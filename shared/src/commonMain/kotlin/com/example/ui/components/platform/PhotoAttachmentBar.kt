package com.example.ui.components.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Platform hook for the photo picker / camera strip used by forms. Android installs the real
 * implementation (gallery + in-app camera) at startup; elsewhere it draws nothing.
 */
object SarimPhotoAttachments {
  var bar: @Composable (
    photoUris: List<String>,
    onAddUris: (List<String>) -> Unit,
    onClearAll: () -> Unit,
    onViewPhotos: (Int) -> Unit,
    modifier: Modifier,
    onError: ((String) -> Unit)?,
    compact: Boolean,
  ) -> Unit = { _, _, _, _, _, _, _ -> }
}

@Composable
fun PhotoAttachmentBar(
  photoUris: List<String>,
  onAddUris: (List<String>) -> Unit,
  onClearAll: () -> Unit,
  onViewPhotos: (Int) -> Unit,
  modifier: Modifier = Modifier,
  onError: ((String) -> Unit)? = null,
  /** Camera icon only (48dp), for sitting in a row beside form fields. */
  compact: Boolean = false,
) = SarimPhotoAttachments.bar(photoUris, onAddUris, onClearAll, onViewPhotos, modifier, onError, compact)
