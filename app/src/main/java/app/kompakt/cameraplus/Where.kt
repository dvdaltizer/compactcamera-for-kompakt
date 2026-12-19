package app.kompakt.cameraplus

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Where the phone is, for the photos and videos taken while the camera is open. The Kompakt has GPS but no
 * Google location service, so this listens to GPS and Android's own fused provider, and only while the camera is
 * on screen: nothing runs in the background.
 */
object Where {
    /** A fix older than this isn't written into a photo; better none than the wrong town. */
    private const val FRESH_MS = 10 * 60 * 1000L

    val last = MutableStateFlow<Location?>(null)
    private var listening = false

    private val listener = LocationListener { fix -> if (better(fix, last.value)) last.value = fix }

    fun allowed(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (listening || !allowed(context)) return
        val lm = context.getSystemService(LocationManager::class.java) ?: return
        val providers = lm.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER }
        // Start from whatever the phone already knows, if it's recent.
        for (p in providers) runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let { if (better(it, last.value)) last.value = it }
        for (p in providers) runCatching { lm.requestLocationUpdates(p, 2_000L, 0f, listener, Looper.getMainLooper()) }
        listening = true
    }

    fun stop(context: Context) {
        if (!listening) return
        runCatching { context.getSystemService(LocationManager::class.java)?.removeUpdates(listener) }
        listening = false
    }

    /** The place to write into a photo taken now: a recent fix, or nothing. */
    fun now(): Location? {
        if (!KameraPlusApp.prefs.location.value) return null
        val fix = last.value ?: return null
        return fix.takeIf { age(it) <= FRESH_MS }
    }

    private fun age(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000

    /** A new fix wins if the old one is stale, or it's at least as accurate, or it's much newer. */
    internal fun better(fix: Location, old: Location?): Boolean {
        if (old == null) return true
        val newer = fix.elapsedRealtimeNanos - old.elapsedRealtimeNanos
        if (newer > 2 * 60 * 1_000_000_000L) return true
        if (newer < 0) return false
        return !fix.hasAccuracy() || !old.hasAccuracy() || fix.accuracy <= old.accuracy * 1.5f
    }
}
