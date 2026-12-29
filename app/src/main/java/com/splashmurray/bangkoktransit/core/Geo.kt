package com.splashmurray.bangkoktransit.core

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class LatLon(val lat: Double, val lon: Double)

object Geo {
    /** Straight-line metres. Flat-earth maths is accurate to well under 1% across Bangkok. */
    fun metres(a: LatLon, b: LatLon) = metres(a.lat, a.lon, b.lat, b.lon)

    fun metres(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val k = cos(Math.toRadians((aLat + bLat) / 2))
        return hypot((aLat - bLat) * 111_195.0, (aLon - bLon) * 111_195.0 * k)
    }

    /** True if segments ab and cd cross. */
    fun crosses(a: LatLon, b: LatLon, c: LatLon, d: LatLon): Boolean {
        if (max(a.lat, b.lat) < min(c.lat, d.lat) || min(a.lat, b.lat) > max(c.lat, d.lat) ||
            max(a.lon, b.lon) < min(c.lon, d.lon) || min(a.lon, b.lon) > max(c.lon, d.lon)) return false
        fun side(p: LatLon, q: LatLon, r: LatLon) =
            (q.lon - p.lon) * (r.lat - p.lat) - (q.lat - p.lat) * (r.lon - p.lon)
        return side(a, b, c) * side(a, b, d) <= 0 && side(c, d, a) * side(c, d, b) <= 0
    }
}
