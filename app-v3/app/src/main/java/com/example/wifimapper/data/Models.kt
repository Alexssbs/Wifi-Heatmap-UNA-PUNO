package com.example.wifimapper.data

/** Una red vista en un escaneo concreto. */
data class WifiReading(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequency: Int,
    val channel: Int,
    val band: String,
    val security: String,
    val capabilities: String,
    val channelWidthMhz: Int,
    val standard: String?,
    val distanceM: Double,
)

/** Posición asociada a un escaneo. */
data class GeoFix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val altitudeM: Double?,
    val speedMps: Float?,
    val provider: String,
    val timeMs: Long,
    val ageMs: Long,
    /** Momento de la lectura en el reloj monotónico del teléfono (SystemClock.elapsedRealtime). */
    val elapsedRealtimeMs: Long,
)

/** Un escaneo completo, listo para guardarse en disco. */
data class ScanRecord(
    val timeMs: Long,
    val sessionId: String,
    /** Nulo si no había una posición reciente y suficientemente precisa. */
    val fix: GeoFix?,
    val readings: List<WifiReading>,
)

/** Resumen de una red durante la sesión actual (lo que muestra la lista). */
data class NetworkItem(
    val bssid: String,
    val ssid: String,
    val rssi: Int,
    val bestRssi: Int,
    val avgRssi: Int,
    val frequency: Int,
    val channel: Int,
    val band: String,
    val security: String,
    val capabilities: String,
    val channelWidthMhz: Int,
    val standard: String?,
    val distanceM: Double,
    val timesSeen: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    /** Vista en el último escaneo. */
    val inRange: Boolean,
)

/** Estado completo que la pantalla dibuja. Es inmutable: cada cambio crea uno nuevo. */
data class ScanState(
    val scanning: Boolean = false,
    val sessionId: String? = null,
    val sessionStartMs: Long = 0L,
    val sessionEndMs: Long = 0L,
    val scanCount: Int = 0,
    val savedWithGps: Int = 0,
    val savedWithoutGps: Int = 0,
    val requestsRejected: Int = 0,
    val requestsAccepted: Int = 0,
    val lastScanMs: Long = 0L,
    val fix: GeoFix? = null,
    val networks: List<NetworkItem> = emptyList(),
    val errorMessage: String? = null,
    val errorId: Long = 0L,
)
