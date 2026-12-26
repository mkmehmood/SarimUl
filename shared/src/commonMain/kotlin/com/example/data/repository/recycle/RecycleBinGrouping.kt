package com.example.data.repository.recycle

import com.example.data.repository.RecycleBinRecord

/**
 * One delete action can soft-delete several rows at once (a sale and its ledger entry, a customer and all of their
 * transactions, a settlement and the sales it covered). The Recycle Bin shows that action once: the main record with the
 * records deleted together listed under it.
 *
 * Records belong to the same delete action when they share a deletion group id, or when one points at the other
 * (ledger entry, linked sale, settlement links) AND both were deleted within [SAME_ACTION_WINDOW_MS] of each other, so a
 * record deleted days later on its own is never folded into an earlier delete.
 */
object RecycleBinGrouping {
  const val SAME_ACTION_WINDOW_MS = 5_000L

  /** Which record leads a group: parents first, then the transaction itself, ledger entries last. */
  private val PRIORITY = listOf(
    "CUSTOMER", "ENTITY", "MATERIAL", "FORMULA", "PURCHASE_LOT", "SETTLEMENT", "SALE", "PAYMENT", "EXPENSE",
    "PRODUCTION", "BATCH", "MATERIAL_SALE", "STOCK_TRANSFER", "PAYMENT_TRANSFER", "RETURN", "MIX_CALC", "LEDGER", "STORE",
  )

  private fun rank(type: String): Int = PRIORITY.indexOf(type).let { if (it < 0) PRIORITY.size else it }

  /**
   * @param groupIdOf deletion group id by record id (only non-blank ids matter)
   * @param links pairs of record ids where one record references the other
   */
  fun groupEntries(
    flat: List<RecycleBinRecord>,
    groupIdOf: Map<String, String>,
    links: Collection<Pair<String, String>>,
  ): List<RecycleBinRecord> {
    if (flat.size < 2) return flat.sortedByDescending { it.deletedAt }
    val parent = IntArray(flat.size) { it }
    fun find(x: Int): Int {
      var r = x
      while (parent[r] != r) r = parent[r]
      var c = x
      while (parent[c] != r) { val n = parent[c]; parent[c] = r; c = n }
      return r
    }
    fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) parent[rb] = ra }

    val indicesById = HashMap<String, MutableList<Int>>()
    flat.forEachIndexed { i, r -> indicesById.getOrPut(r.id) { mutableListOf() } += i }

    // Same deletion group id: always the same delete action.
    val byGroup = HashMap<String, Int>()
    flat.forEachIndexed { i, r ->
      val g = groupIdOf[r.id].orEmpty()
      if (g.isNotBlank()) {
        val first = byGroup[g]
        if (first == null) byGroup[g] = i else union(first, i)
      }
    }
    // A record pointing at another one, deleted in the same moment.
    for ((a, b) in links) {
      val ia = indicesById[a] ?: continue
      val ib = indicesById[b] ?: continue
      for (x in ia) for (y in ib) {
        if (x != y && kotlin.math.abs(flat[x].deletedAt - flat[y].deletedAt) <= SAME_ACTION_WINDOW_MS) union(x, y)
      }
    }

    val components = LinkedHashMap<Int, MutableList<RecycleBinRecord>>()
    flat.forEachIndexed { i, r -> components.getOrPut(find(i)) { mutableListOf() } += r }

    val out = ArrayList<RecycleBinRecord>(components.size)
    for (members in components.values) {
      if (members.size == 1) { out += members[0]; continue }
      val ordered = members.sortedWith(compareBy<RecycleBinRecord> { rank(it.entityType) }.thenBy { it.createdAt }.thenBy { it.id })
      val primary = ordered.first()
      val gid = members.firstNotNullOfOrNull { groupIdOf[it.id]?.takeIf { g -> g.isNotBlank() } }.orEmpty()
      out += primary.copy(groupId = gid, linked = ordered.drop(1).sortedWith(compareBy<RecycleBinRecord> { rank(it.entityType) }.thenBy { it.createdAt }))
    }
    return out.sortedByDescending { it.deletedAt }
  }
}
