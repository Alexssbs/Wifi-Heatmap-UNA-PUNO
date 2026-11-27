package com.example.wifimapper.data

import com.example.wifimapper.BuildConfig
import com.example.wifimapper.util.WifiUtils
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Formato de los archivos scan_*.json. Es compatible con la versión 1 de la app
 * (mismos campos "timestamp", "location" y "results") y agrega campos nuevos.
 */
object ScanJson {

    const val FORMAT_VERSION = 2

    /** Lectura simplificada de un escaneo guardado (sirve para la versión 1 y la 2). */
    data class StoredScan(
        val timeMs: Long,
        val sessionId: String?,
        val lat: Double?,
        val lon: Double?,
        val accuracyM: Double?,
        val readings: List<WifiReading>,
    ) {
        val hasLocation: Boolean get() = lat != null && lon != null
    }

    fun toJson(record: ScanRecord): JSONObject {
        val date = Date(record.timeMs)
        val root = JSONObject()
        // Campo heredado de la versión 1 (lo usan scripts antiguos)
        root.put("timestamp", SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(date))
        root.put("time_ms", record.timeMs)
        root.put("iso_time", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(date))
        root.put("session_id", record.sessionId)
        root.put("format_version", FORMAT_VERSION)
        root.put("app_version", BuildConfig.VERSION_NAME)

        val fix = record.fix
        if (fix != null) {
            val loc = JSONObject()
            loc.put("lat", round(fix.lat, 7))
            loc.put("lon", round(fix.lon, 7))
            loc.put("accuracy", round(fix.accuracyM.toDouble(), 1))
            fix.altitudeM?.let { loc.put("altitude", round(it, 1)) }
            fix.speedMps?.let { loc.put("speed", round(it.toDouble(), 2)) }
            loc.put("provider", fix.provider)
            loc.put("age_ms", fix.ageMs)
            root.put("location", loc)
        }

        val results = JSONArray()
        for (w in record.readings) {
            val o = JSONObject()
            o.put("ssid", w.ssid)
            o.put("bssid", w.bssid)
            o.put("rssi", w.rssi)
            o.put("frequency", w.frequency)
            o.put("channel", w.channel)
            o.put("band", w.band)
            o.put("security", w.security)
            o.put("capabilities", w.capabilities)
            o.put("channel_width", w.channelWidthMhz)
            w.standard?.let { o.put("standard", it) }
            o.put("estimated_distance", round(w.distanceM, 1))
            results.put(o)
        }
        root.put("results", results)
        return root
    }

    /**
     * Lee un archivo guardado. Devuelve null si el JSON está dañado.
     * [fallbackTimeMs] se usa si el archivo antiguo no trae "time_ms".
     */
    fun parse(text: String, fallbackTimeMs: Long): StoredScan? {
        return try {
            val root = JSONObject(text)
            val timeMs = root.optLong("time_ms", 0L).takeIf { it > 0 }
                ?: parseLegacyTimestamp(root.optString("timestamp", ""))
                ?: fallbackTimeMs
            val loc = root.optJSONObject("location")
            val lat = loc?.optDouble("lat", Double.NaN)?.takeIf { !it.isNaN() }
            val lon = loc?.optDouble("lon", Double.NaN)?.takeIf { !it.isNaN() }
            val acc = loc?.optDouble("accuracy", Double.NaN)?.takeIf { !it.isNaN() }
            val arr = root.optJSONArray("results") ?: JSONArray()
            val readings = ArrayList<WifiReading>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val bssid = WifiUtils.normalizeBssid(o.optString("bssid", ""))
                if (bssid.isEmpty()) continue
                val freq = o.optInt("frequency", 0)
                val caps = o.optString("capabilities", "")
                val security = if (caps.isNotEmpty()) WifiUtils.securityFor(caps)
                else WifiUtils.normalizeSecurity(o.optString("security", ""))
                val channel = o.optInt("channel", -1).takeIf { it > 0 } ?: WifiUtils.channelFor(freq)
                val rssi = o.optInt("rssi", -100)
                readings.add(
                    WifiReading(
                        ssid = WifiUtils.cleanSsid(o.optString("ssid", "")),
                        bssid = bssid,
                        rssi = rssi,
                        frequency = freq,
                        channel = channel,
                        band = WifiUtils.bandFor(freq),
                        security = security,
                        capabilities = caps,
                        channelWidthMhz = o.optInt("channel_width", 20),
                        standard = o.optString("standard", "").ifEmpty { null },
                        distanceM = o.optDouble("estimated_distance", WifiUtils.estimateDistance(rssi, freq)),
                    )
                )
            }
            StoredScan(
                timeMs = timeMs,
                sessionId = root.optString("session_id", "").ifEmpty { null },
                lat = if (lat != null && lon != null) lat else null,
                lon = if (lat != null && lon != null) lon else null,
                accuracyM = acc,
                readings = readings,
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun parseLegacyTimestamp(value: String): Long? {
        if (value.isEmpty()) return null
        return try {
            SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).parse(value)?.time
        } catch (e: Exception) {
            null
        }
    }

    private fun round(value: Double, decimals: Int): Double {
        if (value.isNaN() || value.isInfinite()) return 0.0
        var factor = 1.0
        repeat(decimals) { factor *= 10.0 }
        return (value * factor).roundToLong() / factor
    }
}
