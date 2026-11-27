package com.example.wifimapper.survey.data

import java.util.UUID

/**
 * Esquema de campus.db.
 *
 * Versión 1 (WiFiMapper 3.1): puntos, visitas, escaneos y detecciones.
 * Versión 2 (3.2): agrega columnas, nunca borra ni renombra. Las tablas escaneos y detecciones
 * quedan iguales, así los scripts y exportaciones anteriores siguen funcionando.
 *  - puntos: uid global, etiqueta visible, archivado, fechas de creación y modificación;
 *  - visitas: uid global y contadores de diagnóstico (solicitudes, rechazadas, sin_lecturas, nota);
 *  - eventos: actividad de cada visita;
 *  - meta: identificador del teléfono y última etiqueta asignada.
 */
object SurveySchema {

    const val VERSION = 2

    private val CREATE_V1 = listOf(
        "CREATE TABLE puntos(id INTEGER PRIMARY KEY, referencia TEXT, sector TEXT, piso TEXT, lat REAL, lon REAL)",
        """CREATE TABLE visitas(id INTEGER PRIMARY KEY, punto INTEGER, inicio INTEGER, fin INTEGER,
            ssid TEXT, meta INTEGER, lat REAL, lon REAL, origen TEXT, precision REAL, estado TEXT,
            referencia TEXT, sector TEXT, piso TEXT)""",
        "CREATE TABLE escaneos(id INTEGER PRIMARY KEY, visita INTEGER, fecha INTEGER)",
        "CREATE TABLE detecciones(escaneo INTEGER, bssid TEXT, rssi INTEGER, frecuencia INTEGER, canal INTEGER)",
    )

    /** Instalación nueva: crea el esquema 1 y lo actualiza, igual que una instalación previa. */
    fun create(db: Sql, nowMs: Long = System.currentTimeMillis(), uuid: () -> String = ::newUid) {
        CREATE_V1.forEach { db.exec(it) }
        migrate(db, 1, VERSION, nowMs, uuid)
    }

    fun migrate(db: Sql, from: Int, to: Int, nowMs: Long = System.currentTimeMillis(), uuid: () -> String = ::newUid) {
        if (from < 2 && to >= 2) upgradeTo2(db, nowMs, uuid)
    }

    private fun upgradeTo2(db: Sql, nowMs: Long, uuid: () -> String) {
        addColumn(db, "puntos", "uid", "TEXT")
        addColumn(db, "puntos", "etiqueta", "TEXT")
        addColumn(db, "puntos", "archivado", "INTEGER NOT NULL DEFAULT 0")
        addColumn(db, "puntos", "creado", "INTEGER")
        addColumn(db, "puntos", "modificado", "INTEGER")
        addColumn(db, "visitas", "uid", "TEXT")
        addColumn(db, "visitas", "solicitudes", "INTEGER NOT NULL DEFAULT 0")
        addColumn(db, "visitas", "rechazadas", "INTEGER NOT NULL DEFAULT 0")
        addColumn(db, "visitas", "sin_lecturas", "INTEGER NOT NULL DEFAULT 0")
        addColumn(db, "visitas", "nota", "TEXT")
        db.exec("CREATE TABLE IF NOT EXISTS eventos(id INTEGER PRIMARY KEY, visita INTEGER, fecha INTEGER, tipo TEXT, detalle TEXT)")
        db.exec("CREATE TABLE IF NOT EXISTS meta(clave TEXT PRIMARY KEY, valor TEXT)")

        // Visitas que apuntan a un punto inexistente: se recrea el punto (archivado) con los datos
        // guardados en la visita para no perder la relación del historial.
        val orphans = db.query(
            "SELECT DISTINCT punto FROM visitas WHERE punto IS NOT NULL AND punto NOT IN (SELECT id FROM puntos)"
        )
        for (o in orphans) {
            val pointId = o.long("punto") ?: continue
            val last = db.query(
                "SELECT referencia,sector,piso,lat,lon FROM visitas WHERE punto=? ORDER BY id DESC LIMIT 1", pointId
            ).firstOrNull() ?: continue
            db.exec(
                "INSERT INTO puntos(id,referencia,sector,piso,lat,lon,archivado,creado,modificado) VALUES(?,?,?,?,?,?,1,?,?)",
                pointId, last.text("referencia"), last.text("sector"), last.text("piso"),
                last.double("lat") ?: 0.0, last.double("lon") ?: 0.0, nowMs, nowMs,
            )
        }

        // Lo guardado por 3.1 recibe identificadores estables (los mismos que al recuperar su
        // exportación en otro teléfono, ver Legacy31). Los puntos sin visitas reciben uno aleatorio.
        for (r in db.query("SELECT id, inicio, punto FROM visitas WHERE uid IS NULL OR uid=''")) {
            val id = r.long("id") ?: continue
            db.exec("UPDATE visitas SET uid=? WHERE id=?", Legacy31.visitUid(id, r.long("inicio"), r.long("punto")), id)
        }
        val legacyPoints = db.query(
            """SELECT p.id id, min(v.inicio) primero FROM puntos p JOIN visitas v ON v.punto=p.id
               WHERE p.uid IS NULL OR p.uid='' GROUP BY p.id"""
        )
        for (r in legacyPoints) {
            val id = r.long("id") ?: continue
            db.exec("UPDATE puntos SET uid=? WHERE id=?", Legacy31.pointUid(id, r.long("primero")), id)
        }
        fillPointIdentity(db, uuid)
        for (r in db.query("SELECT id FROM visitas WHERE uid IS NULL OR uid=''")) {
            db.exec("UPDATE visitas SET uid=? WHERE id=?", uuid(), r.long("id"))
        }
        if (db.query("SELECT valor FROM meta WHERE clave='dispositivo'").isEmpty()) {
            db.exec("INSERT INTO meta(clave,valor) VALUES('dispositivo',?)", uuid())
        }

        db.exec("CREATE UNIQUE INDEX IF NOT EXISTS puntos_uid ON puntos(uid)")
        db.exec("CREATE UNIQUE INDEX IF NOT EXISTS visitas_uid ON visitas(uid)")
        db.exec("CREATE INDEX IF NOT EXISTS visitas_punto ON visitas(punto)")
        db.exec("CREATE INDEX IF NOT EXISTS escaneos_visita ON escaneos(visita)")
        db.exec("CREATE INDEX IF NOT EXISTS detecciones_escaneo ON detecciones(escaneo)")
        db.exec("CREATE INDEX IF NOT EXISTS eventos_visita ON eventos(visita)")
    }

    /**
     * Completa uid y etiqueta de los puntos que no los tienen. La etiqueta de un punto de la
     * versión 3.1 sale de su número local (P3 pasa a mostrarse como P03).
     */
    fun fillPointIdentity(db: Sql, uuid: () -> String = ::newUid) {
        for (r in db.query("SELECT id FROM puntos WHERE uid IS NULL OR uid=''")) {
            db.exec("UPDATE puntos SET uid=? WHERE id=?", uuid(), r.long("id"))
        }
        db.exec("UPDATE puntos SET etiqueta=printf('P%02d',id) WHERE etiqueta IS NULL OR trim(etiqueta)=''")
    }

    fun newUid(): String = UUID.randomUUID().toString()

    private fun addColumn(db: Sql, table: String, column: String, type: String) {
        val exists = db.query("PRAGMA table_info($table)").any { it.text("name").equals(column, ignoreCase = true) }
        if (!exists) db.exec("ALTER TABLE $table ADD COLUMN $column $type")
    }
}
