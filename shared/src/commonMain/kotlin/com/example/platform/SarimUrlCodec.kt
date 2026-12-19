package com.example.platform

/**
 * Pure Kotlin Multiplatform URI parser and UTF-8 percent-encoder/decoder
 * replacing `java.net.URI`, `java.net.URL`, `java.net.URLEncoder`, and `java.net.URLDecoder`.
 */
data class SarimUri(
  val raw: String,
  val scheme: String?,
  val host: String?,
  val port: Int,
  val path: String,
  val rawQuery: String?,
  val fragment: String?,
  val schemeSpecificPart: String,
) {
  /** Resolves a possibly relative [location] against this URI (for HTTP redirects). */
  fun resolve(location: String): SarimUri? {
    val loc = location.trim()
    if (loc.isEmpty()) return null
    val parsed = parse(loc)
    if (parsed != null && !parsed.scheme.isNullOrEmpty()) return parsed
    if (loc.startsWith("//")) return parse("${scheme ?: "https"}:$loc")
    val baseScheme = scheme ?: return null
    val baseHost = host ?: return null
    val portPart = if (port > 0) ":$port" else ""
    val authority = "$baseScheme://$baseHost$portPart"
    return if (loc.startsWith("/")) {
      parse(authority + loc)
    } else {
      val dir = path.substringBeforeLast('/', "")
      val joined = if (dir.isEmpty()) "/$loc" else "$dir/$loc"
      parse(authority + joined)
    }
  }

  companion object {
    fun parse(raw: String): SarimUri? {
      if (raw.isEmpty()) return null
      // Reject control chars or whitespace inside URI (matches java.net.URI strictness).
      for (c in raw) {
        if (c.code <= 0x20 || c.code == 0x7F) return null
      }
      var rest = raw
      val fragIdx = rest.indexOf('#')
      val fragment = if (fragIdx >= 0) {
        val f = rest.substring(fragIdx + 1)
        rest = rest.substring(0, fragIdx)
        f
      } else null

      val colonIdx = rest.indexOf(':')
      val scheme: String?
      val schemeSpecificPart: String
      if (colonIdx > 0 && isValidScheme(rest.substring(0, colonIdx))) {
        scheme = rest.substring(0, colonIdx)
        schemeSpecificPart = rest.substring(colonIdx + 1)
        rest = schemeSpecificPart
      } else {
        scheme = null
        schemeSpecificPart = rest
      }

      val qIdx = rest.indexOf('?')
      val rawQuery = if (qIdx >= 0) {
        val q = rest.substring(qIdx + 1)
        rest = rest.substring(0, qIdx)
        q
      } else null

      var host: String? = null
      var port = -1
      var path = rest
      if (rest.startsWith("//")) {
        val afterSlashes = rest.substring(2)
        val pathStart = afterSlashes.indexOf('/')
        val authority = if (pathStart >= 0) afterSlashes.substring(0, pathStart) else afterSlashes
        path = if (pathStart >= 0) afterSlashes.substring(pathStart) else ""
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.startsWith('[')) {
          val close = hostPort.indexOf(']')
          if (close > 0) {
            host = hostPort.substring(0, close + 1)
            val portStr = hostPort.substring(close + 1).removePrefix(":")
            if (portStr.isNotEmpty()) port = portStr.toIntOrNull() ?: return null
          } else return null
        } else {
          val pColon = hostPort.lastIndexOf(':')
          if (pColon >= 0) {
            host = hostPort.substring(0, pColon).ifEmpty { null }
            val portStr = hostPort.substring(pColon + 1)
            if (portStr.isNotEmpty()) port = portStr.toIntOrNull() ?: return null
          } else {
            host = hostPort.ifEmpty { null }
          }
        }
      }

      return SarimUri(
        raw = raw,
        scheme = scheme,
        host = host,
        port = port,
        path = path,
        rawQuery = rawQuery,
        fragment = fragment,
        schemeSpecificPart = schemeSpecificPart,
      )
    }

    private fun isValidScheme(s: String): Boolean {
      if (s.isEmpty() || !s[0].isLetter()) return false
      return s.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }
    }
  }
}

object SarimUrlCodec {
  private val HEX = "0123456789ABCDEF".toCharArray()

  /** UTF-8 form URL encoding matching `java.net.URLEncoder.encode(s, "UTF-8")` (space -> '+'). */
  fun encode(value: String): String {
    val bytes = value.encodeToByteArray()
    val sb = StringBuilder(bytes.size + 8)
    for (b in bytes) {
      val c = b.toInt() and 0xFF
      when {
        c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code ||
          c == '-'.code || c == '_'.code || c == '.'.code || c == '*'.code -> sb.append(c.toChar())
        c == ' '.code -> sb.append('+')
        else -> {
          sb.append('%')
          sb.append(HEX[c ushr 4])
          sb.append(HEX[c and 0x0F])
        }
      }
    }
    return sb.toString()
  }

  /** RFC 3986 percent-encoding (space -> %20) suitable for path segments or URLs. */
  fun encodeSegment(value: String): String = encode(value).replace("+", "%20")

  /** UTF-8 URL decoding matching `java.net.URLDecoder.decode(s, "UTF-8")` ('+' -> space). */
  fun decode(value: String): String {
    val out = ArrayList<Byte>(value.length)
    var i = 0
    while (i < value.length) {
      val ch = value[i]
      when {
        ch == '+' -> {
          out.add(' '.code.toByte())
          i++
        }
        ch == '%' && i + 2 < value.length -> {
          val hi = hexVal(value[i + 1])
          val lo = hexVal(value[i + 2])
          if (hi >= 0 && lo >= 0) {
            out.add(((hi shl 4) or lo).toByte())
            i += 3
          } else {
            out.add(ch.code.toByte())
            i++
          }
        }
        else -> {
          val encoded = ch.toString().encodeToByteArray()
          for (b in encoded) out.add(b)
          i++
        }
      }
    }
    return out.toByteArray().decodeToString()
  }

  private fun hexVal(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
  }
}
