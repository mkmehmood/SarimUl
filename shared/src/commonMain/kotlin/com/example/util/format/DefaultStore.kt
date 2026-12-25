package com.example.util.format

import com.example.data.local.StoreEntity

/** Key of the KV row (local-only config) that remembers which store is the default for Calculator / Rep Sales pricing. */
const val DEFAULT_STORE_KV_KEY = "default_store_key"

object DefaultStore {
  /**
   * The store whose sale price drives the Calculator and Rep Sales tabs.
   * Falls back to the first live store when nothing is set or the chosen store was deleted.
   */
  fun resolve(stores: List<StoreEntity>, defaultKey: String): StoreEntity? {
    val live = stores.filter { !it.isDeleted }
    return live.firstOrNull { it.storeKey == defaultKey } ?: live.firstOrNull()
  }
}
