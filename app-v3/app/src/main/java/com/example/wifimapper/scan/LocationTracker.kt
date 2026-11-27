package com.example.wifimapper.scan

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.example.wifimapper.data.GeoFix

/**
 * Sigue la posición con GPS (y con la red como respaldo) y se queda siempre con
 * la mejor lectura reciente. Reemplaza la lógica anterior, que podía guardar
 * escaneos con una posición vieja o de muy baja precisión.
 */
class LocationTracker(
    context: Context,
    private val onUpdate: (GeoFix) -> Unit,
) {
    private val locationManager =
        context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var best: Location? = null
    private var running = false

    /** true mientras hay una escucha de ubicación registrada (start/stop son idempotentes). */
    val isRunning: Boolean get() = running

    /** En pruebas se ignoran las lecturas reales para que solo cuenten las simuladas. */
    @VisibleForTesting
    var acceptRealUpdates = true

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (acceptRealUpdates) offer(location)
        }

        // Android 10 o anterior exige implementar estos métodos (si faltan, la app se cierra)
        @Deprecated("Necesario en Android 10 y versiones anteriores")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

        override fun onProviderEnabled(provider: String) = Unit

        override fun onProviderDisabled(provider: String) = Unit
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        val providers = try {
            locationManager.allProviders
        } catch (e: Exception) {
            emptyList<String>()
        }
        if (providers.contains(LocationManager.GPS_PROVIDER)) request(LocationManager.GPS_PROVIDER, 1_000L)
        if (providers.contains(LocationManager.NETWORK_PROVIDER)) request(LocationManager.NETWORK_PROVIDER, 5_000L)
        // Usa la última posición conocida como punto de partida (si es reciente)
        for (provider in providers) {
            try {
                if (acceptRealUpdates) locationManager.getLastKnownLocation(provider)?.let { offer(it) }
            } catch (e: SecurityException) {
                Log.w(TAG, "Sin permiso para $provider", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Proveedor inválido $provider", e)
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            locationManager.removeUpdates(listener)
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo detener la ubicación", e)
        }
    }

    /** Mejor posición si no es más vieja que [maxAgeMs]; si no, null. */
    fun currentFix(maxAgeMs: Long): GeoFix? {
        val loc = best ?: return null
        val age = ageMs(loc)
        return if (age <= maxAgeMs) toFix(loc, age) else null
    }

    /** Última posición conocida aunque sea antigua (con su edad recalculada), o null si no hubo ninguna. */
    fun lastFix(): GeoFix? {
        val loc = best ?: return null
        return toFix(loc, ageMs(loc))
    }

    /** Entrada para pruebas: una ubicación simulada recorre el mismo camino que una real. */
    @VisibleForTesting
    fun offerForTest(location: Location) = offer(location)

    @SuppressLint("MissingPermission")
    private fun request(provider: String, minTimeMs: Long) {
        try {
            locationManager.requestLocationUpdates(provider, minTimeMs, 0f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.w(TAG, "Sin permiso para $provider", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Proveedor no disponible $provider", e)
        }
    }

    private fun offer(location: Location) {
        if (!isBetter(location, best)) return
        best = location
        onUpdate(toFix(location, ageMs(location)))
    }

    companion object {
        private const val TAG = "LocationTracker"
        private const val SIGNIFICANT_MS = 10_000L

        fun ageMs(location: Location): Long =
            ((SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0L)

        fun toFix(location: Location, ageMs: Long) = GeoFix(
            lat = location.latitude,
            lon = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy else 999f,
            altitudeM = if (location.hasAltitude()) location.altitude else null,
            speedMps = if (location.hasSpeed()) location.speed else null,
            provider = location.provider ?: "?",
            timeMs = location.time,
            ageMs = ageMs,
            elapsedRealtimeMs = location.elapsedRealtimeNanos / 1_000_000L,
        )

        /** Criterio clásico de Android para decidir si una lectura nueva es mejor. */
        fun isBetter(candidate: Location, current: Location?): Boolean {
            if (current == null) return true
            val timeDelta = (candidate.elapsedRealtimeNanos - current.elapsedRealtimeNanos) / 1_000_000L
            if (timeDelta > SIGNIFICANT_MS) return true
            if (timeDelta < -SIGNIFICANT_MS) return false
            val candidateAcc = if (candidate.hasAccuracy()) candidate.accuracy else 999f
            val currentAcc = if (current.hasAccuracy()) current.accuracy else 999f
            val accuracyDelta = candidateAcc - currentAcc
            val newer = timeDelta > 0
            return when {
                accuracyDelta < 0f -> true
                newer && accuracyDelta <= 0f -> true
                newer && accuracyDelta <= 200f && candidate.provider == current.provider -> true
                else -> false
            }
        }
    }
}
