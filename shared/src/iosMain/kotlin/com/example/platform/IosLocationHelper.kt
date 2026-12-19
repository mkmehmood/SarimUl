package com.example.platform

import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreLocation.CLAuthorizationStatus
import platform.CoreLocation.CLGeocoder
import platform.CoreLocation.CLLocation
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.CLPlacemark
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted
import platform.CoreLocation.kCLLocationAccuracyHundredMeters
import platform.Foundation.NSError
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Native iOS CoreLocation + CLGeocoder helper providing real GPS fixes and reverse-geocoded addresses
 * matching Android `LocationHelper`.
 */
@OptIn(ExperimentalForeignApi::class)
object IosLocationHelper {
  private var activeManager: CLLocationManager? = null
  private var activeDelegate: NSObject? = null

  private fun isAuthorized(status: CLAuthorizationStatus): Boolean =
    status == kCLAuthorizationStatusAuthorizedWhenInUse || status == kCLAuthorizationStatusAuthorizedAlways

  suspend fun currentLocationOrNull(timeoutMs: Long = 10_000L): Pair<Double, Double>? =
    withTimeoutOrNull(timeoutMs) {
      suspendCancellableCoroutine { cont ->
        dispatch_async(dispatch_get_main_queue()) {
          val mgr = CLLocationManager()
          val status = mgr.authorizationStatus
          if (status == kCLAuthorizationStatusDenied || status == kCLAuthorizationStatusRestricted) {
            if (cont.isActive) cont.resume(null)
            return@dispatch_async
          }

          fun finish(pair: Pair<Double, Double>?) {
            mgr.stopUpdatingLocation()
            mgr.delegate = null
            if (activeManager === mgr) {
              activeManager = null
              activeDelegate = null
            }
            if (cont.isActive) cont.resume(pair)
          }

          val delegate = object : NSObject(), CLLocationManagerDelegateProtocol {
            override fun locationManager(manager: CLLocationManager, didUpdateLocations: List<*>) {
              val loc = didUpdateLocations.lastOrNull() as? CLLocation
              if (loc != null) {
                val coords = loc.coordinate.useContents { latitude to longitude }
                finish(coords)
              } else {
                finish(null)
              }
            }

            override fun locationManager(manager: CLLocationManager, didFailWithError: NSError) {
              finish(null)
            }

            override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
              val st = manager.authorizationStatus
              if (isAuthorized(st)) {
                manager.requestLocation()
              } else if (st == kCLAuthorizationStatusDenied || st == kCLAuthorizationStatusRestricted) {
                finish(null)
              }
            }
          }

          activeManager = mgr
          activeDelegate = delegate
          mgr.desiredAccuracy = kCLLocationAccuracyHundredMeters
          mgr.delegate = delegate

          cont.invokeOnCancellation {
            dispatch_async(dispatch_get_main_queue()) {
              mgr.stopUpdatingLocation()
              mgr.delegate = null
              if (activeManager === mgr) {
                activeManager = null
                activeDelegate = null
              }
            }
          }

          if (status == kCLAuthorizationStatusNotDetermined) {
            mgr.requestWhenInUseAuthorization()
          } else {
            mgr.requestLocation()
          }
        }
      }
    }

  suspend fun resolveCurrentAddress(): Pair<String?, String> {
    val coords = currentLocationOrNull()
      ?: return null to "Enable Location permission in iOS Settings to capture the current address."
    val (lat, lng) = coords
    return suspendCancellableCoroutine { cont ->
      val geocoder = CLGeocoder()
      val loc = CLLocation(latitude = lat, longitude = lng)
      geocoder.reverseGeocodeLocation(loc) { placemarks, _ ->
        val pm = placemarks?.firstOrNull() as? CLPlacemark
        if (pm == null) {
          val fallback = "${formatCoord(lat)}, ${formatCoord(lng)}"
          if (cont.isActive) cont.resume(fallback to "Captured GPS coordinates.")
        } else {
          val parts = listOfNotNull(
            pm.name?.takeIf { it.isNotBlank() },
            pm.subLocality?.takeIf { it.isNotBlank() },
            pm.locality?.takeIf { it.isNotBlank() },
            pm.administrativeArea?.takeIf { it.isNotBlank() },
          ).distinct()
          val formatted = parts.joinToString(", ").ifBlank { "${formatCoord(lat)}, ${formatCoord(lng)}" }
          if (cont.isActive) cont.resume(formatted to "Captured current GPS address.")
        }
      }
    }
  }

  private fun formatCoord(v: Double): String = SarimNumberFormat.fixed(v, 5)
}
