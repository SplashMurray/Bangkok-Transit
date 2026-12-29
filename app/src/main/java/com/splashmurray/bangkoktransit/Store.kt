package com.splashmurray.bangkoktransit

import com.splashmurray.bangkoktransit.core.CustomRoute
import com.splashmurray.bangkoktransit.core.CustomStop
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Songthaew routes the user has added: a small JSON file, also used as the sharing format. */
class Store(private val file: File) {
    fun load(): List<CustomRoute> = runCatching { parse(file.readText()) }.getOrDefault(emptyList())

    fun save(routes: List<CustomRoute>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(toJson(routes))
        tmp.renameTo(file)
    }

    companion object {
        private const val TAG = "bangkok-transit-routes"

        fun toJson(routes: List<CustomRoute>): String = JSONObject().put(TAG, 1).put("routes", JSONArray(routes.map { r ->
            JSONObject().put("id", r.id).put("name", r.name).put("bothWays", r.bothWays).put("loop", r.loop)
                .put("every", r.everyMin).put("first", r.firstMin).put("last", r.lastMin).put("kmh", r.kmh)
                .put("stops", JSONArray(r.stops.map { JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon) }))
        })).toString(1)

        fun looksLikeRoutes(text: String) = text.contains(TAG)

        /** Throws if the text is not a route list. Values are held to sane ranges. */
        fun parse(text: String): List<CustomRoute> {
            val a = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1)).getJSONArray("routes")
            return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                val s = o.getJSONArray("stops")
                CustomRoute(
                    id = o.getString("id"), name = o.getString("name").take(60),
                    stops = (0 until s.length()).map { s.getJSONObject(it) }
                        .map { CustomStop(it.getString("name").take(80), it.getDouble("lat"), it.getDouble("lon")) }
                        .filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 },
                    bothWays = o.optBoolean("bothWays", true), loop = o.optBoolean("loop", false),
                    everyMin = o.optInt("every", 10).coerceIn(1, 240),
                    firstMin = o.optInt("first", 330).coerceIn(0, 1439), lastMin = o.optInt("last", 1260).coerceIn(0, 1800),
                    kmh = o.optInt("kmh", 14).coerceIn(5, 60),
                )
            }.filter { it.stops.size >= 2 }
        }
    }
}
