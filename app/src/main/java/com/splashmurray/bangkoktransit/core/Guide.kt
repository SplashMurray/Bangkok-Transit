package com.splashmurray.bangkoktransit.core

import kotlin.math.max
import kotlin.math.min

/** A position report. [time] is in milliseconds from any fixed point. */
class Fix(val pos: LatLon, val accuracy: Double, val time: Long)

/**
 * Follows someone along a journey: decides what to say and when, notices when they have left the
 * route, and works out a new one. Knows nothing about Android, so it can be tested with made-up walks.
 */
class Guide(
    private val router: Router, first: Journey, private val destName: String,
    /** Finds a fresh journey to the destination from a position, or null. */
    private val replan: (LatLon) -> Journey?,
) {
    /** What to show. A new one is made after every report. */
    class State(
        val journey: Journey, val walks: Map<WalkLeg, WalkPath>, val leg: Leg?, val step: WalkStep?,
        val turn: Turn?, val headline: String, val thai: String, val detail: String,
        val secondsLeft: Int, val riding: Boolean, val finished: Boolean, val pos: LatLon?,
    )

    companion object {
        private const val OFF_FIXES = 3
        private const val OFF_MS = 7_000L
        private const val COOL_MS = 25_000L
        private val THAI = Regex("[\\u0E00-\\u0E7F]")

        /** Makes text fit for an English voice, which would skip Thai script or read "4-2" as a sum. */
        fun spoken(s: String): String = s
            .replace(Regex("(onto|on|along) [^,.(]*[\\u0E00-\\u0E7F][^,.(]*")) { it.groupValues[1] + " the street ahead" }
            .replace("ต.", "T ").replace(THAI, "")
            .replace(Regex("(\\d)-(\\d)"), "$1 dash $2").replace(Regex("\\s+"), " ").replace(" .", ".").trim()

        fun round(m: Double): Int = when { m < 100 -> max(10, ((m + 5) / 10).toInt() * 10); m < 1000 -> ((m + 25) / 50).toInt() * 50; else -> ((m + 50) / 100).toInt() * 100 }
        fun far(m: Double): String { val r = round(m); return if (r < 1000) "$r metres" else if (r % 1000 == 0) "${r / 1000} kilometre${if (r == 1000) "" else "s"}" else "${r / 1000}.${r % 1000 / 100} kilometres" }

        fun service(r: Route): String {
            val old = Regex("^(.*?) *\\(([^)]*)\\)$").find(r.shortName)
            val n = if (old != null) "${old.groupValues[1]}, old number ${old.groupValues[2]}," else r.shortName
            return when (r.mode) {
                Mode.METRO -> when {
                    r.agency.startsWith("Bangkok Mass Transit") -> "the BTS ${r.shortName} line"
                    r.shortName == "ARL" -> "the Airport Rail Link"
                    r.shortName == "Red" -> "the ${r.nameEn}"
                    else -> "the MRT ${r.shortName} line"
                }
                Mode.TRAIN -> "train $n"
                Mode.BUS -> "bus $n"
                Mode.VAN -> "van $n"
                Mode.MINIBUS, Mode.SUBURBAN -> "minibus or songthaew $n"
                Mode.BOAT -> "the boat"
                Mode.CUSTOM -> "the songthaew, $n"
            }
        }
    }

    /** A line with distances along it. */
    private class Track(val p: List<LatLon>) {
        val at = DoubleArray(p.size).also { for (i in 1 until p.size) it[i] = it[i - 1] + Geo.metres(p[i - 1], p[i]) }
        val length get() = at.last()

        /** Distance along, and distance away, of the closest point between two distances along. */
        fun nearest(q: LatLon, lo: Double = 0.0, hi: Double = length): Pair<Double, Double> {
            var best = lo; var away = Double.MAX_VALUE
            if (p.size == 1) return 0.0 to Geo.metres(p[0], q)
            for (i in 0 until p.size - 1) {
                if (at[i + 1] < lo || at[i] > hi) continue
                val a = p[i]; val b = p[i + 1]
                val dx = (b.lon - a.lon) * 0.9712; val dy = b.lat - a.lat; val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((q.lon - a.lon) * 0.9712 * dx + (q.lat - a.lat) * dy) / l2).coerceIn(0.0, 1.0)
                val d = Geo.metres(q.lat, q.lon, a.lat + dy * t, a.lon + (b.lon - a.lon) * t)
                if (d < away) { away = d; best = at[i] + (at[i + 1] - at[i]) * t }
            }
            return best to away
        }

        /** Prefers to carry on from [from]; only jumps elsewhere if that is clearly a better fit. */
        fun follow(q: LatLon, from: Double): Pair<Double, Double> {
            val near = nearest(q, max(0.0, from - 25), min(length, from + 150))
            if (near.second < 25) return near
            val any = nearest(q)
            return if (any.second < near.second - 15) any else near
        }
    }

    private var journey = first
    private val legs = ArrayList<Leg>()
    private val walks = HashMap<WalkLeg, WalkPath>()
    private var ix = 0
    private var done = false
    private var last: Fix? = null
    private var here: LatLon? = null

    // the leg being followed
    private var track = Track(listOf(LatLon(0.0, 0.0)))
    private var progress = 0.0
    private var stepAt = DoubleArray(0)
    private val told = HashSet<Int>()
    private val stretch = HashSet<Int>()
    private var stopAt = DoubleArray(0)
    private var boarded = false
    private var warned = false
    private var drawnRoughly = false

    private var offCount = 0
    private var offSince = 0L
    private var quietUntil = 0L

    private val trail = ArrayDeque<Fix>()
    private var speed = 0.0
    private var carriedOn = false
    private var astray = false

    private val say = ArrayList<String>()

    /** Metres per second over the last ten seconds or so, which smooths out jumpy positions. */
    private fun pace(f: Fix) {
        trail.addLast(f)
        while (trail.size > 2 && f.time - trail[1].time >= 9_000) trail.removeFirst()
        val a = trail.first(); val s = (f.time - a.time) / 1000.0
        speed = if (s < 5) 0.0 else Geo.metres(a.pos, f.pos) / s
    }

    private fun leg(): Leg? = legs.getOrNull(ix)
    private fun path(l: WalkLeg) = walks.getOrPut(l) { router.directions(l) }
    private fun name(s: Int) = router.net.stops[s].nameEn
    private fun flush(): List<String> = say.map(::spoken).filter { it.isNotEmpty() }.also { say.clear() }

    init { load(first) }

    private fun load(j: Journey) {
        journey = j
        legs.clear(); walks.clear()
        // a few steps along a platform is not worth announcing
        j.legs.filterTo(legs) { it is RideLeg || (it as WalkLeg).metres > 15 }
        legs.filterIsInstance<WalkLeg>().forEach { path(it) }
        ix = 0
    }

    fun begin(): List<String> { enter(true); return flush() }

    /** For when there is no signal underground: "I've boarded", "I've got off", "I'm there". */
    fun next(): List<String> { if (!done) { ix++; enter(false) }; return flush() }

    private fun enter(first: Boolean) {
        offCount = 0; progress = 0.0; told.clear(); stretch.clear(); boarded = false; warned = false; carriedOn = false; astray = false
        when (val l = leg()) {
            null -> { done = true; say += "You've arrived at $destName." }
            is WalkLeg -> {
                val w = path(l)
                follow(w)
                val goal = if (l.toStop >= 0) name(l.toStop) else destName
                val s = w.steps.first()
                say += "${if (first) "Walk" else "Now walk"} ${far(l.metres.toDouble())} to $goal. ${s.text}."
                told += 0
                if (s.points.size == 1 && w.steps.size > 1) { say += "${w.steps[1].text}."; told += 1 }
            }
            is RideLeg -> {
                val pts = Shapes.slice(router.net, l.pattern, l.fromIx, l.toIx)
                track = Track(pts)
                drawnRoughly = pts.size <= l.toIx - l.fromIx + 1
                stopAt = DoubleArray(l.toIx - l.fromIx + 1)
                var at = 0.0
                for (k in stopAt.indices) {
                    if (k > 0) at = track.nearest(router.net.stops[l.pattern.stops[l.fromIx + k]].pos, at, track.length).first
                    stopAt[k] = at
                }
                stopAt[stopAt.size - 1] = track.length
                val n = l.stopCount
                say += "Take ${service(l.route)} towards ${l.pattern.headsignEn}. Get off at ${name(l.pattern.stops[l.toIx])}, ${if (n == 1) "the next stop" else "$n stops away"}."
            }
        }
    }

    private fun follow(w: WalkPath) {
        track = Track(w.points)
        // where along the line each instruction applies
        stepAt = DoubleArray(w.steps.size)
        var at = 0.0
        for ((k, s) in w.steps.withIndex()) {
            stepAt[k] = if (k == 0) 0.0 else if (k == w.steps.size - 1) track.length else track.nearest(s.points.first(), at, min(track.length, at + 60)).first
            at = if (s.points.size > 1) stepAt[k] + s.points.zipWithNext { a, b -> Geo.metres(a, b) }.sum() else stepAt[k]
        }
    }

    fun update(f: Fix): List<String> {
        val before = last
        last = f; here = f.pos
        pace(f)
        if (done) return emptyList()
        when (val l = leg()) {
            is WalkLeg -> walk(l, f)
            is RideLeg -> ride(l, f, before)
            null -> {}
        }
        return flush()
    }

    private fun lower(s: String) = s.replaceFirstChar { it.lowercase() }

    private fun walk(l: WalkLeg, f: Fix) {
        if (f.accuracy > 60) return
        val w = path(l)
        val (at, away) = track.follow(f.pos, progress)
        val slop = min(f.accuracy, 30.0)

        // there?
        val end = track.p.last()
        val left = Geo.metres(f.pos, end)
        if (left < 18 + slop / 2 && (track.length - at < 45 || left < 12)) { ix++; quietUntil = f.time + 45_000; enter(false); return }

        astray = away > 28 + slop
        if (astray) {
            // faster than anyone walks: still on board, so directions on foot would be nonsense
            if (speed > 4) {
                offCount = 0
                if (!carriedOn && away > 150 && legs.take(ix).any { it is RideLeg }) { carriedOn = true; say += "You've gone past your stop. Get off when you can, and I'll find a way from there." }
                return
            }
            if (carriedOn && speed < 2) { carriedOn = false; if (fresh(f, "")) return }
            if (offCount++ == 0) offSince = f.time
            if (w.exact && offCount >= OFF_FIXES && f.time - offSince >= OFF_MS && f.time >= quietUntil) reroute(l, f)
            return
        }
        offCount = 0
        if (speed > 4 && ix > 0) return          // the vehicle has not stopped yet
        progress = at

        val now = stepAt.indexOfLast { it <= progress + 4 }.coerceAtLeast(0)
        for (k in 0..now) told += k
        val next = (now + 1).takeIf { it < w.steps.size } ?: return
        val to = stepAt[next] - progress
        if (next !in told && to <= 32) {
            told += next
            val s = w.steps[next]
            var t = when {
                s.turn == Turn.ARRIVE -> (if (to > 14) "In ${far(to)} you'll reach " else "You're at ") + (if (l.toStop >= 0) "the stop" else destName) +
                    (if ("on your" in s.text) ", on your ${if (s.text.endsWith("left")) "left" else "right"}" else "")
                to > 14 -> "In ${far(to)}, ${lower(s.text)}"
                else -> s.text
            }
            // two turns close together have to be said together
            val after = next + 1
            if (after < w.steps.size && w.steps[after].turn != Turn.ARRIVE && stepAt[after] - stepAt[next] < 22) { t += ", then ${lower(w.steps[after].text)}"; told += after }
            say += "$t."
        } else if (stepAt[next] - stepAt[now] > 150 && progress - stepAt[now] in 5.0..60.0 && to > 100 && stretch.add(now)) {
            say += "Carry on for ${far(to)}."
        }
    }

    private fun reroute(l: WalkLeg, f: Fix) {
        offCount = 0; quietUntil = f.time + COOL_MS; astray = false
        val remaining = track.length - progress
        val rough = (Geo.metres(f.pos, l.to) * 1.4).toInt() + 50
        val trial = WalkLeg(l.start, l.end, f.pos, l.to, rough, -1, l.toStop)
        val w = router.directions(trial)
        val isLast = legs.drop(ix + 1).none { it is RideLeg }
        if (!w.exact || w.metres > remaining + if (isLast) 800 else 400) { if (fresh(f, "You've left the route.")) return }
        if (!w.exact) return
        val n = WalkLeg(l.start, l.start + Router.walkSecs(w.metres.toDouble()), f.pos, l.to, w.metres, -1, l.toStop)
        walks.remove(l); walks[n] = w
        legs[ix] = n
        journey = Journey(legs.toList(), journey.depart, journey.arrive)
        progress = 0.0; told.clear(); stretch.clear()
        follow(w)
        say += "Rerouting. ${w.steps.first().text}."
        told += 0
    }

    /** Starts again from here. */
    private fun fresh(f: Fix, why: String): Boolean {
        quietUntil = f.time + COOL_MS; offCount = 0
        val j = replan(f.pos)
        if (j == null) { say += "$why I can't find another way from here."; return false }
        load(j)
        say += "$why Here's a new route."
        enter(true)
        return true
    }

    private fun ride(l: RideLeg, f: Fix, before: Fix?) {
        if (f.accuracy > 150) return
        val metro = l.route.mode == Mode.METRO || l.route.mode == Mode.TRAIN
        val on = router.net.stops[l.pattern.stops[l.fromIx]].pos
        val off = router.net.stops[l.pattern.stops[l.toIx]].pos
        val fromStart = Geo.metres(f.pos, on); val toEnd = Geo.metres(f.pos, off)
        val (at, away) = if (progress > 0) track.follow(f.pos, progress).let { if (it.second > 100) track.nearest(f.pos) else it } else track.nearest(f.pos, 0.0, track.length)
        val name = name(l.pattern.stops[l.toIx])

        // off at the right place: works even if the whole ride was underground with no signal
        val reach = if (metro) 140.0 else 55.0
        if (toEnd < reach && fromStart > min(toEnd * 1.5, reach) && (boarded || fromStart > toEnd + 60)) {
            val gap = before == null || f.time - before.time > 60_000
            say += if (gap) "You should be at $name now." else "Get off here, at $name."
            ix++; quietUntil = f.time + 45_000; enter(false); return
        }
        if (away < 150 + min(f.accuracy, 50.0) || drawnRoughly && away < 700) {
            offCount = 0
            if (!boarded && fromStart > 130 && at > 100) boarded = true
            if (boarded) progress = max(progress, at)
        } else {
            val limit = if (drawnRoughly) 1200.0 else 300.0
            if (away > limit && fromStart > 200) {
                if (offCount++ == 0) offSince = f.time
                if (offCount >= OFF_FIXES && f.time - offSince >= 15_000 && f.time >= quietUntil) {
                    fresh(f, if (boarded) "This isn't the way to $name." else "You've left the stop.")
                    return
                }
            } else offCount = 0
        }
        if (boarded && !warned) {
            val before2 = stopAt.size - 2
            val left = track.length - progress
            if (progress >= stopAt[before2] - 20 && before2 > 0 || left < (if (metro) 900 else 350)) { warned = true; say += "Your stop is next: $name." }
        }
    }

    fun state(): State {
        val l = leg()
        var left = 0
        for (k in ix + 1 until legs.size) left += legs[k].let { (if (it is RideLeg) it.end - it.ready else it.end - it.start) }
        return when (l) {
            null -> State(journey, walks.toMap(), null, null, Turn.ARRIVE, "You've arrived", "", destName, 0, false, true, here)
            is WalkLeg -> {
                val w = path(l)
                val now = stepAt.indexOfLast { it <= progress + 4 }.coerceAtLeast(0)
                val next = now + 1
                left += Router.walkSecs(max(0.0, track.length - progress))
                // until under way, show how to set off; after that, the next thing to do
                val set = progress < 8 && now == 0
                val s = if (set || next >= w.steps.size) w.steps[now] else w.steps[next]
                val d = if (set) "Then in ${far((stepAt.getOrElse(next) { track.length }) - progress)}" else if (next < w.steps.size) "In ${far(stepAt[next] - progress)}" else ""
                State(journey, walks.toMap(), l, w.steps[now], s.turn, s.text, s.thai,
                    if (astray) "You're off the route. Finding another way if you keep going." else "$d  ·  ${far(max(0.0, track.length - progress))} to ${if (l.toStop >= 0) name(l.toStop) else destName}", left, false, false, here)
            }
            is RideLeg -> {
                val name = name(l.pattern.stops[l.toIx]); val th = router.net.stops[l.pattern.stops[l.toIx]].nameTh
                left += if (boarded) ((l.end - l.start) * (1 - progress / max(1.0, track.length))).toInt() else l.end - l.ready
                val n = stopAt.count { it > progress + 30 }.coerceAtLeast(1)
                if (boarded) State(journey, walks.toMap(), l, null, null, if (n == 1) "Get off at the next stop" else "Get off in $n stops", th, name, left, true, false, here)
                else State(journey, walks.toMap(), l, null, null, "Wait at ${name(l.pattern.stops[l.fromIx])}", router.net.stops[l.pattern.stops[l.fromIx]].nameTh,
                    "Get off at $name, ${if (l.stopCount == 1) "1 stop" else "${l.stopCount} stops"}", left, true, false, here)
            }
        }
    }
}
