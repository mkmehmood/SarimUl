package com.example.desktop

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.example.ui.components.SarimPhotoRenderer
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage

/** Desktop [SarimPhotoRenderer] decoding Base64 data URLs, HTTP(S) URLs, and local image files via Skiko. */
object SkikoPhotoRenderer : SarimPhotoRenderer {
  private val cache: MutableMap<String, ImageBitmap> = Collections.synchronizedMap(
    object : LinkedHashMap<String, ImageBitmap>(48, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 48
    }
  )

  @Composable
  override fun rememberModel(raw: String, maxDim: Int): Any? {
    val key = raw.trim()
    val state by produceState<ImageBitmap?>(initialValue = cache[key], key1 = key) {
      if (key.isBlank()) {
        value = null
        return@produceState
      }
      cache[key]?.let {
        value = it
        return@produceState
      }
      value = withContext(Dispatchers.IO) {
        decodeImageBitmap(key)?.also { cache[key] = it }
      }
    }
    return state
  }

  @Composable
  override fun Image(
    model: Any,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
  ) {
    val bmp = model as? ImageBitmap ?: return
    Image(
      bitmap = bmp,
      contentDescription = contentDescription,
      modifier = modifier,
      contentScale = contentScale,
    )
  }

  private fun decodeImageBitmap(raw: String): ImageBitmap? = runCatching {
    val bytes: ByteArray? = when {
      raw.startsWith("data:image", ignoreCase = true) && raw.contains("base64,", ignoreCase = true) -> {
        val payload = raw.substringAfter("base64,").trim()
        Base64.getDecoder().decode(payload)
      }
      raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> {
        val conn = (URL(raw).openConnection() as HttpURLConnection).apply {
          connectTimeout = 5_000
          readTimeout = 8_000
          setRequestProperty("User-Agent", "SarimDealersDesktop/1.0")
        }
        try {
          if (conn.responseCode in 200..299) conn.inputStream.use { it.readBytes() } else null
        } finally {
          conn.disconnect()
        }
      }
      raw.startsWith("file://", ignoreCase = true) -> {
        File(URI(raw)).takeIf { it.exists() }?.readBytes()
      }
      else -> {
        File(raw).takeIf { it.exists() && it.isFile }?.readBytes()
      }
    }
    bytes?.let { SkiaImage.makeFromEncoded(it).toComposeImageBitmap() }
  }.getOrNull()
}
