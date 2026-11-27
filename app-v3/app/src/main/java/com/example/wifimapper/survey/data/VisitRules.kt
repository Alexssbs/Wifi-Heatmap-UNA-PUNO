package com.example.wifimapper.survey.data

import java.util.Locale

/** Un resultado de escaneo de Android reducido a lo que la visita necesita. */
data class ScanSample(
    val ssid: String,
    val bssid: String,
    val level: Int,
    val frequency: Int,
    /** ScanResult.timestamp: microsegundos desde el arranque del teléfono. */
    val timestampUs: Long,
)

/** Resultado de analizar una difusión de resultados durante una visita. */
data class ScanEvaluation(
    /** Lecturas nuevas y distintas (una por BSSID) obtenidas después del último escaneo válido. */
    val fresh: List<ScanSample>,
    /** Lecturas nuevas del SSID objetivo (una por BSSID). */
    val matches: List<ScanSample>,
) {
    val isValid: Boolean get() = fresh.isNotEmpty()
    val bestRssi: Int? get() = matches.maxOfOrNull { it.level }
}

/** Reglas de la medición por punto. Son funciones puras para poder probarlas sin teléfono. */
object VisitRules {

    /** Un resultado más viejo que esto ya no corresponde a la posición actual. */
    const val MAX_RESULT_AGE_US = 10_000_000L

    /** Intervalo entre solicitudes de escaneo (Android permite 4 cada 2 minutos en primer plano). */
    const val REQUEST_INTERVAL_MS = 30_000L

    const val MIN_GOAL = 1
    const val MAX_GOAL = 20
    const val DEFAULT_SSID = "UNAP WIFI"
    const val DEFAULT_GOAL = 3
    const val DEFAULT_GPS_LIMIT_M = 10

    /**
     * Solo cuenta lecturas nuevas: vistas después de [cutoffUs] (inicio de la visita o último
     * escaneo válido) y con menos de [maxAgeUs] de antigüedad. Un resultado repetido o guardado en
     * caché por Android queda fuera. Cada BSSID cuenta una sola vez.
     */
    fun evaluate(
        results: List<ScanSample>,
        target: String,
        cutoffUs: Long,
        nowUs: Long,
        maxAgeUs: Long = MAX_RESULT_AGE_US,
    ): ScanEvaluation {
        val fresh = results
            .filter { it.bssid.isNotBlank() && it.timestampUs > cutoffUs && nowUs - it.timestampUs in 0L..maxAgeUs }
            .distinctBy { it.bssid.lowercase(Locale.ROOT) }
        val matches = fresh.filter { it.ssid == target }
        return ScanEvaluation(fresh, matches)
    }

    /**
     * Estado final de una visita. Sin escaneos válidos, o sin alcanzar la meta, queda Incompleta;
     * así nunca se confunde una falta de datos con una ausencia de señal.
     */
    fun finalState(validScans: Int, detectedScans: Int, goal: Int): String = when {
        validScans <= 0 -> VisitState.INCOMPLETE
        validScans < goal.coerceAtLeast(MIN_GOAL) -> VisitState.INCOMPLETE
        detectedScans > 0 -> VisitState.DETECTED
        else -> VisitState.NOT_DETECTED
    }

    /** Mediana de los máximos por escaneo (misma fórmula que la versión 3.1). */
    fun median(values: List<Int>): Double? {
        if (values.isEmpty()) return null
        val v = values.sorted()
        return (v[(v.size - 1) / 2] + v[v.size / 2]) / 2.0
    }

    /** Número que se dibuja dentro del pin: «07» para «P07»; otras etiquetas, sus 3 primeros caracteres. */
    fun pinText(label: String): String {
        val m = LABEL_NUMBER.matchEntire(label.trim())
        return m?.groupValues?.get(1) ?: label.trim().take(3)
    }

    fun labelNumber(label: String?): Int? =
        label?.let { LABEL_NUMBER.matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull() }

    fun formatLabel(number: Int): String = String.format(Locale.US, "P%02d", number)

    private val LABEL_NUMBER = Regex("[Pp](\\d{1,6})")
}
