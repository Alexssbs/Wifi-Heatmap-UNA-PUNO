package com.example.wifimapper.survey

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.wifimapper.scan.ScanService
import com.example.wifimapper.survey.data.ScanSample
import com.example.wifimapper.survey.data.SurveyRepository
import com.example.wifimapper.survey.data.VisitNote
import com.example.wifimapper.survey.data.VisitRules
import com.example.wifimapper.survey.data.VisitState

/**
 * Captura de una visita. Vive fuera de la pantalla para sobrevivir a un giro o a un cambio de
 * tema; la pantalla la cierra como Incompleta si la app deja de estar en primer plano.
 *
 * Cada 30 s pide un escaneo a Android y registra si la solicitud fue aceptada o rechazada. Solo
 * cuenta como escaneo válido una difusión con lecturas nuevas y distintas (ver [VisitRules]).
 */
class FieldSession private constructor(private val app: Context) {

    enum class RequestStatus {
        /** Todavía no se envió la primera solicitud. */
        STARTING,
        /** Android aceptó la solicitud y aún no llegan resultados. */
        WAITING_RESULTS,
        /** Android rechazó la solicitud (startScan devolvió false). */
        REJECTED,
        /** Llegó una difusión, pero Android indicó que los resultados no se actualizaron. */
        RESULTS_NOT_UPDATED,
        /** Llegaron resultados, pero ninguno era una lectura nueva. */
        NO_NEW_READINGS,
        /** Se registró un escaneo válido. */
        VALID_SCAN,
    }

    data class State(
        val visitId: Long,
        val pointId: Long,
        val pointLabel: String,
        val target: String,
        val goal: Int,
        val startedElapsedMs: Long,
        val startedWallMs: Long,
        val valid: Int = 0,
        val detected: Int = 0,
        val lastValidWallMs: Long? = null,
        val lastFreshReadings: Int = 0,
        val lastMatches: Int = 0,
        val lastBestRssi: Int? = null,
        val status: RequestStatus = RequestStatus.STARTING,
        val statusSinceElapsedMs: Long = startedElapsedMs,
        val nextRequestElapsedMs: Long = startedElapsedMs,
        val requests: Int = 0,
        val rejected: Int = 0,
        /** Estado final cuando la visita terminó; null mientras sigue la captura. */
        val finishedState: String? = null,
        val finishedNote: String? = null,
    ) {
        val isFinished: Boolean get() = finishedState != null
    }

    fun interface Listener {
        fun onSessionChanged(state: State)
    }

    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()
    private var repo: SurveyRepository? = null
    private var cutoffUs = 0L
    private var receiverRegistered = false

    /** Captura en curso, o null. */
    var active: State? = null
        private set

    /** Última visita terminada (para mostrar el resultado en Medir). */
    var lastFinished: State? = null
        private set

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun start(
        repository: SurveyRepository,
        pointId: Long,
        pointLabel: String,
        target: String,
        goal: Int,
        lat: Double,
        lon: Double,
        origin: String,
        accuracyM: Double?,
    ): Long {
        check(active == null) { "Ya hay una visita en curso" }
        // El escaneo continuo de Redes competiría por las mismas solicitudes
        ScanService.stop(app)
        val visitId = repository.startVisit(pointId, target, goal, lat, lon, origin, accuracyM)
        repo = repository
        val now = SystemClock.elapsedRealtime()
        cutoffUs = SystemClock.elapsedRealtimeNanos() / 1000
        active = State(
            visitId = visitId,
            pointId = pointId,
            pointLabel = pointLabel,
            target = target,
            goal = goal,
            startedElapsedMs = now,
            startedWallMs = System.currentTimeMillis(),
        )
        lastFinished = null
        registerReceiver()
        notifyListeners()
        handler.post(poll)
        return visitId
    }

    /** Termina la visita. El estado final sale de los escaneos guardados. */
    fun stop(note: String): String? {
        val s = active ?: return null
        handler.removeCallbacks(poll)
        unregisterReceiver()
        val state = try {
            repo?.finishVisit(s.visitId, note)
        } catch (e: Exception) {
            Log.e(TAG, "No se pudo cerrar la visita", e)
            null
        }
        // Si la base falló al cerrar, la visita queda «En curso» y se recupera como Incompleta al reabrir
        val finished = s.copy(finishedState = state ?: VisitState.INCOMPLETE, finishedNote = note)
        active = null
        lastFinished = finished
        for (l in listeners.toList()) l.onSessionChanged(finished)
        return state
    }

    fun clearLastFinished() {
        lastFinished = null
    }

    private val poll = object : Runnable {
        override fun run() {
            val s = active ?: return
            val r = repo ?: return
            @Suppress("DEPRECATION")
            val accepted = try {
                wifi.startScan()
            } catch (e: Exception) {
                false
            }
            try {
                r.recordRequest(s.visitId, accepted)
            } catch (e: Exception) {
                Log.e(TAG, "No se pudo registrar la solicitud", e)
            }
            val now = SystemClock.elapsedRealtime()
            update {
                it.copy(
                    status = if (accepted) RequestStatus.WAITING_RESULTS else RequestStatus.REJECTED,
                    statusSinceElapsedMs = now,
                    nextRequestElapsedMs = now + VisitRules.REQUEST_INTERVAL_MS,
                    requests = it.requests + 1,
                    rejected = it.rejected + if (accepted) 0 else 1,
                )
            }
            handler.postDelayed(this, VisitRules.REQUEST_INTERVAL_MS)
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            onResults(intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false))
        }
    }

    private fun onResults(updated: Boolean) {
        val s = active ?: return
        val r = repo ?: return
        val now = SystemClock.elapsedRealtime()
        if (!updated) {
            safely { r.recordResultsNotUpdated(s.visitId) }
            update { it.copy(status = RequestStatus.RESULTS_NOT_UPDATED, statusSinceElapsedMs = now) }
            return
        }
        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000
        val samples = try {
            wifi.scanResults.orEmpty().map {
                @Suppress("DEPRECATION")
                ScanSample(
                    ssid = it.SSID ?: "",
                    bssid = it.BSSID ?: "",
                    level = it.level,
                    frequency = it.frequency,
                    timestampUs = it.timestamp,
                )
            }
        } catch (e: SecurityException) {
            emptyList()
        }
        val evaluation = VisitRules.evaluate(samples, s.target, cutoffUs, nowUs)
        if (!evaluation.isValid) {
            safely { r.recordNoNewReadings(s.visitId, samples.size) }
            update { it.copy(status = RequestStatus.NO_NEW_READINGS, statusSinceElapsedMs = now) }
            return
        }
        // Si la base no guarda el escaneo, no se cuenta: el contador refleja solo lo guardado
        val counts = safely { r.recordValidScan(s.visitId, evaluation, s.target, s.goal) } ?: return
        cutoffUs = nowUs
        update {
            it.copy(
                valid = counts.valid,
                detected = counts.detected,
                lastValidWallMs = System.currentTimeMillis(),
                lastFreshReadings = evaluation.fresh.size,
                lastMatches = evaluation.matches.size,
                lastBestRssi = evaluation.bestRssi,
                status = RequestStatus.VALID_SCAN,
                statusSinceElapsedMs = now,
            )
        }
        if (counts.valid >= s.goal) stop(VisitNote.GOAL_REACHED)
    }

    /** Un error de la base no debe cerrar la app en medio de una captura de campo. */
    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        Log.e(TAG, "No se pudo guardar un registro de la visita", e)
        null
    }

    private inline fun update(change: (State) -> State) {
        val s = active ?: return
        active = change(s)
        notifyListeners()
    }

    private fun notifyListeners() {
        val s = active ?: return
        for (l in listeners.toList()) l.onSessionChanged(s)
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            app, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        try {
            app.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "El receptor ya estaba anulado", e)
        }
        receiverRegistered = false
    }

    companion object {
        private const val TAG = "FieldSession"

        @Volatile
        private var instance: FieldSession? = null

        fun get(context: Context): FieldSession =
            instance ?: synchronized(this) {
                instance ?: FieldSession(context.applicationContext).also { instance = it }
            }

        /** Visita en curso sin crear la sesión (null si no hay ninguna). */
        fun activeVisitId(): Long? = instance?.active?.visitId
    }
}
