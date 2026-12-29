package com.splashmurray.bangkoktransit.core

import kotlin.math.max
import kotlin.math.min

sealed class Leg { abstract val start: Int; abstract val end: Int }

/** Times are seconds after midnight on the day of travel. */
class WalkLeg(
    override val start: Int, override val end: Int, val from: LatLon, val to: LatLon, val metres: Int,
    /** Stops at each end, or -1 for the start or end of the journey. */
    val fromStop: Int = -1, val toStop: Int = -1,
) : Leg()

class RideLeg(
    val ready: Int, override val start: Int, override val end: Int,
    val pattern: Pattern, val route: Route, val fromIx: Int, val toIx: Int,
    /** Minutes between vehicles, or 0 when the departure time is fixed. */
    val headway: Int,
    /** Other route numbers that make the same hop. */
    val alternatives: List<Route>,
) : Leg() {
    val stopCount get() = toIx - fromIx
}

class Journey(val legs: List<Leg>, val depart: Int, val arrive: Int) {
    val rides = legs.filterIsInstance<RideLeg>()
    val changes get() = max(0, rides.size - 1)
    val walkMetres = legs.filterIsInstance<WalkLeg>().sumOf { it.metres }
    val duration get() = arrive - depart
    var tags: List<String> = emptyList()
    val key get() = rides.joinToString("|") { "${it.route.shortName}/${it.route.mode}" }
}

data class Query(
    val from: LatLon, val to: LatLon,
    /** yyyymmdd, and 0 = Monday. */
    val date: Int, val weekday: Int, val prevDate: Int,
    val time: Int, val modes: Set<Mode> = Mode.entries.toSet(),
)

/**
 * RAPTOR, adapted to headway-based services: waiting for a vehicle that comes "every h minutes"
 * is assumed to take h/2. The answer is an expectation, not a promise.
 */
class Router(
    val net: Network, private val barrier: List<List<LatLon>> = emptyList(),
    /** Streets to walk on. Without them, walks are straight lines with an allowance. */
    val streets: WalkGraph? = null, ready: Transfers? = null,
) {
    companion object {
        const val WALK_MPS = 1.2             // 4.3 km/h, for heat and kerbs
        const val DETOUR = 1.3               // streets are longer than straight lines
        const val CHANGE_SLACK = 60          // to get off, look round and find the stop
        const val MAX_ROUNDS = 5
        const val MAX_WALK_ONLY = 3200.0
        private const val INF = Int.MAX_VALUE / 2
        fun walkSecs(m: Double) = (m / WALK_MPS).toInt()
        private const val CELL = 0.004
    }

    private val n = net.stops.size
    private val stopPatterns: Array<IntArray>        // pairs: pattern, index in pattern
    private val grid = HashMap<Long, MutableList<Int>>()
    private val stationPorts: Map<Int, List<WalkGraph.Port>>
    private val ports = arrayOfNulls<List<WalkGraph.Port>>(net.stops.size)      // filled in as needed
    private val walkTo: Array<IntArray>
    private val walkM: Array<IntArray>
    private val isMetro = BooleanArray(n).also { f -> net.patterns.forEach { p -> if (net.routes[p.route].mode == Mode.METRO) p.stops.forEach { f[it] = true } } }
    private val barrierGrid = HashMap<Long, MutableList<Pair<LatLon, LatLon>>>()

    private fun cell(la: Double, lo: Double) = key((la / CELL).toInt(), (lo / CELL).toInt())
    private fun key(a: Int, b: Int) = a.toLong() shl 32 or b.toLong()

    init {
        for (line in barrier) for ((a, b) in line.zipWithNext())
            for (i in (min(a.lat, b.lat) / CELL).toInt()..(max(a.lat, b.lat) / CELL).toInt())
                for (j in (min(a.lon, b.lon) / CELL).toInt()..(max(a.lon, b.lon) / CELL).toInt())
                    barrierGrid.getOrPut(key(i, j)) { ArrayList() } += a to b
        val lists = Array(n) { ArrayList<Int>(8) }
        net.patterns.forEachIndexed { p, pt -> pt.stops.forEachIndexed { i, s -> lists[s] += p; lists[s] += i } }
        stopPatterns = Array(n) { lists[it].toIntArray() }
        net.stops.forEachIndexed { i, s -> grid.getOrPut(cell(s.lat, s.lon)) { ArrayList() } += i }
        stationPorts = streets?.let(::makePorts).orEmpty()
        val to = Array(n) { IntArray(0) }; val m = Array(n) { IntArray(0) }
        // only the stops the file does not cover, such as songthaews just added, need working out here
        val known = if (ready != null && ready.to.size <= n && ready.feedVersion == net.feedVersion) ready.to.size else 0
        for (i in 0 until known) { to[i] = ready!!.to[i]; m[i] = ready.metres[i] }
        for (i in known until n) {
            val near = foot(i)
            to[i] = IntArray(near.size) { near[it].first }
            m[i] = IntArray(near.size) { near[it].second.toInt() }
            if (known > 0) for ((j, d) in near) if (j < known) {
                // keep each list in order of distance
                val at = m[j].count { it <= d }
                to[j] = to[j].toMutableList().apply { add(at, i) }.toIntArray(); m[j] = m[j].toMutableList().apply { add(at, d.toInt()) }.toIntArray()
            }
        }
        walkTo = to; walkM = m
    }

    fun transfers() = Transfers(net.feedVersion, walkTo, walkM)

    /** Stations open onto the street at their numbered exits; everything else at the nearest kerb. */
    private fun makePorts(g: WalkGraph): Map<Int, List<WalkGraph.Port>> {
        val metro = net.patterns.filter { net.routes[it.route].mode == Mode.METRO }.flatMap { it.stops.asList() }.distinct()
        val doors = HashMap<Int, ArrayList<WalkGraph.Port>>()
        for (d in g.doors) {
            if (d.pos.lat !in 13.4..14.2) continue
            val s = metro.minByOrNull { Geo.metres(net.stops[it].pos, d.pos) } ?: continue
            val m = Geo.metres(net.stops[s].pos, d.pos)
            if (m > 300) continue
            val at = g.snap(d.pos, 60.0) ?: continue
            // platforms shared by two lines can be two stops a few metres apart
            for (t in metro) if (t == s || Geo.metres(net.stops[t].pos, net.stops[s].pos) < 60)
                doors.getOrPut(t) { ArrayList() } += WalkGraph.Port(at, Geo.metres(net.stops[t].pos, d.pos), d, d.pos)
        }
        return doors
    }

    private fun portsOf(i: Int): List<WalkGraph.Port> = ports[i] ?: (stationPorts[i] ?: port(net.stops[i].pos)).also { ports[i] = it }

    private fun port(p: LatLon) = listOfNotNull(streets?.snap(p)?.let { WalkGraph.Port(it, 0.0, null, p) })

    /** Stops within walking distance of stop [i], nearest first. */
    private fun foot(i: Int): List<Pair<Int, Double>> {
        val here = net.stops[i].pos
        val c = straight(here, Transfers.REACH).filter { it.first != i }
        val g = streets ?: return c.filter { !blocked(here, net.stops[it.first].pos) }.map { it.first to it.second * DETOUR }.sortedBy { it.second }.take(40)
        val d = g.distances(portsOf(i), c.map { portsOf(it.first) }, Transfers.LIMIT)
        return c.mapIndexedNotNull { k, (s, m) ->
            when {
                isMetro[i] && isMetro[s] && m < 150 -> s to m * DETOUR           // change inside the station
                d[k] != null -> s to d[k]!!
                else -> null
            }
        }.sortedBy { it.second }.take(40)
    }

    /** True when the straight walk would need a swim across the Chao Phraya. */
    fun blocked(a: LatLon, b: LatLon): Boolean {
        if (barrierGrid.isEmpty()) return false
        for (i in (min(a.lat, b.lat) / CELL).toInt()..(max(a.lat, b.lat) / CELL).toInt())
            for (j in (min(a.lon, b.lon) / CELL).toInt()..(max(a.lon, b.lon) / CELL).toInt())
                barrierGrid[key(i, j)]?.forEach { if (Geo.crosses(a, b, it.first, it.second)) return true }
        return false
    }

    private fun straight(p: LatLon, radius: Double): List<Pair<Int, Double>> {
        val r = (radius / 430).toInt() + 1
        val ci = (p.lat / CELL).toInt(); val cj = (p.lon / CELL).toInt()
        val out = ArrayList<Pair<Int, Double>>()
        for (i in ci - r..ci + r) for (j in cj - r..cj + r) grid[key(i, j)]?.forEach {
            val s = net.stops[it]
            val d = Geo.metres(p.lat, p.lon, s.lat, s.lon)
            if (d <= radius) out += it to d
        }
        return out
    }

    /** Every stop within [radius] metres on foot, with the distance. */
    fun near(p: LatLon, radius: Double): List<Pair<Int, Double>> {
        val g = streets ?: return straight(p, radius / DETOUR).filter { !blocked(p, net.stops[it.first].pos) }.map { it.first to it.second * DETOUR }
        val c = straight(p, radius)
        val d = g.distances(port(p), c.map { portsOf(it.first) }, radius)
        return c.mapIndexedNotNull { k, x -> d[k]?.let { x.first to it } }
    }

    private class Around(val stops: List<Pair<Int, Double>>) {
        /** Looks further where stops are scarce: deep sois, housing estates, airports. */
        fun within(radius: Double): List<Pair<Int, Double>> {
            val a = stops.filter { it.second <= radius }
            if (a.size >= 10 || stops.isEmpty()) return a
            val limit = stops.minOf { it.second } + 1000
            return stops.sortedBy { it.second }.take(14).filter { it.second <= limit }
        }
    }

    private fun around(p: LatLon): Around { val a = near(p, 2000.0); return Around(if (a.size >= 14) a else near(p, 4000.0)) }

    /** The streets to follow for one walk, with instructions. */
    fun directions(l: WalkLeg): WalkPath {
        val g = streets
        val from = if (l.fromStop >= 0) portsOf(l.fromStop) else port(l.from)
        val to = if (l.toStop >= 0) portsOf(l.toStop) else port(l.to)
        val inside = l.fromStop >= 0 && l.toStop >= 0 && isMetro[l.fromStop] && isMetro[l.toStop] && Geo.metres(l.from, l.to) < 150
        if (inside) return WalkPath(listOf(l.from, l.to), listOf(WalkStep(Turn.STRAIGHT, "Follow the signs to change lines", "", l.metres, listOf(l.from, l.to))), l.metres, true)
        val f = g?.path(from, to, l.metres * 4.0 + 500)
            ?: return WalkPath(listOf(l.from, l.to), listOf(WalkStep(Turn.STRAIGHT, "No mapped path here: head for the marker", "", l.metres, listOf(l.from, l.to))), l.metres, false)
        return Directions.build(g, f, l.from, l.to, l.toStop >= 0)
    }

    /** Expected departure from stop [i] of a trip for someone there at [t]; INF if none. */
    private fun departure(tr: Trip, i: Int, t: Int): Int {
        val o = tr.dep[i]
        var best = INF
        for (w in tr.windows) {
            val first = w[0] + o
            val d = when {
                w[2] == 0 -> if (t <= first) first else INF
                // about to start: the half-headway wait still applies, it does not leave the moment you arrive
                t <= first -> max(first, t + w[2] / 2)
                t > w[1] + o -> INF
                else -> t + w[2] / 2
            }
            if (d < best) best = d
        }
        return best
    }

    private class Active(val pattern: Int, val trips: List<Trip>, val shift: IntArray)

    private class Label(
        val time: Int, val prev: Label?, val stop: Int,
        // ride
        val pattern: Int = -1, val from: Int = -1, val to: Int = -1, val ready: Int = 0, val dep: Int = 0, val head: Int = 0,
        // walk
        val metres: Int = 0,
    )

    /** Up to six sensible, different ways to make the trip, best first. */
    fun plan(q: Query): List<Journey> {
        val active = net.patterns.mapIndexed { ix, p ->
            if (net.routes[p.route].mode !in q.modes) return@mapIndexed null
            val today = p.trips.filter { net.services[it.service].runs(q.date, q.weekday) }
            // services that started yesterday and are still running after midnight
            val late = p.trips.filter { t ->
                net.services[t.service].runs(q.prevDate, (q.weekday + 6) % 7) && t.windows.any { it[1] + t.arr.last() > 86400 }
            }
            if (today.isEmpty() && late.isEmpty()) null
            else Active(ix, today + late, IntArray(today.size + late.size) { if (it < today.size) 0 else 86400 })
        }
        val found = ArrayList<Journey>()
        val a = around(q.from); val b = around(q.to)
        found += run(q, a, b, active, 1500.0, 520, 0, 1)
        found += run(q, a, b, active, 1500.0, 520, 240, 2)       // each boarding must save 4 minutes, walking counts double
        found += run(q, a, b, active, 600.0, 200, 200, 4)        // little walking
        val noRail = active.map { a -> a?.takeIf { net.routes[net.patterns[it.pattern].route].mode != Mode.METRO } }
        found += run(q, a, b, noRail, 1050.0, 330, 180, 2)        // buses, boats and songthaews only
        val rail = active.map { a -> a?.takeIf { net.routes[net.patterns[it.pattern].route].mode.let { m -> m == Mode.METRO || m == Mode.BOAT } } }
        found += run(q, a, b, rail, 2000.0, 520, 60, 1)           // out of the traffic

        val crow = Geo.metres(q.from, q.to)
        val direct = when {
            crow > MAX_WALK_ONLY -> null
            streets != null -> streets.distances(port(q.from), listOf(port(q.to)), MAX_WALK_ONLY)[0]
            else -> (crow * DETOUR).takeIf { it <= MAX_WALK_ONLY && !blocked(q.from, q.to) }
        }
        if (direct != null) {
            val e = q.time + walkSecs(direct)
            found += Journey(listOf(WalkLeg(q.time, e, q.from, q.to, direct.toInt())), q.time, e)
        }
        return choose(found, q)
    }

    private fun choose(all: List<Journey>, q: Query): List<Journey> {
        if (all.isEmpty()) return emptyList()
        val uniq = all.groupBy { it.key }.map { (_, v) -> v.minBy { it.arrive + it.walkMetres * 0.4 } }
        val fastest = uniq.minBy { it.arrive * 10L + it.rides.size }
        val sane = uniq.filter { it.duration <= fastest.duration * 1.8 + 900 }
        val fewest = sane.minBy { it.rides.size * 1_000_000L + it.arrive }
        val least = sane.minBy { it.walkMetres * 1L + it.changes * 250 + (it.arrive - fastest.arrive) / 6 }
        val rail = sane.filter { j -> j.rides.isNotEmpty() && j.rides.none { it.route.mode.road } }.minByOrNull { it.arrive }
        // time, plus five minutes for each change and a little for walking
        fun cost(j: Journey) = j.arrive + j.changes * 300 + j.walkMetres * 0.4
        val picks = linkedSetOf(fastest, fewest, least)
        rail?.let { picks += it }
        for (j in sane.sortedBy(::cost)) {
            if (picks.size >= 6) break
            // skip anything another choice beats on every count
            if (picks.none { it.arrive <= j.arrive && it.changes <= j.changes && it.walkMetres <= j.walkMetres }) picks += j
        }
        for (j in picks) j.tags = buildList {
            if (j === fastest) add("Fastest")
            if (j === fewest && j.rides.isNotEmpty()) add(if (j.changes == 0) "No changes" else "Fewest changes")
            if (j === least && j.rides.isNotEmpty()) add("Least walking")
            if (j === rail && j !== fastest) add("Avoids traffic")
            if (j.rides.isEmpty()) add("Walk")
        }
        return picks.sortedBy(::cost)
    }

    private fun run(q: Query, start: Around, finish: Around, active: List<Active?>, maxAccess: Double, maxTransfer: Int, boardPenalty: Int, walkWeight: Int): List<Journey> {
        val extra = walkWeight - 1
        // Labels are compared on time + penalties, but carry the real time.
        val bestCost = IntArray(n) { INF }
        var labels = arrayOfNulls<Label>(n)
        var cost = IntArray(n) { INF }
        val egress = IntArray(n) { -1 }
        for ((s, d) in finish.within(maxAccess)) egress[s] = d.toInt()
        if (egress.all { it < 0 }) return emptyList()
        val origin = Label(q.time, null, -1)
        var marked = ArrayList<Int>()
        for ((s, d) in start.within(maxAccess)) {
            val w = walkSecs(d); val t = q.time + w; val c = t + w * extra
            labels[s] = Label(t, origin, s, metres = d.toInt()); cost[s] = c; bestCost[s] = c; marked += s
        }
        val out = ArrayList<Journey>()
        var bestEnd = INF
        val firstIx = IntArray(net.patterns.size)

        for (round in 1..MAX_ROUNDS) {
            if (marked.isEmpty()) break
            val touched = ArrayList<Int>()
            firstIx.fill(-1)
            for (s in marked) {
                val sp = stopPatterns[s]
                for (k in sp.indices step 2) {
                    val p = sp[k]
                    if (active[p] == null) continue
                    if (firstIx[p] < 0) { firstIx[p] = sp[k + 1]; touched += p } else if (sp[k + 1] < firstIx[p]) firstIx[p] = sp[k + 1]
                }
            }
            val nl = arrayOfNulls<Label>(n)
            val nc = IntArray(n) { INF }
            val hit = ArrayList<Int>()
            val slack = if (round == 1) 0 else CHANGE_SLACK
            for (p in touched) {
                val a = active[p]!!
                val st = net.patterns[p].stops
                var trip: Trip? = null; var base = 0; var boardIx = 0; var dep = 0; var pen = 0; var ready = 0; var from: Label? = null
                for (i in firstIx[p] until st.size) {
                    val s = st[i]
                    val tr = trip
                    if (tr != null) {
                        val t = base + tr.arr[i]
                        val c = t + pen
                        if (c < bestCost[s] && c < nc[s] && c < bestEnd) {
                            if (nc[s] == INF) hit += s
                            nc[s] = c; bestCost[s] = c
                            nl[s] = Label(t, from, s, p, boardIx, i, ready, dep, headwayOf(tr, base))
                        }
                    }
                    val l = labels[s] ?: continue
                    val here = l.time + slack
                    val lp = cost[s] - l.time + boardPenalty
                    // hop on here if that beats the vehicle already being ridden
                    if (tr != null && here + lp >= base + tr.dep[i] + pen) continue
                    for ((ti, t) in a.trips.withIndex()) {
                        val sh = a.shift[ti]
                        val d = departure(t, i, here + sh)
                        if (d >= INF) continue
                        val real = d - sh
                        val b = real - t.dep[i]
                        val cur = trip
                        if (cur == null || b + t.arr.last() + lp < base + cur.arr.last() + pen) {
                            trip = t; base = b; boardIx = i; dep = real; pen = lp; ready = here; from = l
                        }
                    }
                }
            }
            // change on foot
            val walked = ArrayList<Int>()
            val wl = arrayOfNulls<Label>(n); val wc = IntArray(n) { INF }
            for (s in hit) {
                val l = nl[s]!!
                val w = walkTo[s]; val m = walkM[s]
                for (k in w.indices) {
                    if (m[k] > maxTransfer) break
                    val w1 = walkSecs(m[k].toDouble()); val t = l.time + w1; val c = nc[s] + w1 * walkWeight; val x = w[k]
                    if (c < bestCost[x] && c < bestEnd) {
                        if (wc[x] == INF) walked += x
                        wc[x] = c; bestCost[x] = c
                        wl[x] = Label(t, l, x, metres = m[k])
                    }
                }
            }
            // arrivals, straight from a vehicle
            var end: Label? = null; var endCost = bestEnd; var endM = 0
            for (s in hit) if (egress[s] >= 0) {
                val c = nc[s] + walkSecs(egress[s].toDouble()) * walkWeight
                if (c < endCost) { endCost = c; end = nl[s]; endM = egress[s] }
            }
            if (end != null) { bestEnd = endCost; out += build(q, end, endM) }
            for (x in walked) if (wc[x] < nc[x]) { if (nc[x] == INF) hit += x; nc[x] = wc[x]; nl[x] = wl[x] }
            labels = nl; cost = nc; marked = hit
        }
        return out
    }

    private fun headwayOf(t: Trip, base: Int): Int {
        val b = ((base % 86400) + 86400) % 86400
        return (t.windows.firstOrNull { b >= it[0] && b <= it[1] } ?: t.windows.minBy { kotlin.math.abs(it[0] - b) })[2] / 60
    }

    private fun build(q: Query, last: Label, egressM: Int): Journey {
        val legs = ArrayList<Leg>()
        val lastPos = net.stops[last.stop].pos
        val end = last.time + walkSecs(egressM.toDouble())
        legs += WalkLeg(last.time, end, lastPos, q.to, egressM, last.stop, -1)
        var l: Label? = last
        while (l != null && l.prev != null) {
            val p = l.prev!!
            if (l.pattern >= 0) {
                val pt = net.patterns[l.pattern]
                legs += RideLeg(l.ready, l.dep, l.time, pt, net.routes[pt.route], l.from, l.to, l.head, alternatives(l, q))
            } else {
                val from = if (p.stop < 0) q.from else net.stops[p.stop].pos
                legs += WalkLeg(p.time, l.time, from, net.stops[l.stop].pos, l.metres, p.stop, l.stop)
            }
            l = p
        }
        legs.reverse()
        // leave home later if the first vehicle has a fixed time
        val first = legs.getOrNull(1) as? RideLeg
        val w0 = legs[0] as WalkLeg
        var depart = q.time
        if (first != null && (first.headway == 0 || first.start - first.ready > first.headway * 60)) {
            val spare = first.start - first.ready - 180
            if (spare > 0) { legs[0] = WalkLeg(w0.start + spare, w0.end + spare, w0.from, w0.to, w0.metres, w0.fromStop, w0.toStop); depart += spare }
        }
        return Journey(legs, depart, end)
    }

    private fun alternatives(l: Label, q: Query): List<Route> {
        val pt = net.patterns[l.pattern]
        val a = pt.stops[l.from]; val b = pt.stops[l.to]
        val ride = l.time - l.dep
        val at = HashMap<Int, Int>()
        val sa = stopPatterns[a]
        for (k in sa.indices step 2) at.merge(sa[k], sa[k + 1]) { x, y -> min(x, y) }
        val out = LinkedHashMap<String, Route>()
        val sb = stopPatterns[b]
        for (k in sb.indices step 2) {
            val i = at[sb[k]] ?: continue
            if (sb[k + 1] <= i) continue
            val o = net.patterns[sb[k]]
            val r = net.routes[o.route]
            if (o.route == pt.route || r.mode !in q.modes || r.shortName == net.routes[pt.route].shortName) continue
            val t = o.trips.firstOrNull { tr ->
                net.services[tr.service].runs(q.date, q.weekday) && tr.windows.any { it[2] > 0 && l.dep in it[0] + tr.dep[i]..it[1] + tr.dep[i] }
            } ?: continue
            if (t.arr[sb[k + 1]] - t.dep[i] <= ride * 1.3 + 120) out[r.shortName] = r
        }
        return out.values.take(8)
    }
}
