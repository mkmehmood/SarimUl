package com.example.desktop

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.example.platform.SarimHttp
import com.example.platform.SarimSyncMap
import com.example.platform.sarimIoDispatcher
import com.example.ui.components.SarimPhotoRenderer
import java.io.File
import java.net.URI
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage

/**
 * Desktop [SarimPhotoRenderer] decoding Base64 data URLs, HTTP(S) URLs (via shared Ktor [SarimHttp]),
 * and local image files via Skiko — matching [com.example.ui.components.IosPhotoRenderer].
 */
@OptIn(ExperimentalEncodingApi::class)
object SkikoPhotoRenderer : SarimPhotoRenderer {
  private val cache = SarimSyncMap<String, ImageBitmap>(maxEntries = 48)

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
      value = withContext(sarimIoDispatcher) {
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

  private suspend fun decodeImageBitmap(raw: String): ImageBitmap? = runCatching {
    val bytes: ByteArray? = when {
      raw.startsWith("data:image", ignoreCase = true) && raw.contains("base64,", ignoreCase = true) -> {
        val payload = raw.substringAfter("base64,").replace(Regex("\\s+"), "")
        Base64.decode(payload)
      }
      raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> {
        val resp = SarimHttp.get(
          url = raw,
          headers = mapOf("User-Agent" to "SarimDealersDesktop/1.0"),
          connectTimeoutMs = 5_000L,
          readTimeoutMs = 8_000L,
        )
        if (resp.isSuccessful) resp.body else null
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
