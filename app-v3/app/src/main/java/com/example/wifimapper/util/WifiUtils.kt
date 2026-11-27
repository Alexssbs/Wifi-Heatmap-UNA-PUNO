package com.example.wifimapper.util

import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/**
 * Funciones puras sobre redes Wi-Fi (sin dependencias de Android, por eso
 * se pueden probar con pruebas unitarias normales).
 */
object WifiUtils {

    const val BAND_24 = "2.4 GHz"
    const val BAND_5 = "5 GHz"
    const val BAND_6 = "6 GHz"
    const val BAND_UNKNOWN = "?"

    const val SEC_OPEN = "Abierta"
    const val SEC_OWE = "OWE"
    const val SEC_WEP = "WEP"
    const val SEC_WPA = "WPA"
    const val SEC_WPA2 = "WPA2"
    const val SEC_WPA2_WPA3 = "WPA2/WPA3"
    const val SEC_WPA3 = "WPA3"
    const val SEC_WPA_ENTERPRISE = "WPA-Enterprise"
    const val SEC_WPA2_ENTERPRISE = "WPA2-Enterprise"
    const val SEC_WPA3_ENTERPRISE = "WPA3-Enterprise"
    const val SEC_WAPI = "WAPI"

    /** Banda a partir de la frecuencia central en MHz. */
    fun bandFor(freqMHz: Int): String = when (freqMHz) {
        in 2400..2500 -> BAND_24
        in 4900..5924 -> BAND_5
        in 5925..7125 -> BAND_6
        else -> BAND_UNKNOWN
    }

    /**
     * Número de canal a partir de la frecuencia. Corrige el canal 14 (2484 MHz),
     * que la versión anterior calculaba como 15.
     */
    fun channelFor(freqMHz: Int): Int = when (freqMHz) {
        2484 -> 14
        in 2412..2472 -> (freqMHz - 2407) / 5
        in 4910..4980 -> (freqMHz - 4000) / 5
        in 5150..5895 -> (freqMHz - 5000) / 5
        5935 -> 2
        in 5950..7115 -> (freqMHz - 5950) / 5
        else -> -1
    }

    /**
     * Clasifica la seguridad leyendo el texto de capacidades que entrega Android,
     * por ejemplo "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]" o "[RSN-SAE-CCMP][ESS]".
     * Nota: WPA3 aparece como "SAE"; la palabra "WPA3" nunca está en ese texto.
     */
    fun securityFor(capabilities: String?): String {
        val c = (capabilities ?: "").uppercase(Locale.ROOT)
        val sae = c.contains("SAE")
        val psk = c.contains("PSK")
        val eap = c.contains("EAP")
        return when {
            c.contains("SUITE_B") || c.contains("SUITE-B") -> SEC_WPA3_ENTERPRISE
            sae && psk -> SEC_WPA2_WPA3
            sae -> SEC_WPA3
            c.contains("OWE") && !c.contains("OWE_TRANSITION") -> SEC_OWE
            c.contains("WAPI") -> SEC_WAPI
            eap && (c.contains("RSN") || c.contains("WPA2")) -> SEC_WPA2_ENTERPRISE
            eap -> SEC_WPA_ENTERPRISE
            c.contains("WPA2") || c.contains("RSN") -> SEC_WPA2
            c.contains("WPA") -> SEC_WPA
            c.contains("WEP") -> SEC_WEP
            else -> SEC_OPEN
        }
    }

    /** Convierte etiquetas de la versión 1 de la app (en francés) al formato actual. */
    fun normalizeSecurity(label: String?): String = when (label?.trim()) {
        null, "", "Ouvert", "OPEN", "Open", "None", "Abierta" -> SEC_OPEN
        "OWE (Open)" -> SEC_OWE
        "WPA3-SAE" -> SEC_WPA3
        "EAP" -> SEC_WPA2_ENTERPRISE
        else -> label.trim()
    }

    /** Sin contraseña ni cifrado. */
    fun isOpen(security: String): Boolean = security == SEC_OPEN

    /** Abierta o con cifrado obsoleto (WEP, WPA con TKIP). */
    fun isRisky(security: String): Boolean =
        security == SEC_OPEN || security == SEC_WEP || security == SEC_WPA

    /**
     * Distancia aproximada en metros con el modelo de pérdida en espacio libre.
     * Es solo orientativa: paredes y personas atenúan mucho la señal.
     */
    fun estimateDistance(rssi: Int, freqMHz: Int): Double {
        if (freqMHz <= 0) return -1.0
        val exponent = (27.55 - 20.0 * log10(freqMHz.toDouble()) + abs(rssi)) / 20.0
        return 10.0.pow(exponent).coerceIn(0.5, 999.0)
    }

    /** Nivel de señal de 0 (muy débil) a 4 (excelente). */
    fun signalLevel(rssi: Int): Int = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -75 -> 2
        rssi >= -85 -> 1
        else -> 0
    }

    /** Calidad aproximada en porcentaje (-100 dBm = 0 %, -50 dBm = 100 %). */
    fun signalQuality(rssi: Int): Int = (2 * (rssi + 100)).coerceIn(0, 100)

    /** Ancho de canal en MHz a partir de la constante ScanResult.CHANNEL_WIDTH_*. */
    fun widthMhz(channelWidth: Int): Int = when (channelWidth) {
        0 -> 20
        1 -> 40
        2 -> 80
        3, 4 -> 160
        5 -> 320
        else -> 20
    }

    /** Nombre comercial del estándar a partir de ScanResult.getWifiStandard(). */
    fun standardLabel(standard: Int, band: String): String? = when (standard) {
        1 -> "802.11a/b/g"
        4 -> "Wi-Fi 4"
        5 -> "Wi-Fi 5"
        6 -> if (band == BAND_6) "Wi-Fi 6E" else "Wi-Fi 6"
        7 -> "WiGig"
        8 -> "Wi-Fi 7"
        else -> null
    }

    fun normalizeBssid(bssid: String?): String = (bssid ?: "").trim().lowercase(Locale.ROOT)

    /** Quita caracteres de control (algunas redes ocultas llegan como "\u0000\u0000..."). */
    fun cleanSsid(ssid: String?): String {
        val raw = ssid ?: return ""
        val cleaned = raw.filter { it >= ' ' && it != '\u007F' }
        return if (cleaned.isBlank()) "" else cleaned
    }

    /** Configuración regional española (coma decimal). */
    val SPANISH: Locale = Locale.forLanguageTag("es")

    /** Distancia redondeada para mostrar: "3,2" o "45". */
    fun formatDistance(meters: Double): String =
        if (meters < 10) String.format(SPANISH, "%.1f", meters)
        else String.format(SPANISH, "%.0f", meters)
}
