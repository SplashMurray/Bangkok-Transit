package com.splashmurray.bangkoktransit

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import androidx.core.os.CancellationSignal
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.splashmurray.bangkoktransit.core.LatLon
import org.maplibre.android.MapLibre

class TransitApp : Application() {
    override fun onCreate() { super.onCreate(); MapLibre.getInstance(this) }
}

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) model.receive(intent)
        setContent { TransitTheme { Root(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        model.receive(intent)
    }
}

private fun allowed(c: Context) = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    .any { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

/** Android's own location service, so the app needs no Google Play services. */
@Suppress("MissingPermission")
private fun locate(c: Context, m: AppModel, centre: Boolean) {
    val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    if (!LocationManagerCompat.isLocationEnabled(lm)) {
        if (centre) m.message = "Location is turned off on this phone"
        return
    }
    val providers = lm.getProviders(true)
    runCatching {
        val last = providers.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < 120_000) { m.located(LatLon(last.latitude, last.longitude), centre); return }
        val p = listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { it in providers } ?: return
        LocationManagerCompat.getCurrentLocation(lm, p, null as CancellationSignal?, ContextCompat.getMainExecutor(c)) { l ->
            val got = l ?: last
            if (got != null) m.located(LatLon(got.latitude, got.longitude), centre)
            else if (centre) m.message = "Couldn't get your location yet. Try again outdoors."
        }
    }
}

/** Keeps the position dot moving while the app is on screen, and only then. */
@Suppress("MissingPermission")
@Composable
private fun Follow(c: Context, m: AppModel) {
    val life = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(life) {
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val hear = LocationListenerCompat { l -> if (!l.hasAccuracy() || l.accuracy < 100) m.track(LatLon(l.latitude, l.longitude)) }
        val ask = LocationRequestCompat.Builder(3000).setMinUpdateDistanceMeters(4f).setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY).build()
        fun start() {
            val p = lm.getProviders(true)
            val use = if ("fused" in p) listOf("fused") else p.filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
            use.forEach { runCatching { LocationManagerCompat.requestLocationUpdates(lm, it, ask, hear, c.mainLooper) } }
        }
        val o = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) start() else if (e == Lifecycle.Event.ON_PAUSE) LocationManagerCompat.removeUpdates(lm, hear)
        }
        life.addObserver(o)
        onDispose { life.removeObserver(o); LocationManagerCompat.removeUpdates(lm, hear) }
    }
}

@Composable
private fun Root(m: AppModel) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(allowed(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) { granted = true; locate(context, m, true) } else m.message = "Without location, choose your start on the map or search for it"
    }
    val locateMe = {
        if (allowed(context)) locate(context, m, true)
        else ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    LaunchedEffect(Unit) { if (allowed(context)) locate(context, m, false) }
    if (granted) Follow(context, m)

    val snack = remember { SnackbarHostState() }
    LaunchedEffect(m.message) { m.message?.let { snack.showSnackbar(it); m.message = null } }

    val activity = context as ComponentActivity
    // guidance carries on in the background
    BackHandler(Nav.state != null) { activity.moveTaskToBack(true) }
    val awake = Nav.state?.finished == false
    DisposableEffect(awake) {
        val w = activity.window; val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (awake) w.addFlags(flag)
        onDispose { w.clearFlags(flag) }
    }
    BackHandler(Nav.state == null && (m.screen != Screen.MAP || m.opened || m.pin != null || m.editing != null || m.to != null)) {
        when {
            m.screen != Screen.MAP -> m.screen = Screen.MAP
            m.editing != null -> { m.editing = null; m.screen = Screen.SONGTHAEWS }
            m.pin != null -> m.pin = null
            m.opened -> m.opened = false
            else -> m.clearTrip()
        }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box {
            MapScreen(m, locateMe)
            when (m.screen) {
                Screen.SEARCH -> SearchScreen(m, locateMe)
                Screen.SONGTHAEWS -> SongthaewScreen(m)
                Screen.ABOUT -> AboutScreen(m)
                Screen.MAP -> {}
            }
            SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 8.dp))
            m.loadError?.let { AlertDialog({}, {}, title = { Text("Can't start") }, text = { Text(it) }) }
        }
    }
}
