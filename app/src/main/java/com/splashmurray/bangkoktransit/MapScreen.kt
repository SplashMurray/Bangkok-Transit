package com.splashmurray.bangkoktransit

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.splashmurray.bangkoktransit.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

fun clock(s: Int): String { val t = ((s % 86400) + 86400) % 86400; return String.format(Locale.ROOT, "%02d:%02d", t / 3600, t / 60 % 60) }
fun mins(s: Int): String { val m = (s + 30) / 60; return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min" }
fun dist(m: Int) = if (m < 995) "${(m + 5) / 10 * 10} m" else String.format(Locale.ROOT, "%.1f km", m / 1000.0)

fun icon(m: Mode): ImageVector = when (m) {
    Mode.METRO -> Icons.Filled.Subway
    Mode.TRAIN -> Icons.Filled.Train
    Mode.BUS -> Icons.Filled.DirectionsBus
    Mode.VAN -> Icons.Filled.AirportShuttle
    Mode.MINIBUS, Mode.SUBURBAN, Mode.CUSTOM -> Icons.Filled.LocalShipping
    Mode.BOAT -> Icons.Filled.DirectionsBoat
}

val FILTERS = listOf(
    "BTS / MRT" to setOf(Mode.METRO), "Buses" to setOf(Mode.BUS), "Songthaews & minibuses" to setOf(Mode.MINIBUS, Mode.SUBURBAN, Mode.CUSTOM),
    "Vans" to setOf(Mode.VAN), "Boats" to setOf(Mode.BOAT), "SRT trains" to setOf(Mode.TRAIN),
)

fun openInMaps(c: Context, p: LatLon) = open(c, Uri.parse("https://www.google.com/maps/search/?api=1&query=${p.lat},${p.lon}"))
fun open(c: Context, u: Uri) { try { c.startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: ActivityNotFoundException) {} }
fun share(c: Context, text: String) = c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

@Composable
fun MapScreen(m: AppModel, locateMe: () -> Unit) {
    val density = LocalDensity.current
    var topH by remember { mutableStateOf(0.dp) }
    var panelH by remember { mutableStateOf(0.dp) }
    val nav = Nav.state
    LaunchedEffect(nav, m.router) { if (nav != null) m.adopt(nav) }
    val hasPanel = nav != null || m.editing != null || m.pin != null || m.planning || m.journeys != null
    Box(Modifier.fillMaxSize()) {
        MapPane(m, if (hasPanel) panelH else 0.dp, topH, Modifier.fillMaxSize())
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 640.dp).onSizeChanged { topH = with(density) { it.height.toDp() } }.statusBarsPadding().padding(12.dp)) {
            if (nav != null) NavCard(nav) else if (m.editing == null) TripCard(m) else EditHint(m)
        }
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth()) {
            SmallFloatingActionButton({ if (nav != null) { Nav.follow = true; m.adopt(nav) } else locateMe() }, Modifier.align(Alignment.End).padding(12.dp).then(if (hasPanel) Modifier else Modifier.navigationBarsPadding()),
                containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.primary) {
                Icon(Icons.Filled.MyLocation, "My location")
            }
            if (hasPanel) Panel(m, Modifier.onSizeChanged { panelH = with(density) { it.height.toDp() } })
        }
    }
}

@Composable
private fun TripCard(m: AppModel) {
    var when_ by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(20.dp), shadowElevation = 4.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    End(Color(0xFF2E7D5B), "From", m.from?.title ?: "Choose a start") { m.startSearch(true) }
                    HorizontalDivider(Modifier.padding(start = 38.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    End(Color(0xFFC62828), "To", m.to?.title ?: "Where to? Name, plus code…") { m.startSearch(false) }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("My songthaews") }, { menu = false; m.screen = Screen.SONGTHAEWS }, leadingIcon = { Icon(Icons.Filled.LocalShipping, null) })
                            DropdownMenuItem({ Text("About & data") }, { menu = false; m.screen = Screen.ABOUT }, leadingIcon = { Icon(Icons.Filled.Info, null) })
                        }
                    }
                    IconButton({ m.swap() }, enabled = m.from != null || m.to != null) { Icon(Icons.Filled.SwapVert, "Swap start and destination") }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp), Arrangement.spacedBy(8.dp)) {
                val l = m.leaveAt
                AssistChip({ when_ = true }, {
                    Text(if (l == null) "Leave now" else (if (l.first == LocalDate.now(BANGKOK)) "" else l.first.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) + ", ") + clock(l.second))
                }, leadingIcon = { Icon(Icons.Filled.Schedule, null, Modifier.size(18.dp)) })
                for ((name, set) in FILTERS) {
                    val on = m.modes.containsAll(set)
                    FilterChip(on, { m.toggle(set) }, { Text(name) }, leadingIcon = if (on) ({ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }) else null)
                }
            }
        }
    }
    if (when_) WhenDialog(m) { when_ = false }
}

@Composable
private fun End(color: Color, label: String, text: String, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = click).heightIn(min = 48.dp).padding(horizontal = 12.dp).semantics { contentDescription = "$label: $text" },
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(14.dp).border(4.dp, color, CircleShape))
        Spacer(Modifier.width(12.dp))
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhenDialog(m: AppModel, close: () -> Unit) {
    val now = ZonedDateTime.now(BANGKOK)
    val start = m.leaveAt ?: (now.toLocalDate() to now.toLocalTime().toSecondOfDay())
    val time = rememberTimePickerState(start.second / 3600 % 24, start.second / 60 % 60, true)
    var day by remember { mutableStateOf(start.first) }
    var pick by remember { mutableStateOf(false) }
    if (pick) {
        val s = rememberDatePickerState(day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog({ pick = false }, { TextButton({ s.selectedDateMillis?.let { day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }; pick = false }) { Text("OK") } }) { DatePicker(s) }
        return
    }
    AlertDialog(close,
        confirmButton = { TextButton({ m.leave(day to LocalTime.of(time.hour, time.minute).toSecondOfDay()); close() }) { Text("Set") } },
        dismissButton = { TextButton({ m.leave(null); close() }) { Text("Leave now") } },
        title = { Text("Leave at") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                TimeInput(time)
                OutlinedButton({ pick = true }) {
                    Icon(Icons.Filled.CalendarMonth, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(day.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)))
                }
            }
        })
}

@Composable
private fun Panel(m: AppModel, modifier: Modifier) {
    val screen = LocalConfiguration.current.screenHeightDp.dp
    var tall by remember { mutableStateOf(false) }
    LaunchedEffect(m.opened, m.editing?.id, m.pin) { tall = false }
    var moved by remember { mutableFloatStateOf(0f) }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), shadowElevation = 8.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.imePadding().navigationBarsPadding()) {
            Box(Modifier.fillMaxWidth().draggable(rememberDraggableState { moved += it }, Orientation.Vertical,
                onDragStarted = { moved = 0f }, onDragStopped = { if (moved < -20) tall = true else if (moved > 20) tall = false })
                .clickable(onClickLabel = if (tall) "Show more map" else "Show more detail") { tall = !tall }.padding(vertical = 10.dp), Alignment.Center) {
                Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant))
            }
            val max: Dp = screen * (if (tall) 0.72f else 0.42f)
            Box(Modifier.heightIn(max = max)) {
                val e = m.editing; val p = m.pin; val j = m.shown
                val n = Nav.state
                when {
                    n != null -> NavPanel(n)
                    e != null -> Editor(m, e)
                    p != null -> PinCard(m, p)
                    m.planning -> Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(16.dp)); Text(if (m.router == null) "Loading the transit map…" else "Finding routes…")
                    }
                    m.opened && j != null -> Detail(m, j)
                    else -> Choices(m)
                }
            }
        }
    }
}

@Composable
private fun Choices(m: AppModel) {
    val js = m.journeys.orEmpty()
    if (js.isEmpty()) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 20.dp), Arrangement.spacedBy(8.dp)) {
            Text("No route found", style = MaterialTheme.typography.titleMedium)
            Text(if (m.tooFar) "One end is too far from any stop in the data. If a songthaew runs there, you can add it yourself."
                 else "Nothing connects these places at this time. Try another time or turn on more types of transport.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (m.tooFar) FilledTonalButton({ m.newRoute() }) { Text("Add a songthaew") }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(js) { j ->
            val on = j === m.shown
            Surface({ if (on) m.opened = true else m.show(j) }, shape = RoundedCornerShape(16.dp),
                color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(14.dp), Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("About ${mins(j.duration)}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("${clock(j.depart)} – ${clock(j.arrive)}", style = MaterialTheme.typography.bodyMedium)
                    }
                    Badges(j)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text((j.tags.take(2) + "${dist(j.walkMetres)} walk").joinToString("  ·  "), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (on) Text("Steps", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Badges(j: Journey) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (j.rides.isEmpty()) Icon(Icons.AutoMirrored.Filled.DirectionsWalk, "Walk")
    j.rides.forEach { Badge(it.route) }
}

@Composable
fun Badge(r: Route) = Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(readable(r.color))).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(icon(r.mode), r.mode.label, Modifier.size(16.dp), tint = Color.White)
    Spacer(Modifier.width(5.dp))
    Text(label(r), color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
}

/** Rail lines and boats are known by name, buses by number. */
fun label(r: Route): String = when {
    r.mode == Mode.METRO && r.agency.startsWith("Bangkok Mass Transit") -> "BTS ${r.shortName}"
    r.mode == Mode.METRO && r.shortName == "Red" -> r.nameEn
    r.mode == Mode.METRO && r.shortName != "ARL" -> "MRT ${r.shortName}"
    r.mode == Mode.BOAT -> BOATS.firstOrNull { it.first in r.shortName || it.first in r.nameTh }?.second ?: r.shortName
    else -> r.shortName
}

private val BOATS = listOf("แสนแสบ" to "Saen Saep boat", "ข้ามฟาก" to "Cross-river ferry", "ธงเขียวเหลือง" to "Green-yellow flag boat",
    "ธงส้ม" to "Orange flag boat", "ธงเหลือง" to "Yellow flag boat", "ธงแดง" to "Red flag boat", "ไม่มีธง" to "Local river boat",
    "ผดุงกรุงเกษม" to "Phadung Krung Kasem boat", "ภาษีเจริญ" to "Phasi Charoen boat")

@Composable
private fun Detail(m: AppModel, j: Journey) {
    val net = m.router?.net ?: return
    val c = LocalContext.current
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 16.dp, bottom = 16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ m.opened = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "All routes") }
                Column(Modifier.weight(1f)) {
                    Text("About ${mins(j.duration)}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("Leave ${clock(j.depart)}, arrive around ${clock(j.arrive)}", style = MaterialTheme.typography.bodyMedium)
                }
                m.to?.let { t -> IconButton({ openInMaps(c, t.pos) }) { Icon(Icons.Filled.Map, "Open destination in Google Maps") } }
            }
            StartButton(m)
            Spacer(Modifier.height(8.dp))
        }
        items(j.legs) { l ->
            when (l) {
                is WalkLeg -> if (l.metres > 15) Step(null, clock(l.start)) { Walk(m, l) }
                is RideLeg -> {
                    var openStops by remember(l) { mutableStateOf(false) }
                    val a = net.stops[l.pattern.stops[l.fromIx]]; val b = net.stops[l.pattern.stops[l.toIx]]
                    Step(l.route, clock(l.start)) {
                        Name(a)
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) { Badge(l.route) }
                        Text("Towards ${l.pattern.headsignEn}" + thai(l.pattern.headsignTh, l.pattern.headsignEn), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                        Text(if (l.headway == 0) "Timetabled departure" else "Listed as every ${l.headway} min", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (l.alternatives.isNotEmpty()) Text("Or take ${l.alternatives.joinToString(", ") { label(it) }}", style = MaterialTheme.typography.bodySmall)
                        if (a.unmarked && l.route.mode.road) Text("No marked stop here: wave one down", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        TextButton({ openStops = !openStops }, contentPadding = PaddingValues(0.dp)) {
                            Text("${l.stopCount} ${if (l.stopCount == 1) "stop" else "stops"}, ${mins(l.end - l.start)}")
                            Icon(if (openStops) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (openStops) "Hide stops" else "Show stops")
                        }
                        if (openStops) for (i in l.fromIx + 1 until l.toIx) Text(net.stops[l.pattern.stops[i]].nameEn, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 3.dp))
                        Row(Modifier.padding(top = 4.dp)) {
                            Column(Modifier.weight(1f)) { Text("Get off at", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Name(b) }
                            Text(clock(l.end), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        item {
            Step(null, clock(j.arrive), last = true) { Text(m.to?.title ?: "Destination", style = MaterialTheme.typography.titleSmall) }
            Text("Times are estimates from published frequencies. Traffic and real waits will vary.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 12.dp))
        }
    }
}

/** Begins spoken guidance, asking for what it needs first. */
@Composable
private fun StartButton(m: AppModel) {
    val c = LocalContext.current
    fun can(p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (can(Manifest.permission.ACCESS_FINE_LOCATION)) m.navigate(c) else m.message = "Guidance needs precise location to follow you"
    }
    Button({
        val need = buildList {
            if (!can(Manifest.permission.ACCESS_FINE_LOCATION)) { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION) }
            // only for the notification; guidance works without it
            if (Build.VERSION.SDK_INT >= 33 && !can(Manifest.permission.POST_NOTIFICATIONS)) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isEmpty()) m.navigate(c) else ask.launch(need.toTypedArray())
    }, Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp)) {
        Icon(Icons.Filled.Navigation, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Start guidance")
    }
}

/** A walk, with a line for each thing to do. Tapping one shows it on the map. */
@Composable
private fun Walk(m: AppModel, l: WalkLeg) {
    val c = LocalContext.current
    val w = m.walks[l]
    var open by remember(l) { mutableStateOf(true) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Show this walk on the map") { w?.let { m.step = null; m.flyTo = it.points } }.padding(vertical = 4.dp)) {
            Text("Walk ${dist(l.metres)}", style = MaterialTheme.typography.titleSmall)
            Text("About ${mins(l.end - l.start)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton({ walkInMaps(c, l) }) { Icon(Icons.Filled.Map, "Walk this part with Google Maps") }
        IconButton({ open = !open }) { Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, if (open) "Hide directions" else "Show directions") }
    }
    if (!open || w == null) return
    val here = m.me?.let { me -> w.steps.filter { it.points.size > 1 }.minByOrNull { away(me, it.points) }?.takeIf { away(me, it.points) < 30 } }
    for (s in w.steps) {
        val on = s === m.step || s === here
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClickLabel = "Show on the map") { m.focus(s) }.heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(turnIcon(s.turn), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(s.text, style = MaterialTheme.typography.bodyMedium)
                if (s.thai.isNotEmpty()) Text(s.thai, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (s === here) Text("You're here", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            if (s.metres > 0) Text(dist(s.metres), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun walkInMaps(c: Context, l: WalkLeg) = open(c, Uri.parse(
    "https://www.google.com/maps/dir/?api=1&origin=${l.from.lat},${l.from.lon}&destination=${l.to.lat},${l.to.lon}&travelmode=walking"))

/** Metres from a point to a line. */
private fun away(p: LatLon, line: List<LatLon>) = line.zipWithNext { a, b ->
    val dx = (b.lon - a.lon) * 0.9712; val dy = b.lat - a.lat; val l2 = dx * dx + dy * dy
    val t = if (l2 == 0.0) 0.0 else (((p.lon - a.lon) * 0.9712 * dx + (p.lat - a.lat) * dy) / l2).coerceIn(0.0, 1.0)
    Geo.metres(p.lat, p.lon, a.lat + dy * t, a.lon + (b.lon - a.lon) * t)
}.min()

fun turnIcon(t: Turn): ImageVector = when (t) {
    Turn.START -> Icons.AutoMirrored.Filled.DirectionsWalk
    Turn.STRAIGHT -> Icons.Filled.Straight
    Turn.SLIGHT_LEFT -> Icons.Filled.TurnSlightLeft
    Turn.LEFT -> Icons.Filled.TurnLeft
    Turn.SLIGHT_RIGHT -> Icons.Filled.TurnSlightRight
    Turn.RIGHT -> Icons.Filled.TurnRight
    Turn.BACK -> Icons.Filled.UTurnLeft
    Turn.BRIDGE, Turn.STAIRS, Turn.UNDERPASS -> Icons.Filled.Stairs
    Turn.CROSSING -> Icons.Filled.Traffic
    Turn.EXIT -> Icons.Filled.MeetingRoom
    Turn.ARRIVE -> Icons.Filled.Place
}

private fun thai(th: String, en: String) = if (th.isNotEmpty() && th != en) "  $th" else ""

@Composable
private fun Name(s: Stop) {
    Text(s.nameEn, style = MaterialTheme.typography.titleSmall)
    if (s.nameTh != s.nameEn) Text(s.nameTh, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One row of the journey: time, a coloured line, and the instructions. */
@Composable
private fun Step(r: Route?, time: String, last: Boolean = false, body: @Composable ColumnScope.() -> Unit) {
    val col = r?.let { Color(readable(it.color)) } ?: MaterialTheme.colorScheme.outline
    Row(Modifier.height(IntrinsicSize.Min)) {
        Text(time, Modifier.width(52.dp).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Box(Modifier.width(28.dp).fillMaxHeight()) {
            if (!last) Box(Modifier.align(Alignment.TopCenter).padding(top = 10.dp).width(if (r != null) 6.dp else 2.dp).fillMaxHeight().background(col))
            Box(Modifier.align(Alignment.TopCenter).padding(top = 3.dp).size(14.dp).background(MaterialTheme.colorScheme.surface, CircleShape).border(3.dp, col, CircleShape))
        }
        Column(Modifier.weight(1f).padding(start = 6.dp, bottom = 18.dp), content = body)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PinCard(m: AppModel, p: Spot) {
    val c = LocalContext.current
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 16.dp), Arrangement.spacedBy(10.dp)) {
        Text(p.title, style = MaterialTheme.typography.titleMedium)
        androidx.compose.foundation.text.selection.SelectionContainer {
            Column {
                Text("${PlusCode.short(p.pos)} Bangkok", style = MaterialTheme.typography.headlineSmall)
                Text("Full plus code ${PlusCode.encode(p.pos)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ m.setEnd(p, false) }, Modifier.weight(1f)) { Text("Go here") }
            FilledTonalButton({ m.setEnd(p, true) }, Modifier.weight(1f)) { Text("Start here") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip({ share(c, PlusCode.encode(p.pos)) }, { Text("Share or copy code") }, leadingIcon = { Icon(Icons.Filled.Share, null, Modifier.size(18.dp)) })
            AssistChip({ openInMaps(c, p.pos) }, { Text("Google Maps") }, leadingIcon = { Icon(Icons.Filled.Map, null, Modifier.size(18.dp)) })
        }
    }
}
