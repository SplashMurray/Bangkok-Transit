package com.splashmurray.bangkoktransit

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.splashmurray.bangkoktransit.core.CustomRoute
import com.splashmurray.bangkoktransit.core.Geo
import com.splashmurray.bangkoktransit.core.Place

@Composable
private fun Page(title: @Composable () -> Unit, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, body: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Box(Modifier.weight(1f)) { title() }
                actions()
            }
            body()
        }
    }
}

@Composable
fun SearchScreen(m: AppModel, locateMe: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val recents = remember { m.recents() }
    Page({
        TextField(m.query, m::type, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
            placeholder = { Text(if (m.searchingFrom) "Start: place, stop or plus code" else "Destination: place, stop or plus code", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { m.results.firstOrNull()?.let(m::choose) }),
            trailingIcon = { if (m.query.isNotEmpty()) IconButton({ m.type("") }) { Icon(Icons.Filled.Close, "Clear") } },
            colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.background, unfocusedContainerColor = MaterialTheme.colorScheme.background))
    }, { m.screen = Screen.MAP }) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (m.query.isBlank()) {
                item {
                    Item(Icons.Filled.MyLocation, "My location", "") {
                        val me = m.me
                        if (me != null) m.choose(Spot("My location", "", me, true)) else { m.screen = Screen.MAP; locateMe() }
                    }
                }
                item { Item(Icons.Filled.TouchApp, "Pick on the map", "Press and hold any spot") { m.screen = Screen.MAP; m.message = "Press and hold the map to drop a pin" } }
                items(recents) { s -> Item(Icons.Filled.History, s.title, s.sub) { m.choose(s) } }
            } else {
                items(m.results) { p -> Item(iconFor(p), p.title, describe(p, m)) { m.choose(p) } }
                if (m.results.isEmpty() && m.places != null && m.query.length > 2) item {
                    Text("Nothing found. Try a nearby landmark or station, or paste the plus code from Google Maps.",
                        Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun iconFor(p: Place): ImageVector = when {
    p.kind.startsWith("BTS") || p.kind == "train station" -> Icons.Filled.Subway
    p.kind == "bus stop" || p.kind == "my songthaew stop" -> Icons.Filled.DirectionsBus
    p.kind == "pier" || p.kind == "ferry terminal" -> Icons.Filled.DirectionsBoat
    p.kind.startsWith("plus code") -> Icons.Filled.GridOn
    else -> Icons.Filled.Place
}

private fun describe(p: Place, m: AppModel) = listOfNotNull(
    p.nameTh.takeIf { it.isNotEmpty() && it != p.title }, p.kind.replaceFirstChar { it.uppercase() },
    m.me?.let { dist(Geo.metres(it, p.pos).toInt()) }).joinToString("  ·  ")

@Composable
private fun Item(i: ImageVector, title: String, sub: String, click: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(i, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(18.dp))
        Column {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (sub.isNotEmpty()) Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

@Composable
fun SongthaewScreen(m: AppModel) {
    val c = LocalContext.current
    var gone by remember { mutableStateOf<CustomRoute?>(null) }
    Page({ Text("My songthaews", style = MaterialTheme.typography.titleLarge) }, { m.screen = Screen.MAP }, {
        IconButton({
            val t = (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c)?.toString().orEmpty()
            m.import(t)
        }) { Icon(Icons.Filled.ContentPaste, "Paste shared routes") }
        if (m.songthaews.isNotEmpty()) IconButton({ share(c, Store.toJson(m.songthaews)) }) { Icon(Icons.Filled.Share, "Share all routes") }
    }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("Add songthaews you know that aren't in the official data. They're used in your route results straight away.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button({ m.newRoute() }, Modifier.padding(top = 12.dp)) { Icon(Icons.Filled.Add, null); Spacer(Modifier.width(8.dp)); Text("Add a route") }
            }
            items(m.songthaews, { it.id }) { r ->
                Surface({ m.edit(r) }, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = MaterialTheme.typography.titleMedium)
                            Text("${r.stops.size} stops, every ${r.everyMin} min, ${clock(r.firstMin * 60)} to ${clock(r.lastMin * 60)}", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton({ share(c, Store.toJson(listOf(r))) }) { Icon(Icons.Filled.Share, "Share ${r.name}") }
                        IconButton({ gone = r }) { Icon(Icons.Filled.Delete, "Delete ${r.name}") }
                    }
                }
            }
        }
    }
    gone?.let { r ->
        AlertDialog({ gone = null }, { TextButton({ m.delete(r); gone = null }) { Text("Delete") } }, dismissButton = { TextButton({ gone = null }) { Text("Keep") } },
            title = { Text("Delete ${r.name}?") }, text = { Text("This can't be undone.") })
    }
}

@Composable
fun EditHint(m: AppModel) = Surface(shape = RoundedCornerShape(20.dp), shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surface) {
    val n = m.editing?.stops?.size ?: 0
    Text(if (n < 2) "Tap the map at each place the songthaew stops, in order." else "$n stops. Keep tapping to add more.", Modifier.fillMaxWidth().padding(16.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Editor(m: AppModel, r: CustomRoute) {
    fun set(n: CustomRoute) { m.editing = n }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ set(r.copy(stops = r.stops.dropLast(1))) }, enabled = r.stops.isNotEmpty()) { Text("Undo stop") }
            Spacer(Modifier.weight(1f))
            TextButton({ m.editing = null; m.screen = Screen.SONGTHAEWS }) { Text("Cancel") }
            Button({ m.saveEditing() }, enabled = r.stops.size >= 2) { Text("Save") }
        }
        OutlinedTextField(r.name, { set(r.copy(name = it.take(60))) }, Modifier.fillMaxWidth(), label = { Text("Route name or number") }, singleLine = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(r.bothWays && !r.loop, { set(r.copy(bothWays = true, loop = false)) }, { Text("Both ways") })
            FilterChip(!r.bothWays && !r.loop, { set(r.copy(bothWays = false, loop = false)) }, { Text("One way") })
            FilterChip(r.loop, { set(r.copy(loop = true, bothWays = false)) }, { Text("Loop") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Number("Every (min)", r.everyMin, 1..240, Modifier.weight(1f)) { set(r.copy(everyMin = it)) }
            Number("Speed (km/h)", r.kmh, 5..60, Modifier.weight(1f)) { set(r.copy(kmh = it)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Number("First (hour)", r.firstMin / 60, 0..23, Modifier.weight(1f)) { set(r.copy(firstMin = it * 60)) }
            Number("Last (hour)", r.lastMin / 60, 0..30, Modifier.weight(1f)) { set(r.copy(lastMin = it * 60)) }
        }
        r.stops.forEachIndexed { i, s ->
            OutlinedTextField(s.name, { v -> set(r.copy(stops = r.stops.mapIndexed { k, o -> if (k == i) o.copy(name = v.take(80)) else o })) },
                Modifier.fillMaxWidth(), label = { Text("Stop ${i + 1}") }, singleLine = true,
                trailingIcon = { IconButton({ set(r.copy(stops = r.stops.filterIndexed { k, _ -> k != i })) }) { Icon(Icons.Filled.Close, "Remove stop ${i + 1}") } })
        }
    }
}

@Composable
private fun Number(label: String, value: Int, range: IntRange, modifier: Modifier, set: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    val n = text.toIntOrNull()
    OutlinedTextField(text, { v -> text = v.filter { it.isDigit() }.take(3); text.toIntOrNull()?.takeIf { it in range }?.let(set) }, modifier,
        label = { Text(label) }, singleLine = true, isError = n == null || n !in range,
        supportingText = if (n == null || n !in range) ({ Text("${range.first} to ${range.last}") }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
fun AboutScreen(m: AppModel) {
    val c = LocalContext.current
    Page({ Text("About & data", style = MaterialTheme.typography.titleLarge) }, { m.screen = Screen.MAP }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(14.dp)) {
            Image(painterResource(R.drawable.lizard), null, Modifier.size(112.dp).clip(RoundedCornerShape(28.dp)).background(colorResource(R.color.icon_background)))
            Text("Bangkok Transit ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.titleMedium)
            m.router?.net?.let { Text("Transit data version ${it.feedVersion}: ${it.stops.size} stops and ${it.routes.size} routes.") }
            Text("Times are estimates. Most services are listed by how often they run, so the app assumes you wait about half that long. It doesn't know about traffic, floods, holidays the data leaves out, or live vehicle positions.")
            Text("Guidance uses your phone's own location and voice, and nothing leaves the phone. It can be a few metres out, more so between tall buildings, and underground it waits for you to come back up. Keep your eyes on the road.")
            Text("Soi minibus and suburban routes are often run by songthaews. The official data doesn't say which vehicle you'll get. Walking directions follow OpenStreetMap, which can miss a closed gate, a blocked pavement or a new footbridge, so trust what you see.")
            Text("Routes and search work without a connection. The background map needs one, except for areas you've viewed recently.")
            HorizontalDivider()
            Text("Routes, stops and frequencies: Namtang, Office of Transport and Traffic Policy and Planning (OTP), Thailand, CC BY 4.0. Adapted for this app.")
            Text("Places, streets and map: © OpenStreetMap contributors, ODbL. Map tiles by OpenFreeMap and OpenMapTiles.")
            Text("Plus codes: Open Location Code. This app isn't connected with OTP, BTS, MRT, BMTA or Google.")
            TextButton({ open(c, Uri.parse("https://www.openstreetmap.org/copyright")) }, contentPadding = PaddingValues(0.dp)) { Text("OpenStreetMap copyright") }
            TextButton({ open(c, Uri.parse("https://github.com/SplashMurray/Bangkok-Transit")) }, contentPadding = PaddingValues(0.dp)) { Text("Source code and data") }
        }
    }
}
