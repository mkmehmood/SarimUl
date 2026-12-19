package com.example.platform

/** Re-entrant mutual exclusion lock usable from commonMain across Android, Desktop JVM, and iOS. */
expect class SarimLock()

/** Runs [block] while holding [lock]. */
expect fun <T> sarimSynchronized(lock: SarimLock, block: () -> T): T

/** Thread-safe map with optional bounded LRU eviction (replaces ConcurrentHashMap and Collections.synchronizedMap). */
class SarimSyncMap<K, V>(private val maxEntries: Int = 0) {
  private val lock = SarimLock()
  private val backing = LinkedHashMap<K, V>()

  operator fun get(key: K): V? = sarimSynchronized(lock) {
    val v = backing[key] ?: return@sarimSynchronized null
    if (maxEntries > 0) {
      backing.remove(key)
      backing[key] = v
    }
    v
  }

  operator fun set(key: K, value: V) { put(key, value) }

  fun put(key: K, value: V): V? = sarimSynchronized(lock) {
    val prev = backing.remove(key)
    backing[key] = value
    if (maxEntries > 0 && backing.size > maxEntries) {
      val it = backing.entries.iterator()
      if (it.hasNext()) { it.next(); it.remove() }
    }
    prev
  }

  fun putIfAbsent(key: K, value: V): V? = sarimSynchronized(lock) {
    val existing = backing[key]
    if (existing != null) existing else { put(key, value); null }
  }

  fun getOrPut(key: K, defaultValue: () -> V): V = sarimSynchronized(lock) {
    backing[key]?.let { existing ->
      if (maxEntries > 0) {
        backing.remove(key)
        backing[key] = existing
      }
      return@sarimSynchronized existing
    }
    val created = defaultValue()
    put(key, created)
    created
  }

  fun remove(key: K): V? = sarimSynchronized(lock) { backing.remove(key) }

  fun containsKey(key: K): Boolean = sarimSynchronized(lock) { backing.containsKey(key) }

  fun clear() = sarimSynchronized(lock) { backing.clear() }

  val size: Int get() = sarimSynchronized(lock) { backing.size }

  fun keysSnapshot(): Set<K> = sarimSynchronized(lock) { LinkedHashSet(backing.keys) }

  fun valuesSnapshot(): List<V> = sarimSynchronized(lock) { ArrayList(backing.values) }

  fun entriesSnapshot(): List<Pair<K, V>> = sarimSynchronized(lock) { backing.entries.map { it.key to it.value } }
}
