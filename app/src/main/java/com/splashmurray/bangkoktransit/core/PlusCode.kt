package com.splashmurray.bangkoktransit.core

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Open Location Code ("plus codes"), worked out on the phone. Spec: github.com/google/open-location-code */
object PlusCode {
    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    private const val PAIRS = 10            // digits made of lat/lon pairs
    private const val GRID_ROWS = 5
    private const val GRID_COLS = 4
    private val GROUP = "[$ALPHABET$ALPHABET]".let { "[23456789CFGHJMPQRVWXcfghjmpqrvwx]" }

    /** A plus code anywhere in some text, e.g. "PGXR+4Q Bangkok" or "7P52PGXR+4Q". */
    private val PATTERN = Regex("(?<![A-Za-z0-9])((?:$GROUP{2}){1,4})\\+($GROUP{2,7})(?![A-Za-z0-9])")

    data class Found(val code: String, val isFull: Boolean, val rest: String)

    fun find(text: String): Found? {
        val m = PATTERN.find(text.replace("%2B", "+", ignoreCase = true)) ?: return null
        val head = m.groupValues[1].uppercase()
        // the first pair of a full code can only reach 90N / 180E
        if (head.length == 8 && (ALPHABET.indexOf(head[0]) > 8 || ALPHABET.indexOf(head[1]) > 17)) return null
        val rest = text.replace("%2B", "+", ignoreCase = true).removeRange(m.range).trim(' ', ',', '\n')
        return Found("$head+${m.groupValues[2].uppercase()}", head.length == 8, rest)
    }

    /** 10-digit code: a square of about 14 m. */
    fun encode(p: LatLon): String {
        // whole units of 1/8000 degree, so rounding cannot push a point into the next square
        var lat = floor((p.lat.coerceIn(-90.0, 90.0 - 1e-9) + 90) * 8000 + 1e-6).toLong()
        var lon = floor(((((p.lon + 180) % 360) + 360) % 360) * 8000 + 1e-6).toLong()
        val out = CharArray(PAIRS)
        for (i in PAIRS - 1 downTo 1 step 2) {
            out[i] = ALPHABET[(lon % 20).toInt()]; lon /= 20
            out[i - 1] = ALPHABET[(lat % 20).toInt()]; lat /= 20
        }
        return String(out, 0, 8) + "+" + String(out, 8, 2)
    }

    /** Centre of a full code. */
    fun decode(code: String): LatLon {
        val d = code.uppercase().replace("+", "").trimEnd('0')
        var lat = -90.0
        var lon = -180.0
        var size = 400.0
        for (i in 0 until min(d.length, PAIRS) step 2) {
            size /= 20
            lat += ALPHABET.indexOf(d[i]) * size
            lon += ALPHABET.indexOf(d[i + 1]) * size
        }
        var h = size
        var w = size
        for (i in PAIRS until d.length) {
            h /= GRID_ROWS; w /= GRID_COLS
            val v = ALPHABET.indexOf(d[i])
            lat += v / GRID_COLS * h
            lon += v % GRID_COLS * w
        }
        return LatLon(lat + h / 2, lon + w / 2)
    }

    /** Completes a short code such as PGXR+4Q using a place near it. */
    fun recover(code: String, near: LatLon): String {
        val plus = code.indexOf('+')
        if (plus >= 8) return code.uppercase()
        val missing = 8 - plus
        val res = 20.0.pow(2 - missing / 2)
        val c = decode(encode(near).substring(0, missing) + code.replace("+", ""))
        var (lat, lon) = c
        if (near.lat + res / 2 < lat && lat - res >= -90) lat -= res
        else if (near.lat - res / 2 > lat && lat + res <= 90) lat += res
        if (near.lon + res / 2 < lon) lon -= res else if (near.lon - res / 2 > lon) lon += res
        val full = encode(LatLon(max(-90.0, lat), lon))
        return full.substring(0, missing) + code.uppercase()
    }

    /** The short form people share, e.g. "PGXR+4Q". Works with a "Bangkok" beside it. */
    fun short(p: LatLon) = encode(p).substring(4)
}
