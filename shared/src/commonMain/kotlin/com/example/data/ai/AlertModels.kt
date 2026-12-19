package com.example.data.ai

/** Anything the notification planner can rank and de-duplicate: buyer insights, business insights, audit findings. */
interface AlertItem {
  val key: String
  val severity: InsightSeverity
  val priority: Double
}

/** Which part of the business an alert is about. */
enum class AlertArea(val label: String) {
  SALES("Sales"),
  COLLECTIONS("Collections"),
  RECEIVABLES("Receivables"),
  REPS("Reps"),
  PRODUCTION("Production"),
  FACTORY("Factory"),
  EXPENSES("Expenses"),
  PAYMENTS("Payments"),
  STOCK("Stock"),
  SYNC("Sync"),
  DATA("Data"),
}

/**
 * One business-wide insight or one data-audit finding in the shape the UI and the notifier use.
 * [isAudit] findings come from [DataAuditEngine]; the rest from [BusinessInsightEngine].
 */
data class AppAlert(
  override val key: String,
  val area: AlertArea,
  override val severity: InsightSeverity,
  val title: String,
  val detail: String,
  override val priority: Double,
  val isAudit: Boolean = false,
  /** Set when the alert is about one customer, so a tap can open them. */
  val customerId: String? = null,
  /** For audit findings: what to do about it. */
  val fix: String? = null,
) : AlertItem

data class AlertPlan<T>(
  /** HIGH-severity items, one heads-up notification each. */
  val individual: List<T>,
  /** MEDIUM items (and HIGH overflow), grouped into one digest. */
  val digest: List<T>,
) {
  val isEmpty: Boolean get() = individual.isEmpty() && digest.isEmpty()
}

object AlertPlanner {
  fun <T : AlertItem> plan(
    items: List<T>,
    notified: Map<String, NotifiedMark>,
    today: Long,
    allowNotify: Boolean,
    maxIndividual: Int = 4,
    maxDigest: Int = 8,
    /** Marks whose key this planner does not own are left alone (several planners share one state). */
    owns: (String) -> Boolean = { true },
    shouldNotify: (T) -> Boolean = { it.severity != InsightSeverity.LOW },
    cooldownDays: (T) -> Int = { if (it.severity == InsightSeverity.HIGH) 3 else 7 },
  ): Pair<AlertPlan<T>, Map<String, NotifiedMark>> {
    val active = items.map { it.key }.toSet()
    val kept = notified.filterKeys { !owns(it) || it in active }
    if (!allowNotify) return AlertPlan<T>(emptyList(), emptyList()) to kept

    val due = items
      .filter(shouldNotify)
      .filter { item ->
        val m = kept[item.key]
        m == null || item.severity.ordinal > m.severityOrdinal || today - m.dayIndex >= cooldownDays(item)
      }
      .sortedByDescending { it.priority }
    val individual = due.filter { it.severity == InsightSeverity.HIGH }.take(maxIndividual)
    val digest = due.filter { it !in individual }.take(maxDigest)

    val marks = kept.toMutableMap()
    (individual + digest).forEach { marks[it.key] = NotifiedMark(today, it.severity.ordinal) }
    return AlertPlan(individual, digest) to marks
  }

  /** Alerts about the whole app: business insights notify at MEDIUM and up; audit findings only for errors, and not too often. */
  fun planApp(
    alerts: List<AppAlert>,
    notified: Map<String, NotifiedMark>,
    today: Long,
    allowNotify: Boolean,
  ): Pair<AlertPlan<AppAlert>, Map<String, NotifiedMark>> = plan(
    items = alerts,
    notified = notified,
    today = today,
    allowNotify = allowNotify,
    owns = { it.startsWith("biz|") || it.startsWith("audit|") },
    shouldNotify = { if (it.isAudit) it.severity == InsightSeverity.HIGH else it.severity != InsightSeverity.LOW },
    cooldownDays = { if (it.isAudit) 7 else if (it.severity == InsightSeverity.HIGH) 3 else 7 },
  )
}
