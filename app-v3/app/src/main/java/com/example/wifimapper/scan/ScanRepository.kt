package com.example.wifimapper.scan

import android.os.Handler
import android.os.Looper
import com.example.wifimapper.data.GeoFix
import com.example.wifimapper.data.NetworkItem
import com.example.wifimapper.data.ScanState
import com.example.wifimapper.data.WifiReading
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

/**
 * Estado de la sesión de escaneo en memoria. El servicio lo actualiza y la
 * pantalla lo escucha. Todas las llamadas ocurren en el hilo principal.
 */
object ScanRepository {

    fun interface Listener {
        fun onScanStateChanged(state: ScanState)
    }

    private class NetworkAgg(first: WifiReading, nowMs: Long) {
        var last: WifiReading = first
        var bestRssi = first.rssi
        var rssiSum = 0L
        var timesSeen = 0
        val firstSeenMs = nowMs
        var lastSeenMs = nowMs
        var lastScanIndex = 0

        fun add(r: WifiReading, nowMs: Long, scanIndex: Int) {
            // Conserva el nombre si en un escaneo llega vacío
            last = if (r.ssid.isEmpty() && last.ssid.isNotEmpty()) r.copy(ssid = last.ssid) else r
            if (r.rssi > bestRssi) bestRssi = r.rssi
            rssiSum += r.rssi
            timesSeen++
            lastSeenMs = nowMs
            lastScanIndex = scanIndex
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val networks = LinkedHashMap<String, NetworkAgg>()
    private var scanIndex = 0

    @Volatile
    var state: ScanState = ScanState()
        private set

    fun addListener(listener: Listener) {
        listeners.add(listener)
        listener.onScanStateChanged(state)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun onSessionStarted(sessionId: String, startMs: Long) = onMain {
        networks.clear()
        scanIndex = 0
        state = ScanState(
            scanning = true,
            sessionId = sessionId,
            sessionStartMs = startMs,
            fix = state.fix,
        )
        publish()
    }

    fun onSessionStopped() = onMain {
        if (!state.scanning) return@onMain
        state = state.copy(scanning = false, sessionEndMs = System.currentTimeMillis())
        publish()
    }

    fun onFix(fix: GeoFix?) = onMain {
        state = state.copy(fix = fix)
        publish()
    }

    fun onScanRequested(accepted: Boolean) = onMain {
        state = if (accepted) state.copy(requestsAccepted = state.requestsAccepted + 1)
        else state.copy(requestsRejected = state.requestsRejected + 1)
        publish()
    }

    fun onScanResults(readings: List<WifiReading>, savedFix: GeoFix?, nowMs: Long) = onMain {
        scanIndex++
        for (r in readings) {
            val agg = networks[r.bssid]
            if (agg == null) {
                networks[r.bssid] = NetworkAgg(r, nowMs).also { it.add(r, nowMs, scanIndex) }
            } else {
                agg.add(r, nowMs, scanIndex)
            }
        }
        state = state.copy(
            scanCount = state.scanCount + 1,
            savedWithGps = state.savedWithGps + if (savedFix != null) 1 else 0,
            savedWithoutGps = state.savedWithoutGps + if (savedFix == null) 1 else 0,
            lastScanMs = nowMs,
            networks = snapshot(),
        )
        publish()
    }

    fun onError(message: String) = onMain {
        state = state.copy(errorMessage = message, errorId = System.nanoTime())
        publish()
    }

    private fun snapshot(): List<NetworkItem> = networks.values.map { a ->
        val r = a.last
        NetworkItem(
            bssid = r.bssid,
            ssid = r.ssid,
            rssi = r.rssi,
            bestRssi = a.bestRssi,
            avgRssi = if (a.timesSeen > 0) (a.rssiSum.toDouble() / a.timesSeen).roundToInt() else r.rssi,
            frequency = r.frequency,
            channel = r.channel,
            band = r.band,
            security = r.security,
            capabilities = r.capabilities,
            channelWidthMhz = r.channelWidthMhz,
            standard = r.standard,
            distanceM = r.distanceM,
            timesSeen = a.timesSeen,
            firstSeenMs = a.firstSeenMs,
            lastSeenMs = a.lastSeenMs,
            inRange = a.lastScanIndex == scanIndex,
        )
    }

    private fun publish() {
        val s = state
        for (l in listeners) l.onScanStateChanged(s)
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post { block() }
    }
}
