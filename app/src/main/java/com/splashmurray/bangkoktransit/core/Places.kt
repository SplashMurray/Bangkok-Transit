package com.splashmurray.bangkoktransit.core

import java.io.DataInputStream
import java.io.InputStream

class Place(val nameTh: String, val nameEn: String, val kind: String, val rank: Int, val lat: Double, val lon: Double) {
    val pos get() = LatLon(lat, lon)
    val title get() = nameEn.ifEmpty { nameTh }
    internal val keyEn = fold(nameEn)
    internal val keyTh = fold(nameTh)
    internal val tight = tighten(keyEn)
    // streets matter more than one of the thousand cafes on them
    internal val weight = if (kind == "street") 1.4 else rank.toDouble()
    companion object {
        /** Lower case, no punctuation, single spaces. Thai vowels and tone marks are kept. */
        fun fold(s: String): String {
            val b = StringBuilder(s.length)
            for (c in s.lowercase()) when {
                c.isLetterOrDigit() || c.code in 0x0E31..0x0E4E -> b.append(c)
                c == '\'' || c == '’' || c == '.' -> {}
                b.isNotEmpty() && b.last() != ' ' -> b.append(' ')
            }
            return b.trim().toString()
        }
        private val ROAD = Regex("\\b(road|rd|thanon|street)\\b|ถนน")
        /** Spelling in English varies ("Khaosan Road", "Khao San"), so also compare without spaces. */
        internal fun tighten(k: String) = k.replace(ROAD, "").replace(" ", "")
    }
}

/** Offline search over OpenStreetMap places, streets and transit stops, plus codes and coordinates. */
class Places(val all: List<Place>, val river: List<List<LatLon>>) {

    fun withStops(net: Network) = Places(
        net.stops.indices.filter { !net.stops[it].unmarked }.let { ix ->
            val mode = HashMap<Int, Mode>()
            net.patterns.forEach { p -> val m = net.routes[p.route].mode; p.stops.forEach { s -> mode.merge(s, m) { a, b -> minOf(a, b) } } }
            ix.map {
                val s = net.stops[it]; val m = mode[it]
                val (kind, rank) = when (m) {
                    Mode.METRO -> "BTS / MRT / rail station" to 0
                    Mode.TRAIN -> "train station" to 1
                    Mode.BOAT -> "pier" to 1
                    Mode.CUSTOM -> "my songthaew stop" to 1
                    else -> "bus stop" to 3
                }
                Place(s.nameTh, s.nameEn, kind, rank, s.lat, s.lon)
            }.distinctBy { listOf(it.nameEn, it.kind, (it.lat * 300).toInt(), (it.lon * 300).toInt()) }
        } + all, river)

    fun search(text: String, near: LatLon, limit: Int = 25): List<Place> {
        PlusCode.find(text)?.let { return listOf(fromPlusCode(it, near)) }
        COORDS.find(text)?.let { m ->
            val la = m.groupValues[1].toDouble(); val lo = m.groupValues[2].toDouble()
            if (la in -90.0..90.0 && lo in -180.0..180.0) return listOf(Place("", "%.5f, %.5f".format(java.util.Locale.ROOT, la, lo), "coordinates", 0, la, lo))
        }
        val q = Place.fold(text)
        if (q.length < 2) return emptyList()
        val words = q.split(' ')
        val tight = Place.tighten(q)
        val hits = ArrayList<Pair<Double, Place>>()
        for (p in all) {
            val a = quality(p.keyEn, q, words); val b = quality(p.keyTh, q, words)
            var m = if (a >= 0 && b >= 0) minOf(a, b) else maxOf(a, b)
            if (tight.length >= 4 && (m < 0 || m > 1)) {
                if (p.tight == tight) m = 1 else if (m < 0 && p.tight.startsWith(tight)) m = 3
            }
            if (m < 0) continue
            hits += m * 4.0 + p.weight * 3 + minOf(Geo.metres(near, p.pos) / 4000, 8.0) to p
        }
        return hits.sortedBy { it.first }.map { it.second }
            .distinctBy { Triple(it.title, (it.lat * 200).toInt(), (it.lon * 200).toInt()) }.take(limit)
    }

    /** Short codes are completed from the place name beside them, or else from [near]. */
    private fun fromPlusCode(f: PlusCode.Found, near: LatLon): Place {
        val area = if (f.isFull) null else f.rest.split(',').map { it.trim() }.filter { it.length > 1 }
            .firstNotNullOfOrNull { w -> val k = Place.fold(w); all.filter { it.keyEn == k || it.keyTh == k }.minByOrNull { it.rank } }
        val full = if (f.isFull) f.code else PlusCode.recover(f.code, area?.pos ?: near)
        val c = PlusCode.decode(full)
        val where = if (f.isFull) "plus code" else "plus code near ${area?.title ?: "Bangkok"}"
        return Place("", full, where, 0, c.lat, c.lon)
    }

    /** 0 is a perfect match, -1 no match. */
    private fun quality(key: String, q: String, words: List<String>): Int = when {
        key.isEmpty() -> -1
        key == q -> 0
        key.startsWith("$q ") -> 1
        " $key ".contains(" $q ") -> 2
        " $key".contains(" $q") -> 3
        words.all { " $key".contains(" $it") } -> 4
        key.contains(q) -> 5
        words.size > 1 && words.all { key.contains(it) } -> 6
        // most of the words, for "Chatuchak Weekend Market" against "Chatuchak Market"
        words.size > 2 && words.count { " $key ".contains(" $it ") } >= words.size - 1 -> 8
        else -> -1
    }

    companion object {
        private val COORDS = Regex("^\\s*(-?\\d{1,3}\\.\\d+)\\s*[, ]\\s*(-?\\d{1,3}\\.\\d+)\\s*$")

        fun read(input: InputStream): Places = DataInputStream(input.buffered(1 shl 16)).use { d ->
            require(d.readInt() == 0x424B4B50 && d.readUnsignedShort() == 1) { "Not a places file" }
            val kinds = List(d.readUnsignedShort()) { d.readUTF() }
            val places = List(d.readInt()) {
                val r = d.readUnsignedByte(); val k = kinds[d.readUnsignedShort()]
                val la = d.readInt() / 1e6; val lo = d.readInt() / 1e6
                Place(d.readUTF(), d.readUTF(), k, r, la, lo)
            }
            Places(places, List(d.readInt()) { List(d.readUnsignedShort()) { LatLon(d.readInt() / 1e6, d.readInt() / 1e6) } })
        }
    }
}
