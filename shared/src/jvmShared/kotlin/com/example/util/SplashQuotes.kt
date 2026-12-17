package com.example.util

import java.net.HttpURLConnection
import java.net.URL
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Where the saved quotes live (web: localStorage `splashQuotePool` / `splashQuoteSeen`). */
interface SplashQuoteStore {
  fun get(key: String): String?
  fun set(key: String, value: String)
}

class InMemorySplashQuoteStore : SplashQuoteStore {
  private val map = HashMap<String, String>()
  @Synchronized override fun get(key: String): String? = map[key]
  @Synchronized override fun set(key: String, value: String) { map[key] = value }
}

/**
 * The web splash's quote pool (index.html): each start shows the next saved quote, the pool is topped up
 * from the internet in the background when it runs low, and a quote is never saved twice. With no saved
 * quote (first start, or no connection yet) a built-in one is shown.
 */
object SplashQuotes {
  const val POOL_KEY = "splashQuotePool"
  const val SEEN_KEY = "splashQuoteSeen"
  const val REFILL_BELOW = 15
  const val POOL_MAX = 60
  const val SEEN_MAX = 500
  private const val MIN_LEN = 20
  private const val MAX_LEN = 150

  data class Quote(val id: String, val text: String, val author: String)

  fun parsePool(json: String?): List<Quote> = try {
    val arr = JSONArray(json ?: "[]")
    (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      val q = o.optString("q"); val a = o.optString("a")
      if (q.isBlank() || a.isBlank()) null else Quote(o.optString("id"), q, a)
    }
  } catch (e: Exception) { emptyList() }

  fun encodePool(list: List<Quote>): String =
    JSONArray(list.map { JSONObject().put("id", it.id).put("q", it.text).put("a", it.author) }).toString()

  fun parseSeen(json: String?): List<String> = try {
    val arr = JSONArray(json ?: "[]")
    (0 until arr.length()).map { arr.optString(it) }
  } catch (e: Exception) { emptyList() }

  /** Takes the next saved quote off the pool, or a built-in one when there is none. */
  fun next(store: SplashQuoteStore, fallback: List<Pair<String, String>>, random: Random = Random): Pair<String, String> {
    val pool = parsePool(store.get(POOL_KEY)).toMutableList()
    val chosen = if (pool.isNotEmpty()) pool.removeAt(0) else null
    runCatching { store.set(POOL_KEY, encodePool(pool)) }
    return chosen?.let { it.text to it.author } ?: fallback[random.nextInt(fallback.size)]
  }

  /** Web `add`: keeps quotes of a sensible length that were never saved before; returns the new pool and seen list. */
  fun accept(items: List<Quote>, pool: List<Quote>, seen: List<String>): Pair<List<Quote>, List<String>> {
    val newPool = pool.toMutableList()
    val newSeen = seen.toMutableList()
    for (it in items) {
      if (it.id.isBlank() || it.text.length < MIN_LEN || it.text.length > MAX_LEN || it.author.isBlank()) continue
      if (it.id in newSeen) continue
      newSeen += it.id
      newPool += it
    }
    return newPool.takeLast(POOL_MAX) to newSeen.takeLast(SEEN_MAX)
  }

  fun parseDummyJson(body: String): List<Quote> = try {
    val arr = JSONObject(body).optJSONArray("quotes") ?: JSONArray()
    (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      Quote("d" + o.opt("id"), o.optString("quote"), o.optString("author"))
    }
  } catch (e: Exception) { emptyList() }

  fun parseQuotable(body: String): List<Quote> = try {
    val arr = JSONArray(body)
    (0 until arr.length()).mapNotNull { i ->
      val o = arr.optJSONObject(i) ?: return@mapNotNull null
      Quote("q" + o.optString("_id"), o.optString("content"), o.optString("author"))
    }
  } catch (e: Exception) { emptyList() }

  private fun httpGet(url: String): String {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
      c.connectTimeout = 7_000
      c.readTimeout = 7_000
      if (c.responseCode !in 200..299) error("http ${c.responseCode}")
      return c.inputStream.bufferedReader().use { it.readText() }
    } finally { c.disconnect() }
  }

  /** Web `refillQuotes`: when fewer than 15 are saved, fetch more. Never throws; offline simply does nothing. */
  suspend fun refillIfLow(
    store: SplashQuoteStore,
    random: Random = Random,
    fetch: (String) -> String = ::httpGet,
  ) = withContext(Dispatchers.IO) {
    try {
      val pool = parsePool(store.get(POOL_KEY))
      if (pool.size >= REFILL_BELOW) return@withContext
      val seen = parseSeen(store.get(SEEN_KEY))
      var (newPool, newSeen) = accept(parseDummyJson(fetch("https://dummyjson.com/quotes?limit=30&skip=${random.nextInt(1420)}")), pool, seen)
      if (newPool.size == pool.size) {
        val second = runCatching { parseQuotable(fetch("https://api.quotable.io/quotes/random?limit=20&maxLength=150")) }.getOrDefault(emptyList())
        val merged = accept(second, newPool, newSeen)
        newPool = merged.first
        newSeen = merged.second
      }
      store.set(SEEN_KEY, JSONArray(newSeen).toString())
      store.set(POOL_KEY, encodePool(newPool))
    } catch (e: Exception) {
      // Offline or the service is down: the saved quotes and the built-in ones are still there.
    }
  }
}
