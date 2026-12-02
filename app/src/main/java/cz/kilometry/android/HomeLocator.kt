package cz.kilometry.android

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Jednorázové zjištění přesné polohy pro „Jsem doma“. Výsledek: poloha, nebo null (nepodařilo se do 90 s). */
object HomeLocator {
    @SuppressLint("MissingPermission")
    fun locate(c: Context, result: (Location?) -> Unit) {
        val lm = c.getSystemService(LocationManager::class.java)
        if (!Health.hasLocation(c)) { result(null); return }
        val main = Handler(Looper.getMainLooper())
        val fresh = try { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) } catch (_: Exception) { null }
        if (fresh != null && fresh.hasAccuracy() && fresh.accuracy <= 50f &&
            SystemClock.elapsedRealtimeNanos() - fresh.elapsedRealtimeNanos < 120_000_000_000L
        ) { result(fresh); return }
        var done = false
        lateinit var listener: LocationListener
        val timeout = Runnable { if (!done) { done = true; lm.removeUpdates(listener); result(null) } }
        listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                if (done || !loc.hasAccuracy() || loc.accuracy > 50f) return
                done = true
                main.removeCallbacks(timeout)
                lm.removeUpdates(this)
                result(loc)
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("API < 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            main.postDelayed(timeout, 90_000)
        } catch (_: Exception) { result(null) }
    }
}
