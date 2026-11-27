package com.example.wifimapper.scan

import android.Manifest
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.wifimapper.R
import com.example.wifimapper.data.AppSettings
import com.example.wifimapper.data.ScanRecord
import com.example.wifimapper.data.ScanState
import com.example.wifimapper.data.ScanStorage
import com.example.wifimapper.data.WifiReading
import com.example.wifimapper.util.WifiUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Servicio en primer plano que escanea redes Wi-Fi y registra la posición.
 *
 * Mejoras frente a la versión 1 (que escaneaba desde la pantalla):
 * - sigue funcionando con la pantalla apagada o con otra app abierta;
 * - registra UN solo receptor (antes se acumulaba uno nuevo cada segundo);
 * - solo guarda resultados nuevos (Android reenvía resultados viejos cuando limita los escaneos);
 * - solo asocia coordenadas recientes y precisas.
 */
class ScanService : Service() {

    companion object {
        const val ACTION_START = "com.example.wifimapper.action.INICIAR"
        const val ACTION_STOP = "com.example.wifimapper.action.DETENER"

        private const val TAG = "ScanService"
        /** Un resultado más viejo que esto ya no corresponde a la posición actual. */
        private const val MAX_RESULT_AGE_MS = 10_000L
        /** Una posición más vieja que esto no se asocia al escaneo. */
        private const val MAX_FIX_AGE_MS = 15_000L
        private const val WAKELOCK_TIMEOUT_MS = 4L * 60 * 60 * 1000
        private const val NOTIFICATION_MIN_GAP_MS = 3_000L

        fun start(context: Context) {
            val intent = Intent(context, ScanService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScanService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wifiManager: WifiManager
    private lateinit var settings: AppSettings
    private var locationTracker: LocationTracker? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var receiverRegistered = false
    private var running = false
    private var sessionId = ""
    private var lastNotificationMs = 0L

    private val scanLoop = object : Runnable {
        override fun run() {
            if (!running) return
            requestScan()
            handler.postDelayed(this, settings.scanIntervalSec * 1000L)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!running || intent.action != WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) return
            // false = Android no hizo un escaneo nuevo (límite de frecuencia): no guardar datos viejos
            val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
            if (updated) handleResults()
        }
    }

    override fun onCreate() {
        super.onCreate()
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        settings = AppSettings(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) beginSession()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        shutdown()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun enterForeground(): Boolean {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(
                this,
                ScanNotifications.NOTIFICATION_ID,
                ScanNotifications.build(this, if (running) ScanRepository.state else ScanState()),
                type,
            )
            if (!hasFineLocation()) {
                ScanRepository.onError(getString(R.string.error_no_location_permission))
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                false
            } else {
                true
            }
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo pasar a primer plano", e)
            ScanRepository.onError(getString(R.string.error_foreground))
            false
        }
    }

    private fun beginSession() {
        running = true
        sessionId = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        ScanRepository.onSessionStarted(sessionId, System.currentTimeMillis())
        acquireWakeLock()
        // SCAN_RESULTS_AVAILABLE es una difusión protegida: solo el sistema puede enviarla,
        // así que marcar el receptor como exportado es seguro y funciona igual en todas las versiones.
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_EXPORTED,
        )
        receiverRegistered = true
        locationTracker = LocationTracker(this) { fix -> ScanRepository.onFix(fix) }.also { it.start() }
        handler.post(scanLoop)
    }

    private fun shutdown() {
        if (!running) return
        running = false
        handler.removeCallbacks(scanLoop)
        locationTracker?.stop()
        locationTracker = null
        if (receiverRegistered) {
            try {
                unregisterReceiver(receiver)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "El receptor ya no estaba registrado", e)
            }
            receiverRegistered = false
        }
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        ScanRepository.onSessionStopped()
    }

    private fun requestScan() {
        val accepted = try {
            @Suppress("DEPRECATION")
            wifiManager.startScan()
        } catch (e: SecurityException) {
            false
        }
        ScanRepository.onScanRequested(accepted)
    }

    private fun handleResults() {
        val results: List<ScanResult> = try {
            wifiManager.scanResults ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        // ScanResult.timestamp está en microsegundos desde el arranque del teléfono
        val nowUs = SystemClock.elapsedRealtime() * 1000L
        val fresh = results.filter { it.timestamp > 0 && nowUs - it.timestamp in 0L..(MAX_RESULT_AGE_MS * 1000L) }
        val chosen = fresh
        val readings = chosen
            .filter { !it.BSSID.isNullOrEmpty() }
            .map { toReading(it) }
            .distinctBy { it.bssid }
        if (readings.isEmpty()) return

        val now = System.currentTimeMillis()
        val fix = locationTracker?.currentFix(MAX_FIX_AGE_MS)
        val maxAccuracy = settings.maxGpsAccuracyM
        val usableFix = fix?.takeIf { maxAccuracy <= 0 || it.accuracyM <= maxAccuracy }

        ScanStorage.save(this, ScanRecord(now, sessionId, usableFix, readings))
        ScanRepository.onScanResults(readings, usableFix, now)
        maybeUpdateNotification(now)
    }

    private fun toReading(r: ScanResult): WifiReading {
        @Suppress("DEPRECATION")
        val ssid = WifiUtils.cleanSsid(r.SSID)
        val frequency = r.frequency
        val band = WifiUtils.bandFor(frequency)
        val standard = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WifiUtils.standardLabel(r.wifiStandard, band)
        } else {
            null
        }
        val capabilities = r.capabilities ?: ""
        return WifiReading(
            ssid = ssid,
            bssid = WifiUtils.normalizeBssid(r.BSSID),
            rssi = r.level,
            frequency = frequency,
            channel = WifiUtils.channelFor(frequency),
            band = band,
            security = WifiUtils.securityFor(capabilities),
            capabilities = capabilities,
            channelWidthMhz = WifiUtils.widthMhz(r.channelWidth),
            standard = standard,
            distanceM = WifiUtils.estimateDistance(r.level, frequency),
        )
    }

    private fun maybeUpdateNotification(now: Long) {
        if (now - lastNotificationMs < NOTIFICATION_MIN_GAP_MS) return
        lastNotificationMs = now
        ScanNotifications.update(this, ScanRepository.state)
    }

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WifiMapper:escaneo").apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: RuntimeException) {
            Log.w(TAG, "No se pudo liberar el wakelock", e)
        }
        wakeLock = null
    }
}
