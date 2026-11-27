package com.example.wifimapper.survey.data

import com.example.wifimapper.export.Csv
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * ZIP para la fase de mapas de calor. Conserva exactamente los nombres, columnas y relaciones de
 * la versión 3.1:
 *  - puntos_medidos.csv: una fila por visita (visita_id), con rssi_max_dbm como valor principal y
 *    rssi_mediana_dbm como complemento. Una visita completa sin detecciones conserva estado y
 *    coordenadas con el RSSI vacío.
 *  - escaneos.csv: escaneo_id, visita_id, fecha_unix_ms.
 *  - detecciones.csv: escaneo_id, bssid, rssi_dbm, frecuencia_mhz, canal (solo el SSID objetivo).
 *  - sectores.geojson, si existe.
 * Incluye las visitas de puntos archivados: siguen siendo parte del historial.
 */
object HeatmapExport {

    const val FILE_NAME = "WiFiMapper_campus.zip"
    const val MIME = "application/zip"

    val POINTS_HEADER = listOf(
        "punto_id", "visita_id", "referencia", "sector", "piso", "inicio_unix_ms", "fin_unix_ms", "ssid",
        "lat", "lon", "origen", "precision_gps_m", "meta", "estado", "escaneos_validos",
        "escaneos_con_deteccion", "rssi_max_dbm", "rssi_mediana_dbm",
    )
    val SCANS_HEADER = listOf("escaneo_id", "visita_id", "fecha_unix_ms")
    val DETECTIONS_HEADER = listOf("escaneo_id", "bssid", "rssi_dbm", "frecuencia_mhz", "canal")

    private const val POINTS_SQL = """SELECT v.punto punto_id,v.id visita_id,v.referencia referencia,v.sector sector,v.piso piso,
        v.inicio inicio_unix_ms,v.fin fin_unix_ms,v.ssid ssid,v.lat lat,v.lon lon,v.origen origen,v.precision precision_gps_m,
        v.meta meta,v.estado estado,count(e.id) escaneos_validos,count(e.mejor) escaneos_con_deteccion,
        max(e.mejor) rssi_max_dbm FROM visitas v LEFT JOIN
        (SELECT s.id id,s.visita visita,max(d.rssi) mejor FROM escaneos s LEFT JOIN detecciones d ON d.escaneo=s.id GROUP BY s.id) e
        ON e.visita=v.id GROUP BY v.id ORDER BY v.id"""

    data class Counts(val visits: Int, val scans: Int, val detections: Int)

    /** Escribe el ZIP en [out] y lo cierra. Lee todo dentro de una transacción para que las tablas sean coherentes. */
    fun write(db: Sql, sectorsGeoJson: String?, out: OutputStream): Counts = db.transaction {
        val points = db.query(POINTS_SQL)
        val scans = db.query("SELECT id escaneo_id,visita visita_id,fecha fecha_unix_ms FROM escaneos ORDER BY id")
        val detections = db.query(
            "SELECT escaneo escaneo_id,bssid bssid,rssi rssi_dbm,frecuencia frecuencia_mhz,canal canal FROM detecciones ORDER BY rowid"
        )
        val peaks = HashMap<Long, MutableList<Int>>()
        db.query("SELECT e.visita visita, max(d.rssi) m FROM escaneos e JOIN detecciones d ON d.escaneo=e.id GROUP BY e.id")
            .forEach { r ->
                val visit = r.long("visita") ?: return@forEach
                val m = r.int("m") ?: return@forEach
                peaks.getOrPut(visit) { ArrayList() }.add(m)
            }
        ZipOutputStream(out.buffered()).use { zip ->
            if (sectorsGeoJson != null) {
                zip.putNextEntry(ZipEntry(SectorsGeoJson.FILE_NAME))
                zip.write(sectorsGeoJson.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            writeTable(zip, "puntos_medidos.csv", POINTS_HEADER, points) { row ->
                val base = POINTS_HEADER.dropLast(1).map { cell(row[it]) }
                val median = row.long("visita_id")?.let { VisitRules.median(peaks[it].orEmpty()) }
                base + (median?.toString() ?: "")
            }
            writeTable(zip, "escaneos.csv", SCANS_HEADER, scans) { row -> SCANS_HEADER.map { cell(row[it]) } }
            writeTable(zip, "detecciones.csv", DETECTIONS_HEADER, detections) { row -> DETECTIONS_HEADER.map { cell(row[it]) } }
        }
        Counts(points.size, scans.size, detections.size)
    }

    private fun writeTable(
        zip: ZipOutputStream,
        name: String,
        header: List<String>,
        rows: List<Row>,
        values: (Row) -> List<String>,
    ) {
        zip.putNextEntry(ZipEntry(name))
        val writer = zip.bufferedWriter()
        writer.appendLine(header.joinToString(","))
        for (r in rows) writer.appendLine(values(r).joinToString(","))
        writer.flush()
        zip.closeEntry()
    }

    /** Mismo criterio que la versión 3.1: texto con protección para Excel; números tal cual. */
    private fun cell(value: Any?): String = when (value) {
        null -> ""
        is String -> Csv.text(value)
        is Double -> sqliteReal(value)
        else -> value.toString()
    }

    /**
     * Texto de un REAL como lo devuelve SQLite (15 cifras significativas, siempre con decimal),
     * para que las coordenadas salgan igual que en la versión 3.1 en cualquier teléfono.
     */
    fun sqliteReal(value: Double): String {
        if (value.isNaN()) return ""
        if (value.isInfinite()) return if (value > 0) "Inf" else "-Inf"
        if (value == 0.0) return "0.0"
        val raw = String.format(Locale.US, "%.15g", value)
        val expAt = raw.indexOfFirst { it == 'e' || it == 'E' }
        val mantissa = if (expAt >= 0) raw.substring(0, expAt) else raw
        val exponent = if (expAt >= 0) raw.substring(expAt).lowercase(Locale.ROOT) else ""
        var m = mantissa
        if (m.contains('.')) {
            m = m.trimEnd('0')
            if (m.endsWith('.')) m += "0"
        } else {
            m += ".0"
        }
        return m + exponent
    }
}
