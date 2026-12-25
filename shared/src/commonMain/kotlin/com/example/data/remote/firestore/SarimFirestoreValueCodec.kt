package com.example.data.remote.firestore

import com.example.platform.PlatformTime
import com.example.platform.SarimJsonArray
import com.example.platform.SarimJsonNull
import com.example.platform.SarimJsonObject

/** Sentinel equivalent to `FieldValue.serverTimestamp()` for Firestore REST `:commit`. */
data object SarimServerTimestamp

/** Explicit epoch timestamp wrapper so Firestore stores a native `timestampValue`. */
data class SarimTimestampValue(val epochMillis: Long)

/**
 * Pure Kotlin Multiplatform bidirectional converter between Kotlin maps/lists/primitives
 * and Firestore REST JSON Value objects (`commonMain`, zero `org.json` / `java.time`).
 */
object SarimFirestoreValueCodec {

  fun decodeDocument(docObj: SarimJsonObject): Pair<String, MutableMap<String, Any>> {
    val fullName = docObj.optString("name")
    val docId = fullName.substringAfterLast("/")
    val fields = decodeFields(docObj.optJSONObject("fields"))
    return docId to fields
  }

  fun decodeFields(fieldsObj: SarimJsonObject?): MutableMap<String, Any> {
    val out = linkedMapOf<String, Any>()
    if (fieldsObj == null) return out
    val keys = fieldsObj.keys()
    while (keys.hasNext()) {
      val k = keys.next()
      val v = fieldsObj.optJSONObject(k) ?: continue
      val decoded = decodeValue(v)
      if (decoded != null) out[k] = decoded
    }
    return out
  }

  fun decodeValue(v: SarimJsonObject): Any? = when {
    v.has("nullValue") -> null
    v.has("booleanValue") -> v.optBoolean("booleanValue")
    v.has("integerValue") -> {
      val raw = v.opt("integerValue")?.toString().orEmpty()
      raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: 0L
    }
    v.has("doubleValue") -> v.optDouble("doubleValue", 0.0)
    v.has("stringValue") -> v.optString("stringValue")
    v.has("timestampValue") -> {
      val iso = v.optString("timestampValue")
      PlatformTime.parseIsoInstant(iso) ?: 0L
    }
    v.has("referenceValue") -> v.optString("referenceValue")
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
      else (0 until arr.length()).map { idx ->
        arr.optJSONObject(idx)?.let { decodeValue(it) }
      }
    }
    else -> null
  }

  fun encodeValue(value: Any?): SarimJsonObject = when (value) {
    null, SarimJsonNull -> SarimJsonObject().put("nullValue", SarimJsonNull)
    is Boolean -> SarimJsonObject().put("booleanValue", value)
    is Int -> SarimJsonObject().put("integerValue", value.toLong().toString())
    is Long -> SarimJsonObject().put("integerValue", value.toString())
    is Short -> SarimJsonObject().put("integerValue", value.toLong().toString())
    is Byte -> SarimJsonObject().put("integerValue", value.toLong().toString())
    is Float -> {
      val d = if (value.isNaN() || value.isInfinite()) 0.0 else value.toDouble()
      SarimJsonObject().put("doubleValue", d)
    }
    is Double -> {
      val d = if (value.isNaN() || value.isInfinite()) 0.0 else value
      SarimJsonObject().put("doubleValue", d)
    }
    is SarimTimestampValue -> SarimJsonObject().put("timestampValue", PlatformTime.utcIsoString(value.epochMillis))
    is Map<*, *> -> {
      val f = SarimJsonObject()
      for ((mk, mv) in value) {
        if (mv === SarimServerTimestamp) continue
        f.put(mk.toString(), encodeValue(mv))
      }
      SarimJsonObject().put("mapValue", SarimJsonObject().put("fields", f))
    }
    is Iterable<*> -> {
      val arr = SarimJsonArray()
      for (item in value) {
        if (item !== SarimServerTimestamp) arr.put(encodeValue(item))
      }
      SarimJsonObject().put("arrayValue", SarimJsonObject().put("values", arr))
    }
    is Array<*> -> {
      val arr = SarimJsonArray()
      for (item in value) {
        if (item !== SarimServerTimestamp) arr.put(encodeValue(item))
      }
      SarimJsonObject().put("arrayValue", SarimJsonObject().put("values", arr))
    }
    else -> SarimJsonObject().put("stringValue", value.toString())
  }

  private fun collectMergeDetails(
    prefix: String,
    map: Map<*, *>,
    fieldsOut: SarimJsonObject,
    maskOut: MutableList<String>,
    transformsOut: MutableList<String>,
  ) {
    for ((rawKey, value) in map) {
      val k = rawKey?.toString() ?: continue
      val path = if (prefix.isEmpty()) k else "$prefix.$k"
      when {
        value === SarimServerTimestamp -> transformsOut += path
        value == null -> maskOut += path
        value is Map<*, *> && containsServerTimestamp(value) -> {
          val childFields = SarimJsonObject()
          collectMergeDetails(path, value, childFields, maskOut, transformsOut)
          if (childFields.length() > 0) {
            fieldsOut.put(k, SarimJsonObject().put("mapValue", SarimJsonObject().put("fields", childFields)))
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
    fieldsOut: SarimJsonObject,
    transformsOut: MutableList<String>,
  ) {
    for ((rawKey, value) in map) {
      val k = rawKey?.toString() ?: continue
      val path = if (prefix.isEmpty()) k else "$prefix.$k"
      when {
        value === SarimServerTimestamp -> transformsOut += path
        value == null -> Unit
        value is Map<*, *> && containsServerTimestamp(value) -> {
          val childFields = SarimJsonObject()
          collectReplaceDetails(path, value, childFields, transformsOut)
          fieldsOut.put(k, SarimJsonObject().put("mapValue", SarimJsonObject().put("fields", childFields)))
        }
        else -> fieldsOut.put(k, encodeValue(value))
      }
    }
  }

  private fun containsServerTimestamp(map: Map<*, *>): Boolean =
    map.values.any { v -> v === SarimServerTimestamp || (v is Map<*, *> && containsServerTimestamp(v)) }

  fun buildCommitWrite(
    fullDocName: String,
    data: Map<String, Any?>,
    merge: Boolean,
  ): SarimJsonObject {
    val fieldsObj = SarimJsonObject()
    val maskPaths = mutableListOf<String>()
    val transforms = mutableListOf<String>()
    if (merge) {
      collectMergeDetails("", data, fieldsObj, maskPaths, transforms)
    } else {
      collectReplaceDetails("", data, fieldsObj, transforms)
    }

    val transformsArr = SarimJsonArray()
    transforms.forEach { fp ->
      transformsArr.put(
        SarimJsonObject()
          .put("fieldPath", fp)
          .put("setToServerValue", "REQUEST_TIME"),
      )
    }

    val write = SarimJsonObject()
    if (merge && maskPaths.isEmpty() && transformsArr.length() > 0) {
      write.put(
        "transform",
        SarimJsonObject()
          .put("document", fullDocName)
          .put("fieldTransforms", transformsArr),
      )
      return write
    }

    write.put(
      "update",
      SarimJsonObject()
        .put("name", fullDocName)
        .put("fields", fieldsObj),
    )
    if (merge) {
      write.put("updateMask", SarimJsonObject().put("fieldPaths", SarimJsonArray(maskPaths)))
    }
    if (transformsArr.length() > 0) {
      write.put("updateTransforms", transformsArr)
    }
    return write
  }

  fun buildCommitDelete(fullDocName: String): SarimJsonObject =
    SarimJsonObject().put("delete", fullDocName)
}
