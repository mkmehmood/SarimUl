package com.example.util.format

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Platform-neutral GPS maths shared by Android ([LocationHelper]) and desktop. */
object GeoDistance {
  const val GPS_CLUSTER_RADIUS_METERS = 150.0
  private const val EARTH_RADIUS_METERS = 6_371_000.0

  private fun toRadians(deg: Double): Double = deg * (PI / 180.0)

  /** Distance in meters using Earth radius 6,371,000 m. */
  fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = toRadians(lat2 - lat1)
    val dLon = toRadians(lon2 - lon1)
    val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
      cos(toRadians(lat1)) * cos(toRadians(lat2)) *
      sin(dLon / 2.0) * sin(dLon / 2.0)
    val c = 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    return EARTH_RADIUS_METERS * c
  }
}
