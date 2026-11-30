package com.example.util

import com.example.data.local.ProductionEntryEntity

/** Platform hook for sharing captioned production photos. Android installs the real handler. */
object SarimProductionPhotoShare {
  @Volatile
  var handler: (suspend (List<ProductionEntryEntity>, Boolean, (suspend (String) -> String?)?) -> Result<Pair<Int, ShareOutcome>>)? = null

  suspend fun share(
    entries: List<ProductionEntryEntity>,
    privacyHidden: Boolean,
    resolve: (suspend (String) -> String?)? = null,
  ): Result<Pair<Int, ShareOutcome>> =
    handler?.invoke(entries, privacyHidden, resolve)
      ?: Result.failure(UnsupportedOperationException("Photo sharing is not available on this platform yet"))
}
