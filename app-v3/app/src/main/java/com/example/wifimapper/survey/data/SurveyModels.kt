package com.example.wifimapper.survey.data

/** Estados de una visita. Se guardan como texto, igual que en la versión 3.1. */
object VisitState {
    const val IN_PROGRESS = "En curso"
    const val DETECTED = "Detectada"
    const val NOT_DETECTED = "No detectada"
    const val INCOMPLETE = "Incompleta"

    /** Solo para puntos sin visitas (no se guarda en la tabla de visitas). */
    const val PENDING = "Pendiente"

    val STORED = setOf(IN_PROGRESS, DETECTED, NOT_DETECTED, INCOMPLETE)
    val FINISHED = setOf(DETECTED, NOT_DETECTED, INCOMPLETE)

    /** Orden fijo para leyendas y filtros. */
    val DISPLAY_ORDER = listOf(DETECTED, NOT_DETECTED, INCOMPLETE, PENDING)
}

/** Origen de las coordenadas guardadas en una visita (valores de la versión 3.1). */
object LocationOrigin {
    const val PLAN = "plano"
    const val GPS = "gps"
}

/** Motivos de cierre que se guardan en la visita (columna nota). */
object VisitNote {
    const val GOAL_REACHED = "Meta alcanzada"
    const val ENDED_BY_USER = "Finalizada antes de la meta por el usuario"
    const val LEFT_FOREGROUND = "Interrumpida: la app dejó de estar en primer plano"
    const val RECOVERED = "Interrumpida: la sesión anterior no se cerró"
}

/**
 * Tipos de evento de la actividad de una visita. Describen hechos que la app puede comprobar,
 * sin suponer la causa (por ejemplo, «Android rechazó la solicitud», no «Android limitó los escaneos»).
 */
object EventType {
    const val START = "inicio"
    const val REQUEST_ACCEPTED = "solicitud_aceptada"
    const val REQUEST_REJECTED = "solicitud_rechazada"
    const val RESULTS_NOT_UPDATED = "resultados_no_actualizados"
    const val NO_NEW_READINGS = "sin_lecturas_nuevas"
    const val VALID_SCAN = "escaneo_valido"
    const val END = "fin"
}

data class SurveyPoint(
    val id: Long,
    val uid: String,
    val label: String,
    val reference: String,
    val sector: String,
    val floor: String,
    val lat: Double,
    val lon: Double,
    val archived: Boolean,
    val createdMs: Long?,
    val modifiedMs: Long?,
)

/** Punto con el resumen de su historial (para el mapa, Medir y Archivados). */
data class PointSummary(
    val point: SurveyPoint,
    val visits: Int,
    val lastState: String?,
    val lastRssi: Int?,
    val lastVisitMs: Long?,
    val lastSsid: String?,
) {
    /** Estado que se dibuja: el de la visita más reciente, o Pendiente si no tiene visitas. */
    val status: String get() = lastState ?: VisitState.PENDING
}

data class VisitRecord(
    val id: Long,
    val uid: String?,
    val pointId: Long?,
    val startMs: Long?,
    val endMs: Long?,
    val ssid: String,
    val goal: Int,
    val lat: Double?,
    val lon: Double?,
    val origin: String,
    val accuracyM: Double?,
    val state: String,
    val reference: String,
    val sector: String,
    val floor: String,
    val requests: Int,
    val rejected: Int,
    val noNewReadings: Int,
    val note: String?,
)

/** Visita con sus conteos, tal como se muestra en Resultados. */
data class VisitSummary(
    val visit: VisitRecord,
    val pointLabel: String?,
    val pointArchived: Boolean,
    val validScans: Int,
    val detectedScans: Int,
    val rssiMax: Int?,
    val rssiMedian: Double?,
)

data class VisitEvent(
    val id: Long,
    val visitId: Long,
    val timeMs: Long,
    val type: String,
    val detail: String,
)

data class ScanWithDetections(
    val id: Long,
    val timeMs: Long?,
    val detections: List<Detection>,
)

data class Detection(
    val bssid: String,
    val rssi: Int?,
    val frequency: Int?,
    val channel: Int?,
)

/** Filtros de Resultados. Un valor nulo significa «todos». */
data class VisitFilter(
    val sector: String? = null,
    val ssid: String? = null,
    val state: String? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
) {
    val isEmpty: Boolean get() = sector == null && ssid == null && state == null && fromMs == null && toMs == null
}
