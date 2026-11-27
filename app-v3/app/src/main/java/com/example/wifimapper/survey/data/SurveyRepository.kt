package com.example.wifimapper.survey.data

import com.example.wifimapper.util.WifiUtils
import java.util.Calendar

/**
 * Operaciones sobre campus.db: puntos del recorrido, visitas, escaneos y su actividad.
 * No depende de Android: recibe un [Sql].
 */
class SurveyRepository(
    val db: Sql,
    private val clock: () -> Long = System::currentTimeMillis,
    private val uuid: () -> String = SurveySchema::newUid,
) {

    data class ScanCounts(val valid: Int, val detected: Int)

    data class Totals(
        val points: Int,
        val archivedPoints: Int,
        val visits: Int,
        val scans: Int,
        val detections: Int,
    )

    /** Un día con visitas (para el filtro de fecha de Resultados). */
    data class VisitDay(val startMs: Long, val endMs: Long, val visits: Int)

    // ------------------------------------------------------------------ puntos

    fun point(id: Long): SurveyPoint? =
        db.query("SELECT $POINT_COLUMNS FROM puntos WHERE id=?", id).firstOrNull()?.let(::toPoint)

    fun pointByUid(uid: String): SurveyPoint? =
        db.query("SELECT $POINT_COLUMNS FROM puntos WHERE uid=?", uid).firstOrNull()?.let(::toPoint)

    fun points(includeArchived: Boolean = true): List<SurveyPoint> {
        val where = if (includeArchived) "" else "WHERE archivado=0"
        return db.query("SELECT $POINT_COLUMNS FROM puntos $where ORDER BY id").map(::toPoint)
    }

    /**
     * Puntos con el resumen de su historial. El estado sale de la visita más reciente del [ssid]
     * indicado (o de cualquier red si es nulo). El total de visitas cuenta todas las redes.
     */
    fun pointSummaries(archived: Boolean, ssid: String? = null): List<PointSummary> {
        val ssidClause = if (ssid != null) "AND v2.ssid=?" else ""
        val args = ArrayList<Any?>()
        if (ssid != null) args.add(ssid)
        args.add(if (archived) 1 else 0)
        val rows = db.query(
            """SELECT p.id,p.uid,p.etiqueta,p.referencia,p.sector,p.piso,p.lat,p.lon,p.archivado,p.creado,p.modificado,
                (SELECT count(*) FROM visitas v WHERE v.punto=p.id) n_visitas,
                lv.id ultima_id, lv.estado ultimo_estado, lv.inicio ultimo_inicio, lv.ssid ultimo_ssid,
                (SELECT max(d.rssi) FROM escaneos e JOIN detecciones d ON d.escaneo=e.id WHERE e.visita=lv.id) ultimo_rssi
               FROM puntos p LEFT JOIN visitas lv ON lv.id=(SELECT v2.id FROM visitas v2
                   WHERE v2.punto=p.id AND coalesce(v2.estado,'')<>'En curso' $ssidClause
                   ORDER BY v2.inicio DESC, v2.id DESC LIMIT 1)
               WHERE p.archivado=?
               ORDER BY p.id""",
            *args.toTypedArray(),
        )
        return rows.map { r ->
            PointSummary(
                point = toPoint(r),
                visits = r.int("n_visitas") ?: 0,
                lastState = r.str("ultimo_estado")?.takeIf { r.long("ultima_id") != null },
                lastRssi = r.int("ultimo_rssi"),
                lastVisitMs = r.long("ultimo_inicio"),
                lastSsid = r.str("ultimo_ssid"),
            )
        }
    }

    fun pointSummary(id: Long, ssid: String? = null): PointSummary? {
        val p = point(id) ?: return null
        return pointSummaries(p.archived, ssid).firstOrNull { it.point.id == id }
    }

    fun createPoint(
        reference: String,
        sector: String,
        floor: String,
        lat: Double,
        lon: Double,
        label: String? = null,
    ): Long = db.transaction {
        val now = clock()
        val finalLabel = label?.trim()?.takeIf { it.isNotEmpty() } ?: nextLabel()
        val id = db.insert(
            "INSERT INTO puntos(uid,etiqueta,referencia,sector,piso,lat,lon,archivado,creado,modificado) VALUES(?,?,?,?,?,?,?,0,?,?)",
            uuid(), finalLabel, reference.trim(), sector.trim(), floor.trim(), lat, lon, now, now,
        )
        rememberLabel(finalLabel)
        id
    }

    /** Cambia los datos planificados del punto. Las visitas conservan sus propias coordenadas y datos. */
    fun updatePoint(id: Long, label: String, reference: String, sector: String, floor: String, lat: Double, lon: Double) {
        db.transaction {
            val finalLabel = label.trim().ifEmpty { point(id)?.label ?: nextLabel() }
            db.exec(
                "UPDATE puntos SET etiqueta=?,referencia=?,sector=?,piso=?,lat=?,lon=?,modificado=? WHERE id=?",
                finalLabel, reference.trim(), sector.trim(), floor.trim(), lat, lon, clock(), id,
            )
            rememberLabel(finalLabel)
        }
    }

    fun visitCount(pointId: Long): Int =
        db.query("SELECT count(*) n FROM visitas WHERE punto=?", pointId).first().int("n") ?: 0

    /** Elimina un punto sin visitas. Si tiene visitas lanza [IllegalStateException]: hay que archivarlo. */
    fun deletePoint(id: Long) {
        db.transaction {
            check(visitCount(id) == 0) { "El punto tiene visitas: archívalo para conservar su historial" }
            db.exec("DELETE FROM puntos WHERE id=?", id)
        }
    }

    fun archivePoint(id: Long) = db.exec("UPDATE puntos SET archivado=1,modificado=? WHERE id=?", clock(), id)

    fun restorePoint(id: Long) = db.exec("UPDATE puntos SET archivado=0,modificado=? WHERE id=?", clock(), id)

    /** Otro punto (activo o archivado) que ya usa esta etiqueta. */
    fun pointWithLabel(label: String, exceptId: Long? = null): SurveyPoint? =
        db.query("SELECT $POINT_COLUMNS FROM puntos WHERE lower(trim(etiqueta))=lower(?) ORDER BY id", label.trim())
            .map(::toPoint)
            .firstOrNull { it.id != exceptId }

    /** Siguiente etiqueta libre (P01, P02…). Nunca reutiliza un número ya asignado en este teléfono. */
    fun nextLabel(): String {
        val fromLabels = db.query("SELECT etiqueta FROM puntos").mapNotNull { VisitRules.labelNumber(it.str("etiqueta")) }.maxOrNull() ?: 0
        val maxId = db.query("SELECT coalesce(max(id),0) m FROM puntos").first().long("m")?.toInt() ?: 0
        val stored = metaValue(META_LAST_LABEL)?.toIntOrNull() ?: 0
        return VisitRules.formatLabel(maxOf(fromLabels, maxId, stored) + 1)
    }

    internal fun rememberLabel(label: String) {
        val n = VisitRules.labelNumber(label) ?: return
        val stored = metaValue(META_LAST_LABEL)?.toIntOrNull() ?: 0
        if (n > stored) setMeta(META_LAST_LABEL, n.toString())
    }

    /** Pisos de los puntos activos (para el filtro del mapa). */
    fun floors(): List<String> =
        db.query("SELECT DISTINCT piso FROM puntos WHERE archivado=0 AND piso IS NOT NULL AND trim(piso)<>'' ORDER BY piso COLLATE NOCASE")
            .map { it.text("piso") }

    // ------------------------------------------------------------------ visitas

    fun startVisit(
        pointId: Long,
        ssid: String,
        goal: Int,
        lat: Double,
        lon: Double,
        origin: String,
        accuracyM: Double?,
    ): Long = db.transaction {
        val p = point(pointId) ?: throw IllegalArgumentException("El punto ya no existe")
        val now = clock()
        val id = db.insert(
            """INSERT INTO visitas(uid,punto,inicio,ssid,meta,lat,lon,origen,precision,estado,referencia,sector,piso,
                solicitudes,rechazadas,sin_lecturas) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,0,0,0)""",
            uuid(), pointId, now, ssid, goal, lat, lon, origin, accuracyM, VisitState.IN_PROGRESS,
            p.reference, p.sector, p.floor,
        )
        val where = if (origin == LocationOrigin.GPS) {
            "GPS" + (accuracyM?.let { " ±${Math.round(it)} m" } ?: "")
        } else {
            "punto del plano"
        }
        addEvent(id, now, EventType.START, "Visita iniciada en ${p.label} · red $ssid · meta $goal · ubicación: $where")
        id
    }

    fun recordRequest(visitId: Long, accepted: Boolean) {
        db.transaction {
            db.exec(
                "UPDATE visitas SET solicitudes=solicitudes+1,rechazadas=rechazadas+? WHERE id=?",
                if (accepted) 0 else 1, visitId,
            )
            if (accepted) {
                addEvent(visitId, clock(), EventType.REQUEST_ACCEPTED, "Android aceptó la solicitud de escaneo")
            } else {
                addEvent(visitId, clock(), EventType.REQUEST_REJECTED, "Android rechazó la solicitud de escaneo")
            }
        }
    }

    fun recordResultsNotUpdated(visitId: Long) {
        db.transaction {
            db.exec("UPDATE visitas SET sin_lecturas=sin_lecturas+1 WHERE id=?", visitId)
            addEvent(
                visitId, clock(), EventType.RESULTS_NOT_UPDATED,
                "Android avisó que los resultados no se actualizaron; no se registraron lecturas",
            )
        }
    }

    fun recordNoNewReadings(visitId: Long, received: Int) {
        db.transaction {
            db.exec("UPDATE visitas SET sin_lecturas=sin_lecturas+1 WHERE id=?", visitId)
            addEvent(
                visitId, clock(), EventType.NO_NEW_READINGS,
                "Llegaron $received resultados, pero ninguno era una lectura nueva; no cuenta como escaneo válido",
            )
        }
    }

    /** Guarda un escaneo válido con las detecciones del SSID objetivo. Devuelve los conteos actualizados. */
    fun recordValidScan(visitId: Long, evaluation: ScanEvaluation, target: String, goal: Int): ScanCounts =
        db.transaction {
            require(evaluation.isValid) { "Un escaneo sin lecturas nuevas no es válido" }
            val now = clock()
            val scanId = db.insert("INSERT INTO escaneos(visita,fecha) VALUES(?,?)", visitId, now)
            for (m in evaluation.matches) {
                db.exec(
                    "INSERT INTO detecciones(escaneo,bssid,rssi,frecuencia,canal) VALUES(?,?,?,?,?)",
                    scanId, m.bssid, m.level, m.frequency, WifiUtils.channelFor(m.frequency),
                )
            }
            val counts = scanCounts(visitId)
            val found = if (evaluation.matches.isEmpty()) {
                "$target no detectada"
            } else {
                "$target: ${evaluation.matches.size} BSSID, máx ${evaluation.bestRssi} dBm"
            }
            addEvent(
                visitId, now, EventType.VALID_SCAN,
                "Escaneo válido ${counts.valid} de $goal · ${evaluation.fresh.size} lecturas nuevas · $found",
            )
            counts
        }

    fun scanCounts(visitId: Long): ScanCounts {
        val r = db.query(
            """SELECT (SELECT count(*) FROM escaneos WHERE visita=?) validos,
               (SELECT count(DISTINCT e.id) FROM escaneos e JOIN detecciones d ON d.escaneo=e.id WHERE e.visita=?) detectados""",
            visitId, visitId,
        ).first()
        return ScanCounts(r.int("validos") ?: 0, r.int("detectados") ?: 0)
    }

    /**
     * Cierra la visita. El estado sale de los escaneos guardados: sin escaneos válidos o sin
     * alcanzar la meta queda Incompleta; con la meta, Detectada o No detectada.
     */
    fun finishVisit(visitId: Long, note: String): String? = db.transaction {
        val v = visit(visitId) ?: return@transaction null
        if (v.state != VisitState.IN_PROGRESS) return@transaction v.state
        val counts = scanCounts(visitId)
        val state = VisitRules.finalState(counts.valid, counts.detected, v.goal)
        val now = clock()
        db.exec("UPDATE visitas SET fin=?,estado=?,nota=? WHERE id=?", now, state, note, visitId)
        addEvent(
            visitId, now, EventType.END,
            "Visita finalizada: $state · ${counts.valid} de ${v.goal} escaneos válidos · $note",
        )
        state
    }

    /** Visitas que quedaron «En curso» porque la app se cerró: pasan a su estado final (normalmente Incompleta). */
    fun recoverInterruptedVisits(exceptVisitId: Long? = null): Int = db.transaction {
        val open = db.query("SELECT id FROM visitas WHERE estado=?", VisitState.IN_PROGRESS)
            .mapNotNull { it.long("id") }
            .filter { it != exceptVisitId }
        for (id in open) {
            val v = visit(id) ?: continue
            val counts = scanCounts(id)
            val state = VisitRules.finalState(counts.valid, counts.detected, v.goal)
            val end = db.query("SELECT max(fecha) f FROM escaneos WHERE visita=?", id).first().long("f") ?: v.startMs
            db.exec("UPDATE visitas SET fin=?,estado=?,nota=? WHERE id=?", end, state, VisitNote.RECOVERED, id)
            addEvent(id, clock(), EventType.END, "Visita cerrada al abrir la app: $state · ${counts.valid} de ${v.goal} escaneos válidos · ${VisitNote.RECOVERED}")
        }
        open.size
    }

    fun visit(id: Long): VisitRecord? =
        db.query("SELECT $VISIT_COLUMNS FROM visitas v WHERE v.id=?", id).firstOrNull()?.let(::toVisit)

    fun visitSummaries(filter: VisitFilter = VisitFilter()): List<VisitSummary> = visitSummaries(filter, null)

    private fun visitSummaries(filter: VisitFilter, onlyId: Long?): List<VisitSummary> {
        val where = StringBuilder("WHERE 1=1")
        val args = ArrayList<Any?>()
        onlyId?.let { where.append(" AND v.id=?"); args.add(it) }
        filter.sector?.let { where.append(" AND coalesce(v.sector,'')=?"); args.add(it) }
        filter.ssid?.let { where.append(" AND coalesce(v.ssid,'')=?"); args.add(it) }
        filter.state?.let { where.append(" AND coalesce(v.estado,'')=?"); args.add(it) }
        filter.fromMs?.let { where.append(" AND v.inicio>=?"); args.add(it) }
        filter.toMs?.let { where.append(" AND v.inicio<?"); args.add(it) }
        val rows = db.query(
            """SELECT $VISIT_COLUMNS, p.etiqueta p_etiqueta, p.archivado p_archivado,
                (SELECT count(*) FROM escaneos e WHERE e.visita=v.id) n_validos,
                (SELECT count(DISTINCT e.id) FROM escaneos e JOIN detecciones d ON d.escaneo=e.id WHERE e.visita=v.id) n_detectados,
                (SELECT max(d.rssi) FROM escaneos e JOIN detecciones d ON d.escaneo=e.id WHERE e.visita=v.id) rssi_max
               FROM visitas v LEFT JOIN puntos p ON p.id=v.punto
               $where
               ORDER BY coalesce(v.inicio,0) DESC, v.id DESC""",
            *args.toTypedArray(),
        )
        val medians = scanPeaksByVisit()
        return rows.map { r ->
            val v = toVisit(r)
            VisitSummary(
                visit = v,
                pointLabel = r.str("p_etiqueta"),
                pointArchived = (r.long("p_archivado") ?: 0L) == 1L,
                validScans = r.int("n_validos") ?: 0,
                detectedScans = r.int("n_detectados") ?: 0,
                rssiMax = r.int("rssi_max"),
                rssiMedian = VisitRules.median(medians[v.id].orEmpty()),
            )
        }
    }

    fun visitSummary(id: Long): VisitSummary? = visitSummaries(VisitFilter(), id).firstOrNull()

    /** Máximo RSSI de cada escaneo con detección, agrupado por visita (para la mediana). */
    fun scanPeaksByVisit(): Map<Long, List<Int>> {
        val map = HashMap<Long, MutableList<Int>>()
        db.query(
            "SELECT e.visita visita, max(d.rssi) m FROM escaneos e JOIN detecciones d ON d.escaneo=e.id GROUP BY e.id"
        ).forEach { r ->
            val visit = r.long("visita") ?: return@forEach
            val m = r.int("m") ?: return@forEach
            map.getOrPut(visit) { ArrayList() }.add(m)
        }
        return map
    }

    /** Visita más reciente (terminada) de un punto, opcionalmente de un SSID concreto. */
    fun latestVisit(pointId: Long, ssid: String? = null): VisitSummary? {
        val ids = if (ssid != null) {
            db.query(
                "SELECT id FROM visitas WHERE punto=? AND ssid=? AND estado<>'En curso' ORDER BY inicio DESC, id DESC LIMIT 1",
                pointId, ssid,
            )
        } else {
            db.query(
                "SELECT id FROM visitas WHERE punto=? AND estado<>'En curso' ORDER BY inicio DESC, id DESC LIMIT 1",
                pointId,
            )
        }
        val id = ids.firstOrNull()?.long("id") ?: return null
        return visitSummary(id)
    }

    fun visitEvents(visitId: Long): List<VisitEvent> =
        db.query("SELECT id,visita,fecha,tipo,detalle FROM eventos WHERE visita=? ORDER BY fecha, id", visitId).map {
            VisitEvent(
                id = it.long("id") ?: 0L,
                visitId = it.long("visita") ?: visitId,
                timeMs = it.long("fecha") ?: 0L,
                type = it.text("tipo"),
                detail = it.text("detalle"),
            )
        }

    fun visitScans(visitId: Long): List<ScanWithDetections> {
        val scans = db.query("SELECT id,fecha FROM escaneos WHERE visita=? ORDER BY coalesce(fecha,0), id", visitId)
        return scans.map { s ->
            val sid = s.long("id") ?: 0L
            val detections = db.query(
                "SELECT bssid,rssi,frecuencia,canal FROM detecciones WHERE escaneo=? ORDER BY bssid", sid
            ).map { d -> Detection(d.text("bssid"), d.int("rssi"), d.int("frecuencia"), d.int("canal")) }
            ScanWithDetections(sid, s.long("fecha"), detections)
        }
    }

    fun distinctSsids(): List<String> =
        db.query("SELECT DISTINCT ssid FROM visitas WHERE ssid IS NOT NULL AND ssid<>'' ORDER BY ssid COLLATE NOCASE")
            .map { it.text("ssid") }

    fun distinctSectors(): List<String> =
        db.query("SELECT DISTINCT sector FROM visitas WHERE sector IS NOT NULL AND trim(sector)<>'' ORDER BY sector COLLATE NOCASE")
            .map { it.text("sector") }

    /** Días (hora local del teléfono) en los que hay visitas, del más reciente al más antiguo. */
    fun visitDays(): List<VisitDay> {
        val counts = LinkedHashMap<Long, Int>()
        db.query("SELECT inicio FROM visitas WHERE inicio IS NOT NULL ORDER BY inicio DESC").forEach { r ->
            val start = startOfDay(r.long("inicio") ?: return@forEach)
            counts[start] = (counts[start] ?: 0) + 1
        }
        return counts.map { (start, n) -> VisitDay(start, endOfDay(start), n) }
    }

    fun totals(): Totals {
        val r = db.query(
            """SELECT (SELECT count(*) FROM puntos) puntos,
                (SELECT count(*) FROM puntos WHERE archivado=1) archivados,
                (SELECT count(*) FROM visitas) visitas,
                (SELECT count(*) FROM escaneos) escaneos,
                (SELECT count(*) FROM detecciones) detecciones"""
        ).first()
        return Totals(
            points = r.int("puntos") ?: 0,
            archivedPoints = r.int("archivados") ?: 0,
            visits = r.int("visitas") ?: 0,
            scans = r.int("escaneos") ?: 0,
            detections = r.int("detecciones") ?: 0,
        )
    }

    /** Completa uid y etiquetas que falten (filas creadas por otras herramientas o versiones). */
    fun ensureIdentity() {
        db.transaction {
            SurveySchema.fillPointIdentity(db, uuid)
            for (r in db.query("SELECT id FROM visitas WHERE uid IS NULL OR uid=''")) {
                db.exec("UPDATE visitas SET uid=? WHERE id=?", uuid(), r.long("id"))
            }
        }
    }

    fun deviceUid(): String = metaValue(META_DEVICE) ?: uuid().also { setMeta(META_DEVICE, it) }

    // ------------------------------------------------------------------ utilidades internas

    internal fun addEvent(visitId: Long, timeMs: Long, type: String, detail: String) {
        db.exec("INSERT INTO eventos(visita,fecha,tipo,detalle) VALUES(?,?,?,?)", visitId, timeMs, type, detail)
    }

    fun metaValue(key: String): String? =
        db.query("SELECT valor FROM meta WHERE clave=?", key).firstOrNull()?.str("valor")

    fun setMeta(key: String, value: String) =
        db.exec("INSERT OR REPLACE INTO meta(clave,valor) VALUES(?,?)", key, value)

    private fun startOfDay(ms: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = ms
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun endOfDay(start: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = start
        c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    companion object {
        const val POINT_COLUMNS = "id,uid,etiqueta,referencia,sector,piso,lat,lon,archivado,creado,modificado"
        const val VISIT_COLUMNS = "v.id,v.uid,v.punto,v.inicio,v.fin,v.ssid,v.meta,v.lat,v.lon,v.origen,v.precision," +
            "v.estado,v.referencia,v.sector,v.piso,v.solicitudes,v.rechazadas,v.sin_lecturas,v.nota"
        private const val META_LAST_LABEL = "ultima_etiqueta"
        private const val META_DEVICE = "dispositivo"

        fun toPoint(r: Row) = SurveyPoint(
            id = r.long("id") ?: 0L,
            uid = r.text("uid"),
            label = r.str("etiqueta")?.takeIf { it.isNotBlank() } ?: VisitRules.formatLabel((r.long("id") ?: 0L).toInt()),
            reference = r.text("referencia"),
            sector = r.text("sector"),
            floor = r.text("piso"),
            lat = r.double("lat") ?: 0.0,
            lon = r.double("lon") ?: 0.0,
            archived = (r.long("archivado") ?: 0L) == 1L,
            createdMs = r.long("creado"),
            modifiedMs = r.long("modificado"),
        )

        fun toVisit(r: Row) = VisitRecord(
            id = r.long("id") ?: 0L,
            uid = r.str("uid")?.takeIf { it.isNotBlank() },
            pointId = r.long("punto"),
            startMs = r.long("inicio"),
            endMs = r.long("fin"),
            ssid = r.text("ssid"),
            goal = r.int("meta") ?: 0,
            lat = r.double("lat"),
            lon = r.double("lon"),
            origin = r.text("origen"),
            accuracyM = r.double("precision"),
            state = r.text("estado"),
            reference = r.text("referencia"),
            sector = r.text("sector"),
            floor = r.text("piso"),
            requests = r.int("solicitudes") ?: 0,
            rejected = r.int("rechazadas") ?: 0,
            noNewReadings = r.int("sin_lecturas") ?: 0,
            note = r.str("nota"),
        )
    }
}
