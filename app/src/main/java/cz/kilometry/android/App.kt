package cz.kilometry.android

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import cz.kilometry.core.Engine
import cz.kilometry.core.PlaceType
import cz.kilometry.core.TripClass
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class App : Application() {

    lateinit var store: SqliteStore
        private set

    /** Vlákno pro čtení dat pro UI a pro operace mimo službu. */
    val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "kilometry-io") }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = SqliteStore(this)
        io.execute { if (store.get(cz.kilometry.core.Keys.EMPLOYEE) == null) store.put(cz.kilometry.core.Keys.EMPLOYEE, Settings.DEFAULT_EMPLOYEE) }
        presetHome()
        Notifications.createChannels(this)
    }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** Upozorní UI na změnu dat (volá se z libovolného vlákna). */
    fun notifyChanged() {
        main.post { listeners.forEach { it() } }
    }

    /**
     * Akce uživatele nad daty. Běží-li služba, provede se na jejím vlákně (jediný vlastník enginu),
     * jinak na pomocném vlákně s dočasnou instancí enginu (bez senzorů).
     */
    fun withEngine(block: (Engine) -> Unit) {
        val svc = TrackingService.instance
        if (svc != null) {
            svc.post { block(svc.engine) }
        } else {
            io.execute {
                val e = Engine(store, object : Engine.Platform {
                    override fun startGps(intervalMs: Long) {}
                    override fun stopGps() {}
                    override fun armMotion(delayMs: Long) {}
                    override fun onChanged() { notifyChanged() }
                    override fun resolved(tripId: Long) = Notifications.cancelTrip(this@App, tripId)
                })
                block(e)
            }
        }
    }

    fun classify(tripId: Long, cls: TripClass) = withEngine {
        it.classify(tripId, cls, System.currentTimeMillis())
        Notifications.cancelTrip(this, tripId)
        TrackingService.instance?.refreshNotification()
    }

    fun updatePlace(placeId: Long, name: String?, type: PlaceType) =
        withEngine { it.updatePlace(placeId, name, type, System.currentTimeMillis()) }

    fun setHome(lat: Double, lon: Double) = withEngine { it.setHome(lat, lon, System.currentTimeMillis()) }

    /**
     * Firemní přednastavení domova (adresa zaměstnance je známá) – zaměstnanec ho nemusí ukládat.
     * Provede se jen jednou; když si domov později změní v nastavení, už se nepřepisuje.
     */
    private fun presetHome() {
        val home = Settings.PRESET_HOME ?: return
        io.execute {
            if (store.get(KEY_HOME_PRESET) != null) return@execute
            store.put(KEY_HOME_PRESET, "1")
            if (store.places().any { it.type == PlaceType.HOME && it.typeConfirmed }) return@execute
            setHome(home.first, home.second)
        }
    }

    companion object {
        private const val KEY_HOME_PRESET = "home_preset_applied"
        @Volatile private var instance: App? = null
        fun get(c: Context): App = instance ?: (c.applicationContext as App)
    }
}
