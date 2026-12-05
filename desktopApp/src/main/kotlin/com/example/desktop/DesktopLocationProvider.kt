package com.example.desktop

import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Result of an approximate desktop location + Nominatim reverse-geocode lookup. */
data class DesktopAddressLookupResult(
  val coordinates: Pair<Double, Double>?,
  val address: String?,
  val isApproximate: Boolean,
  val statusMessage: String,
)

/**
 * Resolves approximate desktop coordinates via public IP geolocation and reverse-geocodes them
 * with OpenStreetMap Nominatim. Results are clearly marked approximate (ISP / city-level) so
 * callers surface an explicit "Approximate" label in the UI and never treat them as exact GPS.
 */
class DesktopLocationProvider(
  private val ipEndpoints: List<String> = DEFAULT_IP_ENDPOINTS,
  private val nominatimReverseTemplate: String = DEFAULT_NOMINATIM_TEMPLATE,
  private val userAgent: String = "SarimDealersDesktop/1.0 (https://sarim.app)",
  private val cacheTtlMs: Long = 5 * 60 * 1000L,
  private val nowMs: () -> Long = System::currentTimeMillis,
) {
  companion object {
    val DEFAULT_IP_ENDPOINTS: List<String> = listOf(
      "https://ipapi.co/json/",
      "https://ipwho.is/",
      "http://ip-api.com/json/?fields=status,lat,lon,city,regionName,country",
    )
    const val DEFAULT_NOMINATIM_TEMPLATE: String =
      "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%s&lon=%s&zoom=16&addressdetails=1"

    internal fun parseIpGeoJson(rawJson: String): IpGeoFix? = runCatching {
      val json = JSONObject(rawJson)
      if (json.has("success") && !json.optBoolean("success", true)) return@runCatching null
      if (json.has("status") && json.optString("status").equals("fail", ignoreCase = true)) return@runCatching null
      if (json.optBoolean("error", false)) return@runCatching null

      val lat = parseCoord(json, "latitude") ?: parseCoord(json, "lat") ?: return@runCatching null
      val lng = parseCoord(json, "longitude") ?: parseCoord(json, "lon") ?: parseCoord(json, "lng") ?: return@runCatching null
      if (!isValidCoordinatePair(lat, lng)) return@runCatching null

      val fallbackArea = listOfNotNull(
        json.optString("city").trim().takeIf { it.isNotEmpty() },
        json.optString("regionName").trim().takeIf { it.isNotEmpty() }
          ?: json.optString("region").trim().takeIf { it.isNotEmpty() },
        json.optString("country_name").trim().takeIf { it.isNotEmpty() }
          ?: json.optString("country").trim().takeIf { it.isNotEmpty() },
      ).distinctBy { it.lowercase(Locale.US) }.joinToString(", ")

      IpGeoFix(
        latitude = lat,
        longitude = lng,
        fallbackLabel = fallbackArea.takeIf { it.isNotBlank() },
      )
    }.getOrNull()

    internal fun parseNominatimAddress(rawJson: String): String? = runCatching {
      val json = JSONObject(rawJson)
      val addrObj = json.optJSONObject("address")
      val parts = buildList {
        if (addrObj != null) {
          firstNonBlank(addrObj, "neighbourhood", "suburb", "quarter", "city_district", "hamlet")?.let(::add)
          firstNonBlank(addrObj, "city", "town", "village", "municipality", "county", "state_district")?.let(::add)
          firstNonBlank(addrObj, "state", "region", "country")?.let(::add)
        }
      }.distinctBy { it.lowercase(Locale.US) }

      when {
        parts.isNotEmpty() -> parts.joinToString(", ")
        else -> json.optString("display_name").trim().takeIf { it.isNotBlank() }
      }
    }.getOrNull()

    private fun firstNonBlank(obj: JSONObject, vararg keys: String): String? =
      keys.firstNotNullOfOrNull { k -> obj.optString(k).trim().takeIf { it.isNotEmpty() } }

    private fun parseCoord(obj: JSONObject, key: String): Double? {
      if (!obj.has(key) || obj.isNull(key)) return null
      val raw = obj.opt(key)
      val num = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull()
        else -> null
      }
      return num?.takeIf { it.isFinite() }
    }

    internal fun isValidCoordinatePair(lat: Double, lng: Double): Boolean {
      if (!lat.isFinite() || !lng.isFinite()) return false
      if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
      if (lat == 0.0 && lng == 0.0) return false
      return true
    }
  }

  internal data class IpGeoFix(
    val latitude: Double,
    val longitude: Double,
    val fallbackLabel: String?,
  )

  private data class CachedFix(
    val fix: IpGeoFix,
    val resolvedAddress: String?,
    val fetchedAtMs: Long,
  )

  private val mutex = Mutex()
  @Volatile private var cached: CachedFix? = null

  suspend fun currentLocationOrNull(): Pair<Double, Double>? = withContext(Dispatchers.IO) {
    resolveFix()?.let { it.latitude to it.longitude }
  }

  suspend fun locateApproximateAddress(): DesktopAddressLookupResult = withContext(Dispatchers.IO) {
    val fix = resolveFix()
    if (fix == null) {
      return@withContext DesktopAddressLookupResult(
        coordinates = null,
        address = null,
        isApproximate = true,
        statusMessage = "Approximate location unavailable (offline or blocked); enter address manually.",
      )
    }

    val reverse = resolveReverseAddress(fix)
    val coordLabel = String.format(Locale.US, "%.4f, %.4f", fix.latitude, fix.longitude)
    val resolvedAddress = reverse?.takeIf { it.isNotBlank() }
      ?: fix.fallbackLabel?.takeIf { it.isNotBlank() }
      ?: coordLabel

    val sourceNote = if (!reverse.isNullOrBlank()) {
      "Approximate location (IP + OpenStreetMap · $coordLabel) — verify exact street address."
    } else {
      "Approximate location (IP-based · $coordLabel) — verify exact street address."
    }

    DesktopAddressLookupResult(
      coordinates = fix.latitude to fix.longitude,
      address = resolvedAddress,
      isApproximate = true,
      statusMessage = sourceNote,
    )
  }

  fun clearCache() {
    cached = null
  }

  private suspend fun resolveFix(): IpGeoFix? = mutex.withLock {
    val existing = cached
    val now = nowMs()
    if (existing != null && now - existing.fetchedAtMs in 0..cacheTtlMs) {
      return@withLock existing.fix
    }
    for (url in ipEndpoints) {
      val body = fetchJson(url) ?: continue
      val parsed = parseIpGeoJson(body) ?: continue
      cached = CachedFix(parsed, resolvedAddress = null, fetchedAtMs = now)
      return@withLock parsed
    }
    null
  }

  private suspend fun resolveReverseAddress(fix: IpGeoFix): String? = mutex.withLock {
    val existing = cached
    val now = nowMs()
    if (existing != null &&
      existing.fix.latitude == fix.latitude &&
      existing.fix.longitude == fix.longitude &&
      existing.resolvedAddress != null &&
      now - existing.fetchedAtMs in 0..cacheTtlMs
    ) {
      return@withLock existing.resolvedAddress
    }
    val url = String.format(
      Locale.US,
      nominatimReverseTemplate,
      String.format(Locale.US, "%.6f", fix.latitude),
      String.format(Locale.US, "%.6f", fix.longitude),
    )
    val body = fetchJson(url) ?: return@withLock null
    val parsed = parseNominatimAddress(body)
    if (parsed != null) {
      cached = CachedFix(fix, resolvedAddress = parsed, fetchedAtMs = now)
    }
    parsed
  }

  private fun fetchJson(urlString: String): String? = runCatching {
    val conn = (URI(urlString).toURL().openConnection() as HttpURLConnection).apply {
      connectTimeout = 5_000
      readTimeout = 7_000
      requestMethod = "GET"
      setRequestProperty("User-Agent", userAgent)
      setRequestProperty("Accept", "application/json")
      setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag().ifBlank { "en" })
    }
    try {
      if (conn.responseCode in 200..299) {
        conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
      } else {
        null
      }
    } finally {
      conn.disconnect()
    }
  }.getOrNull()
}
