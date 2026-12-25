package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.example.sharing.rememberPhotoModel
/** Android implementation of the shared [SarimPhotoRenderer]: Coil + the app's photo store. */
object CoilPhotoRenderer : SarimPhotoRenderer {
  @Composable
  override fun rememberModel(raw: String, maxDim: Int): Any? = rememberPhotoModel(raw, maxDim).value

  @Composable
  override fun Image(
    model: Any,
    contentDescription: String?,
    modifier: Modifier,
    contentScale: ContentScale,
  ) {
    AsyncImage(model = model, contentDescription = contentDescription, contentScale = contentScale, modifier = modifier)
  }
}
