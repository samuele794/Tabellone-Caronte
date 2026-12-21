package com.takaotech.departureboard.sleep

import com.takaotech.departureboard.rfi.LatLng
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Conti sulla sfera terrestre: bastano per raggi di decine di km. */
object GeoMath {
    private const val EARTH_RADIUS_KM = 6371.0088

    /** Distanza in linea d'aria tra [a] e [b], in km (formula dell'emisenoverso). */
    fun distanceKm(a: LatLng, b: LatLng): Double {
        val dLat = (b.lat - a.lat).toRadians()
        val dLon = (b.lon - a.lon).toRadians()
        val h = sin(dLat / 2).let { it * it } +
                cos(a.lat.toRadians()) * cos(b.lat.toRadians()) * sin(dLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_KM * asin(min(1.0, sqrt(h)))
    }

    /** Il punto a [distanceKm] da [from] nella direzione [bearingDegrees] (0 = nord, 90 = est). */
    fun destination(from: LatLng, bearingDegrees: Double, distanceKm: Double): LatLng {
        val angular = distanceKm / EARTH_RADIUS_KM
        val bearing = bearingDegrees.toRadians()
        val lat = from.lat.toRadians()
        val lat2 = asin(sin(lat) * cos(angular) + cos(lat) * sin(angular) * cos(bearing))
        val lon2 = from.lon.toRadians() + atan2(
            sin(bearing) * sin(angular) * cos(lat),
            cos(angular) - sin(lat) * sin(lat2),
        )
        return LatLng(lat2.toDegrees(), lon2.toDegrees())
    }

    /** Il cerchio di raggio [radiusKm] attorno a [center], come anello chiuso di [points] + 1 punti. */
    fun circle(center: LatLng, radiusKm: Double, points: Int = 72): List<LatLng> {
        val ring = (0 until points).map { destination(center, it * 360.0 / points, radiusKm) }
        return ring + ring.first()
    }

    private fun Double.toRadians() = this * PI / 180

    private fun Double.toDegrees() = this * 180 / PI
}
