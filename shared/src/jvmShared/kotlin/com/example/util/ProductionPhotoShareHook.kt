package com.example.util

import com.example.data.local.ProductionEntryEntity

/** Shared caption/summary helper for captioned production photo sharing on Android & Desktop. */
object SarimProductionCaptions {
  /** Business name printed as the caption header. The store name is intentionally never part of a caption. */
  const val BUSINESS_TITLE = "GULL AND ZUBAIR NASWAR DEALERS"

  /** One caption row: a muted [label] on the left and a bold [value] on the right. */
  data class CaptionRow(val label: String, val value: String, val emphasized: Boolean = false)

  /**
   * Redesigned photo caption: business [title] and [date] on top, a tile per weight stat ([stats]: Gross,
   * Container, Net — Net emphasised) and, unless redacted, a full-width [total] value strip. No store name.
   */
  data class CaptionCard(
    val title: String,
    val date: String,
    val stats: List<CaptionRow>,
    val total: CaptionRow?,
  )

  fun buildCaptionCard(group: DayStoreGroup, privacyHidden: Boolean): CaptionCard {
    val rows = buildCaptionRows(group, privacyHidden)
    return CaptionCard(
      title = BUSINESS_TITLE,
      date = group.dateLabel,
      stats = rows.filter { it.label == "Gross" || it.label == "Container" || it.label == "Net" },
      total = rows.firstOrNull { it.label == "Value" },
    )
  }

  /** All entries of one store on one day (returns are kept apart), shared as a single captioned unit. */
  data class DayStoreGroup(
    val dateLabel: String,
    val storeKey: String,
    val storeName: String,
    val entries: List<ProductionEntryEntity>,
  ) {
    val grossWeightKg: Double get() = entries.sumOf { it.grossWeightKg }
    val containerWeightKg: Double get() = entries.sumOf { it.containerWeightKg }
    val netWeightKg: Double get() = entries.sumOf { it.netWeightKg }
    val totalValue: Double get() = entries.sumOf { it.totalValue }
  }

  /** Groups entries per day per store (one or many entries each), oldest entry first inside a group. */
  fun groupByDayAndStore(entries: List<ProductionEntryEntity>): List<DayStoreGroup> =
    entries
      .groupBy { Triple(it.dateStr.ifBlank { SarimFormat.dateInput(it.dateEpoch) }, it.storeKey, it.isReturn) }
      .map { (k, list) ->
        val sorted = list.sortedBy { it.createdAt }
        DayStoreGroup(k.first, k.second, sorted.first().storeName.ifBlank { k.second }, sorted)
      }
      .sortedBy { it.entries.first().dateEpoch }

  /** Structured caption rows for one group (Date, Gross, Container, Net and, unless redacted, Value). Never cost or profit. */
  fun buildCaptionRows(group: DayStoreGroup, privacyHidden: Boolean): List<CaptionRow> =
    buildList {
      add(CaptionRow("Date", group.dateLabel))
      add(CaptionRow("Gross", SarimFormat.formatKg(group.grossWeightKg)))
      add(CaptionRow("Container", SarimFormat.formatKg(group.containerWeightKg)))
      add(CaptionRow("Net", SarimFormat.formatKg(group.netWeightKg), emphasized = true))
      if (!privacyHidden) {
        add(CaptionRow("Value", SarimFormat.formatRs(group.totalValue, true, false), emphasized = true))
      }
    }

  /** Caption rows for a single entry (a group of one). */
  fun buildCaptionRows(entry: ProductionEntryEntity, privacyHidden: Boolean): List<CaptionRow> =
    buildCaptionRows(groupByDayAndStore(listOf(entry)).first(), privacyHidden)

  /**
   * Message shared with the photos (WhatsApp-friendly): bold business header, then one block per store/day with
   * Date, Gross, Container, Net and (unless redacted) Value, and a grand total when several days are shared.
   * Never the store name.
   */
  fun buildSummaryText(entries: List<ProductionEntryEntity>, privacyHidden: Boolean): String {
    val groups = groupByDayAndStore(entries)
    if (groups.isEmpty()) return ""
    val blocks = groups.map { g ->
      buildList {
        add("📅 ${g.dateLabel}")
        add("⚖️ Gross: ${SarimFormat.formatKg(g.grossWeightKg)}")
        add("📦 Container: ${SarimFormat.formatKg(g.containerWeightKg)}")
        add("✅ Net: *${SarimFormat.formatKg(g.netWeightKg)}*")
        if (!privacyHidden) add("💰 Value: *${SarimFormat.formatRs(g.totalValue, true, false)}*")
      }.joinToString("\n")
    }
    return buildList {
      add("*$BUSINESS_TITLE*")
      add("")
      add(blocks.joinToString("\n──────────\n"))
      if (groups.size > 1) {
        add("")
        add("Σ ${groups.size} days · Net *${SarimFormat.formatKg(groups.sumOf { it.netWeightKg })}*")
      }
    }.joinToString("\n")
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
