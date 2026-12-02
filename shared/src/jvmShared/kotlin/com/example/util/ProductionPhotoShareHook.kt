package com.example.util

import com.example.data.local.ProductionEntryEntity

/** Shared caption/summary helper for captioned production photo sharing on Android & Desktop. */
object SarimProductionCaptions {
  /** Business name printed as the caption header. The store name is intentionally never part of a caption. */
  const val BUSINESS_TITLE = "GULL AND ZUBAIR NASWAR DEALERS"

  /** One caption row: a muted [label] on the left and a bold [value] on the right. */
  data class CaptionRow(val label: String, val value: String, val emphasized: Boolean = false)

  /** Structured caption rows (Date, Gross, Container, Net and, unless redacted, Value). Never cost or profit. */
  fun buildCaptionRows(entry: ProductionEntryEntity, privacyHidden: Boolean): List<CaptionRow> {
    val dateLabel = entry.dateStr.ifBlank { SarimFormat.dateInput(entry.dateEpoch) }
    return buildList {
      add(CaptionRow("Date", dateLabel))
      add(CaptionRow("Gross", SarimFormat.formatKg(entry.grossWeightKg)))
      add(CaptionRow("Container", SarimFormat.formatKg(entry.containerWeightKg)))
      add(CaptionRow("Net", SarimFormat.formatKg(entry.netWeightKg), emphasized = true))
      if (!privacyHidden) {
        add(CaptionRow("Value", SarimFormat.formatRs(entry.totalValue, false, false), emphasized = true))
      }
    }
  }

  /** Plain-text form of [buildCaptionRows] ("Label: value"), without the business title or store name. */
  fun buildCaptionLines(entry: ProductionEntryEntity, privacyHidden: Boolean): List<String> =
    buildCaptionRows(entry, privacyHidden).map { "${it.label}: ${it.value}" }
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
