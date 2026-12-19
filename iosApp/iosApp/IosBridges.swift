import CommonCrypto
import CryptoKit
import Foundation
import Security
import SarimShared

final class AppleCryptoBridge: IosCryptoBridge {
  func randomBytes(size: Int32) -> KotlinByteArray {
    var raw = [UInt8](repeating: 0, count: Int(max(0, size)))
    if !raw.isEmpty {
      let status = SecRandomCopyBytes(kSecRandomDefault, raw.count, &raw)
      precondition(status == errSecSuccess, "SecRandomCopyBytes failed with status \(status)")
    }
    return toKotlinBytes(raw)
  }

  func sha1(data: KotlinByteArray) -> KotlinByteArray {
    let bytes = toSwiftData(data)
    let digest = Insecure.SHA1.hash(data: bytes)
    return toKotlinBytes(Array(digest))
  }

  func sha256(data: KotlinByteArray) -> KotlinByteArray {
    let bytes = toSwiftData(data)
    let digest = SHA256.hash(data: bytes)
    return toKotlinBytes(Array(digest))
  }

  func hmacSha512(key: KotlinByteArray, data: KotlinByteArray) -> KotlinByteArray {
    let symKey = SymmetricKey(data: toSwiftData(key))
    let mac = HMAC<SHA512>.authenticationCode(for: toSwiftData(data), using: symKey)
    return toKotlinBytes(Array(mac))
  }

  func pbkdf2HmacSha512(
    passwordUtf8: KotlinByteArray,
    salt: KotlinByteArray,
    iterations: Int32,
    keyBytes: Int32
  ) -> KotlinByteArray {
    var pwd = Array(toSwiftData(passwordUtf8))
    defer {
      for i in pwd.indices { pwd[i] = 0 }
    }
    let saltArr = Array(toSwiftData(salt))
    var out = [UInt8](repeating: 0, count: Int(keyBytes))
    let status = pwd.withUnsafeBytes { pwdBuf in
      saltArr.withUnsafeBytes { saltBuf in
        out.withUnsafeMutableBytes { outBuf in
          CCKeyDerivationPBKDF(
            CCPBKDFAlgorithm(kCCPBKDF2),
            pwdBuf.baseAddress?.assumingMemoryBound(to: Int8.self),
            pwd.count,
            saltBuf.baseAddress?.assumingMemoryBound(to: UInt8.self),
            saltArr.count,
            CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA512),
            UInt32(max(1, iterations)),
            outBuf.baseAddress?.assumingMemoryBound(to: UInt8.self),
            Int(keyBytes)
          )
        }
      }
    }
    precondition(status == kCCSuccess, "CCKeyDerivationPBKDF failed with status \(status)")
    return toKotlinBytes(out)
  }

  func aes256GcmEncrypt(
    key: KotlinByteArray,
    iv: KotlinByteArray,
    plaintext: KotlinByteArray,
    tagBits: Int32
  ) -> KotlinByteArray {
    precondition(tagBits == 128, "CryptoKit AES-GCM supports 128-bit tags only (got \(tagBits))")
    do {
      let symKey = SymmetricKey(data: toSwiftData(key))
      let nonce = try AES.GCM.Nonce(data: toSwiftData(iv))
      let sealed = try AES.GCM.seal(toSwiftData(plaintext), using: symKey, nonce: nonce)
      return toKotlinBytes(Array(sealed.ciphertext + sealed.tag))
    } catch {
      fatalError("AES-GCM encrypt failed: \(error)")
    }
  }

  func aes256GcmDecrypt(
    key: KotlinByteArray,
    iv: KotlinByteArray,
    ciphertextWithTag: KotlinByteArray,
    tagBits: Int32
  ) -> KotlinByteArray {
    precondition(tagBits == 128, "CryptoKit AES-GCM supports 128-bit tags only (got \(tagBits))")
    let tagLen = Int(tagBits) / 8
    let combined = toSwiftData(ciphertextWithTag)
    guard combined.count >= tagLen else {
      fatalError("AES-GCM ciphertext too short for \(tagLen)-byte tag")
    }
    do {
      let ct = combined.prefix(combined.count - tagLen)
      let tag = combined.suffix(tagLen)
      let symKey = SymmetricKey(data: toSwiftData(key))
      let nonce = try AES.GCM.Nonce(data: toSwiftData(iv))
      let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ct, tag: tag)
      let plain = try AES.GCM.open(box, using: symKey)
      return toKotlinBytes(Array(plain))
    } catch {
      fatalError("AES-GCM decrypt failed: \(error)")
    }
  }
}

private final class NoRedirectDelegate: NSObject, URLSessionTaskDelegate {
  func urlSession(
    _ session: URLSession,
    task: URLSessionTask,
    willPerformHTTPRedirection response: HTTPURLResponse,
    newRequest request: URLRequest,
    completionHandler: @escaping (URLRequest?) -> Void
  ) {
    completionHandler(nil)
  }
}

final class AppleHttpBridge: IosHttpBridge {
  func request(
    method: String,
    url: String,
    headers: [String: String],
    body: KotlinByteArray?,
    connectTimeoutMs: Int32,
    readTimeoutMs: Int32,
    followRedirects: Bool
  ) -> PlatformHttpResponse {
    guard let parsedUrl = URL(string: url) else {
      return PlatformHttpResponse(code: 0, body: toKotlinBytes([]), headers: [:])
    }
    var req = URLRequest(url: parsedUrl)
    req.httpMethod = method
    req.timeoutInterval = Double(max(connectTimeoutMs, readTimeoutMs)) / 1000.0
    for (k, v) in headers {
      req.setValue(v, forHTTPHeaderField: k)
    }
    if let body = body {
      req.httpBody = toSwiftData(body)
    }
    let session: URLSession
    let delegate: NoRedirectDelegate?
    if followRedirects {
      session = URLSession.shared
      delegate = nil
    } else {
      let d = NoRedirectDelegate()
      delegate = d
      session = URLSession(configuration: .ephemeral, delegate: d, delegateQueue: nil)
    }
    defer {
      if delegate != nil {
        session.finishTasksAndInvalidate()
      }
    }
    let sem = DispatchSemaphore(value: 0)
    var statusCode: Int32 = 0
    var respBody = Data()
    var respHeaders: [String: String] = [:]
    let task = session.dataTask(with: req) { data, response, _ in
      if let http = response as? HTTPURLResponse {
        statusCode = Int32(http.statusCode)
        for (k, v) in http.allHeaderFields {
          respHeaders[String(describing: k).lowercased()] = String(describing: v)
        }
      }
      if let data = data {
        respBody = data
      }
      sem.signal()
    }
    task.resume()
    _ = sem.wait(timeout: .now() + req.timeoutInterval + 5.0)
    return PlatformHttpResponse(code: statusCode, body: toKotlinBytes(Array(respBody)), headers: respHeaders)
  }
}

private func toSwiftData(_ arr: KotlinByteArray) -> Data {
  var bytes = [UInt8](repeating: 0, count: Int(arr.size))
  for i in 0..<bytes.count {
    bytes[i] = UInt8(bitPattern: arr.get(index: Int32(i)))
  }
  return Data(bytes)
}

private func toKotlinBytes(_ bytes: [UInt8]) -> KotlinByteArray {
  let out = KotlinByteArray(size: Int32(bytes.count))
  for i in 0..<bytes.count {
    out.set(index: Int32(i), value: Int8(bitPattern: bytes[i]))
  }
  return out
}
