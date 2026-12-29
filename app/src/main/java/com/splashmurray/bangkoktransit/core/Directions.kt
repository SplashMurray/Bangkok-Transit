package com.splashmurray.bangkoktransit.core

import kotlin.math.atan2

enum class Turn { START, STRAIGHT, SLIGHT_LEFT, LEFT, SLIGHT_RIGHT, RIGHT, BACK, BRIDGE, UNDERPASS, STAIRS, CROSSING, EXIT, ARRIVE }

class WalkStep(val turn: Turn, val text: String, val thai: String, val metres: Int, val points: List<LatLon>)

/** A walk along real streets. [exact] is false when only a straight line was possible. */
class WalkPath(val points: List<LatLon>, val steps: List<WalkStep>, val metres: Int, val exact: Boolean)

/** Turns a list of street segments into instructions a person can follow. */
object Directions {
    private class Part(val kind: Int, val en: String, val th: String, val private: Boolean, val points: List<LatLon>, val metres: Double) {
        val special get() = kind > WalkGraph.PATH
    }

    private fun bearing(a: LatLon, b: LatLon) = Math.toDegrees(atan2((b.lon - a.lon) * 0.9712, b.lat - a.lat))
    private fun diff(a: Double, b: Double): Double { var d = (b - a) % 360; if (d > 180) d -= 360; if (d < -180) d += 360; return d }

    /** Heading over the last (or first) [reach] metres of a line, so a kink at a kerb is not called a turn. */
    private fun heading(p: List<LatLon>, atEnd: Boolean, reach: Double = 18.0): Double {
        val q = if (atEnd) p.asReversed() else p
        var far = q.last()
        for (x in q) if (Geo.metres(q[0], x) >= reach) { far = x; break }
        return if (atEnd) bearing(far, q[0]) else bearing(q[0], far)
    }

    private fun compass(b: Double) = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")[(((b + 382.5) % 360) / 45).toInt() % 8]

    private fun plain(kind: Int) = when (kind) {
        WalkGraph.MAJOR -> "the main road"
        WalkGraph.STREET -> "the side street"
        WalkGraph.SERVICE -> "the service road"
        else -> "the footpath"
    }

    fun build(g: WalkGraph, f: WalkGraph.Found, start: LatLon, end: LatLon, stopAhead: Boolean = false): WalkPath {
        val parts = ArrayList<Part>()
        var i = 0
        val ps = f.pieces
        while (i < ps.size) {
            val p = ps[i]
            var kind = g.kind(p.edge)
            val pts = ArrayList(p.points); var m = p.metres; var j = i + 1
            val special = kind == WalkGraph.STEPS || kind == WalkGraph.BRIDGE || kind == WalkGraph.UNDERPASS
            if (special) {
                // stairs up, over, and down again are one thing to do
                while (j < ps.size) {
                    val k = g.kind(ps[j].edge)
                    val more = k == WalkGraph.STEPS || k == WalkGraph.BRIDGE || k == WalkGraph.UNDERPASS
                    val gap = !more && ps[j].metres < 12 && j + 1 < ps.size && g.kind(ps[j + 1].edge).let { it == WalkGraph.STEPS || it == WalkGraph.BRIDGE || it == WalkGraph.UNDERPASS }
                    if (!more && !gap) break
                    if (kind == WalkGraph.STEPS && more) kind = k
                    pts += ps[j].points.drop(1); m += ps[j].metres; j++
                }
            } else {
                val en = g.nameEn(p.edge)
                while (j < ps.size) {
                    val k = g.kind(ps[j].edge)
                    if (k == WalkGraph.STEPS || k == WalkGraph.BRIDGE || k == WalkGraph.UNDERPASS || (k == WalkGraph.CROSSING) != (kind == WalkGraph.CROSSING)) break
                    if (g.nameEn(ps[j].edge) != en) break
                    if (en.isEmpty() && (k == WalkGraph.PATH) != (kind == WalkGraph.PATH)) break
                    val node = ps[j - 1].endNode
                    if (node >= 0 && g.degree(node) > 2 && kotlin.math.abs(diff(heading(pts, true), heading(ahead(ps, j), false))) > 50) break
                    pts += ps[j].points.drop(1); m += ps[j].metres; j++
                }
            }
            if (kind == WalkGraph.STEPS && m < 6 || kind == WalkGraph.UNDERPASS && m < 6) kind = WalkGraph.PATH   // a kerb or a doorway
            parts += Part(kind, g.nameEn(p.edge), g.nameTh(p.edge), g.isPrivate(p.edge), pts, m)
            i = j
        }
        val tidy = tidy(parts)

        val steps = ArrayList<WalkStep>()
        f.from.door?.let { steps += WalkStep(Turn.EXIT, "Leave the station by ${it.label}", "", 0, listOf(it.pos)) }
        tidy.forEachIndexed { n, p ->
            val on = p.en.ifEmpty { plain(p.kind) }
            val thai = p.th.takeIf { it != p.en }.orEmpty()
            val t = if (n == 0) 0.0 else diff(heading(tidy[n - 1].points, true), heading(from(tidy, n), false)); val side = if (t < 0) "left" else "right"; val s = kotlin.math.abs(t)
            val (turn, text) = when (p.kind) {
                WalkGraph.BRIDGE -> Turn.BRIDGE to if (p.metres < 15) "Cross the small bridge" else "Cross the footbridge"
                WalkGraph.UNDERPASS -> Turn.UNDERPASS to "Take the underpass"
                WalkGraph.STEPS -> Turn.STAIRS to "Take the steps"
                WalkGraph.CROSSING -> Turn.CROSSING to "Cross at the pedestrian crossing"
                else -> when {
                    n == 0 -> Turn.START to "Head ${compass(heading(p.points, false))} on $on"
                    s < 25 -> Turn.STRAIGHT to if (p.en.isNotEmpty() && tidy[n - 1].en == p.en) "Continue on $on" else "Continue onto $on"
                    s < 50 -> (if (t < 0) Turn.SLIGHT_LEFT else Turn.SLIGHT_RIGHT) to "Bear $side onto $on"
                    s < 150 -> (if (t < 0) Turn.LEFT else Turn.RIGHT) to if (p.en.isNotEmpty() && tidy[n - 1].en == p.en) "Turn $side, staying on $on" else "Turn $side onto $on"
                    else -> Turn.BACK to "Double back along $on"
                }
            }
            steps += WalkStep(turn, if (p.private && !p.special && p.metres > 60 && n > 0 && n < tidy.size - 1) "$text (may be private)" else text, if (!p.special) thai else "", p.metres.toInt(), p.points)
        }
        val all = ArrayList<LatLon>()
        all += f.from.door?.pos ?: start
        tidy.forEach { all += it.points }
        all += f.to.door?.pos ?: end
        val door = f.to.door
        steps += if (door != null) WalkStep(Turn.EXIT, "Go in at ${door.label}", "", 0, listOf(door.pos)) else {
            val last = tidy.lastOrNull()?.points
            val off = f.to.snap.off
            val d = if (last != null && last.size > 1) diff(heading(last, true), bearing(f.to.snap.pos, end)) else 0.0
            WalkStep(Turn.ARRIVE, if (off > 6 && kotlin.math.abs(d) in 35.0..145.0) "${if (stopAhead) "The stop is" else "It's"} on your ${if (d < 0) "left" else "right"}" else if (stopAhead) "The stop is here" else "You've arrived", "", 0, listOf(end))
        }
        return WalkPath(all, steps, f.metres.toInt(), true)
    }

    private fun join(a: Part, b: Part, like: Part) = Part(like.kind, like.en, like.th, like.private, a.points + b.points.drop(1), a.metres + b.metres)

    private fun from(p: List<Part>, n: Int): List<LatLon> {
        val out = ArrayList(p[n].points); var k = n + 1; var m = p[n].metres
        while (m < 20 && k < p.size) { out += p[k].points.drop(1); m += p[k].metres; k++ }
        return out
    }

    /** Kerb-to-kerb scraps are how maps are drawn, not how people walk. Fold them into their neighbours. */
    private fun tidy(all: List<Part>): List<Part> {
        val p = ArrayList(all)
        var changed = true
        while (changed && p.size > 1) {
            changed = false
            // two halves of a wide road, or an island between them, are one crossing
            for (i in 0 until p.size - 1) {
                val a = p[i]; val b = p[i + 1]; val c = p.getOrNull(i + 2)
                if (a.kind == WalkGraph.CROSSING && b.kind == WalkGraph.CROSSING) { p[i] = join(a, b, a); p.removeAt(i + 1); changed = true; break }
                if (c != null && a.kind == WalkGraph.CROSSING && c.kind == WalkGraph.CROSSING && b.metres < 20) {
                    p[i] = join(join(a, b, a), c, a); p.removeAt(i + 2); p.removeAt(i + 1); changed = true; break
                }
                // the same street again, with or without a hop across its side roads
                if (!a.special && !b.special && a.en.isNotEmpty() && a.en == b.en && kotlin.math.abs(diff(heading(a.points, true), heading(from(p, i + 1), false))) < 50) {
                    p[i] = join(a, b, a); p.removeAt(i + 1); changed = true; break
                }
                if (c != null && !a.special && !b.special && !c.special && b.metres < 30 && a.en.isNotEmpty() && a.en == c.en) {
                    p[i] = join(join(a, b, a), c, a); p.removeAt(i + 2); p.removeAt(i + 1); changed = true; break
                }
            }
            if (changed) continue
            val i = p.indices.filter { !p[it].special && p[it].metres < 18 }.minByOrNull { p[it].metres } ?: break
            val before = p.getOrNull(i - 1); val after = p.getOrNull(i + 1)
            when {
                after != null && !after.special -> { p[i] = join(p[i], after, after); p.removeAt(i + 1); changed = true }
                before != null && !before.special -> { p[i - 1] = join(before, p[i], before); p.removeAt(i); changed = true }
                before != null -> { p[i - 1] = join(before, p[i], before); p.removeAt(i); changed = true }
                after != null -> { p[i] = join(p[i], after, after); p.removeAt(i + 1); changed = true }
            }
        }
        return p
    }

    /** Points from piece [i] on, long enough to judge a direction. */
    private fun ahead(ps: List<WalkGraph.Piece>, i: Int): List<LatLon> {
        val out = ArrayList<LatLon>(); var m = 0.0; var k = i
        while (k < ps.size && m < 20) { out += if (out.isEmpty()) ps[k].points else ps[k].points.drop(1); m += ps[k].metres; k++ }
        return out
    }
}
