package com.splashmurray.bangkoktransit.core

/** Cuts the drawn line of a route down to the part actually ridden. */
object Shapes {
    private class At(val seg: Int, val pos: LatLon)

    fun slice(net: Network, p: Pattern, fromIx: Int, toIx: Int): List<LatLon> {
        val sh = p.shape
        fun plain() = (fromIx..toIx).map { net.stops[p.stops[it]].pos }
        if (sh.size < 2) return plain()
        var at = At(0, sh[0])
        var start: At? = null
        for (i in 0..toIx) {
            at = next(sh, at, net.stops[p.stops[i]].pos)
            if (i == fromIx) start = at
        }
        val a = start ?: return plain()
        val out = ArrayList<LatLon>()
        out += a.pos
        for (k in a.seg + 1..at.seg) out += sh[k]
        out += at.pos
        // a line that ends up nowhere near the stops is worse than a plain one
        val ok = Geo.metres(a.pos, net.stops[p.stops[fromIx]].pos) < 250 && Geo.metres(at.pos, net.stops[p.stops[toIx]].pos) < 250
        return if (ok) out else plain()
    }

    /** First good match for [q] at or after [from], so routes that double back stay in order. */
    private fun next(sh: Array<LatLon>, from: At, q: LatLon): At {
        var best = from; var bestD = Geo.metres(from.pos, q); var since = 0.0
        for (k in from.seg until sh.size - 1) {
            val a = if (k == from.seg) from.pos else sh[k]
            val b = sh[k + 1]
            val dx = b.lon - a.lon; val dy = b.lat - a.lat
            val kx = 0.9426 // cos²(13.8°)
            val len = dx * dx * kx + dy * dy
            val u = if (len == 0.0) 0.0 else (((q.lon - a.lon) * dx * kx + (q.lat - a.lat) * dy) / len).coerceIn(0.0, 1.0)
            val c = LatLon(a.lat + dy * u, a.lon + dx * u)
            val d = Geo.metres(c, q)
            if (d < bestD - 1) { best = At(k, c); bestD = d; since = 0.0 } else since += Geo.metres(a, b)
            if (bestD < 60 && since > 400) break
        }
        return best
    }
}
