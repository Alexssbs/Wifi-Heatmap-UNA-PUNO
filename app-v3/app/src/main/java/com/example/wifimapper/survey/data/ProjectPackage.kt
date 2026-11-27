package com.example.wifimapper.survey.data

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * proyecto_wifi.zip: copia completa para pasar el trabajo a otro teléfono o restaurarlo.
 *
 * Contenido:
 *  - manifest.json: formato, versión, claves de relación, filas y SHA-256 de cada archivo;
 *  - puntos.csv (incluye pendientes y archivados), visitas.csv, escaneos.csv, detecciones.csv,
 *    eventos.csv (actividad de cada visita) y sectores.geojson si existe.
 *
 * Relaciones: puntos.punto_uid ← visitas.punto_uid; visitas.visita_uid ← escaneos.visita_uid y
 * eventos.visita_uid; escaneos.escaneo_id (válido solo dentro del paquete) ← detecciones.escaneo_id.
 *
 * La importación valida el paquete entero antes de tocar la base, compara por uid (nunca por la
 * etiqueta visible), informa conflictos y aplica todo en una sola transacción. Importar el mismo
 * paquete dos veces deja la base igual que importarlo una vez.
 */
object ProjectPackage {

    const val FORMAT = "wifimapper-proyecto"
    const val VERSION = 1
    const val FILE_NAME = "proyecto_wifi.zip"
    const val MIME = "application/zip"
    const val MANIFEST = "manifest.json"
    const val POINTS = "puntos.csv"
    const val VISITS = "visitas.csv"
    const val SCANS = "escaneos.csv"
    const val DETECTIONS = "detecciones.csv"
    const val EVENTS = "eventos.csv"
    const val SECTORS = SectorsGeoJson.FILE_NAME

    private const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 160L * 1024 * 1024
    private const val MAX_ENTRIES = 64

    val POINT_COLUMNS = listOf(
        "punto_uid", "punto_id", "etiqueta", "referencia", "sector", "piso", "lat", "lon", "archivado",
        "creado_unix_ms", "modificado_unix_ms",
    )
    val VISIT_COLUMNS = listOf(
        "visita_uid", "visita_id", "punto_uid", "inicio_unix_ms", "fin_unix_ms", "ssid", "meta", "lat", "lon",
        "origen", "precision_gps_m", "estado", "referencia", "sector", "piso", "solicitudes", "rechazadas",
        "sin_lecturas", "nota",
    )
    val SCAN_COLUMNS = listOf("escaneo_id", "visita_uid", "fecha_unix_ms")
    val DETECTION_COLUMNS = listOf("escaneo_id", "bssid", "rssi_dbm", "frecuencia_mhz", "canal")
    val EVENT_COLUMNS = listOf("visita_uid", "fecha_unix_ms", "tipo", "detalle")

    private val REQUIRED_FILES = listOf(POINTS, VISITS, SCANS, DETECTIONS)
    private val KNOWN_FILES = REQUIRED_FILES + listOf(EVENTS, SECTORS)

    class InvalidPackage(message: String) : Exception(message)

    // ------------------------------------------------------------------ modelo del paquete

    data class PkgPoint(
        val uid: String,
        val sourceId: Long?,
        val label: String?,
        val reference: String,
        val sector: String,
        val floor: String,
        val lat: Double,
        val lon: Double,
        val archived: Boolean,
        val createdMs: Long?,
        val modifiedMs: Long?,
    )

    data class PkgScan(val sourceId: Long, val timeMs: Long?, val detections: List<Detection>)

    data class PkgEvent(val timeMs: Long?, val type: String, val detail: String)

    data class PkgVisit(
        val uid: String,
        val sourceId: Long?,
        val pointUid: String?,
        val startMs: Long?,
        val endMs: Long?,
        val ssid: String,
        val goal: Int?,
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
        val scans: List<PkgScan>,
        val events: List<PkgEvent>,
    )

    data class Parsed(
        val formatVersion: Int,
        val appVersion: String,
        val exportedMs: Long?,
        val deviceUid: String?,
        val points: List<PkgPoint>,
        val visits: List<PkgVisit>,
        val sectorsGeoJson: String?,
    ) {
        val scanCount: Int get() = visits.sumOf { it.scans.size }
        val detectionCount: Int get() = visits.sumOf { v -> v.scans.sumOf { it.detections.size } }
    }

    data class ExportSummary(
        val points: Int,
        val archivedPoints: Int,
        val visits: Int,
        val scans: Int,
        val detections: Int,
        val events: Int,
        val hasSectors: Boolean,
    )

    enum class SectorsAction { NONE, NEW, SAME, CONFLICT }

    data class PointConflict(val incoming: PkgPoint, val local: SurveyPoint, val differences: List<String>)

    data class VisitConflict(val incoming: PkgVisit, val localId: Long, val differences: List<String>)

    data class Plan(
        val newPoints: List<PkgPoint>,
        val identicalPoints: Int,
        val pointConflicts: List<PointConflict>,
        val newVisits: List<PkgVisit>,
        val identicalVisits: Int,
        val visitConflicts: List<VisitConflict>,
        val sectors: SectorsAction,
        val labelClashes: List<PkgPoint>,
    ) {
        val conflictCount: Int
            get() = pointConflicts.size + visitConflicts.size + if (sectors == SectorsAction.CONFLICT) 1 else 0
        val hasNewData: Boolean
            get() = newPoints.isNotEmpty() || newVisits.isNotEmpty() || sectors == SectorsAction.NEW
    }

    data class Outcome(
        val pointsAdded: Int,
        val pointsReplaced: Int,
        val pointsUnchanged: Int,
        val visitsAdded: Int,
        val visitsReplaced: Int,
        val visitsUnchanged: Int,
        val scansAdded: Int,
        val sectorsWritten: Boolean,
    )

    /** Dónde vive sectores.geojson. La escritura se prepara antes y se confirma dentro de la transacción. */
    interface SectorsStore {
        fun read(): String?
        fun stage(text: String)
        fun commitStaged()
        fun discardStaged()
    }

    // ------------------------------------------------------------------ exportar

    fun write(repo: SurveyRepository, sectorsGeoJson: String?, appVersion: String, nowMs: Long, out: OutputStream): ExportSummary {
        repo.ensureIdentity()
        val db = repo.db
        return db.transaction {
            val points = db.query(
                "SELECT ${SurveyRepository.POINT_COLUMNS} FROM puntos ORDER BY id"
            ).map(SurveyRepository::toPoint)
            val visitRows = db.query(
                "SELECT ${SurveyRepository.VISIT_COLUMNS}, p.uid p_uid FROM visitas v LEFT JOIN puntos p ON p.id=v.punto ORDER BY v.id"
            )
            val visitUidById = HashMap<Long, String>()
            val visitsCsv = StringBuilder(CsvTable.line(VISIT_COLUMNS)).append('\n')
            for (r in visitRows) {
                val v = SurveyRepository.toVisit(r)
                val uid = v.uid ?: continue
                visitUidById[v.id] = uid
                visitsCsv.append(
                    CsvTable.line(
                        listOf(
                            uid, v.id, r.str("p_uid").orEmpty(), v.startMs, v.endMs, v.ssid, r.long("meta"), v.lat, v.lon,
                            v.origin, v.accuracyM, v.state, v.reference, v.sector, v.floor, v.requests, v.rejected,
                            v.noNewReadings, v.note,
                        )
                    )
                ).append('\n')
            }
            val pointsCsv = StringBuilder(CsvTable.line(POINT_COLUMNS)).append('\n')
            for (p in points) {
                pointsCsv.append(
                    CsvTable.line(
                        listOf(
                            p.uid, p.id, p.label, p.reference, p.sector, p.floor, p.lat, p.lon, p.archived,
                            p.createdMs, p.modifiedMs,
                        )
                    )
                ).append('\n')
            }
            val scanIds = HashSet<Long>()
            val scansCsv = StringBuilder(CsvTable.line(SCAN_COLUMNS)).append('\n')
            var scanCount = 0
            for (s in db.query("SELECT id,visita,fecha FROM escaneos ORDER BY id")) {
                val id = s.long("id") ?: continue
                val visitUid = s.long("visita")?.let { visitUidById[it] } ?: continue
                scanIds.add(id)
                scansCsv.append(CsvTable.line(listOf(id, visitUid, s.long("fecha")))).append('\n')
                scanCount++
            }
            val detectionsCsv = StringBuilder(CsvTable.line(DETECTION_COLUMNS)).append('\n')
            var detectionCount = 0
            for (d in db.query("SELECT escaneo,bssid,rssi,frecuencia,canal FROM detecciones ORDER BY rowid")) {
                val scan = d.long("escaneo") ?: continue
                if (scan !in scanIds) continue
                detectionsCsv.append(
                    CsvTable.line(listOf(scan, d.text("bssid"), d.long("rssi"), d.long("frecuencia"), d.long("canal")))
                ).append('\n')
                detectionCount++
            }
            val eventsCsv = StringBuilder(CsvTable.line(EVENT_COLUMNS)).append('\n')
            var eventCount = 0
            for (e in db.query("SELECT visita,fecha,tipo,detalle FROM eventos ORDER BY id")) {
                val visitUid = e.long("visita")?.let { visitUidById[it] } ?: continue
                eventsCsv.append(CsvTable.line(listOf(visitUid, e.long("fecha"), e.text("tipo"), e.text("detalle")))).append('\n')
                eventCount++
            }

            val files = linkedMapOf(
                POINTS to pointsCsv.toString().toByteArray(Charsets.UTF_8),
                VISITS to visitsCsv.toString().toByteArray(Charsets.UTF_8),
                SCANS to scansCsv.toString().toByteArray(Charsets.UTF_8),
                DETECTIONS to detectionsCsv.toString().toByteArray(Charsets.UTF_8),
                EVENTS to eventsCsv.toString().toByteArray(Charsets.UTF_8),
            )
            if (sectorsGeoJson != null) files[SECTORS] = sectorsGeoJson.toByteArray(Charsets.UTF_8)
            val rowCounts = mapOf(
                POINTS to points.size, VISITS to visitUidById.size, SCANS to scanCount,
                DETECTIONS to detectionCount, EVENTS to eventCount,
            )
            val manifest = manifest(repo, appVersion, nowMs, files, rowCounts)

            ZipOutputStream(out.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(MANIFEST))
                zip.write(manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                for ((name, bytes) in files) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            ExportSummary(
                points = points.size,
                archivedPoints = points.count { it.archived },
                visits = visitUidById.size,
                scans = scanCount,
                detections = detectionCount,
                events = eventCount,
                hasSectors = sectorsGeoJson != null,
            )
        }
    }

    private fun manifest(
        repo: SurveyRepository,
        appVersion: String,
        nowMs: Long,
        files: Map<String, ByteArray>,
        rowCounts: Map<String, Int>,
    ): String {
        val archivos = JSONObject()
        for ((name, bytes) in files) {
            val info = JSONObject()
            rowCounts[name]?.let { info.put("filas", it) }
            info.put("sha256", sha256(bytes))
            archivos.put(name, info)
        }
        val relaciones = JSONObject()
        relaciones.put(POINTS, JSONObject().put("clave", "punto_uid"))
        relaciones.put(VISITS, JSONObject().put("clave", "visita_uid").put("punto_uid", "$POINTS:punto_uid"))
        relaciones.put(SCANS, JSONObject().put("clave", "escaneo_id").put("visita_uid", "$VISITS:visita_uid").put("alcance_clave", "paquete"))
        relaciones.put(DETECTIONS, JSONObject().put("escaneo_id", "$SCANS:escaneo_id"))
        relaciones.put(EVENTS, JSONObject().put("visita_uid", "$VISITS:visita_uid"))
        val root = JSONObject()
        root.put("formato", FORMAT)
        root.put("version_formato", VERSION)
        root.put("aplicacion", "WiFiMapper UNA")
        root.put("version_app", appVersion)
        root.put("exportado_unix_ms", nowMs)
        root.put("dispositivo_uid", repo.deviceUid())
        root.put("relaciones", relaciones)
        root.put("archivos", archivos)
        return root.toString(1)
    }

    // ------------------------------------------------------------------ leer y validar

    /** Lee y valida el paquete completo. No toca la base de datos. */
    fun read(input: InputStream): Parsed = read(unzip(input))

    /** Igual que [read], con el ZIP ya descomprimido (ver [unzip]). */
    fun read(entries: Map<String, ByteArray>): Parsed {
        val manifestName = entries.keys.filter { it == MANIFEST || it.endsWith("/$MANIFEST") }.minByOrNull { it.count { c -> c == '/' } }
            ?: throw InvalidPackage(
                "Falta manifest.json: el archivo no es un proyecto de WiFiMapper ni una exportación para mapa de calor"
            )
        val prefix = manifestName.removeSuffix(MANIFEST)
        fun file(name: String): ByteArray? = entries[prefix + name]

        val manifest = try {
            JSONObject(String(file(MANIFEST)!!, Charsets.UTF_8).removePrefix("﻿"))
        } catch (e: JSONException) {
            throw InvalidPackage("manifest.json está dañado")
        }
        if (manifest.optStringOrNull("formato") != FORMAT) {
            throw InvalidPackage("manifest.json no corresponde a un proyecto de WiFiMapper")
        }
        val version = manifest.optStringOrNull("version_formato")?.toIntOrNull()
            ?: throw InvalidPackage("manifest.json no indica la versión del formato")
        if (version > VERSION) {
            throw InvalidPackage("El proyecto usa el formato $version, más nuevo que el de esta app ($VERSION). Actualiza WiFiMapper.")
        }
        if (version < 1) throw InvalidPackage("Versión de formato no válida: $version")
        val archivos = manifest.optJSONObject("archivos") ?: throw InvalidPackage("manifest.json no lista los archivos del paquete")

        for (name in REQUIRED_FILES) {
            if (!archivos.has(name)) throw InvalidPackage("manifest.json no declara $name")
        }
        for (name in KNOWN_FILES) {
            val declared = archivos.has(name)
            val present = file(name) != null
            if (declared && !present) throw InvalidPackage("Falta $name, declarado en manifest.json")
            if (!declared && present) throw InvalidPackage("$name no está declarado en manifest.json")
            if (declared) {
                val info = archivos.optJSONObject(name) ?: throw InvalidPackage("Entrada inválida para $name en manifest.json")
                val expected = info.optStringOrNull("sha256")
                if (expected != null && !expected.equals(sha256(file(name)!!), ignoreCase = true)) {
                    throw InvalidPackage("$name no coincide con su suma de verificación: el paquete está dañado o fue modificado")
                }
            }
        }

        fun table(name: String, columns: List<String>): CsvTable.Table {
            val bytes = file(name) ?: return CsvTable.Table(columns, emptyList())
            val table = try {
                CsvTable.parse(String(bytes, Charsets.UTF_8))
            } catch (e: CsvTable.MalformedCsv) {
                throw InvalidPackage("$name: ${e.message}")
            }
            val missing = columns.filter { !table.has(it) }
            if (missing.isNotEmpty()) throw InvalidPackage("$name: faltan las columnas ${missing.joinToString(", ")}")
            val expectedRows = archivos.optJSONObject(name)?.optStringOrNull("filas")?.toIntOrNull()
            if (expectedRows != null && expectedRows != table.rows.size) {
                throw InvalidPackage("$name tiene ${table.rows.size} filas; manifest.json indica $expectedRows")
            }
            return table
        }

        val pointsTable = table(POINTS, POINT_COLUMNS)
        val visitsTable = table(VISITS, VISIT_COLUMNS)
        val scansTable = table(SCANS, SCAN_COLUMNS)
        val detectionsTable = table(DETECTIONS, DETECTION_COLUMNS)
        val eventsTable = table(EVENTS, EVENT_COLUMNS)

        // Puntos
        val points = ArrayList<PkgPoint>()
        val pointUids = HashSet<String>()
        pointsTable.rows.forEachIndexed { i, row ->
            val where = "$POINTS, fila ${i + 2}"
            val v = { c: String -> pointsTable.value(row, c) }
            val uid = uid(v("punto_uid"), where)
            if (!pointUids.add(uid)) throw InvalidPackage("$where: el punto $uid está repetido")
            val lat = coordinate(v("lat"), -90.0, 90.0, "lat", where)
            val lon = coordinate(v("lon"), -180.0, 180.0, "lon", where)
            points.add(
                PkgPoint(
                    uid = uid,
                    sourceId = optLong(v("punto_id"), "punto_id", where),
                    label = v("etiqueta").trim().takeIf { it.isNotEmpty() },
                    reference = v("referencia"),
                    sector = v("sector"),
                    floor = v("piso"),
                    lat = lat,
                    lon = lon,
                    archived = flag(v("archivado"), where),
                    createdMs = optLong(v("creado_unix_ms"), "creado_unix_ms", where),
                    modifiedMs = optLong(v("modificado_unix_ms"), "modificado_unix_ms", where),
                )
            )
        }

        // Escaneos y detecciones
        val visitUidsInFile = visitsTable.rows.map { visitsTable.value(it, "visita_uid").trim() }.toSet()
        data class ScanRow(val id: Long, val visitUid: String, val timeMs: Long?)
        val scanRows = LinkedHashMap<Long, ScanRow>()
        scansTable.rows.forEachIndexed { i, row ->
            val where = "$SCANS, fila ${i + 2}"
            val id = optLong(scansTable.value(row, "escaneo_id"), "escaneo_id", where)
                ?: throw InvalidPackage("$where: falta escaneo_id")
            if (scanRows.containsKey(id)) throw InvalidPackage("$where: el escaneo $id está repetido")
            val visitUid = scansTable.value(row, "visita_uid").trim()
            if (visitUid !in visitUidsInFile) throw InvalidPackage("$where: la visita $visitUid no existe en $VISITS")
            scanRows[id] = ScanRow(id, visitUid, optLong(scansTable.value(row, "fecha_unix_ms"), "fecha_unix_ms", where))
        }
        val detectionsByScan = HashMap<Long, MutableList<Detection>>()
        detectionsTable.rows.forEachIndexed { i, row ->
            val where = "$DETECTIONS, fila ${i + 2}"
            val scan = optLong(detectionsTable.value(row, "escaneo_id"), "escaneo_id", where)
                ?: throw InvalidPackage("$where: falta escaneo_id")
            if (!scanRows.containsKey(scan)) throw InvalidPackage("$where: el escaneo $scan no existe en $SCANS")
            val rssi = optLong(detectionsTable.value(row, "rssi_dbm"), "rssi_dbm", where)?.toInt()
            if (rssi != null && rssi !in -127..20) throw InvalidPackage("$where: RSSI fuera de rango ($rssi dBm)")
            detectionsByScan.getOrPut(scan) { ArrayList() }.add(
                Detection(
                    bssid = detectionsTable.value(row, "bssid"),
                    rssi = rssi,
                    frequency = optLong(detectionsTable.value(row, "frecuencia_mhz"), "frecuencia_mhz", where)?.toInt(),
                    channel = optLong(detectionsTable.value(row, "canal"), "canal", where)?.toInt(),
                )
            )
        }
        val eventsByVisit = HashMap<String, MutableList<PkgEvent>>()
        eventsTable.rows.forEachIndexed { i, row ->
            val where = "$EVENTS, fila ${i + 2}"
            val visitUid = eventsTable.value(row, "visita_uid").trim()
            if (visitUid !in visitUidsInFile) throw InvalidPackage("$where: la visita $visitUid no existe en $VISITS")
            eventsByVisit.getOrPut(visitUid) { ArrayList() }.add(
                PkgEvent(
                    timeMs = optLong(eventsTable.value(row, "fecha_unix_ms"), "fecha_unix_ms", where),
                    type = eventsTable.value(row, "tipo"),
                    detail = eventsTable.value(row, "detalle"),
                )
            )
        }
        val scansByVisit = scanRows.values.groupBy { it.visitUid }

        // Visitas
        val visits = ArrayList<PkgVisit>()
        val seenVisits = HashSet<String>()
        visitsTable.rows.forEachIndexed { i, row ->
            val where = "$VISITS, fila ${i + 2}"
            val v = { c: String -> visitsTable.value(row, c) }
            val uid = uid(v("visita_uid"), where)
            if (!seenVisits.add(uid)) throw InvalidPackage("$where: la visita $uid está repetida")
            val pointUid = v("punto_uid").trim().takeIf { it.isNotEmpty() }
            if (pointUid != null && pointUid !in pointUids) {
                throw InvalidPackage("$where: el punto $pointUid no existe en $POINTS")
            }
            val rawState = v("estado").trim()
            if (rawState !in VisitState.STORED) throw InvalidPackage("$where: estado desconocido «$rawState»")
            val state = if (rawState == VisitState.IN_PROGRESS) VisitState.INCOMPLETE else rawState
            val lat = v("lat").takeIf { it.isNotBlank() }?.let { coordinate(it, -90.0, 90.0, "lat", where) }
            val lon = v("lon").takeIf { it.isNotBlank() }?.let { coordinate(it, -180.0, 180.0, "lon", where) }
            val goal = optLong(v("meta"), "meta", where)?.toInt()
            if (goal != null && goal !in 0..1000) throw InvalidPackage("$where: meta fuera de rango")
            val scans = scansByVisit[uid].orEmpty().map { s ->
                PkgScan(s.id, s.timeMs, detectionsByScan[s.id].orEmpty())
            }
            visits.add(
                PkgVisit(
                    uid = uid,
                    sourceId = optLong(v("visita_id"), "visita_id", where),
                    pointUid = pointUid,
                    startMs = optLong(v("inicio_unix_ms"), "inicio_unix_ms", where),
                    endMs = optLong(v("fin_unix_ms"), "fin_unix_ms", where),
                    ssid = v("ssid"),
                    goal = goal,
                    lat = lat,
                    lon = lon,
                    origin = v("origen"),
                    accuracyM = optDouble(v("precision_gps_m"), "precision_gps_m", where),
                    state = state,
                    reference = v("referencia"),
                    sector = v("sector"),
                    floor = v("piso"),
                    requests = optLong(v("solicitudes"), "solicitudes", where)?.toInt() ?: 0,
                    rejected = optLong(v("rechazadas"), "rechazadas", where)?.toInt() ?: 0,
                    noNewReadings = optLong(v("sin_lecturas"), "sin_lecturas", where)?.toInt() ?: 0,
                    note = v("nota").takeIf { it.isNotEmpty() },
                    scans = scans,
                    events = eventsByVisit[uid].orEmpty(),
                )
            )
        }

        val sectors = file(SECTORS)?.let { String(it, Charsets.UTF_8) }
        if (sectors != null) {
            try {
                SectorsGeoJson.parse(sectors)
            } catch (e: SectorsGeoJson.InvalidFile) {
                throw InvalidPackage("$SECTORS: ${e.message}")
            }
        }

        return Parsed(
            formatVersion = version,
            appVersion = manifest.optStringOrNull("version_app").orEmpty(),
            exportedMs = manifest.optStringOrNull("exportado_unix_ms")?.toLongOrNull(),
            deviceUid = manifest.optStringOrNull("dispositivo_uid"),
            points = points,
            visits = visits,
            sectorsGeoJson = sectors,
        )
    }

    /** Descomprime con límites de tamaño y cantidad de archivos. Lanza [InvalidPackage] si el ZIP no se puede leer. */
    fun unzip(input: InputStream): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    if (out.containsKey(name)) throw InvalidPackage("El ZIP contiene dos veces $name")
                    if (out.size >= MAX_ENTRIES) throw InvalidPackage("El ZIP contiene demasiados archivos")
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(16 * 1024)
                    var size = 0L
                    while (true) {
                        val n = zip.read(chunk)
                        if (n < 0) break
                        size += n
                        total += n
                        if (size > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                            throw InvalidPackage("El paquete es demasiado grande para ser un proyecto de WiFiMapper")
                        }
                        buffer.write(chunk, 0, n)
                    }
                    out[name] = buffer.toByteArray()
                }
            }
        } catch (e: ZipException) {
            throw InvalidPackage("No se pudo leer el ZIP: ${e.message ?: "formato inválido"}")
        } catch (e: IOException) {
            throw InvalidPackage("No se pudo leer el archivo: ${e.message ?: "error de lectura"}")
        }
        if (out.isEmpty()) throw InvalidPackage("El archivo no es un ZIP válido o está vacío")
        return out
    }

    // ------------------------------------------------------------------ comparar con la base

    fun plan(repo: SurveyRepository, parsed: Parsed, localSectors: String?): Plan {
        val newPoints = ArrayList<PkgPoint>()
        val pointConflicts = ArrayList<PointConflict>()
        val clashes = ArrayList<PkgPoint>()
        var identicalPoints = 0
        for (p in parsed.points) {
            val local = repo.pointByUid(p.uid)
            if (local == null) {
                newPoints.add(p)
                if (p.label != null && repo.pointWithLabel(p.label) != null) clashes.add(p)
            } else {
                val diff = pointDifferences(p, local)
                if (diff.isEmpty()) identicalPoints++ else pointConflicts.add(PointConflict(p, local, diff))
            }
        }
        val newVisits = ArrayList<PkgVisit>()
        val visitConflicts = ArrayList<VisitConflict>()
        var identicalVisits = 0
        for (v in parsed.visits) {
            val localRow = repo.db.query(
                "SELECT ${SurveyRepository.VISIT_COLUMNS}, p.uid p_uid FROM visitas v LEFT JOIN puntos p ON p.id=v.punto WHERE v.uid=?",
                v.uid,
            ).firstOrNull()
            if (localRow == null) {
                newVisits.add(v)
            } else {
                val local = SurveyRepository.toVisit(localRow)
                val diff = visitDifferences(v, local, localRow.str("p_uid"), repo.visitScans(local.id))
                if (diff.isEmpty()) identicalVisits++ else visitConflicts.add(VisitConflict(v, local.id, diff))
            }
        }
        val sectors = when {
            parsed.sectorsGeoJson == null -> SectorsAction.NONE
            localSectors == null -> SectorsAction.NEW
            localSectors.trim() == parsed.sectorsGeoJson.trim() -> SectorsAction.SAME
            else -> SectorsAction.CONFLICT
        }
        return Plan(newPoints, identicalPoints, pointConflicts, newVisits, identicalVisits, visitConflicts, sectors, clashes)
    }

    /**
     * Aplica la importación en una transacción: o se guarda todo o no se guarda nada.
     * Con [replaceConflicts] en false se conservan los datos de este teléfono cuando difieren.
     */
    fun apply(
        repo: SurveyRepository,
        parsed: Parsed,
        replaceConflicts: Boolean,
        sectorsStore: SectorsStore,
        nowMs: Long = System.currentTimeMillis(),
    ): Outcome {
        val db = repo.db
        try {
            return db.transaction {
                val plan = plan(repo, parsed, sectorsStore.read())
                val writeSectors = plan.sectors == SectorsAction.NEW ||
                    (plan.sectors == SectorsAction.CONFLICT && replaceConflicts)
                if (writeSectors) sectorsStore.stage(parsed.sectorsGeoJson!!)

                for (p in plan.newPoints) {
                    val label = p.label ?: repo.nextLabel()
                    db.insert(
                        "INSERT INTO puntos(uid,etiqueta,referencia,sector,piso,lat,lon,archivado,creado,modificado) VALUES(?,?,?,?,?,?,?,?,?,?)",
                        p.uid, label, p.reference, p.sector, p.floor, p.lat, p.lon, if (p.archived) 1 else 0,
                        p.createdMs ?: nowMs, p.modifiedMs ?: nowMs,
                    )
                    repo.rememberLabel(label)
                }
                var pointsReplaced = 0
                if (replaceConflicts) {
                    for (c in plan.pointConflicts) {
                        val p = c.incoming
                        db.exec(
                            "UPDATE puntos SET etiqueta=?,referencia=?,sector=?,piso=?,lat=?,lon=?,archivado=?,modificado=? WHERE id=?",
                            p.label ?: c.local.label, p.reference, p.sector, p.floor, p.lat, p.lon,
                            if (p.archived) 1 else 0, p.modifiedMs ?: nowMs, c.local.id,
                        )
                        p.label?.let { repo.rememberLabel(it) }
                        pointsReplaced++
                    }
                }
                val pointIds = HashMap<String, Long>()
                for (p in parsed.points) {
                    repo.pointByUid(p.uid)?.let { pointIds[p.uid] = it.id }
                }

                var scansAdded = 0
                for (v in plan.newVisits) {
                    val id = db.insert(
                        """INSERT INTO visitas(uid,punto,inicio,fin,ssid,meta,lat,lon,origen,precision,estado,referencia,sector,piso,
                            solicitudes,rechazadas,sin_lecturas,nota) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        *visitValues(v, pointIds).toTypedArray(),
                    )
                    scansAdded += insertChildren(db, id, v)
                }
                var visitsReplaced = 0
                if (replaceConflicts) {
                    for (c in plan.visitConflicts) {
                        val v = c.incoming
                        db.exec("DELETE FROM detecciones WHERE escaneo IN (SELECT id FROM escaneos WHERE visita=?)", c.localId)
                        db.exec("DELETE FROM escaneos WHERE visita=?", c.localId)
                        db.exec("DELETE FROM eventos WHERE visita=?", c.localId)
                        db.exec(
                            """UPDATE visitas SET uid=?,punto=?,inicio=?,fin=?,ssid=?,meta=?,lat=?,lon=?,origen=?,precision=?,estado=?,
                                referencia=?,sector=?,piso=?,solicitudes=?,rechazadas=?,sin_lecturas=?,nota=? WHERE id=?""",
                            *(visitValues(v, pointIds) + c.localId).toTypedArray(),
                        )
                        scansAdded += insertChildren(db, c.localId, v)
                        visitsReplaced++
                    }
                }
                if (writeSectors) sectorsStore.commitStaged()
                Outcome(
                    pointsAdded = plan.newPoints.size,
                    pointsReplaced = pointsReplaced,
                    pointsUnchanged = plan.identicalPoints + plan.pointConflicts.size - pointsReplaced,
                    visitsAdded = plan.newVisits.size,
                    visitsReplaced = visitsReplaced,
                    visitsUnchanged = plan.identicalVisits + plan.visitConflicts.size - visitsReplaced,
                    scansAdded = scansAdded,
                    sectorsWritten = writeSectors,
                )
            }
        } catch (e: Throwable) {
            sectorsStore.discardStaged()
            throw e
        }
    }

    private fun visitValues(v: PkgVisit, pointIds: Map<String, Long>): List<Any?> = listOf(
        v.uid, v.pointUid?.let { pointIds[it] }, v.startMs, v.endMs, v.ssid, v.goal, v.lat, v.lon, v.origin,
        v.accuracyM, v.state, v.reference, v.sector, v.floor, v.requests, v.rejected, v.noNewReadings, v.note,
    )

    private fun insertChildren(db: Sql, visitId: Long, v: PkgVisit): Int {
        for (s in v.scans) {
            val scanId = db.insert("INSERT INTO escaneos(visita,fecha) VALUES(?,?)", visitId, s.timeMs)
            for (d in s.detections) {
                db.exec(
                    "INSERT INTO detecciones(escaneo,bssid,rssi,frecuencia,canal) VALUES(?,?,?,?,?)",
                    scanId, d.bssid, d.rssi, d.frequency, d.channel,
                )
            }
        }
        for (e in v.events) {
            db.exec("INSERT INTO eventos(visita,fecha,tipo,detalle) VALUES(?,?,?,?)", visitId, e.timeMs, e.type, e.detail)
        }
        return v.scans.size
    }

    // ------------------------------------------------------------------ diferencias

    fun pointDifferences(p: PkgPoint, local: SurveyPoint): List<String> {
        val out = ArrayList<String>()
        if (p.label != null && p.label != local.label) out.add("etiqueta: ${local.label} → ${p.label}")
        if (p.reference != local.reference) out.add("referencia: «${local.reference}» → «${p.reference}»")
        if (p.sector != local.sector) out.add("sector: «${local.sector}» → «${p.sector}»")
        if (p.floor != local.floor) out.add("piso: «${local.floor}» → «${p.floor}»")
        if (!PointsGeoJson.sameCoordinate(p.lat, local.lat) || !PointsGeoJson.sameCoordinate(p.lon, local.lon)) {
            out.add(String.format(Locale.US, "coordenadas: %.6f, %.6f → %.6f, %.6f", local.lat, local.lon, p.lat, p.lon))
        }
        if (p.archived != local.archived) out.add(if (p.archived) "archivado en el paquete" else "activo en el paquete")
        return out
    }

    fun visitDifferences(p: PkgVisit, local: VisitRecord, localPointUid: String?, localScans: List<ScanWithDetections>): List<String> {
        val out = ArrayList<String>()
        fun text(name: String, a: String?, b: String?) {
            if (a.orEmpty() != b.orEmpty()) out.add("$name: «${a.orEmpty()}» → «${b.orEmpty()}»")
        }
        fun number(name: String, a: Long?, b: Long?) {
            if (a != b) out.add("$name: ${a ?: "vacío"} → ${b ?: "vacío"}")
        }
        fun real(name: String, a: Double?, b: Double?) {
            val same = (a == null && b == null) || (a != null && b != null && PointsGeoJson.sameCoordinate(a, b))
            if (!same) out.add("$name: ${a ?: "vacío"} → ${b ?: "vacío"}")
        }
        text("punto", localPointUid, p.pointUid)
        number("inicio", local.startMs, p.startMs)
        number("fin", local.endMs, p.endMs)
        text("ssid", local.ssid, p.ssid)
        number("meta", local.goal.takeIf { it != 0 }?.toLong(), p.goal?.takeIf { it != 0 }?.toLong())
        real("lat", local.lat, p.lat)
        real("lon", local.lon, p.lon)
        text("origen", local.origin, p.origin)
        real("precisión", local.accuracyM, p.accuracyM)
        text("estado", local.state, p.state)
        text("referencia", local.reference, p.reference)
        text("sector", local.sector, p.sector)
        text("piso", local.floor, p.floor)
        number("solicitudes", local.requests.toLong(), p.requests.toLong())
        number("rechazadas", local.rejected.toLong(), p.rejected.toLong())
        number("sin lecturas", local.noNewReadings.toLong(), p.noNewReadings.toLong())
        text("nota", local.note, p.note)
        val a = localScans.map { scanKey(it.timeMs, it.detections) }
        val b = p.scans.map { scanKey(it.timeMs, it.detections) }
        if (a.size != b.size) {
            out.add("escaneos: ${a.size} → ${b.size}")
        } else if (a.sorted() != b.sorted()) {
            out.add("escaneos o detecciones distintos")
        }
        return out
    }

    private fun scanKey(timeMs: Long?, detections: List<Detection>): String =
        (timeMs?.toString() ?: "") + "|" + detections
            .map { "${it.bssid.lowercase(Locale.ROOT)};${it.rssi ?: ""};${it.frequency ?: ""};${it.channel ?: ""}" }
            .sorted()
            .joinToString(",")

    // ------------------------------------------------------------------ utilidades

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val UID_CHARS = Regex("[A-Za-z0-9._:-]{1,100}")

    private fun uid(raw: String, where: String): String {
        val uid = raw.trim()
        if (uid.isEmpty()) throw InvalidPackage("$where: falta el identificador")
        if (!UID_CHARS.matches(uid)) throw InvalidPackage("$where: identificador no válido «$uid»")
        return uid
    }

    internal fun coordinate(raw: String, min: Double, max: Double, name: String, where: String): Double {
        val d = raw.trim().toDoubleOrNull() ?: throw InvalidPackage("$where: $name no es un número («$raw»)")
        if (d.isNaN() || d < min || d > max) throw InvalidPackage("$where: $name fuera de rango ($d)")
        return d
    }

    internal fun optLong(raw: String, name: String, where: String): Long? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        return t.toLongOrNull() ?: throw InvalidPackage("$where: $name debe ser un número entero («$raw»)")
    }

    internal fun optDouble(raw: String, name: String, where: String): Double? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val d = t.toDoubleOrNull() ?: throw InvalidPackage("$where: $name debe ser un número («$raw»)")
        if (d.isNaN() || d.isInfinite()) throw InvalidPackage("$where: $name no es un número finito")
        return d
    }

    private fun flag(raw: String, where: String): Boolean = when (raw.trim()) {
        "", "0" -> false
        "1" -> true
        else -> throw InvalidPackage("$where: archivado debe ser 0 o 1")
    }
}
