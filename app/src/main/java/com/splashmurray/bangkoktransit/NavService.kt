package com.splashmurray.bangkoktransit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import com.splashmurray.bangkoktransit.core.*
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale

/** The guidance under way, shared by the service that runs it and the screen that shows it. */
object Nav {
    class Plan(val router: Router, val journey: Journey, val dest: Spot, val modes: Set<Mode>)

    var state by mutableStateOf<Guide.State?>(null)
    var dest by mutableStateOf<Spot?>(null)
    var muted by mutableStateOf(false)
    /** Null until known; false when the phone has no usable English voice. */
    var voice by mutableStateOf<Boolean?>(null)
    var follow by mutableStateOf(true)
    internal var plan: Plan? = null

    fun start(c: Context, p: Plan) {
        plan = p; dest = p.dest; follow = true
        muted = c.getSharedPreferences("app", Context.MODE_PRIVATE).getBoolean("muted", false)
        ContextCompat.startForegroundService(c, Intent(c, NavService::class.java))
    }

    fun next(c: Context) = send(c, NavService.NEXT)
    fun stop(c: Context) = send(c, NavService.STOP)
    fun repeat(c: Context) = send(c, NavService.REPEAT)
    fun mute(c: Context, on: Boolean) {
        muted = on
        c.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putBoolean("muted", on).apply()
        if (on) send(c, NavService.HUSH)
    }

    private fun send(c: Context, a: String) { if (state != null) c.startService(Intent(c, NavService::class.java).setAction(a)) }
}

fun queryAt(from: LatLon, to: LatLon, day: LocalDate, secs: Int, modes: Set<Mode>): Query {
    fun num(d: LocalDate) = d.year * 10000 + d.monthValue * 100 + d.dayOfMonth
    return Query(from, to, num(day), day.dayOfWeek.value - 1, num(day.minusDays(1)), secs, modes)
}

/** Follows the route and speaks, with the screen on or off, until the journey ends or is stopped. */
class NavService : Service() {
    companion object {
        const val NEXT = "next"; const val STOP = "stop"; const val REPEAT = "repeat"; const val HUSH = "hush"
        private const val CHANNEL = "guidance"; private const val ID = 7
        private const val TAG = "BkkNav"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var thread: HandlerThread
    private lateinit var work: Handler
    private lateinit var lm: LocationManager
    private lateinit var audio: AudioManager
    private var guide: Guide? = null            // touched only on the work thread
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val waiting = ArrayList<String>()
    private var lastSaid = ""
    private var count = 0

    private val speech = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus by lazy { AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(speech).build() }

    private val hear = LocationListenerCompat { l ->
        val f = Fix(LatLon(l.latitude, l.longitude), if (l.hasAccuracy()) l.accuracy.toDouble() else 30.0, SystemClock.elapsedRealtime())
        guide?.let { publish(it.update(f), it) }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("guidance").apply { start() }
        work = Handler(thread.looper)
        lm = getSystemService(LOCATION_SERVICE) as LocationManager
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Route guidance", NotificationManager.IMPORTANCE_LOW))
        tts = TextToSpeech(this) { status -> main.post { voiceReady(status == TextToSpeech.SUCCESS) } }
    }

    private fun voiceReady(ok: Boolean) {
        val t = tts ?: return
        // an English voice, because the instructions are in English
        val found = ok && listOf(Locale.UK, Locale.US, Locale.ENGLISH).any { t.setLanguage(it) >= TextToSpeech.LANG_AVAILABLE }
        Nav.voice = found; ttsReady = found
        Log.i(TAG, "voice ready: $found")
        if (!found) { waiting.clear(); return }
        t.setAudioAttributes(speech)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { release(id) }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { release(id) }
            override fun onError(id: String?, code: Int) { release(id) }
        })
        waiting.toList().also { waiting.clear() }.forEach(::say)
    }

    private fun release(id: String?) { main.post { if (id == count.toString()) { audio.abandonAudioFocusRequest(focus); if (Nav.state == null) stopSelf() } } }

    private fun say(text: String) {
        Log.i(TAG, "say: $text")
        if (Nav.muted) return
        if (!ttsReady) { if (Nav.voice != false) waiting += text; return }
        audio.requestAudioFocus(focus)
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, (++count).toString())
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            NEXT -> work.post { guide?.let { publish(it.next(), it) } }
            REPEAT -> say(lastSaid)
            HUSH -> { waiting.clear(); tts?.stop(); audio.abandonAudioFocusRequest(focus) }
            STOP -> finish()
            else -> begin()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val p = Nav.plan
        try {
            ServiceCompat.startForeground(this, ID, note("Starting…", ""), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) { Log.w(TAG, "cannot run in the foreground", e); stopSelf(); return }
        if (p == null) { stopSelf(); return }
        work.post {
            val g = Guide(p.router, p.journey, p.dest.title) { pos ->
                val now = ZonedDateTime.now(BANGKOK)
                p.router.plan(queryAt(pos, p.dest.pos, now.toLocalDate(), now.toLocalTime().toSecondOfDay(), p.modes)).firstOrNull()
            }
            guide = g
            publish(g.begin(), g)
        }
        val ask = LocationRequestCompat.Builder(2000).setMinUpdateIntervalMillis(1000).setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY).build()
        val on = lm.getProviders(true)
        val use = if ("fused" in on) listOf("fused") else listOf(LocationManager.GPS_PROVIDER).filter { it in on }.ifEmpty { on - LocationManager.PASSIVE_PROVIDER }
        LocationManagerCompat.removeUpdates(lm, hear)
        try { use.forEach { LocationManagerCompat.requestLocationUpdates(lm, it, ask, hear, thread.looper) } }
        catch (e: SecurityException) { Log.w(TAG, "no location permission", e) }
    }

    /** Work thread to main thread. */
    private fun publish(lines: List<String>, g: Guide) {
        val s = g.state()
        main.post {
            if (guide == null) return@post
            Nav.state = s
            if (lines.isNotEmpty()) { lastSaid = lines.joinToString(" "); lines.forEach(::say) }
            getSystemService(NotificationManager::class.java).notify(ID, note(s.headline, s.detail))
            if (s.finished) LocationManagerCompat.removeUpdates(lm, hear)
        }
    }

    private var shownNote = ""
    private fun note(title: String, text: String): Notification {
        shownNote = title
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, NavService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_launcher_mono).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stop).build()
    }

    private fun finish() {
        Nav.state = null; Nav.plan = null; Nav.dest = null
        stopSelf()
    }

    override fun onDestroy() {
        LocationManagerCompat.removeUpdates(lm, hear)
        guide = null
        tts?.stop(); tts?.shutdown(); tts = null
        audio.abandonAudioFocusRequest(focus)
        thread.quitSafely()
        Nav.state = null; Nav.voice = null
        super.onDestroy()
    }
}
