package com.splashmurray.bangkoktransit.core

import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Every walkable street and path, from OpenStreetMap. Built by tools/build_walk.py. */
class WalkGraph private constructor(
    val lat: IntArray, val lon: IntArray,
    val a: IntArray, val b: IntArray, val name: IntArray,
    /** Tenths of a metre. */
    val len: IntArray,
    private val g: IntArray, private val geom: ShortArray, private val kinds: ByteArray,
    private val names: Array<String>, val doors: List<Door>,
) {
    class Door(val pos: LatLon, val ref: String, val name: String) {
        val label get() = when {
            ref.isNotEmpty() -> "Exit $ref"
            name.isNotEmpty() -> name
            else -> "station entrance"
        }
    }

    /** A place on an edge, [along] tenths of a metre from its first end, [off] metres from the point asked for. */
    class Snap(val edge: Int, val along: Int, val pos: LatLon, val off: Double)

    /** A way in or out of a place: where it meets the street, and any extra metres beyond that. */
    class Port(val snap: Snap, val extra: Double, val door: Door? = null, val pos: LatLon)

    companion object {
        const val MAJOR = 0; const val STREET = 1; const val SERVICE = 2; const val PATH = 3
        const val STEPS = 4; const val BRIDGE = 5; const val CROSSING = 6; const val UNDERPASS = 7
        private const val PRIVATE = 8
        /** Reluctance per kind, in percent of the true length. */
        private val COST = intArrayOf(115, 100, 108, 100, 160, 115, 100, 115)
        private const val CELL = 2000            // millionths of a degree, about 220 m
        private const val INF = Int.MAX_VALUE / 2

        fun read(input: InputStream): WalkGraph {
            val buf = ByteBuffer.wrap(input.use { it.readBytes() })
            require(buf.int == 0x424B4B57 && buf.short.toInt() == 1) { "Not a walking map" }
            val n = buf.int; val m = buf.int; val gn = buf.int; val nn = buf.int
            buf.position((buf.position() + 3) / 4 * 4)
            fun ints(k: Int) = IntArray(k).also { buf.asIntBuffer().get(it); buf.position(buf.position() + 4 * k) }
            val lat = ints(n); val lon = ints(n); val a = ints(m); val b = ints(m); val name = ints(m); val len = ints(m); val g = ints(m + 1)
            val geom = ShortArray(gn).also { buf.asShortBuffer().get(it); buf.position(buf.position() + 2 * gn) }
            val kinds = ByteArray(m).also { buf.get(it) }
            fun text(): String { val k = buf.short.toInt() and 0xFFFF; val s = String(buf.array(), buf.position(), k, Charsets.UTF_8); buf.position(buf.position() + k); return s }
            val names = Array(nn * 2) { text() }
            val doors = List(buf.int) { Door(LatLon(buf.int / 1e6, buf.int / 1e6), text(), text()) }
            return WalkGraph(lat, lon, a, b, name, len, g, geom, kinds, names, doors)
        }
    }

    fun kind(e: Int) = kinds[e].toInt() and 7
    fun isPrivate(e: Int) = kinds[e].toInt() and PRIVATE != 0
    fun nameTh(e: Int) = names[name[e] * 2]
    fun nameEn(e: Int) = names[name[e] * 2 + 1].ifEmpty { nameTh(e) }
    private fun cost(e: Int, dm: Int) = (dm.toLong() * COST[kind(e)] / 100).toInt() * if (isPrivate(e)) 3 else 1

    // ---- adjacency and a grid of edges, both as flat arrays
    private val adjStart = IntArray(lat.size + 1)
    private val adj: IntArray
    private val rowMin = floorDiv(lat.min()); private val colMin = floorDiv(lon.min())
    private val rows = floorDiv(lat.max()) - rowMin + 1; private val cols = floorDiv(lon.max()) - colMin + 1
    private val cellStart = IntArray(rows * cols + 1)
    private val cellEdges: IntArray
    private fun floorDiv(v: Int) = Math.floorDiv(v, CELL)

    init {
        for (e in a.indices) { adjStart[a[e] + 1]++; adjStart[b[e] + 1]++ }
        for (i in 1..lat.size) adjStart[i] += adjStart[i - 1]
        adj = IntArray(a.size * 2)
        val at = adjStart.copyOf()
        for (e in a.indices) { adj[at[a[e]]++] = e; adj[at[b[e]]++] = e }

        fun cells(e: Int, f: (Int) -> Unit) {
            var y0 = min(lat[a[e]], lat[b[e]]); var y1 = max(lat[a[e]], lat[b[e]])
            var x0 = min(lon[a[e]], lon[b[e]]); var x1 = max(lon[a[e]], lon[b[e]])
            var y = lat[a[e]]; var x = lon[a[e]]
            var i = g[e]
            while (i < g[e + 1]) {
                y += geom[i]; x += geom[i + 1]; i += 2
                y0 = min(y0, y); y1 = max(y1, y); x0 = min(x0, x); x1 = max(x1, x)
            }
            for (r in max(0, floorDiv(y0) - rowMin)..min(rows - 1, floorDiv(y1) - rowMin))
                for (c in max(0, floorDiv(x0) - colMin)..min(cols - 1, floorDiv(x1) - colMin)) f(r * cols + c)
        }
        for (e in a.indices) cells(e) { cellStart[it + 1]++ }
        for (i in 1 until cellStart.size) cellStart[i] += cellStart[i - 1]
        cellEdges = IntArray(cellStart.last())
        val fill = cellStart.copyOf()
        for (e in a.indices) cells(e) { cellEdges[fill[it]++] = e }
    }

    /** The bends of an edge, both ends included. */
    fun shape(e: Int): List<LatLon> {
        val out = ArrayList<LatLon>((g[e + 1] - g[e]) / 2 + 2)
        var y = lat[a[e]]; var x = lon[a[e]]
        out += LatLon(y / 1e6, x / 1e6)
        var i = g[e]
        while (i < g[e + 1]) { y += geom[i]; x += geom[i + 1]; i += 2; out += LatLon(y / 1e6, x / 1e6) }
        out += LatLon(lat[b[e]] / 1e6, lon[b[e]] / 1e6)
        return out
    }

    /** Nearest street or path to a point, within [limit] metres. */
    fun snap(p: LatLon, limit: Double = 600.0): Snap? {
        val r0 = floorDiv((p.lat * 1e6).toInt()) - rowMin; val c0 = floorDiv((p.lon * 1e6).toInt()) - colMin
        var best: Snap? = null; var bestScore = limit
        for (ring in 0..(limit / 210).toInt() + 1) {
            if (best != null && bestScore < (ring - 1) * 210.0) break
            for (r in r0 - ring..r0 + ring) for (c in c0 - ring..c0 + ring) {
                if (max(abs(r - r0), abs(c - c0)) != ring || r !in 0 until rows || c !in 0 until cols) continue
                for (k in cellStart[r * cols + c] until cellStart[r * cols + c + 1]) {
                    val e = cellEdges[k]
                    // a stop is on the pavement, not on the footbridge above it
                    val handicap = when (kind(e)) { STEPS, BRIDGE, UNDERPASS -> 15.0; else -> 0.0 }
                    if (handicap >= bestScore) continue
                    var run = 0.0; val s = shape(e)
                    for (i in 0 until s.size - 1) {
                        val u = s[i]; val v = s[i + 1]
                        val dx = (v.lon - u.lon) * 0.9712; val dy = v.lat - u.lat
                        val l2 = dx * dx + dy * dy
                        val t = if (l2 == 0.0) 0.0 else (((p.lon - u.lon) * 0.9712 * dx + (p.lat - u.lat) * dy) / l2).coerceIn(0.0, 1.0)
                        val q = LatLon(u.lat + (v.lat - u.lat) * t, u.lon + (v.lon - u.lon) * t)
                        val d = Geo.metres(p, q); val seg = Geo.metres(u, v)
                        if (d + handicap < bestScore) {
                            bestScore = d + handicap
                            best = Snap(e, min(len[e], ((run + seg * t) * 10).toInt()), q, d)
                        }
                        run += seg
                    }
                }
            }
        }
        return best
    }

    // ---- shortest paths. One set of work arrays, so callers take the lock.
    private val dist = IntArray(lat.size)
    private val gone = IntArray(lat.size)         // true tenths of a metre
    private val via = IntArray(lat.size)          // edge used to arrive, or -1 - port at the start
    private val stamp = IntArray(lat.size)
    private var epoch = 0
    private var heap = LongArray(4096)
    private var heapSize = 0

    private fun push(d: Int, n: Int) {
        if (heapSize == heap.size) heap = heap.copyOf(heapSize * 2)
        val v = d.toLong() shl 32 or n.toLong()
        var i = heapSize++
        while (i > 0) { val p = (i - 1) / 2; if (heap[p] <= v) break; heap[i] = heap[p]; i = p }
        heap[i] = v
    }

    private fun pop(): Long {
        val top = heap[0]; val v = heap[--heapSize]
        var i = 0
        while (true) {
            var c = 2 * i + 1
            if (c >= heapSize) break
            if (c + 1 < heapSize && heap[c + 1] < heap[c]) c++
            if (heap[c] >= v) break
            heap[i] = heap[c]; i = c
        }
        heap[i] = v
        return top
    }

    private fun offer(n: Int, d: Int, m: Int, v: Int) {
        if (stamp[n] == epoch && dist[n] <= d) return
        stamp[n] = epoch; dist[n] = d; gone[n] = m; via[n] = v
        push(d, n)
    }

    private fun offDm(p: Port) = ((p.snap.off + p.extra) * 10).toInt()

    /** Spread out from [from] until [limit] metres of effort, or until nothing nearer than [stop] can turn up. */
    private fun spread(from: List<Port>, limit: Double, stop: (() -> Int)? = null) {
        epoch++; heapSize = 0
        from.forEachIndexed { i, p ->
            val e = p.snap.edge; val o = offDm(p)
            offer(a[e], o + cost(e, p.snap.along), o + p.snap.along, -1 - i)
            offer(b[e], o + cost(e, len[e] - p.snap.along), o + len[e] - p.snap.along, -1 - i)
        }
        val top = (limit * 10).toInt()
        while (heapSize > 0) {
            val v = pop(); val d = (v ushr 32).toInt(); val n = v.toInt()
            if (d > dist[n]) continue
            if (d > top || stop != null && d >= stop()) break
            for (k in adjStart[n] until adjStart[n + 1]) {
                val e = adj[k]
                offer(if (a[e] == n) b[e] else a[e], d + cost(e, len[e]), gone[n] + len[e], e)
            }
        }
    }

    private class End(val cost: Int, val dm: Int, val port: Int, val node: Int, val fromPort: Int)

    /** Best way to finish at one of [to], given the last [spread]. node = -1 means straight along a shared edge. */
    private fun finish(from: List<Port>, to: List<Port>): End? {
        var best: End? = null
        to.forEachIndexed { i, p ->
            val e = p.snap.edge; val o = offDm(p)
            fun via(n: Int, rest: Int) {
                if (stamp[n] != epoch) return
                val c = dist[n] + cost(e, rest) + o
                if (best == null || c < best!!.cost) best = End(c, gone[n] + rest + o, i, n, -1)
            }
            via(a[e], p.snap.along); via(b[e], len[e] - p.snap.along)
            from.forEachIndexed { j, q ->
                if (q.snap.edge == e) {
                    val d = abs(q.snap.along - p.snap.along)
                    val c = cost(e, d) + o + offDm(q)
                    if (best == null || c <= best!!.cost) best = End(c, d + o + offDm(q), i, -1, j)
                }
            }
        }
        return best
    }

    /** Walking metres from [from] to each of [targets], or null where it is further than [limit]. */
    fun distances(from: List<Port>, targets: List<List<Port>>, limit: Double): List<Double?> = synchronized(this) {
        if (from.isEmpty()) return targets.map { null }
        spread(from, limit * 1.4)
        targets.map { t -> finish(from, t)?.let { it.dm / 10.0 }?.takeIf { it <= limit } }
    }

    /** One stretch of an edge, in the direction walked. */
    class Piece(val edge: Int, val points: List<LatLon>, val metres: Double, val endNode: Int)
    class Found(val from: Port, val to: Port, val pieces: List<Piece>, val metres: Double)

    fun degree(n: Int) = adjStart[n + 1] - adjStart[n]

    fun path(from: List<Port>, to: List<Port>, limit: Double): Found? = synchronized(this) {
        if (from.isEmpty() || to.isEmpty()) return null
        var known = INF
        val goals = to.flatMap { listOf(a[it.snap.edge], b[it.snap.edge]) }.toSet()
        spread(from, limit * 1.6) {
            // stop once every remaining place is further than a finish already found
            if (goals.any { stamp[it] == epoch }) known = finish(from, to)?.cost ?: INF
            known
        }
        val end = finish(from, to) ?: return null
        val t = to[end.port]
        if (end.node < 0) {
            val f = from[end.fromPort]
            return Found(f, t, listOf(cut(f.snap.edge, f.snap.along, t.snap.along, -1)), end.dm / 10.0)
        }
        val out = ArrayList<Piece>()
        val te = t.snap.edge
        out += cut(te, if (end.node == a[te]) 0 else len[te], t.snap.along, -1)
        var n = end.node
        while (via[n] >= 0) {
            val e = via[n]; val p = if (a[e] == n) b[e] else a[e]
            out += if (p == a[e]) cut(e, 0, len[e], n) else cut(e, len[e], 0, n)
            n = p
        }
        val f = from[-1 - via[n]]
        out += cut(f.snap.edge, f.snap.along, if (n == a[f.snap.edge]) 0 else len[f.snap.edge], n)
        out.reverse()
        return Found(f, t, out.filter { it.metres > 0.05 }, end.dm / 10.0)
    }

    /** The part of an edge between two distances along it (tenths of a metre), in that order. */
    private fun cut(e: Int, from: Int, to: Int, endNode: Int): Piece {
        val s = shape(e); val lo = min(from, to) / 10.0; val hi = max(from, to) / 10.0
        val out = ArrayList<LatLon>(); var run = 0.0
        for (i in 0 until s.size - 1) {
            val d = Geo.metres(s[i], s[i + 1])
            fun at(m: Double): LatLon { val t = if (d == 0.0) 0.0 else ((m - run) / d).coerceIn(0.0, 1.0); return LatLon(s[i].lat + (s[i + 1].lat - s[i].lat) * t, s[i].lon + (s[i + 1].lon - s[i].lon) * t) }
            val last = i == s.size - 2
            if (out.isEmpty() && (lo <= run + d || last)) out += at(lo)
            if (out.isNotEmpty()) { if (hi <= run + d || last) { out += at(hi); break } else out += s[i + 1] }
            run += d
        }
        if (from > to) out.reverse()
        return Piece(e, out, abs(to - from) / 10.0, endNode)
    }
}
