package com.example.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * Minimal iOS Keychain helper storing sensitive credentials (Firebase refresh/ID tokens and
 * PBKDF2 lock secrets) with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` instead of
 * plaintext `NSUserDefaults`.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object IosKeychain {
  private const val SERVICE = "com.gullzubair.sarim"

  private inline fun <T> withRetained(obj: Any, block: (CFTypeRef?) -> T): T {
    val ref = CFBridgingRetain(obj)
    return try {
      block(ref)
    } finally {
      if (ref != null) CFRelease(ref)
    }
  }

  fun setString(account: String, value: String): Boolean {
    val nsData = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: return false
    return withRetained(SERVICE) { svcRef ->
      withRetained(account) { acctRef ->
        withRetained(nsData) { dataRef ->
          val query = CFDictionaryCreateMutable(null, 3, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
            ?: return@withRetained false
          try {
            CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionarySetValue(query, kSecAttrService, svcRef)
            CFDictionarySetValue(query, kSecAttrAccount, acctRef)

            val updateAttrs = CFDictionaryCreateMutable(null, 2, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
              ?: return@withRetained false
            try {
              CFDictionarySetValue(updateAttrs, kSecValueData, dataRef)
              CFDictionarySetValue(updateAttrs, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
              val status = SecItemUpdate(query, updateAttrs)
              if (status == errSecSuccess) {
                true
              } else if (status == errSecItemNotFound) {
                CFDictionarySetValue(query, kSecValueData, dataRef)
                CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                SecItemAdd(query, null) == errSecSuccess
              } else {
                false
              }
            } finally {
              CFRelease(updateAttrs)
            }
          } finally {
            CFRelease(query)
          }
        }
      }
    }
  }

  fun getString(account: String): String? = withRetained(SERVICE) { svcRef ->
    withRetained(account) { acctRef ->
      val query = CFDictionaryCreateMutable(null, 5, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        ?: return@withRetained null
      try {
        CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionarySetValue(query, kSecAttrService, svcRef)
        CFDictionarySetValue(query, kSecAttrAccount, acctRef)
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        CFDictionarySetValue(query, kSecMatchLimit, kSecMatchLimitOne)
        memScoped {
          val result = alloc<CFTypeRefVar>()
          val status = SecItemCopyMatching(query, result.ptr)
          if (status != errSecSuccess) return@withRetained null
          val data = CFBridgingRelease(result.value) as? NSData ?: return@withRetained null
          val len = data.length.toInt()
          if (len <= 0) return@withRetained ""
          val bytes = data.bytes?.readBytes(len) ?: return@withRetained null
          bytes.decodeToString()
        }
      } finally {
        CFRelease(query)
      }
    }
  }

  fun delete(account: String): Boolean = withRetained(SERVICE) { svcRef ->
    withRetained(account) { acctRef ->
      val query = CFDictionaryCreateMutable(null, 3, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        ?: return@withRetained false
      try {
        CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionarySetValue(query, kSecAttrService, svcRef)
        CFDictionarySetValue(query, kSecAttrAccount, acctRef)
        val status = SecItemDelete(query)
        status == errSecSuccess || status == errSecItemNotFound
      } finally {
        CFRelease(query)
      }
    }
  }
}
