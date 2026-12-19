package com.example.desktop

import com.example.data.remote.SarimAddressLookupResult
import com.example.data.remote.SarimIpLocationProvider

/** Compatibility type alias pointing at the shared commonMain [SarimAddressLookupResult]. */
typealias DesktopAddressLookupResult = SarimAddressLookupResult

/**
 * Thin Desktop wrapper delegating all IP geolocation & Nominatim reverse-geocoding to
 * [SarimIpLocationProvider] in `shared/src/commonMain`.
 */
class DesktopLocationProvider(
  ipEndpoints: List<String> = DEFAULT_IP_ENDPOINTS,
  nominatimReverseTemplate: String = DEFAULT_NOMINATIM_TEMPLATE,
  userAgent: String = "SarimDealersDesktop/1.0 (https://sarim.app)",
  cacheTtlMs: Long = 5 * 60 * 1000L,
  nowMs: () -> Long = System::currentTimeMillis,
) {
  private val delegate = SarimIpLocationProvider(
    ipEndpoints = ipEndpoints,
    nominatimReverseTemplate = nominatimReverseTemplate,
    userAgent = userAgent,
    cacheTtlMs = cacheTtlMs,
    nowMs = nowMs,
  )

  suspend fun currentLocationOrNull(): Pair<Double, Double>? = delegate.currentLocationOrNull()

  suspend fun locateApproximateAddress(): DesktopAddressLookupResult = delegate.locateApproximateAddress()

  companion object {
    val DEFAULT_IP_ENDPOINTS: List<String> = SarimIpLocationProvider.DEFAULT_IP_ENDPOINTS
    const val DEFAULT_NOMINATIM_TEMPLATE: String = SarimIpLocationProvider.DEFAULT_NOMINATIM_TEMPLATE

    internal fun parseIpGeoJson(rawJson: String) = SarimIpLocationProvider.parseIpGeoJson(rawJson)
    internal fun parseNominatimAddress(rawJson: String): String? = SarimIpLocationProvider.parseNominatimAddress(rawJson)
    internal fun isValidCoordinatePair(lat: Double, lng: Double): Boolean =
      SarimIpLocationProvider.isValidCoordinatePair(lat, lng)
  }
}
