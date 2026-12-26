package com.example.data.model

/**
 * Recycle Bin visibility rules (`recycleCollections`, `recycleFilters`,
 * `isRecycleRecordAllowed`, `recycleAmountText`):
 * - Non-admin sessions only see Recycle Bin items for the tabs granted by their roles.
 * - Money-restricted roles (`userrole` without `REP`/`ADMIN`) only see non-monetary quantities (`kg`, `units`);
 *   currency figures are redacted.
 */
object RecycleBinScope {
  val ALL_FILTER_OPTIONS = listOf(
    "All Tabs",
    "Sales Tab",
    "Rep Tab",
    "Manufacturing Tab",
    "Calculator Tab",
    "Factory Tab",
    "Payments Tab",
    "Daily Ledger",
    "Formula Store",
  )

  private fun tabCategoryForMainTab(tab: MainTab): String? = when (tab) {
    MainTab.PRODUCTION -> "Manufacturing Tab"
    MainTab.FACTORY -> "Factory Tab"
    MainTab.SALES -> "Sales Tab"
    MainTab.PAYMENTS -> "Payments Tab"
    MainTab.REP_SALES -> "Rep Tab"
    MainTab.CALCULATOR -> "Calculator Tab"
    MainTab.OVERVIEW -> null
  }

  private val QUANTITY_REGEX = Regex("^[-\\d.,\\s]+(kg|units?)$", RegexOption.IGNORE_CASE)

  fun allowedTabCategories(activeRoles: Set<UserRole>): Set<String>? {
    if (UserRole.ADMIN in activeRoles) return null
    val roleTabs = RolesHelper.tabsForRoles(RolesHelper.fromUserRoleSet(activeRoles))
    return roleTabs.mapNotNull(::tabCategoryForMainTab).toSet()
  }

  fun allowedFilterOptions(activeRoles: Set<UserRole>): List<String> {
    val allowed = allowedTabCategories(activeRoles) ?: return ALL_FILTER_OPTIONS
    return listOf("All Tabs") + ALL_FILTER_OPTIONS.drop(1).filter { it in allowed }
  }

  private val ADMIN_ONLY_ENTITY_TYPES: Set<String> = setOf(
    "MATERIAL",
    "PURCHASE_LOT",
    "MATERIAL_SALE",
    "FORMULA",
    "MIX_CALC",
    "STORE",
  )

  fun isCategoryAllowed(tabCategory: String, activeRoles: Set<UserRole>): Boolean {
    val allowed = allowedTabCategories(activeRoles) ?: return true
    return tabCategory in allowed
  }

  fun isRecordAllowed(tabCategory: String, entityType: String = "", activeRoles: Set<UserRole>): Boolean {
    if (UserRole.ADMIN in activeRoles) return true
    if (entityType.uppercase() in ADMIN_ONLY_ENTITY_TYPES) return false
    return isCategoryAllowed(tabCategory, activeRoles)
  }

  fun redactRecycleAmount(amountText: String, hideMoneyFigures: Boolean): String {
    val trimmed = amountText.trim()
    if (trimmed.isEmpty()) return ""
    if (!hideMoneyFigures) return trimmed
    return if (QUANTITY_REGEX.matches(trimmed)) trimmed else "••••"
  }
}
