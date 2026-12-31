package pl.family.airchat

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Położenie tego telefonu z samego GPS, bez internetu. Działa tylko za zgodą właściciela telefonu
 * i tylko wtedy, gdy jest komu je przekazać. Wywoływać z głównego wątku.
 */
class Locator(
    private val context: Context,
    private val log: (String) -> Unit,
    private val onLocation: (Location, ts: Long) -> Unit,
) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val prefs = context.getSharedPreferences("location", Context.MODE_PRIVATE)
    private val listener = LocationListenerCompat(::report)
    private var running = false

    private val _sharing = MutableStateFlow(if (prefs.contains(SHARING)) prefs.getBoolean(SHARING, false) else null)
    /** null, dopóki właściciel telefonu nie zdecyduje. */
    val sharing: StateFlow<Boolean?> = _sharing

    val allowed get() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val gpsOn get() = LocationManagerCompat.isLocationEnabled(manager)

    fun setSharing(on: Boolean) {
        prefs.edit().putBoolean(SHARING, on).apply()
        _sharing.value = on
        if (!on) stop()
    }

    /** Włącza GPS, gdy [someoneNear], a właściciel się zgodził; w przeciwnym razie go wyłącza. */
    @SuppressLint("MissingPermission") // Sprawdza allowed.
    fun update(someoneNear: Boolean) {
        val wanted = someoneNear && _sharing.value == true && allowed
        if (!wanted) return stop()
        if (running) return
        if (LocationManager.GPS_PROVIDER !in manager.allProviders) return log("Ten telefon nie ma GPS")
        running = true
        manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let(::report)
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, EVERY_MS, 0f, listener, Looper.getMainLooper())
    }

    fun stop() {
        if (!running) return
        running = false
        manager.removeUpdates(listener)
    }

    private fun report(location: Location) {
        // Wiek liczony zegarem od startu telefonu, bo czas z satelitów i zegar telefonu mogą się różnić.
        val age = SystemClock.elapsedRealtime() - location.elapsedRealtimeNanos / 1_000_000
        onLocation(location, System.currentTimeMillis() - maxOf(0, age))
    }

    private companion object {
        const val SHARING = "sharing"
        const val EVERY_MS = 120_000L
    }
}
