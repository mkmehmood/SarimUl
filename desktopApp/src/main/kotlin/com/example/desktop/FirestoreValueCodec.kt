package com.example.desktop

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Date

/** Sentinel equivalent to `FieldValue.serverTimestamp()` for Firestore REST `:commit`. */
data object FirestoreServerTimestamp

/** Explicit epoch timestamp wrapper so Firestore stores a native `timestampValue`. */
data class FirestoreTimestampValue(val epochMillis: Long)

/** Bidirectional converter between Kotlin maps/lists/primitives and Firestore REST JSON Value objects. */
object FirestoreValueCodec {

  fun decodeDocument(docObj: JSONObject): Pair<String, MutableMap<String, Any>> {
    val fullName = docObj.optString("name")
    val docId = fullName.substringAfterLast("/")
    val fields = decodeFields(docObj.optJSONObject("fields"))
    return docId to fields
  }

  fun decodeFields(fieldsObj: JSONObject?): MutableMap<String, Any> {
    val out = linkedMapOf<String, Any>()
    if (fieldsObj == null) return out
    val keys = fieldsObj.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      val v = fieldsObj.optJSONObject(k) ?: continue
      val decoded = decodeValue(v)
      if (decoded != null) {
        out[k] = decoded
      }
    }
    return out
  }

  fun decodeValue(v: JSONObject): Any? = when {
    v.has("nullValue") -> null
    v.has("booleanValue") -> v.getBoolean("booleanValue")
    v.has("integerValue") -> {
      val raw = v.get("integerValue").toString()
      raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: 0L
    }
    v.has("doubleValue") -> v.getDouble("doubleValue")
    v.has("stringValue") -> v.getString("stringValue")
    v.has("timestampValue") -> {
      val iso = v.getString("timestampValue")
      runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }
    v.has("referenceValue") -> v.getString("referenceValue")
    v.has("mapValue") -> {
      val mapFields = v.optJSONObject("mapValue")?.optJSONObject("fields")
      val out = linkedMapOf<String, Any?>()
      if (mapFields != null) {
        val keys = mapFields.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          val child = mapFields.optJSONObject(k)
          out[k] = if (child != null) decodeValue(child) else null
        }
      }
      out
    }
    v.has("arrayValue") -> {
      val arr = v.optJSONObject("arrayValue")?.optJSONArray("values")
      if (arr == null) emptyList<Any?>()
      else (0 until arr.length()).map { idx -> decodeValue(arr.getJSONObject(idx)) }
    }
    else -> null
  }

  fun encodeValue(value: Any?): JSONObject = when (value) {
    null -> JSONObject().put("nullValue", JSONObject.NULL)
    is Boolean -> JSONObject().put("booleanValue", value)
    is Int -> JSONObject().put("integerValue", value.toLong().toString())
    is Long -> JSONObject().put("integerValue", value.toString())
    is Short -> JSONObject().put("integerValue", value.toLong().toString())
    is Byte -> JSONObject().put("integerValue", value.toLong().toString())
    is Float -> {
      val d = if (value.isNaN() || value.isInfinite()) 0.0 else value.toDouble()
      JSONObject().put("doubleValue", d)
    }
    is Double -> {
      val d = if (value.isNaN() || value.isInfinite()) 0.0 else value
      JSONObject().put("doubleValue", d)
    }
    is Number -> JSONObject().put("doubleValue", value.toDouble())
    is FirestoreTimestampValue -> JSONObject().put(
      "timestampValue",
      DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(value.epochMillis)),
    )
    is Date -> JSONObject().put(
      "timestampValue",
      DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(value.time)),
    )
    is Instant -> JSONObject().put("timestampValue", DateTimeFormatter.ISO_INSTANT.format(value))
    is Map<*, *> -> {
      val f = JSONObject()
      for ((mk, mv) in value) {
        if (mv === FirestoreServerTimestamp) continue
        f.put(mk.toString(), encodeValue(mv))
      }
      JSONObject().put("mapValue", JSONObject().put("fields", f))
    }
    is Iterable<*> -> {
      val arr = JSONArray()
      for (item in value) {
        if (item !== FirestoreServerTimestamp) {
          arr.put(encodeValue(item))
        }
      }
      JSONObject().put("arrayValue", JSONObject().put("values", arr))
    }
    is Array<*> -> {
      val arr = JSONArray()
      for (item in value) {
        if (item !== FirestoreServerTimestamp) {
          arr.put(encodeValue(item))
        }
      }
      JSONObject().put("arrayValue", JSONObject().put("values", arr))
    }
    else -> JSONObject().put("stringValue", value.toString())
  }

  private fun collectMergeDetails(
    prefix: String,
    map: Map<*, *>,
    fieldsOut: JSONObject,
    maskOut: MutableList<String>,
    transformsOut: MutableList<String>,
  ) {
    for ((rawKey, value) in map) {
      val k = rawKey?.toString() ?: continue
      val path = if (prefix.isEmpty()) k else "$prefix.$k"
      when {
        value === FirestoreServerTimestamp -> {
          transformsOut += path
        }
        value == null -> {
          // Omitting from `fields` while including in `updateMask` deletes the field on Firestore.
          maskOut += path
        }
        value is Map<*, *> && containsServerTimestamp(value) -> {
          val childFields = JSONObject()
          collectMergeDetails(path, value, childFields, maskOut, transformsOut)
          if (childFields.length() > 0) {
            fieldsOut.put(k, JSONObject().put("mapValue", JSONObject().put("fields", childFields)))
          }
        }
        else -> {
          fieldsOut.put(k, encodeValue(value))
          maskOut += path
        }
      }
    }
  }

  private fun collectReplaceDetails(
    prefix: String,
    map: Map<*, *>,
    fieldsOut: JSONObject,
    transformsOut: MutableList<String>,
  ) {
    for ((rawKey, value) in map) {
      val k = rawKey?.toString() ?: continue
      val path = if (prefix.isEmpty()) k else "$prefix.$k"
      when {
        value === FirestoreServerTimestamp -> {
          transformsOut += path
        }
        value == null -> {
          // Skip null on full document creation/replacement just like Android sanitized map.
        }
        value is Map<*, *> && containsServerTimestamp(value) -> {
          val childFields = JSONObject()
          collectReplaceDetails(path, value, childFields, transformsOut)
          fieldsOut.put(k, JSONObject().put("mapValue", JSONObject().put("fields", childFields)))
        }
        else -> {
          fieldsOut.put(k, encodeValue(value))
        }
      }
    }
  }

  private fun containsServerTimestamp(map: Map<*, *>): Boolean =
    map.values.any { v -> v === FirestoreServerTimestamp || (v is Map<*, *> && containsServerTimestamp(v)) }

  fun buildCommitWrite(
    fullDocName: String,
    data: Map<String, Any?>,
    merge: Boolean,
  ): JSONObject {
    val fieldsObj = JSONObject()
    val maskPaths = mutableListOf<String>()
    val transforms = mutableListOf<String>()
    if (merge) {
      collectMergeDetails("", data, fieldsObj, maskPaths, transforms)
    } else {
      collectReplaceDetails("", data, fieldsObj, transforms)
    }

    val transformsArr = JSONArray()
    transforms.forEach { fp ->
      transformsArr.put(
        JSONObject()
          .put("fieldPath", fp)
          .put("setToServerValue", "REQUEST_TIME")
      )
    }

    val write = JSONObject()
    if (merge && maskPaths.isEmpty() && transformsArr.length() > 0) {
      write.put(
        "transform",
        JSONObject()
          .put("document", fullDocName)
          .put("fieldTransforms", transformsArr)
      )
      return write
    }

    write.put(
      "update",
      JSONObject()
        .put("name", fullDocName)
        .put("fields", fieldsObj)
    )
    if (merge) {
      write.put("updateMask", JSONObject().put("fieldPaths", JSONArray(maskPaths)))
    }
    if (transformsArr.length() > 0) {
      write.put("updateTransforms", transformsArr)
    }
    return write
  }

  fun buildCommitDelete(fullDocName: String): JSONObject =
    JSONObject().put("delete", fullDocName)
}
