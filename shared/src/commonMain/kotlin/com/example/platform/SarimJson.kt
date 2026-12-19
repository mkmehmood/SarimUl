package com.example.platform

/**
 * Pure Kotlin Multiplatform RFC-8259 JSON library providing an `org.json`-compatible API
 * (`SarimJsonObject`, `SarimJsonArray`, `SarimJsonNull`) so existing Firestore/backup/settings
 * serialization stays byte-compatible across Android, Desktop JVM, and iOS with zero JVM imports.
 */
class SarimJsonException(message: String) : RuntimeException(message)

object SarimJsonNull {
  override fun toString(): String = "null"
}

class SarimJsonObject {
  private val map = LinkedHashMap<String, Any?>()

  constructor()

  constructor(source: String) {
    val parsed = SarimJsonParser(source).parseValue()
    if (parsed !is SarimJsonObject) {
      throw SarimJsonException("Expected JSON object")
    }
    map.putAll(parsed.map)
  }

  constructor(entries: Map<*, *>) {
    for ((k, v) in entries) {
      if (k != null) {
        map[k.toString()] = wrapValue(v)
      }
    }
  }

  fun put(key: String, value: Any?): SarimJsonObject {
    if (value == null) {
      map.remove(key)
    } else {
      map[key] = wrapValue(value)
    }
    return this
  }

  fun put(key: String, value: Boolean): SarimJsonObject {
    map[key] = value
    return this
  }

  fun put(key: String, value: Int): SarimJsonObject {
    map[key] = value
    return this
  }

  fun put(key: String, value: Long): SarimJsonObject {
    map[key] = value
    return this
  }

  fun put(key: String, value: Double): SarimJsonObject {
    map[key] = value
    return this
  }

  fun putOpt(key: String?, value: Any?): SarimJsonObject {
    if (key != null && value != null) map[key] = wrapValue(value)
    return this
  }

  fun remove(key: String): Any? = map.remove(key)

  fun has(key: String): Boolean = map.containsKey(key)

  fun isNull(key: String): Boolean {
    val v = map[key]
    return v == null || v === SarimJsonNull
  }

  fun length(): Int = map.size

  fun keys(): Iterator<String> = map.keys.iterator()

  fun keySet(): Set<String> = LinkedHashSet(map.keys)

  fun opt(key: String): Any? = map[key]

  fun get(key: String): Any = map[key] ?: throw SarimJsonException("No value for $key")

  fun optString(key: String, fallback: String = ""): String {
    val v = map[key] ?: return fallback
    if (v === SarimJsonNull) return fallback
    return when (v) {
      is String -> v
      else -> v.toString()
    }
  }

  fun getString(key: String): String = when (val v = map[key]) {
    is String -> v
    null, SarimJsonNull -> throw SarimJsonException("No string value for $key")
    else -> throw SarimJsonException("Value for $key is not a string")
  }

  fun optBoolean(key: String, fallback: Boolean = false): Boolean = when (val v = map[key]) {
    is Boolean -> v
    is String -> when {
      v.equals("true", ignoreCase = true) -> true
      v.equals("false", ignoreCase = true) -> false
      else -> fallback
    }
    else -> fallback
  }

  fun getBoolean(key: String): Boolean = when (val v = map[key]) {
    is Boolean -> v
    is String -> when {
      v.equals("true", ignoreCase = true) -> true
      v.equals("false", ignoreCase = true) -> false
      else -> throw SarimJsonException("Value for $key is not a boolean")
    }
    else -> throw SarimJsonException("No boolean value for $key")
  }

  fun optInt(key: String, fallback: Int = 0): Int = when (val v = map[key]) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull() ?: v.toDoubleOrNull()?.toInt() ?: fallback
    else -> fallback
  }

  fun optLong(key: String, fallback: Long = 0L): Long = when (val v = map[key]) {
    is Number -> v.toLong()
    is String -> v.toLongOrNull() ?: v.toDoubleOrNull()?.toLong() ?: fallback
    else -> fallback
  }

  fun optDouble(key: String, fallback: Double = Double.NaN): Double = when (val v = map[key]) {
    is Number -> v.toDouble()
    is String -> v.toDoubleOrNull() ?: fallback
    else -> fallback
  }

  fun optJSONObject(key: String): SarimJsonObject? = map[key] as? SarimJsonObject

  fun getJSONObject(key: String): SarimJsonObject =
    map[key] as? SarimJsonObject ?: throw SarimJsonException("No object value for $key")

  fun optJSONArray(key: String): SarimJsonArray? = map[key] as? SarimJsonArray

  fun getJSONArray(key: String): SarimJsonArray =
    map[key] as? SarimJsonArray ?: throw SarimJsonException("No array value for $key")

  override fun toString(): String = toString(0)

  fun toString(indentFactor: Int): String = buildString {
    writeObject(this, map, indentFactor, 0)
  }

  companion object {
    val NULL: Any = SarimJsonNull

    internal fun wrapValue(v: Any?): Any? = when (v) {
      null -> SarimJsonNull
      SarimJsonNull, is Boolean, is Int, is Long, is Double, is Float, is Short, is Byte, is String,
      is SarimJsonObject, is SarimJsonArray -> v
      is Map<*, *> -> SarimJsonObject(v)
      is Collection<*> -> SarimJsonArray(v)
      is Array<*> -> SarimJsonArray(v.toList())
      else -> v.toString()
    }

    internal fun writeValue(sb: StringBuilder, v: Any?, indentFactor: Int, depth: Int) {
      when (v) {
        null, SarimJsonNull -> sb.append("null")
        is Boolean -> sb.append(if (v) "true" else "false")
        is Number -> {
          val d = v.toDouble()
          if (d.isNaN() || d.isInfinite()) sb.append("null")
          else if (v is Long || v is Int || v is Short || v is Byte) sb.append(v.toString())
          else sb.append(formatJsonDouble(d))
        }
        is String -> writeQuotedString(sb, v)
        is SarimJsonObject -> writeObject(sb, v.map, indentFactor, depth)
        is SarimJsonArray -> writeArray(sb, v.items, indentFactor, depth)
        else -> writeQuotedString(sb, v.toString())
      }
    }

    private fun formatJsonDouble(d: Double): String {
      if (d == 0.0) return "0"
      val l = d.toLong()
      return if (l.toDouble() == d && d > -1e15 && d < 1e15) l.toString() else d.toString()
    }

    internal fun writeObject(sb: StringBuilder, entries: Map<String, Any?>, indentFactor: Int, depth: Int) {
      if (entries.isEmpty()) {
        sb.append("{}")
        return
      }
      sb.append('{')
      val pretty = indentFactor > 0
      var first = true
      for ((k, v) in entries) {
        if (!first) sb.append(',')
        first = false
        if (pretty) {
          sb.append('\n')
          appendIndent(sb, (depth + 1) * indentFactor)
        }
        writeQuotedString(sb, k)
        sb.append(if (pretty) ": " else ":")
        writeValue(sb, v, indentFactor, depth + 1)
      }
      if (pretty) {
        sb.append('\n')
        appendIndent(sb, depth * indentFactor)
      }
      sb.append('}')
    }

    internal fun writeArray(sb: StringBuilder, items: List<Any?>, indentFactor: Int, depth: Int) {
      if (items.isEmpty()) {
        sb.append("[]")
        return
      }
      sb.append('[')
      val pretty = indentFactor > 0
      for (i in items.indices) {
        if (i > 0) sb.append(',')
        if (pretty) {
          sb.append('\n')
          appendIndent(sb, (depth + 1) * indentFactor)
        }
        writeValue(sb, items[i], indentFactor, depth + 1)
      }
      if (pretty) {
        sb.append('\n')
        appendIndent(sb, depth * indentFactor)
      }
      sb.append(']')
    }

    private fun appendIndent(sb: StringBuilder, count: Int) {
      repeat(count) { sb.append(' ') }
    }

    internal fun writeQuotedString(sb: StringBuilder, s: String) {
      sb.append('"')
      for (c in s) {
        when (c) {
          '"' -> sb.append("\\\"")
          '\\' -> sb.append("\\\\")
          '\b' -> sb.append("\\b")
          '\u000C' -> sb.append("\\f")
          '\n' -> sb.append("\\n")
          '\r' -> sb.append("\\r")
          '\t' -> sb.append("\\t")
          else -> if (c.code < 0x20) {
            sb.append("\\u")
            sb.append(c.code.toString(16).padStart(4, '0'))
          } else {
            sb.append(c)
          }
        }
      }
      sb.append('"')
    }
  }
}

class SarimJsonArray {
  internal val items = ArrayList<Any?>()

  constructor()

  constructor(source: String) {
    val parsed = SarimJsonParser(source).parseValue()
    if (parsed !is SarimJsonArray) {
      throw SarimJsonException("Expected JSON array")
    }
    items.addAll(parsed.items)
  }

  constructor(collection: Collection<*>) {
    for (v in collection) items.add(SarimJsonObject.wrapValue(v))
  }

  fun length(): Int = items.size

  fun put(value: Any?): SarimJsonArray {
    items.add(SarimJsonObject.wrapValue(value))
    return this
  }

  fun put(index: Int, value: Any?): SarimJsonArray {
    while (items.size <= index) items.add(SarimJsonNull)
    items[index] = SarimJsonObject.wrapValue(value)
    return this
  }

  fun isNull(index: Int): Boolean {
    val v = items.getOrNull(index)
    return v == null || v === SarimJsonNull
  }

  fun opt(index: Int): Any? = items.getOrNull(index)

  fun get(index: Int): Any = items.getOrNull(index) ?: throw SarimJsonException("Index $index out of bounds")

  fun optString(index: Int, fallback: String = ""): String {
    val v = items.getOrNull(index) ?: return fallback
    if (v === SarimJsonNull) return fallback
    return if (v is String) v else v.toString()
  }

  fun optInt(index: Int, fallback: Int = 0): Int = when (val v = items.getOrNull(index)) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull() ?: v.toDoubleOrNull()?.toInt() ?: fallback
    else -> fallback
  }

  fun optLong(index: Int, fallback: Long = 0L): Long = when (val v = items.getOrNull(index)) {
    is Number -> v.toLong()
    is String -> v.toLongOrNull() ?: v.toDoubleOrNull()?.toLong() ?: fallback
    else -> fallback
  }

  fun optDouble(index: Int, fallback: Double = Double.NaN): Double = when (val v = items.getOrNull(index)) {
    is Number -> v.toDouble()
    is String -> v.toDoubleOrNull() ?: fallback
    else -> fallback
  }

  fun optBoolean(index: Int, fallback: Boolean = false): Boolean = when (val v = items.getOrNull(index)) {
    is Boolean -> v
    is String -> when {
      v.equals("true", ignoreCase = true) -> true
      v.equals("false", ignoreCase = true) -> false
      else -> fallback
    }
    else -> fallback
  }

  fun optJSONObject(index: Int): SarimJsonObject? = items.getOrNull(index) as? SarimJsonObject

  fun getJSONObject(index: Int): SarimJsonObject =
    items.getOrNull(index) as? SarimJsonObject ?: throw SarimJsonException("No object at index $index")

  fun optJSONArray(index: Int): SarimJsonArray? = items.getOrNull(index) as? SarimJsonArray

  fun getJSONArray(index: Int): SarimJsonArray =
    items.getOrNull(index) as? SarimJsonArray ?: throw SarimJsonException("No array at index $index")

  override fun toString(): String = toString(0)

  fun toString(indentFactor: Int): String = buildString {
    SarimJsonObject.writeArray(this, items, indentFactor, 0)
  }
}

private class SarimJsonParser(private val src: String) {
  private var pos = 0

  fun parseValue(): Any? {
    skipWs()
    if (pos >= src.length) throw SarimJsonException("Unexpected end of JSON")
    val value = when (src[pos]) {
      '{' -> parseObject()
      '[' -> parseArray()
      '"' -> parseString()
      't' -> { expectLiteral("true"); true }
      'f' -> { expectLiteral("false"); false }
      'n' -> { expectLiteral("null"); SarimJsonNull }
      '-', in '0'..'9' -> parseNumber()
      else -> throw SarimJsonException("Unexpected char '${src[pos]}' at index $pos")
    }
    skipWs()
    return value
  }

  private fun parseObject(): SarimJsonObject {
    pos++ // '{'
    val obj = SarimJsonObject()
    skipWs()
    if (pos < src.length && src[pos] == '}') { pos++; return obj }
    while (pos < src.length) {
      skipWs()
      if (pos >= src.length || src[pos] != '"') throw SarimJsonException("Expected string key at index $pos")
      val key = parseString()
      skipWs()
      if (pos >= src.length || src[pos] != ':') throw SarimJsonException("Expected ':' at index $pos")
      pos++
      val v = parseValue()
      if (v === SarimJsonNull) {
        obj.put(key, SarimJsonNull)
      } else {
        obj.put(key, v)
      }
      skipWs()
      if (pos >= src.length) throw SarimJsonException("Unterminated object")
      when (src[pos]) {
        ',' -> pos++
        '}' -> { pos++; return obj }
        else -> throw SarimJsonException("Expected ',' or '}' at index $pos")
      }
    }
    throw SarimJsonException("Unterminated object")
  }

  private fun parseArray(): SarimJsonArray {
    pos++ // '['
    val arr = SarimJsonArray()
    skipWs()
    if (pos < src.length && src[pos] == ']') { pos++; return arr }
    while (pos < src.length) {
      arr.put(parseValue())
      skipWs()
      if (pos >= src.length) throw SarimJsonException("Unterminated array")
      when (src[pos]) {
        ',' -> pos++
        ']' -> { pos++; return arr }
        else -> throw SarimJsonException("Expected ',' or ']' at index $pos")
      }
    }
    throw SarimJsonException("Unterminated array")
  }

  private fun parseString(): String {
    pos++ // '"'
    val sb = StringBuilder()
    while (pos < src.length) {
      val c = src[pos++]
      if (c == '"') return sb.toString()
      if (c == '\\') {
        if (pos >= src.length) throw SarimJsonException("Unterminated escape")
        when (val esc = src[pos++]) {
          '"', '\\', '/' -> sb.append(esc)
          'b' -> sb.append('\b')
          'f' -> sb.append('\u000C')
          'n' -> sb.append('\n')
          'r' -> sb.append('\r')
          't' -> sb.append('\t')
          'u' -> {
            if (pos + 4 > src.length) throw SarimJsonException("Invalid unicode escape")
            val hex = src.substring(pos, pos + 4)
            pos += 4
            val code = hex.toIntOrNull(16) ?: throw SarimJsonException("Invalid unicode escape \\u$hex")
            sb.append(code.toChar())
          }
          else -> sb.append(esc)
        }
      } else {
        sb.append(c)
      }
    }
    throw SarimJsonException("Unterminated string")
  }

  private fun parseNumber(): Number {
    val start = pos
    if (src[pos] == '-') pos++
    while (pos < src.length && src[pos].isDigit()) pos++
    var isFloat = false
    if (pos < src.length && src[pos] == '.') {
      isFloat = true
      pos++
      while (pos < src.length && src[pos].isDigit()) pos++
    }
    if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
      isFloat = true
      pos++
      if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
      while (pos < src.length && src[pos].isDigit()) pos++
    }
    val token = src.substring(start, pos)
    return if (isFloat) {
      token.toDoubleOrNull() ?: throw SarimJsonException("Invalid number '$token'")
    } else {
      val l = token.toLongOrNull() ?: return token.toDoubleOrNull() ?: throw SarimJsonException("Invalid number '$token'")
      if (l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l
    }
  }

  private fun expectLiteral(lit: String) {
    if (!src.startsWith(lit, pos)) throw SarimJsonException("Expected '$lit' at index $pos")
    pos += lit.length
  }

  private fun skipWs() {
    while (pos < src.length && (src[pos] == ' ' || src[pos] == '\t' || src[pos] == '\n' || src[pos] == '\r')) pos++
  }
}
