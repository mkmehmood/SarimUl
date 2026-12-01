package com.example.util

import com.example.data.local.ProductionEntryEntity

/** Shared caption/summary helper for captioned production photo sharing on Android & Desktop. */
object SarimProductionCaptions {
  fun buildCaptionLines(entry: ProductionEntryEntity, privacyHidden: Boolean): List<String> {
    val dateLabel = entry.dateStr.ifBlank { SarimFormat.dateInput(entry.dateEpoch) }
    val storeLabel = entry.storeName.ifBlank { entry.storeKey }
    return buildList {
      add("$storeLabel · $dateLabel")
      add(
        "Gross: ${SarimFormat.formatKg(entry.grossWeightKg)} | Container: ${SarimFormat.formatKg(entry.containerWeightKg)} | Net: ${SarimFormat.formatKg(entry.netWeightKg)}",
      )
      if (!privacyHidden) {
        add("Value: ${SarimFormat.formatRs(entry.totalValue, false, false)}")
      }
    }
  }
}

/** Platform hook for sharing captioned production photos. Android and Desktop install their handlers. */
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
