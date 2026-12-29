package com.splashmurray.bangkoktransit

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.splashmurray.bangkoktransit.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

val BANGKOK: ZoneId = ZoneId.of("Asia/Bangkok")
val CITY = LatLon(13.7466, 100.5347)

data class Spot(val title: String, val sub: String, val pos: LatLon, val isMe: Boolean = false)

enum class Screen { MAP, SEARCH, SONGTHAEWS, ABOUT }

class AppModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    private val store = Store(File(app.filesDir, "songthaews.json"))
    private var base: Network? = null
    private var streets: WalkGraph? = null
    private var transfers: Transfers? = null
    private var walkJob: Job? = null
    private var basePlaces: Places? = null
    private var job: Job? = null
    private var searchJob: Job? = null

    var router by mutableStateOf<Router?>(null); private set
    var places by mutableStateOf<Places?>(null); private set
    var loadError by mutableStateOf<String?>(null); private set

    var screen by mutableStateOf(Screen.MAP)
    var searchingFrom by mutableStateOf(false)
    var query by mutableStateOf(""); private set
    var results by mutableStateOf<List<Place>>(emptyList()); private set

    var from by mutableStateOf<Spot?>(null); private set
    var to by mutableStateOf<Spot?>(null); private set
    /** Seconds after midnight and day; null means now. */
    var leaveAt by mutableStateOf<Pair<LocalDate, Int>?>(null); private set
    var modes by mutableStateOf(savedModes()); private set
    var planning by mutableStateOf(false); private set
    var journeys by mutableStateOf<List<Journey>?>(null); private set
    var shown by mutableStateOf<Journey?>(null)
    var opened by mutableStateOf(false)
    /** Street-by-street walks for the journey on show. */
    var walks by mutableStateOf<Map<WalkLeg, WalkPath>>(emptyMap()); private set
    var step by mutableStateOf<WalkStep?>(null)
    var flyClose = false
    var tooFar by mutableStateOf(false); private set

    var me by mutableStateOf<LatLon?>(null); private set
    var pin by mutableStateOf<Spot?>(null)
    var message by mutableStateOf<String?>(null)
    /** Set to move the map; the map clears it. */
    var flyTo by mutableStateOf<List<LatLon>?>(null)

    var songthaews by mutableStateOf<List<CustomRoute>>(emptyList()); private set
    var editing by mutableStateOf<CustomRoute?>(null)

    init {
        viewModelScope.launch {
            try {
                val (n, p, s) = withContext(Dispatchers.IO) {
                    val a = app.assets
                    Triple(Network.read(a.open("network.bin")), Places.read(a.open("places.bin")), store.load())
                }
                base = n; basePlaces = p; songthaews = s
                withContext(Dispatchers.IO) {
                    streets = WalkGraph.read(app.assets.open("walk.bin"))
                    transfers = Transfers.read(app.assets.open("transfers.bin"))
                }
                rebuild()
            } catch (e: Exception) {
                loadError = "The transit data could not be read. Reinstalling the app should fix it.\n\n$e"
            }
        }
    }

    private suspend fun rebuild() {
        val n = base ?: return; val p = basePlaces ?: return; val s = songthaews
        val (r, pl) = withContext(Dispatchers.Default) {
            val net = n.plus(s)
            Router(net, p.river, streets, transfers) to p.withStops(net)
        }
        router = r; places = pl
        plan()
    }

    // ---- search
    fun startSearch(forFrom: Boolean) { searchingFrom = forFrom; type(""); screen = Screen.SEARCH }

    fun type(text: String) {
        query = text
        searchJob?.cancel()
        if (text.isBlank()) { results = emptyList(); return }
        searchJob = viewModelScope.launch {
            delay(120)
            val p = places ?: return@launch
            results = withContext(Dispatchers.Default) { p.search(text, me ?: CITY) }
        }
    }

    fun choose(p: Place) {
        val s = Spot(p.title, if (p.nameEn.isNotEmpty() && p.nameTh.isNotEmpty() && p.nameTh != p.nameEn) p.nameTh else p.kind, p.pos)
        remember(s)
        choose(s)
    }

    fun choose(s: Spot) {
        if (searchingFrom) from = s else to = s
        screen = Screen.MAP
        afterChange(s)
    }

    fun setEnd(s: Spot, asFrom: Boolean) {
        if (asFrom) from = s else to = s
        pin = null
        afterChange(s)
    }

    private fun afterChange(s: Spot) {
        if (from == null && to != null) me?.let { from = Spot("My location", "", it, true) }
        if (from == null || to == null) flyTo = listOf(s.pos)
        plan()
    }

    fun swap() { val a = from; from = to; to = a; plan() }
    fun clearTrip() { job?.cancel(); planning = false; to = null; journeys = null; shown = null; opened = false }
    fun leave(at: Pair<LocalDate, Int>?) { leaveAt = at; plan() }

    fun toggle(group: Set<Mode>) {
        val next = if (modes.containsAll(group)) modes - group else modes + group
        if (next.isEmpty()) { message = "Keep at least one type of transport on"; return }
        modes = next
        prefs.edit().putStringSet("off", (Mode.entries.toSet() - next).map { it.name }.toSet()).apply()
        plan()
    }

    private fun savedModes(): Set<Mode> {
        val off = prefs.getStringSet("off", emptySet()).orEmpty()
        return Mode.entries.filter { it.name !in off }.toSet().ifEmpty { Mode.entries.toSet() }
    }

    /** Recent places, newest first. */
    fun recents(): List<Spot> = prefs.getString("recent", "").orEmpty().lines().mapNotNull {
        val f = it.split('\t')
        if (f.size == 4) runCatching { Spot(f[0], f[1], LatLon(f[2].toDouble(), f[3].toDouble())) }.getOrNull() else null
    }

    private fun remember(s: Spot) {
        val clean = { x: String -> x.replace('\t', ' ').replace('\n', ' ') }
        val all = (listOf(s) + recents().filter { it.title != s.title }).take(8)
        prefs.edit().putString("recent", all.joinToString("\n") { "${clean(it.title)}\t${clean(it.sub)}\t${it.pos.lat}\t${it.pos.lon}" }).apply()
    }

    // ---- planning
    fun plan() {
        job?.cancel()
        if (Nav.state != null) return
        opened = false
        val a = from; val b = to; val r = router
        if (a == null || b == null) { journeys = null; shown = null; planning = false; return }
        if (r == null) { planning = true; return }          // runs again once the data has loaded
        planning = true; journeys = null; shown = null
        job = viewModelScope.launch {
            val now = ZonedDateTime.now(BANGKOK)
            val day = leaveAt?.first ?: now.toLocalDate()
            val secs = leaveAt?.second ?: now.toLocalTime().toSecondOfDay()
            val q = queryAt(a.pos, b.pos, day, secs, modes)
            val js = withContext(Dispatchers.Default) { r.plan(q) }
            tooFar = js.isEmpty() && withContext(Dispatchers.Default) { r.near(a.pos, 1500.0).isEmpty() || r.near(b.pos, 1500.0).isEmpty() }
            journeys = js; shown = js.firstOrNull(); planning = false; trace(shown, r)
            flyTo = listOf(a.pos, b.pos) + extent(shown, r.net)
        }
    }

    /** Every stop used, so the whole trip fits on screen. */
    private fun extent(j: Journey?, net: Network) = j?.rides.orEmpty().flatMap { l -> (l.fromIx..l.toIx).map { net.stops[l.pattern.stops[it]].pos } }

    private fun trace(j: Journey?, r: Router) {
        walkJob?.cancel()
        walks = emptyMap(); step = null
        val legs = j?.legs?.filterIsInstance<WalkLeg>()?.filter { it.metres > 15 } ?: return
        walkJob = viewModelScope.launch { walks = withContext(Dispatchers.Default) { legs.associateWith { r.directions(it) } } }
    }

    /** Brings the map in line with the guidance, which may have found a new route. */
    fun adopt(s: Guide.State) {
        shown = s.journey; walks = s.walks; step = s.step; opened = true
        Nav.dest?.let { if (to == null) to = it }
        s.pos?.let {
            me = it
            if (Nav.follow) { flyClose = !s.riding; flyTo = listOf(it) }
        }
    }

    fun navigate(c: Context) {
        val j = shown; val t = to; val r = router
        if (j != null && t != null && r != null) Nav.start(c, Nav.Plan(r, j, t, modes))
    }

    fun focus(s: WalkStep) { step = s; flyClose = true; flyTo = s.points }

    /** Live position. Moves the dot, but never replans the journey being followed. */
    fun track(p: LatLon) {
        if (Nav.state != null) return          // the guidance has its own, finer positions
        me = p
        val f = from
        if (to == null && (f == null || f.isMe)) from = Spot("My location", "", p, true)
    }

    fun show(j: Journey) {
        shown = j
        router?.let { trace(j, it) }
        val a = from; val b = to; val r = router
        if (a != null && b != null && r != null) flyTo = listOf(a.pos, b.pos) + extent(j, r.net)
    }

    // ---- where things are
    fun located(p: LatLon, centre: Boolean) {
        me = p
        if (!opened && (from == null || from?.isMe == true)) {
            val had = from
            from = Spot("My location", "", p, true)
            if (to != null && (had == null || Geo.metres(had.pos, p) > 150)) plan()
        }
        if (centre && (to == null || opened)) { flyClose = opened; flyTo = listOf(p) }
    }

    fun dropPin(p: LatLon) {
        val near = nameNear(p)
        pin = Spot(near?.let { "Near $it" } ?: "Dropped pin", PlusCode.encode(p), p)
    }

    /** Closest named place within 150 m. */
    private fun nameNear(p: LatLon): String? = places?.all
        ?.filter { kotlin.math.abs(it.lat - p.lat) < .0015 && kotlin.math.abs(it.lon - p.lon) < .0015 }
        ?.minByOrNull { Geo.metres(it.pos, p) }?.takeIf { Geo.metres(it.pos, p) < 150 }?.title

    /** Things other apps send: geo: links, shared plus codes and coordinates, shared songthaew routes. */
    fun receive(i: Intent) {
        val text = when (i.action) {
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> i.data?.takeIf { it.scheme == "geo" }?.schemeSpecificPart
            else -> null
        } ?: return
        if (Store.looksLikeRoutes(text)) { import(text); return }
        viewModelScope.launch {
            while (places == null && loadError == null) delay(100)
            val p = places ?: return@launch
            val decoded = Uri.decode(text)
            val q = Regex("[?&]q=([^&]*)").find(decoded)?.groupValues?.get(1)?.replace(Regex("\\(.*\\)"), "")
            val ll = Regex("^(-?\\d+\\.?\\d*),(-?\\d+\\.?\\d*)").find(decoded)
            val found = withContext(Dispatchers.Default) {
                when {
                    PlusCode.find(decoded) != null -> p.search(decoded, me ?: CITY)
                    !q.isNullOrBlank() -> p.search(q, me ?: CITY)
                    ll != null && ll.value != "0,0" -> p.search("${ll.groupValues[1].toDouble()}, ${ll.groupValues[2].toDouble()}", CITY)
                    else -> p.search(decoded.trim().lineSequence().first().take(80), me ?: CITY)
                }
            }.firstOrNull()
            if (found == null) message = "Couldn't find a place in that. Try sharing the plus code instead."
            else { searchingFrom = false; choose(found) }
        }
    }

    // ---- songthaews
    fun newRoute() { editing = CustomRoute(UUID.randomUUID().toString(), "", emptyList()); clearTrip(); screen = Screen.MAP }
    fun edit(r: CustomRoute) { editing = r; clearTrip(); screen = Screen.MAP; flyTo = r.stops.map { LatLon(it.lat, it.lon) } }

    fun addStop(p: LatLon) {
        val r = editing ?: return
        editing = r.copy(stops = r.stops + CustomStop(nameNear(p) ?: "Stop ${r.stops.size + 1}", p.lat, p.lon))
    }

    fun saveEditing() {
        val r = editing ?: return
        val name = r.name.trim().ifEmpty { "${r.stops.first().name} – ${r.stops.last().name}" }
        keep(songthaews.filter { it.id != r.id } + r.copy(name = name))
        editing = null; screen = Screen.SONGTHAEWS
    }

    fun delete(r: CustomRoute) = keep(songthaews - r)

    fun import(text: String) {
        val got = runCatching { Store.parse(text) }.getOrNull()
        if (got.isNullOrEmpty()) { message = "There are no songthaew routes in that text"; return }
        val ids = got.map { it.id }.toSet()
        keep(songthaews.filter { it.id !in ids } + got)
        message = if (got.size == 1) "Added 1 route" else "Added ${got.size} routes"
        screen = Screen.SONGTHAEWS
    }

    private fun keep(all: List<CustomRoute>) {
        songthaews = all
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.save(all) }
            rebuild()
        }
    }
}
