package com.example.data.remote

import com.example.platform.SarimHttp
import com.example.platform.SarimJsonObject
import com.example.platform.SarimNumberFormat
import com.example.platform.epochMillis
import com.example.platform.lowerAscii
import com.example.platform.sarimIoDispatcher
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Result of an approximate IP geolocation + OpenStreetMap Nominatim reverse-geocode lookup. */
data class SarimAddressLookupResult(
  val coordinates: Pair<Double, Double>?,
  val address: String?,
  val isApproximate: Boolean,
  val statusMessage: String,
)

/**
 * Pure Kotlin Multiplatform approximate geolocation + Nominatim reverse-geocoding client
 * powered by shared Ktor [SarimHttp] and [SarimJsonObject] (`commonMain` — zero `java.net` / `org.json`).
 *
 * Results are always marked approximate (ISP / city-level) so callers show an explicit
 * "Approximate" label in the UI and never overwrite exact GPS fixes.
 */
class SarimIpLocationProvider(
  private val ipEndpoints: List<String> = DEFAULT_IP_ENDPOINTS,
  private val nominatimReverseTemplate: String = DEFAULT_NOMINATIM_TEMPLATE,
  private val userAgent: String = "SarimDealers/1.0 (https://sarim.app)",
  private val cacheTtlMs: Long = 5 * 60 * 1000L,
  private val nowMs: () -> Long = ::epochMillis,
) {
  companion object {
    val DEFAULT_IP_ENDPOINTS: List<String> = listOf(
      "https://ipapi.co/json/",
      "https://ipwho.is/",
      "http://ip-api.com/json/?fields=status,lat,lon,city,regionName,country",
    )
    const val DEFAULT_NOMINATIM_TEMPLATE: String =
      "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%s&lon=%s&zoom=16&addressdetails=1"

    fun parseIpGeoJson(rawJson: String): IpGeoFix? = runCatching {
      val json = SarimJsonObject(rawJson)
      if (json.has("success") && !json.optBoolean("success", true)) return@runCatching null
      if (json.has("status") && json.optString("status").lowerAscii() == "fail") return@runCatching null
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
      ).distinctBy { it.lowerAscii() }.joinToString(", ")

      IpGeoFix(
        latitude = lat,
        longitude = lng,
        fallbackLabel = fallbackArea.takeIf { it.isNotBlank() },
      )
    }.getOrNull()

    fun parseNominatimAddress(rawJson: String): String? = runCatching {
      val json = SarimJsonObject(rawJson)
      val addrObj = json.optJSONObject("address")
      val parts = buildList {
        if (addrObj != null) {
          firstNonBlank(addrObj, "neighbourhood", "suburb", "quarter", "city_district", "hamlet")?.let(::add)
          firstNonBlank(addrObj, "city", "town", "village", "municipality", "county", "state_district")?.let(::add)
          firstNonBlank(addrObj, "state", "region", "country")?.let(::add)
        }
      }.distinctBy { it.lowerAscii() }

      when {
        parts.isNotEmpty() -> parts.joinToString(", ")
        else -> json.optString("display_name").trim().takeIf { it.isNotBlank() }
      }
    }.getOrNull()

    private fun firstNonBlank(obj: SarimJsonObject, vararg keys: String): String? =
      keys.firstNotNullOfOrNull { k -> obj.optString(k).trim().takeIf { it.isNotEmpty() } }

    private fun parseCoord(obj: SarimJsonObject, key: String): Double? {
      if (!obj.has(key) || obj.isNull(key)) return null
      val raw = obj.opt(key)
      val num = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull()
        else -> null
      }
      return num?.takeIf { it.isFinite() }
    }

    fun isValidCoordinatePair(lat: Double, lng: Double): Boolean {
      if (!lat.isFinite() || !lng.isFinite()) return false
      if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return false
      if (lat == 0.0 && lng == 0.0) return false
      return true
    }

    internal fun formatTemplate(template: String, latStr: String, lngStr: String): String {
      var firstReplaced = false
      val sb = StringBuilder(template.length + latStr.length + lngStr.length)
      var i = 0
      while (i < template.length) {
        if (i + 1 < template.length && template[i] == '%' && template[i + 1] == 's') {
          sb.append(if (!firstReplaced) latStr else lngStr)
          firstReplaced = true
          i += 2
        } else {
          sb.append(template[i])
          i++
        }
      }
      return sb.toString()
    }
  }

  data class IpGeoFix(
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

  suspend fun currentLocationOrNull(): Pair<Double, Double>? = withContext(sarimIoDispatcher) {
    resolveFix()?.let { it.latitude to it.longitude }
  }

  suspend fun locateApproximateAddress(): SarimAddressLookupResult = withContext(sarimIoDispatcher) {
    val fix = resolveFix()
    if (fix == null) {
      return@withContext SarimAddressLookupResult(
        coordinates = null,
        address = null,
        isApproximate = true,
        statusMessage = "Approximate location unavailable (offline or blocked); enter address manually.",
      )
    }

    val reverse = resolveReverseAddress(fix)
    val coordLabel = "${SarimNumberFormat.fixed(fix.latitude, 4)}, ${SarimNumberFormat.fixed(fix.longitude, 4)}"
    val resolvedAddress = reverse?.takeIf { it.isNotBlank() }
      ?: fix.fallbackLabel?.takeIf { it.isNotBlank() }
      ?: coordLabel

    val sourceNote = if (!reverse.isNullOrBlank()) {
      "Approximate location (IP + OpenStreetMap · $coordLabel) — verify exact street address."
    } else {
      "Approximate location (IP-based · $coordLabel) — verify exact street address."
    }

    SarimAddressLookupResult(
      coordinates = fix.latitude to fix.longitude,
      address = resolvedAddress,
      isApproximate = true,
      statusMessage = sourceNote,
    )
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
    val url = formatTemplate(
      nominatimReverseTemplate,
      SarimNumberFormat.fixed(fix.latitude, 6),
      SarimNumberFormat.fixed(fix.longitude, 6),
    )
    val body = fetchJson(url) ?: return@withLock null
    val parsed = parseNominatimAddress(body)
    if (parsed != null) {
      cached = CachedFix(fix, resolvedAddress = parsed, fetchedAtMs = now)
    }
    parsed
  }

  private suspend fun fetchJson(urlString: String): String? = runCatching {
    val resp = SarimHttp.get(
      url = urlString,
      headers = mapOf(
        "User-Agent" to userAgent,
        "Accept" to "application/json",
        "Accept-Language" to "en",
      ),
      connectTimeoutMs = 5_000L,
      readTimeoutMs = 7_000L,
    )
    if (resp.isSuccessful) resp.bodyText() else null
  }.getOrNull()
}
