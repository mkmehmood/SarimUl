package com.example.data.local

/** Persists the last successful sync time. Android backs it with DataStore. */
interface LastSyncStore {
  suspend fun setLastSync(millis: Long)
}
