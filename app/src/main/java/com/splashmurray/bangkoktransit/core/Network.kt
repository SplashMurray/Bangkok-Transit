package com.splashmurray.bangkoktransit.core

import java.io.DataInputStream
import java.io.InputStream

enum class Mode(val label: String, val road: Boolean) {
    METRO("BTS, MRT & city rail", false),
    TRAIN("SRT trains", false),
    BUS("Buses", true),
    VAN("Vans", true),
    MINIBUS("Soi minibuses & songthaews", true),
    SUBURBAN("Suburban buses & songthaews", true),
    BOAT("Boats & ferries", false),
    CUSTOM("My songthaews", true),
}

class Stop(val lat: Double, val lon: Double, val nameTh: String, val nameEn: String, val unmarked: Boolean) {
    val pos get() = LatLon(lat, lon)
}

class Route(val mode: Mode, val color: Int, val shortName: String, val nameTh: String, val nameEn: String, val agency: String)

/** Weekly service with dated exceptions. Dates are yyyymmdd. */
class Service(val mask: Int, val start: Int, val end: Int, val exceptions: Map<Int, Boolean>) {
    /** [weekday] 0 = Monday. */
    fun runs(date: Int, weekday: Int) = exceptions[date] ?: (date in start..end && mask shr weekday and 1 == 1)
}

/**
 * One timetable block: running times from the first stop, plus windows of [start, end, headway]
 * seconds after midnight at the first stop. Headway 0 is a single fixed departure.
 */
class Trip(val service: Int, val arr: IntArray, val dep: IntArray, val windows: Array<IntArray>)

class Pattern(
    val route: Int, val headsignTh: String, val headsignEn: String,
    val stops: IntArray, val trips: List<Trip>, val shape: Array<LatLon>,
)

/** Everything the router needs. Built by tools/build_network.py. */
class Network(
    val feedVersion: String, val built: String,
    val services: List<Service>, val stops: List<Stop>, val routes: List<Route>, val patterns: List<Pattern>,
) {
    /** The same network with extra routes added, e.g. songthaews the user has mapped. */
    fun plus(extra: List<CustomRoute>): Network {
        if (extra.isEmpty()) return this
        val s = stops.toMutableList(); val r = routes.toMutableList(); val p = patterns.toMutableList()
        val daily = services.size
        for (c in extra) {
            if (c.stops.size < 2) continue
            val first = s.size
            c.stops.forEach { s += Stop(it.lat, it.lon, it.name, it.name, false) }
            r += Route(Mode.CUSTOM, c.color, c.name, c.name, c.name, "Added by you")
            val ids = IntArray(c.stops.size) { first + it }
            val runs = when {
                c.loop -> listOf(ids + ids[0])
                c.bothWays -> listOf(ids, ids.reversedArray())
                else -> listOf(ids)
            }
            for (q in runs) {
                val t = IntArray(q.size)
                for (i in 1 until q.size) t[i] = t[i - 1] +
                    (Geo.metres(s[q[i - 1]].pos, s[q[i]].pos) * 1.2 / (c.kmh / 3.6)).toInt().coerceAtLeast(20)
                p += Pattern(r.size - 1, s[q.last()].nameTh, s[q.last()].nameEn, q,
                    listOf(Trip(daily, t, t, arrayOf(intArrayOf(c.firstMin * 60, c.lastMin * 60, c.everyMin * 60)))),
                    Array(q.size) { s[q[it]].pos })
            }
        }
        return Network(feedVersion, built, services + Service(127, 0, 99999999, emptyMap()), s, r, p)
    }

    companion object {
        private val FILE_MODES = arrayOf(Mode.METRO, Mode.TRAIN, Mode.BUS, Mode.VAN, Mode.MINIBUS, Mode.SUBURBAN, Mode.BOAT)

        fun read(input: InputStream): Network = DataInputStream(input.buffered(1 shl 16)).use { d ->
            require(d.readInt() == 0x424B4B54) { "Not a network file" }
            require(d.readUnsignedShort() == 1) { "Unknown network file version" }
            val version = d.readUTF(); val built = d.readUTF()
            val services = List(d.readUnsignedShort()) {
                val m = d.readUnsignedByte(); val a = d.readInt(); val b = d.readInt()
                Service(m, a, b, (0 until d.readUnsignedShort()).associate { d.readInt() to (d.readUnsignedByte() == 1) })
            }
            val stops = List(d.readInt()) {
                val la = d.readInt() / 1e6; val lo = d.readInt() / 1e6; val u = d.readUnsignedByte() == 1
                Stop(la, lo, d.readUTF(), d.readUTF(), u)
            }
            val routes = List(d.readInt()) {
                Route(FILE_MODES[d.readUnsignedByte()], d.readInt(), d.readUTF(), d.readUTF(), d.readUTF(), d.readUTF())
            }
            val patterns = List(d.readInt()) {
                val r = d.readInt(); val th = d.readUTF(); val en = d.readUTF()
                val st = IntArray(d.readUnsignedShort()) { d.readUnsignedShort() }
                val trips = List(d.readUnsignedShort()) {
                    val sv = d.readUnsignedByte()
                    val w = Array(d.readUnsignedShort()) { intArrayOf(d.readInt(), d.readInt(), d.readUnsignedShort()) }
                    val a = IntArray(st.size); val dp = IntArray(st.size)
                    for (i in st.indices) { a[i] = d.readInt(); dp[i] = a[i] + d.readUnsignedByte() }
                    Trip(sv, a, dp, w)
                }
                Pattern(r, th, en, st, trips, Array(d.readUnsignedShort()) { LatLon(d.readInt() / 1e6, d.readInt() / 1e6) })
            }
            Network(version, built, services, stops, routes, patterns)
        }
    }
}

/** A songthaew (or anything else) the user has added. Times are minutes after midnight. */
data class CustomStop(val name: String, val lat: Double, val lon: Double)

data class CustomRoute(
    val id: String, val name: String, val stops: List<CustomStop>,
    val bothWays: Boolean = true, val loop: Boolean = false,
    val everyMin: Int = 10, val firstMin: Int = 5 * 60 + 30, val lastMin: Int = 21 * 60,
    val kmh: Int = 14, val color: Int = 0xD84315,
)
