package com.example.wifimapper.export

import com.example.wifimapper.data.ScanJson
import com.example.wifimapper.util.WifiUtils
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Resumen por red de todos los escaneos guardados (para CSV y KML). */
class NetworkSummary(val bssid: String) {
    var ssid = ""
    var frequency = 0
    var channel = -1
    var band = WifiUtils.BAND_UNKNOWN
    var security = WifiUtils.SEC_OPEN
    var standard: String? = null
    var detections = 0
    var detectionsWithGps = 0
    var bestRssi = Int.MIN_VALUE
    var rssiSum = 0L
    var bestLat: Double? = null
    var bestLon: Double? = null
    var bestAccuracy: Double? = null
    var bestRssiWithGps = Int.MIN_VALUE
    var firstMs = Long.MAX_VALUE
    var lastMs = 0L

    val avgRssi: Int get() = if (detections > 0) (rssiSum / detections).toInt() else 0
}

/** Acumula los escaneos leídos para construir las tablas. */
class ExportAggregator {
    val networks = LinkedHashMap<String, NetworkSummary>()
    val track = ArrayList<DoubleArray>()   // [lat, lon, precisión]
    var scans = 0
    var scansWithGps = 0
    var detections = 0
    var firstMs = Long.MAX_VALUE
    var lastMs = 0L

    fun add(scan: ScanJson.StoredScan) {
        scans++
        detections += scan.readings.size
        if (scan.timeMs < firstMs) firstMs = scan.timeMs
        if (scan.timeMs > lastMs) lastMs = scan.timeMs
        val lat = scan.lat
        val lon = scan.lon
        if (lat != null && lon != null) {
            scansWithGps++
            track.add(doubleArrayOf(lat, lon, scan.accuracyM ?: -1.0))
        }
        for (r in scan.readings) {
            val n = networks.getOrPut(r.bssid) { NetworkSummary(r.bssid) }
            if (r.ssid.isNotEmpty()) n.ssid = r.ssid
            n.frequency = r.frequency
            n.channel = r.channel
            n.band = r.band
            n.security = r.security
            if (r.standard != null) n.standard = r.standard
            n.detections++
            n.rssiSum += r.rssi
            if (r.rssi > n.bestRssi) n.bestRssi = r.rssi
            if (scan.timeMs < n.firstMs) n.firstMs = scan.timeMs
            if (scan.timeMs > n.lastMs) n.lastMs = scan.timeMs
            if (lat != null && lon != null) {
                n.detectionsWithGps++
                // La posición con mejor señal es una buena aproximación de dónde está el router
                if (r.rssi > n.bestRssiWithGps) {
                    n.bestRssiWithGps = r.rssi
                    n.bestLat = lat
                    n.bestLon = lon
                    n.bestAccuracy = scan.accuracyM
                }
            }
        }
    }
}

/** Escritura de CSV compatible con Excel (UTF-8 con BOM, separador coma). */
object Csv {
    const val BOM = "﻿"

    /** Celda de texto: comillas cuando hace falta y protección contra fórmulas (=, +, -, @). */
    fun text(value: String?): String {
        var s = value ?: ""
        if (s.isNotEmpty() && s[0] in "=+-@\t\r") s = "'$s"
        val needsQuotes = s.any { it == ',' || it == '"' || it == '\n' || it == '\r' || it == ';' }
        return if (needsQuotes) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun num(value: Double?, decimals: Int): String =
        if (value == null || value.isNaN()) "" else String.format(Locale.US, "%.${decimals}f", value)

    fun date(ms: Long): String =
        if (ms <= 0L || ms == Long.MAX_VALUE) "" else SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))

    fun writeNetworks(agg: ExportAggregator, out: Writer) {
        out.write(BOM)
        out.write("ssid,bssid,banda,canal,frecuencia_mhz,seguridad,estandar,detecciones,detecciones_con_gps,rssi_max_dbm,rssi_promedio_dbm,lat_mejor_senal,lon_mejor_senal,precision_gps_m,primera_vez,ultima_vez\r\n")
        val sorted = agg.networks.values.sortedByDescending { it.bestRssi }
        for (n in sorted) {
            out.write(
                listOf(
                    text(n.ssid),
                    text(n.bssid),
                    text(n.band),
                    n.channel.toString(),
                    n.frequency.toString(),
                    text(n.security),
                    text(n.standard),
                    n.detections.toString(),
                    n.detectionsWithGps.toString(),
                    n.bestRssi.toString(),
                    n.avgRssi.toString(),
                    num(n.bestLat, 7),
                    num(n.bestLon, 7),
                    num(n.bestAccuracy, 1),
                    date(n.firstMs),
                    date(n.lastMs),
                ).joinToString(",") + "\r\n"
            )
        }
    }

    fun writeDetectionsHeader(out: Writer) {
        out.write(BOM)
        out.write("fecha,lat,lon,precision_gps_m,ssid,bssid,rssi_dbm,frecuencia_mhz,canal,banda,seguridad\r\n")
    }

    fun writeDetections(scan: ScanJson.StoredScan, out: Writer) {
        val fecha = date(scan.timeMs)
        val lat = num(scan.lat, 7)
        val lon = num(scan.lon, 7)
        val acc = num(scan.accuracyM, 1)
        for (r in scan.readings) {
            out.write(
                listOf(
                    fecha, lat, lon, acc,
                    text(r.ssid), text(r.bssid), r.rssi.toString(), r.frequency.toString(),
                    r.channel.toString(), text(r.band), text(r.security),
                ).joinToString(",") + "\r\n"
            )
        }
    }
}

/** KML para Google Earth / Google My Maps: una marca por red y la línea del recorrido. */
object Kml {

    fun write(agg: ExportAggregator, title: String, out: Writer) {
        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.write("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        out.write("<name>${esc(title)}</name>\n")
        out.write(
            "<description>${esc("Marcas ubicadas en el punto donde cada red tuvo mejor señal (posición aproximada del router).")}</description>\n"
        )
        style(out, "abierta", "http://maps.google.com/mapfiles/kml/paddle/red-circle.png")
        style(out, "debil", "http://maps.google.com/mapfiles/kml/paddle/ylw-circle.png")
        style(out, "segura", "http://maps.google.com/mapfiles/kml/paddle/grn-circle.png")
        out.write("<Style id=\"recorrido\"><LineStyle><color>ccb5680a</color><width>3</width></LineStyle></Style>\n")

        out.write("<Folder><name>Redes Wi-Fi</name>\n")
        for (n in agg.networks.values.sortedByDescending { it.bestRssi }) {
            val lat = n.bestLat ?: continue
            val lon = n.bestLon ?: continue
            val styleId = when {
                WifiUtils.isOpen(n.security) -> "abierta"
                WifiUtils.isRisky(n.security) -> "debil"
                else -> "segura"
            }
            val name = n.ssid.ifEmpty { "(red oculta)" }
            val desc = buildString {
                append("BSSID: ").append(n.bssid).append('\n')
                append("Seguridad: ").append(n.security).append('\n')
                append("Banda: ").append(n.band).append(", canal ").append(n.channel).append('\n')
                append("Señal máxima: ").append(n.bestRssi).append(" dBm\n")
                append("Detecciones: ").append(n.detections)
            }
            out.write("<Placemark><name>${esc(name)}</name><description>${esc(desc)}</description>")
            out.write("<styleUrl>#$styleId</styleUrl><Point><coordinates>")
            out.write(String.format(Locale.US, "%.7f,%.7f,0", lon, lat))
            out.write("</coordinates></Point></Placemark>\n")
        }
        out.write("</Folder>\n")

        if (agg.track.size >= 2) {
            out.write("<Placemark><name>Recorrido</name><styleUrl>#recorrido</styleUrl><LineString><tessellate>1</tessellate><coordinates>\n")
            for (p in agg.track) {
                out.write(String.format(Locale.US, "%.7f,%.7f,0\n", p[1], p[0]))
            }
            out.write("</coordinates></LineString></Placemark>\n")
        }
        out.write("</Document>\n</kml>\n")
    }

    private fun style(out: Writer, id: String, icon: String) {
        out.write("<Style id=\"$id\"><IconStyle><scale>1.1</scale><Icon><href>$icon</href></Icon></IconStyle></Style>\n")
    }

    /** Escapa XML y quita caracteres no válidos en XML 1.0. */
    fun esc(value: String): String {
        val sb = StringBuilder(value.length + 16)
        for (ch in value) {
            when {
                ch == '&' -> sb.append("&amp;")
                ch == '<' -> sb.append("&lt;")
                ch == '>' -> sb.append("&gt;")
                ch == '"' -> sb.append("&quot;")
                ch == '\'' -> sb.append("&apos;")
                ch == '\n' || ch == '\t' || ch == '\r' -> sb.append(ch)
                ch < ' ' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
