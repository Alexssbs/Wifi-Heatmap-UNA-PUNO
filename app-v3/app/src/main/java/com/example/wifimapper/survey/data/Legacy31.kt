package com.example.wifimapper.survey.data

import java.util.UUID

/**
 * Compatibilidad con WiFiMapper 3.1.
 *
 * Identificadores estables. Las visitas y los puntos guardados por 3.1 reciben un uid que sale de
 * su número local y de la hora de inicio. Es el mismo al actualizar la app sobre la instalación
 * anterior ([SurveySchema]) y al recuperar su exportación en otro teléfono ([convert]), así que
 * después se pueden intercambiar proyectos sin duplicar el historial.
 *
 * Recuperación. Si no se puede instalar 3.2 encima de 3.1 (por ejemplo, porque el APK se firmó con
 * otra clave y hay que desinstalar), el ZIP de «Exportar para mapa de calor» de 3.1 permite
 * recuperar las visitas, los escaneos, las detecciones y los sectores. Ese ZIP no trae los puntos
 * sin visitas ni la coordenada planificada: se toma la de su última visita con ubicación del plano
 * o, si no hay, la de su última visita. La conversión produce un [ProjectPackage.Parsed], así que
 * la vista previa, los conflictos y la transacción son los mismos que al importar un proyecto.
 * Una visita que ya está en el teléfono (mismo uid, o mismo inicio, fin, SSID y coordenadas) no
 * se vuelve a agregar: recuperar el mismo ZIP dos veces deja la base igual.
 */
object Legacy31 {

    const val VISITS_FILE = "puntos_medidos.csv"
    const val SCANS_FILE = "escaneos.csv"
    const val DETECTIONS_FILE = "detecciones.csv"

    private val VISIT_COLUMNS = listOf(
        "punto_id", "visita_id", "referencia", "sector", "piso", "inicio_unix_ms", "fin_unix_ms", "ssid",
        "lat", "lon", "origen", "precision_gps_m", "meta", "estado",
    )
    private val SCAN_COLUMNS = listOf("escaneo_id", "visita_id", "fecha_unix_ms")
    private val DETECTION_COLUMNS = listOf("escaneo_id", "bssid", "rssi_dbm", "frecuencia_mhz", "canal")

    // ------------------------------------------------------------------ identificadores

    fun visitUid(localId: Long, startMs: Long?, pointId: Long?): String =
        nameUid("visita|$localId|${startMs ?: ""}|${pointId ?: ""}")

    fun pointUid(localId: Long, firstVisitStartMs: Long?): String =
        nameUid("punto|$localId|${firstVisitStartMs ?: ""}")

    private fun nameUid(key: String): String =
        UUID.nameUUIDFromBytes("wifimapper-3.1|$key".toByteArray(Charsets.UTF_8)).toString()

    // ------------------------------------------------------------------ recuperación desde el ZIP

    data class Conversion(
        val parsed: ProjectPackage.Parsed,
        /** Visitas en el archivo. */
        val visitsInFile: Int,
        /** Visitas del archivo que ya están en este teléfono (no se agregan otra vez). */
        val visitsAlreadyHere: Int,
        /** Puntos distintos con visitas en el archivo. */
        val pointsInFile: Int,
        /** De ellos, los que ya existen aquí: sus visitas nuevas se agregan a esos puntos. */
        val pointsAlreadyHere: Int,
    )

    /** El ZIP es una exportación para mapa de calor (de 3.1 o posterior) y no un proyecto. */
    fun isHeatmapExport(entries: Map<String, ByteArray>): Boolean =
        locate(entries, VISITS_FILE) != null && locate(entries, ProjectPackage.MANIFEST) == null

    private fun locate(entries: Map<String, ByteArray>, name: String): String? =
        entries.keys.filter { it == name || it.endsWith("/$name") }.minByOrNull { k -> k.count { it == '/' } }

    private class LegacyVisit(
        val sourceId: Long,
        val pointId: Long?,
        val reference: String,
        val sector: String,
        val floor: String,
        val startMs: Long?,
        val endMs: Long?,
        val ssid: String,
        val lat: Double?,
        val lon: Double?,
        val origin: String,
        val accuracyM: Double?,
        val goal: Int?,
        val state: String,
        val scans: List<ProjectPackage.PkgScan>,
    ) {
        val uid: String get() = visitUid(sourceId, startMs, pointId)
    }

    private val NEWEST_LAST = compareBy<LegacyVisit>({ it.startMs ?: Long.MIN_VALUE }, { it.sourceId })

    /**
     * Valida el ZIP completo y lo convierte en un paquete listo para [ProjectPackage.plan] y
     * [ProjectPackage.apply]. Solo lee la base (para reconocer lo que ya está); no escribe nada.
     */
    fun convert(repo: SurveyRepository, entries: Map<String, ByteArray>): Conversion {
        val visitsName = locate(entries, VISITS_FILE)
            ?: throw ProjectPackage.InvalidPackage("Falta $VISITS_FILE: el archivo no es una exportación para mapa de calor")
        val prefix = visitsName.removeSuffix(VISITS_FILE)
        fun file(name: String): ByteArray? = entries[prefix + name]
        fun table(name: String, columns: List<String>): CsvTable.Table {
            val bytes = file(name) ?: throw ProjectPackage.InvalidPackage("Falta $name junto a $VISITS_FILE")
            val table = try {
                CsvTable.parse(String(bytes, Charsets.UTF_8))
            } catch (e: CsvTable.MalformedCsv) {
                throw ProjectPackage.InvalidPackage("$name: ${e.message}")
            }
            val missing = columns.filter { !table.has(it) }
            if (missing.isNotEmpty()) throw ProjectPackage.InvalidPackage("$name: faltan las columnas ${missing.joinToString(", ")}")
            return table
        }
        val visitsTable = table(VISITS_FILE, VISIT_COLUMNS)
        val scansTable = table(SCANS_FILE, SCAN_COLUMNS)
        val detectionsTable = table(DETECTIONS_FILE, DETECTION_COLUMNS)

        // Visitas (primero solo sus números, para validar las relaciones)
        val visitIds = LinkedHashSet<Long>()
        visitsTable.rows.forEachIndexed { i, row ->
            val where = "$VISITS_FILE, fila ${i + 2}"
            val id = ProjectPackage.optLong(visitsTable.value(row, "visita_id"), "visita_id", where)
                ?: throw ProjectPackage.InvalidPackage("$where: falta visita_id")
            if (!visitIds.add(id)) throw ProjectPackage.InvalidPackage("$where: la visita $id está repetida")
        }

        // Escaneos y detecciones
        data class ScanRow(val id: Long, val visitId: Long, val timeMs: Long?)
        val scanRows = LinkedHashMap<Long, ScanRow>()
        scansTable.rows.forEachIndexed { i, row ->
            val where = "$SCANS_FILE, fila ${i + 2}"
            val id = ProjectPackage.optLong(scansTable.value(row, "escaneo_id"), "escaneo_id", where)
                ?: throw ProjectPackage.InvalidPackage("$where: falta escaneo_id")
            if (scanRows.containsKey(id)) throw ProjectPackage.InvalidPackage("$where: el escaneo $id está repetido")
            val visit = ProjectPackage.optLong(scansTable.value(row, "visita_id"), "visita_id", where)
            if (visit == null || visit !in visitIds) {
                throw ProjectPackage.InvalidPackage("$where: la visita ${visit ?: "(vacía)"} no existe en $VISITS_FILE")
            }
            scanRows[id] = ScanRow(id, visit, ProjectPackage.optLong(scansTable.value(row, "fecha_unix_ms"), "fecha_unix_ms", where))
        }
        val detectionsByScan = HashMap<Long, MutableList<Detection>>()
        detectionsTable.rows.forEachIndexed { i, row ->
            val where = "$DETECTIONS_FILE, fila ${i + 2}"
            val scan = ProjectPackage.optLong(detectionsTable.value(row, "escaneo_id"), "escaneo_id", where)
                ?: throw ProjectPackage.InvalidPackage("$where: falta escaneo_id")
            if (!scanRows.containsKey(scan)) throw ProjectPackage.InvalidPackage("$where: el escaneo $scan no existe en $SCANS_FILE")
            val rssi = ProjectPackage.optLong(detectionsTable.value(row, "rssi_dbm"), "rssi_dbm", where)?.toInt()
            if (rssi != null && rssi !in -127..20) throw ProjectPackage.InvalidPackage("$where: RSSI fuera de rango ($rssi dBm)")
            detectionsByScan.getOrPut(scan) { ArrayList() }.add(
                Detection(
                    bssid = plain(detectionsTable.value(row, "bssid")),
                    rssi = rssi,
                    frequency = ProjectPackage.optLong(detectionsTable.value(row, "frecuencia_mhz"), "frecuencia_mhz", where)?.toInt(),
                    channel = ProjectPackage.optLong(detectionsTable.value(row, "canal"), "canal", where)?.toInt(),
                )
            )
        }
        val scansByVisit = scanRows.values.groupBy { it.visitId }

        val visits = ArrayList<LegacyVisit>()
        visitsTable.rows.forEachIndexed { i, row ->
            val where = "$VISITS_FILE, fila ${i + 2}"
            val v = { c: String -> visitsTable.value(row, c) }
            val id = ProjectPackage.optLong(v("visita_id"), "visita_id", where)!!
            val rawState = plain(v("estado")).trim()
            if (rawState !in VisitState.STORED) throw ProjectPackage.InvalidPackage("$where: estado desconocido «$rawState»")
            val goal = ProjectPackage.optLong(v("meta"), "meta", where)?.toInt()
            if (goal != null && goal !in 0..1000) throw ProjectPackage.InvalidPackage("$where: meta fuera de rango")
            val scans = scansByVisit[id].orEmpty().map { s ->
                ProjectPackage.PkgScan(s.id, s.timeMs, detectionsByScan[s.id].orEmpty())
            }
            // Las columnas calculadas deben coincidir con escaneos.csv y detecciones.csv: así se nota
            // un archivo incompleto o tablas de exportaciones distintas mezcladas
            val declaredValid = v("escaneos_validos").trim().toIntOrNull()
            if (declaredValid != null && declaredValid != scans.size) {
                throw ProjectPackage.InvalidPackage(
                    "$where: indica $declaredValid escaneos válidos, pero $SCANS_FILE tiene ${scans.size} para la visita $id"
                )
            }
            val declaredDetected = v("escaneos_con_deteccion").trim().toIntOrNull()
            val detected = scans.count { s -> s.detections.any { it.rssi != null } }
            if (declaredDetected != null && declaredDetected != detected) {
                throw ProjectPackage.InvalidPackage(
                    "$where: indica $declaredDetected escaneos con detección, pero $DETECTIONS_FILE tiene $detected para la visita $id"
                )
            }
            visits.add(
                LegacyVisit(
                    sourceId = id,
                    pointId = ProjectPackage.optLong(v("punto_id"), "punto_id", where),
                    reference = plain(v("referencia")),
                    sector = plain(v("sector")),
                    floor = plain(v("piso")),
                    startMs = ProjectPackage.optLong(v("inicio_unix_ms"), "inicio_unix_ms", where),
                    endMs = ProjectPackage.optLong(v("fin_unix_ms"), "fin_unix_ms", where),
                    ssid = plain(v("ssid")),
                    lat = v("lat").takeIf { it.isNotBlank() }?.let { ProjectPackage.coordinate(it, -90.0, 90.0, "lat", where) },
                    lon = v("lon").takeIf { it.isNotBlank() }?.let { ProjectPackage.coordinate(it, -180.0, 180.0, "lon", where) },
                    origin = plain(v("origen")),
                    accuracyM = ProjectPackage.optDouble(v("precision_gps_m"), "precision_gps_m", where),
                    goal = goal,
                    state = if (rawState == VisitState.IN_PROGRESS) VisitState.INCOMPLETE else rawState,
                    scans = scans,
                )
            )
        }

        val sectors = file(SectorsGeoJson.FILE_NAME)?.let { String(it, Charsets.UTF_8) }
        if (sectors != null) {
            try {
                SectorsGeoJson.parse(sectors)
            } catch (e: SectorsGeoJson.InvalidFile) {
                throw ProjectPackage.InvalidPackage("${SectorsGeoJson.FILE_NAME}: ${e.message}")
            }
        }

        // ¿Qué visitas ya están en este teléfono? (por uid o por su contenido)
        val localPointOfVisit = HashMap<Long, String?>()
        for (v in visits) {
            val match = findLocalVisit(repo, v) ?: continue
            localPointOfVisit[v.sourceId] = match
        }

        val labeled = ArrayList<ProjectPackage.PkgPoint>()
        val unlabeled = ArrayList<ProjectPackage.PkgPoint>()
        val newVisits = ArrayList<ProjectPackage.PkgVisit>()
        var pointsAlreadyHere = 0
        val takenLabels = HashSet<String>()
        val mirrored = HashSet<String>()
        val groups = visits.groupBy { it.pointId }
        for ((pointId, group) in groups) {
            val pending = group.filter { it.sourceId !in localPointOfVisit }
            var target: String? = null
            if (pointId != null) {
                val firstStart = group.mapNotNull { it.startMs }.minOrNull()
                val viaVisits = group.mapNotNull { localPointOfVisit[it.sourceId]?.takeIf { uid -> uid.isNotEmpty() } }
                    .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                val local = viaVisits?.let { repo.pointByUid(it) } ?: repo.pointByUid(pointUid(pointId, firstStart))
                if (local != null) {
                    target = local.uid
                    // Se incluye tal como está aquí (una sola vez): el plan lo verá idéntico y las
                    // visitas nuevas se le asocian
                    if (mirrored.add(local.uid)) {
                        pointsAlreadyHere++
                        unlabeled.add(
                            ProjectPackage.PkgPoint(
                                uid = local.uid, sourceId = local.id, label = local.label, reference = local.reference,
                                sector = local.sector, floor = local.floor, lat = local.lat, lon = local.lon,
                                archived = local.archived, createdMs = local.createdMs, modifiedMs = local.modifiedMs,
                            )
                        )
                    }
                } else {
                    val newest = group.maxWith(NEWEST_LAST)
                    val located = group.filter { it.lat != null && it.lon != null }
                    val where = located.filter { it.origin == LocationOrigin.PLAN }.maxWithOrNull(NEWEST_LAST)
                        ?: located.maxWithOrNull(NEWEST_LAST)
                    if (where != null) {
                        target = pointUid(pointId, firstStart)
                        // Se conserva la etiqueta de 3.1 (P03 para el punto 3) si está libre en este teléfono
                        val label = VisitRules.formatLabel(pointId.toInt()).takeIf {
                            pointId in 1..99_999 && it !in takenLabels && repo.pointWithLabel(it) == null
                        }
                        label?.let { takenLabels.add(it) }
                        val point = ProjectPackage.PkgPoint(
                            uid = target, sourceId = pointId, label = label, reference = newest.reference,
                            sector = newest.sector, floor = newest.floor, lat = where.lat!!, lon = where.lon!!,
                            archived = false, createdMs = firstStart, modifiedMs = newest.endMs ?: newest.startMs,
                        )
                        // Primero los que conservan su etiqueta: así la numeración automática no la ocupa
                        if (label != null) labeled.add(point) else unlabeled.add(point)
                    }
                }
            }
            for (v in pending) newVisits.add(v.toPkg(target))
        }

        // Orden de 3.1 (número de punto y de visita): los números locales nuevos siguen el mismo orden
        val parsed = ProjectPackage.Parsed(
            formatVersion = 0,
            appVersion = "",
            exportedMs = null,
            deviceUid = null,
            points = labeled.sortedBy { it.sourceId } + unlabeled.sortedBy { it.sourceId },
            visits = newVisits.sortedBy { it.sourceId },
            sectorsGeoJson = sectors,
        )
        return Conversion(
            parsed = parsed,
            visitsInFile = visits.size,
            visitsAlreadyHere = localPointOfVisit.size,
            pointsInFile = groups.keys.count { it != null },
            pointsAlreadyHere = pointsAlreadyHere,
        )
    }

    /** uid del punto de la visita local equivalente ("" si no tiene punto), o null si no está. */
    private fun findLocalVisit(repo: SurveyRepository, v: LegacyVisit): String? {
        repo.db.query("SELECT v.id, p.uid p_uid FROM visitas v LEFT JOIN puntos p ON p.id=v.punto WHERE v.uid=?", v.uid)
            .firstOrNull()?.let { return it.str("p_uid").orEmpty() }
        val start = v.startMs ?: return null
        return repo.db.query(
            "SELECT v.fin fin, v.ssid ssid, v.lat lat, v.lon lon, p.uid p_uid FROM visitas v LEFT JOIN puntos p ON p.id=v.punto WHERE v.inicio=?",
            start,
        ).firstOrNull { r ->
            r.long("fin") == v.endMs && r.text("ssid") == v.ssid && same(r.double("lat"), v.lat) && same(r.double("lon"), v.lon)
        }?.let { it.str("p_uid").orEmpty() }
    }

    private fun same(a: Double?, b: Double?): Boolean =
        (a == null && b == null) || (a != null && b != null && PointsGeoJson.sameCoordinate(a, b))

    private fun LegacyVisit.toPkg(pointUid: String?): ProjectPackage.PkgVisit = ProjectPackage.PkgVisit(
        uid = uid, sourceId = sourceId, pointUid = pointUid?.takeIf { it.isNotEmpty() }, startMs = startMs, endMs = endMs,
        ssid = ssid, goal = goal, lat = lat, lon = lon, origin = origin, accuracyM = accuracyM, state = state,
        reference = reference, sector = sector, floor = floor, requests = 0, rejected = 0, noNewReadings = 0, note = null,
        scans = scans, events = emptyList(),
    )

    /** Quita la protección contra fórmulas que la exportación CSV agrega a los textos (='… → =…). */
    internal fun plain(cell: String): String =
        if (cell.length >= 2 && cell[0] == '\'' && cell[1] in "=+-@\t\r") cell.substring(1) else cell
}
