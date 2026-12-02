package cz.kilometry.android

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import cz.kilometry.core.Engine
import cz.kilometry.core.Fix
import cz.kilometry.core.Format
import cz.kilometry.core.MonthSummary
import cz.kilometry.core.Trip
import cz.kilometry.core.TripClass
import cz.kilometry.core.TripDetector
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Služba sledování (foreground service typu „location“). Běží trvale; v klidu má vypnuté GPS a čeká
 * na hardwarový senzor významného pohybu (téměř nulová spotřeba). Teprve po pohybu krátce zapne GPS,
 * ověří jízdu autem a případně ji zaznamená. Všechny výpočty běží na jednom vlákně enginu.
 */
@SuppressLint("MissingPermission") // oprávnění k poloze se ověřuje před spuštěním služby (Health.canTrack)
class TrackingService : Service(), Engine.Platform {

    companion object {
        @Volatile var instance: TrackingService? = null
            private set

        private const val TICK_MS = 10_000L
        private const val POINT_RETENTION_MS = 100L * 24 * 3600 * 1000 // body tras ~3 měsíce, souhrny jízd trvale

        /** Spustí sledování, pokud neběží. Bezpečné volat opakovaně. */
        fun start(c: Context, fromBackground: Boolean = false) {
            if (instance != null) return
            if (!Health.canTrack(c)) {
                if (fromBackground) {
                    Notifications.alert(
                        c, Notifications.ID_ALERT_TRACKING, "Jízdy se nezapisují",
                        "Otevřete aplikaci Pracovní km a dokončete nastavení.",
                    )
                }
                return
            }
            try {
                c.startForegroundService(Intent(c, TrackingService::class.java))
            } catch (e: Exception) {
                Notifications.alert(
                    c, Notifications.ID_ALERT_TRACKING, "Jízdy se nezapisují",
                    "Otevřete aplikaci Pracovní km – tím se zase zapne.",
                )
            }
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    lateinit var engine: Engine
        private set
    private val app get() = App.get(this)

    private lateinit var lm: LocationManager
    private lateinit var sm: SensorManager
    private var smd: Sensor? = null
    private var accel: AccelMotion? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var gpsOn = false
    private var stopped = false
    private var lastNotify = 0L
    private val armToken = Any()

    // ------------------------------------------------------------------------------- životní cyklus

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val ok = startForegroundSafe(Notifications.status(this, "Pracovní km", "Zapínám…"))
        if (!ok || !Health.canTrack(this)) {
            stopped = true
            stopSelf()
            return
        }
        thread = HandlerThread("kilometry-engine").also { it.start() }
        handler = Handler(thread.looper)
        lm = getSystemService(LocationManager::class.java)
        sm = getSystemService(SensorManager::class.java)
        smd = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
        if (smd == null) {
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { accel = AccelMotion(sm, it, handler) { onMotionDetected() } }
        }
        engine = Engine(app.store, this)
        instance = this
        Notifications.cancel(this, Notifications.ID_ALERT_TRACKING)

        handler.post {
            val now = System.currentTimeMillis()
            val bootTime = now - SystemClock.elapsedRealtime()
            engine.onServiceStart(now, lastExitTime(), bootTime)
            engine.onGpsEnabled(Health.gpsEnabled(this), now)
            engine.periodic(now)
            app.store.prunePoints(now - POINT_RETENTION_MS)
            startPassive()
            refreshNotification(force = true)
        }
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(providersReceiver, filter, null, handler, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(providersReceiver, filter, null, handler)
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(netCallback, handler)
        Alarms.scheduleWatchdog(this)
        Reporting.run(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        if (instance === this) instance = null
        if (::engine.isInitialized) {
            try { unregisterReceiver(providersReceiver) } catch (_: Exception) { }
            try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) } catch (_: Exception) { }
            if (!stopped) runOnEngine { engine.onServiceStop(System.currentTimeMillis()) }
            handler.post {
                stopGps()
                stopPassive()
                disarm()
                releaseWakeLock()
                thread.quitSafely()
            }
        }
        super.onDestroy()
    }

    /** Vypnutí telefonu: synchronně uloží rozpracovanou jízdu a začátek výpadku. */
    fun stopForShutdown() {
        if (stopped) return
        stopped = true
        runOnEngine { engine.onServiceStop(System.currentTimeMillis()) }
    }

    fun post(r: () -> Unit) { handler.post(r) }

    private fun runOnEngine(r: () -> Unit) {
        if (Thread.currentThread() === thread) { r(); return }
        val latch = CountDownLatch(1)
        handler.post { try { r() } finally { latch.countDown() } }
        latch.await(3, TimeUnit.SECONDS)
    }

    private fun startForegroundSafe(n: android.app.Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Notifications.ID_STATUS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(Notifications.ID_STATUS, n)
        }
        true
    } catch (e: Exception) {
        Notifications.alert(
            this, Notifications.ID_ALERT_TRACKING, "Jízdy se nezapisují",
            "Otevřete aplikaci Pracovní km a dokončete nastavení.",
        )
        false
    }

    private fun lastExitTime(): Long? = if (Build.VERSION.SDK_INT >= 30) {
        try {
            getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull()?.timestamp
        } catch (_: Exception) { null }
    } else null

    // ------------------------------------------------------------------------------- Engine.Platform

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onLocation(loc)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("API < 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun startGps(intervalMs: Long) {
        try {
            if (gpsOn) lm.removeUpdates(gpsListener)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, gpsListener, thread.looper)
            gpsOn = true
            acquireWakeLock()
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        } catch (e: SecurityException) {
            gpsOn = false
        } catch (e: IllegalArgumentException) {
            gpsOn = false // GPS není v zařízení
        }
        refreshNotification(force = true)
    }

    override fun stopGps() {
        if (gpsOn) lm.removeUpdates(gpsListener)
        gpsOn = false
        handler.removeCallbacks(tick)
        releaseWakeLock()
        refreshNotification(force = true)
    }

    override fun armMotion(delayMs: Long) {
        handler.removeCallbacksAndMessages(armToken)
        if (delayMs <= 0) arm() else handler.postAtTime({ arm() }, armToken, SystemClock.uptimeMillis() + delayMs)
    }

    private val pauseTick = Runnable { engine.onTick(System.currentTimeMillis()) }

    override fun scheduleTick(delayMs: Long) {
        handler.removeCallbacks(pauseTick)
        handler.postDelayed(pauseTick, delayMs + 1_000)
    }

    override fun ask(trip: Trip) {
        Notifications.tripToConfirm(this, trip, app.store.places().associateBy { it.id })
    }

    override fun resolved(tripId: Long) = Notifications.cancelTrip(this, tripId)

    override fun onTripFinished(trip: Trip) {
        // report mohl čekat na dokončení jízdy přes půlnoc
        Reporting.run(this)
    }

    override fun onChanged() {
        app.notifyChanged()
        refreshNotification()
    }

    // ------------------------------------------------------------------------------- senzory a poloha

    private val trigger = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) = onMotionDetected()
    }

    private fun onMotionDetected() {
        handler.post { engine.onMotion(System.currentTimeMillis()) }
    }

    private fun arm() {
        val s = smd
        if (s != null) {
            sm.cancelTriggerSensor(trigger, s)
            sm.requestTriggerSensor(trigger, s)
        } else {
            accel?.start()
        }
    }

    private fun disarm() {
        smd?.let { sm.cancelTriggerSensor(trigger, it) }
        accel?.stop()
    }

    private fun onLocation(loc: Location) {
        if (isMock(loc)) return // podvržená poloha se nikdy nezapočítá
        val ageMs = (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
        val fix = Fix(
            time = System.currentTimeMillis() - ageMs,
            lat = loc.latitude, lon = loc.longitude,
            accuracy = if (loc.hasAccuracy()) loc.accuracy else 999f,
            speed = if (loc.hasSpeed()) loc.speed else Float.NaN,
        )
        engine.onFix(fix)
        if (engine.isRecording) refreshNotification()
    }

    @Suppress("DEPRECATION")
    private fun isMock(loc: Location) = if (Build.VERSION.SDK_INT >= 31) loc.isMock else loc.isFromMockProvider

    /**
     * Pasivní příjem poloh, které si vyžádaly jiné aplikace (např. navigace) – bez jakékoli spotřeby.
     * Pokud z nich vyplývá jízda, spustí se ověření stejně jako po signálu pohybového senzoru.
     */
    private val passiveListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            if (!gpsOn && !isMock(loc) && loc.hasSpeed() && loc.speed >= engine.detector.cfg.drivingSpeed &&
                (engine.detector.state == TripDetector.State.IDLE || engine.detector.state == TripDetector.State.PAUSED)
            ) engine.onMotion(System.currentTimeMillis())
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("API < 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private fun startPassive() {
        try {
            lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 10_000L, 0f, passiveListener, thread.looper)
        } catch (_: Exception) { }
    }

    private fun stopPassive() {
        try { lm.removeUpdates(passiveListener) } catch (_: Exception) { }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            engine.onTick(now)
            if (engine.detector.state == TripDetector.State.RECORDING || engine.detector.state == TripDetector.State.PROBING) {
                acquireWakeLock()
                handler.postDelayed(this, TICK_MS)
            }
        }
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kilometry:trip").also { it.setReferenceCounted(false); wakeLock = it }
        wl.acquire(10 * 60_000L)
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    private val providersReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            engine.onGpsEnabled(Health.gpsEnabled(c), System.currentTimeMillis())
            refreshNotification(force = true)
        }
    }

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Reporting.run(this@TrackingService, retryTransientNow = true)
        }
    }

    // ------------------------------------------------------------------------------- stavové oznámení

    fun refreshNotification(force: Boolean = false) {
        if (!::handler.isInitialized) return
        handler.post {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastNotify < 15_000) return@post
            lastNotify = now
            val (title, text) = statusText()
            try {
                getSystemService(android.app.NotificationManager::class.java)
                    .notify(Notifications.ID_STATUS, Notifications.status(this, title, text))
            } catch (_: SecurityException) { }
        }
    }

    private fun statusText(): Pair<String, String> {
        if (!Health.gpsEnabled(this)) return "Poloha v telefonu je vypnutá" to "Zapněte ji, jinak se jízdy nezapisují"
        return when (engine.detector.state) {
            TripDetector.State.RECORDING -> "Jedete" to "Zatím ${Format.km(engine.currentDistanceM)} km"
            TripDetector.State.PAUSED -> "Stojíte – jízda pokračuje" to "Zatím ${Format.km(engine.currentDistanceM)} km. Až se rozjedete, jízda pojede dál."
            TripDetector.State.PROBING -> if (engine.isPaused) "Stojíte – jízda pokračuje" to "Zatím ${Format.km(engine.currentDistanceM)} km"
                else "Pracovní km" to "Zjišťuji, jestli jedete autem…"
            TripDetector.State.IDLE -> {
                val z = ZoneId.systemDefault()
                val s = MonthSummary.of(app.store, YearMonth.now(z), z)
                val pending = s.pending.size
                "Pracovní km: ${Format.km(s.workM)} km" to (if (pending > 0) "U $pending ${if (pending == 1) "jízdy" else "jízd"} čekáme na vaši odpověď"
                    else "Vše funguje, jízdy se zapisují samy")
            }
        }
    }
}

/**
 * Náhradní detekce pohybu pro telefony bez senzoru významného pohybu: akcelerometr s nízkou
 * frekvencí a dávkováním (data se doručují po 10 s, procesor se kvůli nim neprobouzí častěji).
 */
class AccelMotion(
    private val sm: SensorManager,
    private val sensor: Sensor,
    private val handler: Handler,
    private val onMotion: () -> Unit,
) : SensorEventListener {
    private val samples = ArrayDeque<Pair<Long, Float>>()
    private var active = false

    fun start() {
        if (active) return
        active = true
        samples.clear()
        sm.registerListener(this, sensor, 200_000, 10_000_000, handler)
    }

    fun stop() {
        if (!active) return
        active = false
        sm.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        val t = e.timestamp / 1_000_000
        val m = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
        samples.addLast(t to m)
        while (samples.isNotEmpty() && t - samples.first().first > 8_000) samples.removeFirst()
        if (samples.size >= 25 && t - samples.first().first >= 5_000) {
            val mean = samples.map { it.second }.average()
            val sd = sqrt(samples.map { (it.second - mean) * (it.second - mean) }.average())
            if (sd > 0.6) {
                stop()
                onMotion()
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
}
