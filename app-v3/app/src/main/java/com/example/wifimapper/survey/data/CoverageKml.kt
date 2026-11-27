package com.example.wifimapper.survey.data

import com.example.wifimapper.export.Kml
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * puntos_cobertura.kml para Google Earth. Incluye puntos planificados y medidos:
 *  - un punto medido usa la visita más reciente del SSID elegido y la coordenada de esa visita;
 *  - un punto sin visitas de ese SSID queda Pendiente en su coordenada planificada;
 *  - cada estado tiene forma y color propios, y el documento trae la leyenda;
 *  - los puntos archivados van en una carpeta aparte, oculta al abrir.
 */
object CoverageKml {

    const val FILE_NAME = "puntos_cobertura.kml"
    const val MIME = "application/vnd.google-earth.kml+xml"

    /** Estilo de cada estado: id, ícono de Google Earth (con forma distinta), color aabbggrr y color HTML. */
    data class StateStyle(val id: String, val icon: String, val kmlColor: String, val htmlColor: String, val symbol: String)

    val STYLES: Map<String, StateStyle> = linkedMapOf(
        VisitState.DETECTED to StateStyle("detectada", "http://maps.google.com/mapfiles/kml/shapes/placemark_circle.png", "ff4f7f1e", "#1E7F4F", "●"),
        VisitState.NOT_DETECTED to StateStyle("no_detectada", "http://maps.google.com/mapfiles/kml/shapes/placemark_square.png", "ff1a1aba", "#BA1A1A", "■"),
        VisitState.INCOMPLETE to StateStyle("incompleta", "http://maps.google.com/mapfiles/kml/shapes/triangle.png", "ff005a8f", "#8F5A00", "▲"),
        VisitState.PENDING to StateStyle("pendiente", "http://maps.google.com/mapfiles/kml/shapes/open-diamond.png", "ff746800", "#006874", "◆"),
    )

    data class Entry(
        val point: SurveyPoint,
        /** Detectada, No detectada, Incompleta o Pendiente. */
        val status: String,
        /** Visita mostrada (la más reciente del SSID), o null si el punto está pendiente. */
        val visit: VisitSummary?,
        val visitsForSsid: Int,
        val visitsTotal: Int,
    ) {
        /** Coordenada que se dibuja: la de la visita si existe; si no, la planificada. */
        val lat: Double get() = visit?.visit?.lat ?: point.lat
        val lon: Double get() = visit?.visit?.lon ?: point.lon
        val usesVisitCoordinate: Boolean get() = visit?.visit?.lat != null && visit.visit.lon != null
    }

    fun entries(repo: SurveyRepository, ssid: String): List<Entry> {
        val visitsBySsid = repo.visitSummaries(VisitFilter(ssid = ssid))
            .filter { it.visit.state != VisitState.IN_PROGRESS && it.visit.pointId != null }
            .groupBy { it.visit.pointId!! }
        val totals = repo.db.query("SELECT punto, count(*) n FROM visitas WHERE punto IS NOT NULL GROUP BY punto")
            .associate { (it.long("punto") ?: -1L) to (it.int("n") ?: 0) }
        return repo.points(includeArchived = true).map { p ->
            val list = visitsBySsid[p.id].orEmpty()
            val latest = list.firstOrNull() // ya viene ordenada de la más reciente a la más antigua
            val status = latest?.visit?.state?.takeIf { it in VisitState.FINISHED } ?: VisitState.PENDING
            Entry(p, status, if (status == VisitState.PENDING) null else latest, list.size, totals[p.id] ?: 0)
        }
    }

    fun write(repo: SurveyRepository, ssid: String, appVersion: String, nowMs: Long, out: Writer): List<Entry> {
        val entries = entries(repo, ssid)
        val active = entries.filter { !it.point.archived }
        val archived = entries.filter { it.point.archived }
        val stamp = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(nowMs))

        out.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.write("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        out.write("<name>${Kml.esc("Cobertura $ssid · WiFiMapper UNA")}</name>\n")
        out.write("<open>1</open>\n")
        out.write("<description><![CDATA[")
        out.write(legendHtml(ssid, stamp, appVersion, active))
        out.write("]]></description>\n")
        for ((_, s) in STYLES) {
            out.write(
                "<Style id=\"${s.id}\"><IconStyle><color>${s.kmlColor}</color><scale>1.2</scale>" +
                    "<Icon><href>${s.icon}</href></Icon></IconStyle><LabelStyle><scale>0.8</scale></LabelStyle></Style>\n"
            )
        }
        for (state in VisitState.DISPLAY_ORDER) {
            val group = active.filter { it.status == state }
            out.write("<Folder><name>${Kml.esc("$state (${group.size})")}</name>\n")
            for (e in group) placemark(out, e, ssid, visible = true)
            out.write("</Folder>\n")
        }
        if (archived.isNotEmpty()) {
            out.write("<Folder><name>${Kml.esc("Puntos archivados con historial (${archived.size})")}</name><visibility>0</visibility>\n")
            for (e in archived) placemark(out, e, ssid, visible = false)
            out.write("</Folder>\n")
        }
        out.write("</Document>\n</kml>\n")
        out.flush()
        return entries
    }

    private fun legendHtml(ssid: String, stamp: String, appVersion: String, active: List<Entry>): String {
        val counts = VisitState.DISPLAY_ORDER.associateWith { s -> active.count { it.status == s } }
        val d = STYLES.getValue(VisitState.DETECTED)
        val n = STYLES.getValue(VisitState.NOT_DETECTED)
        val i = STYLES.getValue(VisitState.INCOMPLETE)
        val p = STYLES.getValue(VisitState.PENDING)
        return buildString {
            append("<b>Cobertura de ").append(html(ssid)).append("</b><br/>")
            append("Exportado el ").append(stamp).append(" con WiFiMapper UNA ").append(html(appVersion)).append(".<br/>")
            append("Cada punto muestra la visita más reciente de ").append(html(ssid))
            append(" en la coordenada de esa visita. Los puntos sin visitas de esa red aparecen como Pendiente en su coordenada planificada.<br/><br/>")
            append("<b>Leyenda</b><br/>")
            append("<font color=\"").append(d.htmlColor).append("\">").append(d.symbol).append("</font> Detectada (círculo): al menos un escaneo válido detectó la red.<br/>")
            append("<font color=\"").append(n.htmlColor).append("\">").append(n.symbol).append("</font> No detectada (cuadrado): se completó la meta de escaneos válidos sin detectar la red; RSSI vacío.<br/>")
            append("<font color=\"").append(i.htmlColor).append("\">").append(i.symbol).append("</font> Incompleta (triángulo): la visita terminó antes de la meta; no permite concluir.<br/>")
            append("<font color=\"").append(p.htmlColor).append("\">").append(p.symbol).append("</font> Pendiente (rombo): punto planificado sin visitas de esta red.<br/><br/>")
            append("Totales: ")
            append(VisitState.DISPLAY_ORDER.joinToString(" · ") { "${counts[it] ?: 0} $it" })
        }
    }

    private fun placemark(out: Writer, e: Entry, ssid: String, visible: Boolean) {
        val style = STYLES.getValue(e.status)
        val v = e.visit
        val p = e.point
        val date = v?.visit?.startMs?.let { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(it)) }
        val data = linkedMapOf(
            "punto_uid" to p.uid,
            "etiqueta" to p.label,
            "referencia" to p.reference,
            "sector" to p.sector,
            "piso" to p.floor,
            "estado" to e.status,
            "ssid" to ssid,
            "fecha" to (date ?: ""),
            "inicio_unix_ms" to (v?.visit?.startMs?.toString() ?: ""),
            "rssi_max_dbm" to (v?.rssiMax?.toString() ?: ""),
            "rssi_mediana_dbm" to (v?.rssiMedian?.toString() ?: ""),
            "escaneos_validos" to (v?.validScans?.toString() ?: ""),
            "escaneos_con_deteccion" to (v?.detectedScans?.toString() ?: ""),
            "meta" to (v?.visit?.goal?.toString() ?: ""),
            "origen" to (v?.visit?.origin ?: ""),
            "precision_gps_m" to (v?.visit?.accuracyM?.let { HeatmapExport.sqliteReal(it) } ?: ""),
            "visitas_ssid" to e.visitsForSsid.toString(),
            "visitas_total" to e.visitsTotal.toString(),
            "coordenada" to if (e.usesVisitCoordinate) "visita" else "planificada",
            "archivado" to if (p.archived) "1" else "0",
        )
        out.write("<Placemark>")
        out.write("<name>${Kml.esc(p.label)}</name>")
        if (!visible) out.write("<visibility>0</visibility>")
        out.write("<description><![CDATA[")
        out.write(descriptionHtml(e, ssid, date))
        out.write("]]></description>")
        out.write("<styleUrl>#${style.id}</styleUrl>")
        out.write("<ExtendedData>")
        for ((k, value) in data) out.write("<Data name=\"$k\"><value>${Kml.esc(value)}</value></Data>")
        out.write("</ExtendedData>")
        out.write("<Point><coordinates>")
        out.write(String.format(Locale.US, "%.7f,%.7f,0", e.lon, e.lat))
        out.write("</coordinates></Point></Placemark>\n")
    }

    private fun descriptionHtml(e: Entry, ssid: String, date: String?): String {
        val p = e.point
        val v = e.visit
        return buildString {
            append("<b>").append(html(p.label)).append(" · ").append(html(p.reference)).append("</b><br/>")
            append("Sector: ").append(html(p.sector.ifEmpty { "—" })).append(" · Piso: ").append(html(p.floor.ifEmpty { "—" })).append("<br/>")
            if (v == null) {
                append("Estado: <b>Pendiente</b> · sin visitas de ").append(html(ssid)).append("<br/>")
                if (e.visitsTotal > 0) append("Tiene ").append(e.visitsTotal).append(" visita(s) de otras redes.<br/>")
                append("Coordenada planificada.")
            } else {
                val visit = v.visit
                append("Estado: <b>").append(html(e.status)).append("</b> (visita más reciente de ").append(html(ssid)).append(")<br/>")
                append("Fecha: ").append(html(date ?: "—")).append("<br/>")
                append("SSID: ").append(html(visit.ssid)).append("<br/>")
                val rssi = when {
                    v.rssiMax != null -> "máx ${v.rssiMax} dBm" + (v.rssiMedian?.let { " · mediana $it dBm" } ?: "")
                    e.status == VisitState.NOT_DETECTED -> "sin detección (vacío)"
                    else -> "no disponible"
                }
                append("RSSI: ").append(html(rssi)).append("<br/>")
                append("Escaneos válidos: ").append(v.validScans).append(" de ").append(visit.goal)
                append(" · con detección: ").append(v.detectedScans).append("<br/>")
                val origin = if (visit.origin == LocationOrigin.GPS) {
                    "GPS" + (visit.accuracyM?.let { " ±${Math.round(it)} m" } ?: "")
                } else {
                    "punto del plano"
                }
                append("Ubicación: ").append(html(origin)).append(if (e.usesVisitCoordinate) " (coordenada de la visita)" else " (coordenada planificada)").append("<br/>")
                append("Visitas de ").append(html(ssid)).append(": ").append(e.visitsForSsid)
                if (e.visitsForSsid > 1) append(" (se muestra la más reciente)")
            }
            if (p.archived) append("<br/><i>Punto archivado: fuera del recorrido activo.</i>")
        }
    }

    private fun html(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
