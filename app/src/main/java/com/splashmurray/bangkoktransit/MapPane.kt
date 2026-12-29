package com.splashmurray.bangkoktransit

import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.view.Gravity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.splashmurray.bangkoktransit.core.*
import com.splashmurray.bangkoktransit.core.Network as TransitNetwork
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource

private const val LIGHT = "https://tiles.openfreemap.org/styles/liberty"
private const val DARK = "https://tiles.openfreemap.org/styles/dark"

/** Used when there is no connection: a plain background that routes are still drawn on. */
private fun plainStyle(dark: Boolean) =
    """{"version":8,"sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"${if (dark) "#10181B" else "#EEF1EE"}"}}]}"""

private fun online(c: Context) = (c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork != null

private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)
private fun pt(p: LatLon) = JSONArray().put(p.lon).put(p.lat)
private fun feature(type: String, coords: JSONArray, vararg props: Pair<String, Any>) = JSONObject().put("type", "Feature")
    .put("geometry", JSONObject().put("type", type).put("coordinates", coords))
    .put("properties", JSONObject().apply { props.forEach { put(it.first, it.second) } })
private fun line(ps: List<LatLon>, vararg props: Pair<String, Any>) =
    feature("LineString", JSONArray().apply { ps.forEach { put(pt(it)) } }, *props)
private fun collection(fs: List<JSONObject>) =
    JSONObject().put("type", "FeatureCollection").put("features", JSONArray(fs)).toString()

private fun tripFeatures(m: AppModel): List<JSONObject> {
    val out = ArrayList<JSONObject>()
    val net = m.router?.net
    val j = m.shown
    if (j != null && net != null) {
        for (l in j.legs) when (l) {
            is WalkLeg -> if (l.metres > 15) out += line(m.walks[l]?.points ?: listOf(l.from, l.to), "t" to "walk")
            is RideLeg -> {
                val s = Shapes.slice(net, l.pattern, l.fromIx, l.toIx)
                out += line(s, "t" to "ride", "c" to hex(readable(l.route.color)))
                out += feature("Point", pt(s.first()), "t" to "stop", "c" to hex(readable(l.route.color)))
                out += feature("Point", pt(s.last()), "t" to "stop", "c" to hex(readable(l.route.color)))
            }
        }
    }
    m.step?.takeIf { m.opened }?.let { s ->
        out += if (s.points.size > 1) line(s.points, "t" to "step") else feature("Point", pt(s.points[0]), "t" to "end", "c" to "#E65100")
    }
    m.editing?.let { r ->
        val ps = r.stops.map { LatLon(it.lat, it.lon) }
        if (ps.size > 1) out += line(if (r.loop) ps + ps.first() else ps, "t" to "ride", "c" to hex(r.color))
        ps.forEach { out += feature("Point", pt(it), "t" to "stop", "c" to hex(r.color)) }
    }
    if (m.editing == null) {
        m.from?.takeIf { !it.isMe }?.let { out += feature("Point", pt(it.pos), "t" to "end", "c" to "#2E7D5B") }
        m.to?.let { out += feature("Point", pt(it.pos), "t" to "end", "c" to "#C62828") }
    }
    m.pin?.let { out += feature("Point", pt(it.pos), "t" to "end", "c" to "#6A1B9A") }
    m.me?.let { out += feature("Point", pt(it), "t" to "me", "c" to "#1A73E8") }
    return out
}

private fun railFeatures(net: TransitNetwork) = net.patterns.filter { net.routes[it.route].mode == Mode.METRO }
    .groupBy { it.route }.map { (r, ps) -> ps.maxBy { it.stops.size }.let { line(it.shape.toList(), "c" to hex(net.routes[r].color)) } }

private fun addLayers(style: Style) {
    val color = Expression.toColor(Expression.get("c"))
    fun kind(k: String) = Expression.eq(Expression.get("t"), Expression.literal(k))
    style.addSource(GeoJsonSource("rail"))
    style.addSource(GeoJsonSource("trip"))
    style.addLayer(LineLayer("rail", "rail").withProperties(
        lineColor(color), lineWidth(3f), lineOpacity(0.75f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addLayer(LineLayer("ride-edge", "trip").withFilter(kind("ride")).withProperties(
        lineColor(Color.WHITE), lineWidth(9f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addLayer(LineLayer("ride", "trip").withFilter(kind("ride")).withProperties(
        lineColor(color), lineWidth(6f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addLayer(LineLayer("walk", "trip").withFilter(kind("walk")).withProperties(
        lineColor(Color.parseColor("#2F6FDE")), lineWidth(5f), lineDasharray(arrayOf(0.1f, 1.8f)), lineCap(Property.LINE_CAP_ROUND)))
    style.addLayer(LineLayer("step", "trip").withFilter(kind("step")).withProperties(
        lineColor(Color.parseColor("#E65100")), lineWidth(8f), lineOpacity(0.85f), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addLayer(CircleLayer("stop", "trip").withFilter(kind("stop")).withProperties(
        circleColor(Color.WHITE), circleRadius(5f), circleStrokeColor(color), circleStrokeWidth(3f)))
    style.addLayer(CircleLayer("end", "trip").withFilter(kind("end")).withProperties(
        circleColor(color), circleRadius(8f), circleStrokeColor(Color.WHITE), circleStrokeWidth(3f)))
    style.addLayer(CircleLayer("me", "trip").withFilter(kind("me")).withProperties(
        circleColor(color), circleRadius(7f), circleStrokeColor(Color.WHITE), circleStrokeWidth(3f)))
}

@Composable
fun MapPane(m: AppModel, bottom: Dp, top: Dp, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val density = LocalDensity.current
    val view = remember { MapView(context).apply { onCreate(Bundle()) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val life = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(life) {
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> {}
            }
        }
        life.addObserver(o)
        onDispose {
            life.removeObserver(o)
            if (life.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (life.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }

    LaunchedEffect(Unit) {
        view.getMapAsync { mp ->
            mp.cameraPosition = CameraPosition.Builder().target(LatLng(CITY.lat, CITY.lon)).zoom(11.0).build()
            mp.setMinZoomPreference(6.0)
            mp.uiSettings.apply { isRotateGesturesEnabled = false; isTiltGesturesEnabled = false; isLogoEnabled = false; attributionGravity = Gravity.BOTTOM or Gravity.START }
            mp.addOnMapClickListener { p -> if (m.editing != null) { m.addStop(LatLon(p.latitude, p.longitude)); true } else { m.pin = null; false } }
            mp.addOnMapLongClickListener { p -> if (m.editing == null && Nav.state == null) m.dropPin(LatLon(p.latitude, p.longitude)); true }
            mp.addOnCameraMoveStartedListener { why -> if (why == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) Nav.follow = false }
            map = mp
        }
    }

    // The real map when there is a connection (or a cached copy); otherwise a plain background,
    // swapped for the real one as soon as the phone is back online.
    var plain by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(map, dark, attempt) {
        val mp = map ?: return@LaunchedEffect
        style = null
        mp.setStyle(Style.Builder().fromUri(if (dark) DARK else LIGHT)) { s -> addLayers(s); plain = false; style = s }
        delay(if (online(context)) 12_000 else 2_000)
        if (style == null) mp.setStyle(Style.Builder().fromJson(plainStyle(dark))) { s -> addLayers(s); plain = true; style = s }
    }
    DisposableEffect(Unit) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val back = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { view.post { if (plain) attempt++ } }
        }
        cm.registerDefaultNetworkCallback(back)
        onDispose { cm.unregisterNetworkCallback(back) }
    }

    val rail = remember(m.router) { m.router?.let { collection(railFeatures(it.net)) } }
    LaunchedEffect(style, rail) { if (rail != null) style?.getSourceAs<GeoJsonSource>("rail")?.setGeoJson(rail) }
    val trip = remember(m.shown, m.walks, m.step, m.opened, m.editing, m.from, m.to, m.pin, m.me, m.router) { collection(tripFeatures(m)) }
    LaunchedEffect(style, trip) { style?.getSourceAs<GeoJsonSource>("trip")?.setGeoJson(trip) }

    val pb = with(density) { bottom.roundToPx() }
    val pt = with(density) { top.roundToPx() }
    LaunchedEffect(map, pb) { map?.uiSettings?.setAttributionMargins(24, 0, 0, pb + 16) }
    LaunchedEffect(map, m.flyTo, pb, pt) {
        val mp = map ?: return@LaunchedEffect
        val ps = m.flyTo ?: return@LaunchedEffect
        if (Nav.state == null) delay(250)      // the results panel is still opening; this restarts when its height changes
        val side = 40.dpInt()
        val b = LatLngBounds.Builder().apply { ps.forEach { include(LatLng(it.lat, it.lon)) } }
        val spread = ps.maxOf { p -> Geo.metres(p, ps[0]) }
        if (ps.size == 1 || spread < 80) {
            mp.setPadding(0, pt, 0, pb)
            mp.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(ps[0].lat, ps[0].lon), if (m.flyClose) 17.0 else 14.5))
        } else {
            mp.setPadding(0, 0, 0, 0)
            // leave room only if the panels do not already fill the screen
            val room = view.height - pt - pb > side * 4
            mp.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), side, if (room) pt + side else side, side, if (room) pb + side else side))
        }
        m.flyTo = null
        m.flyClose = false
    }
    AndroidView({ view }, modifier)
}

private fun Int.dpInt(): Int = (this * android.content.res.Resources.getSystem().displayMetrics.density).toInt()
