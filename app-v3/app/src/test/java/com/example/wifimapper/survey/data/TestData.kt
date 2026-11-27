package com.example.wifimapper.survey.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Datos de prueba compartidos por las pruebas de la capa de datos. */
object TestData {

    const val T0 = 1_764_000_000_000L // 24/11/2025, solo como referencia fija

    /** Reloj controlable: cada lectura avanza un segundo. */
    class Clock(var now: Long = T0) {
        fun tick(): Long {
            now += 1_000
            return now
        }
    }

    /** UUID deterministas para que las pruebas sean reproducibles. */
    class Uids(private val prefix: String) {
        private var n = 0
        fun next(): String {
            n++
            return String.format("%s-0000-4000-8000-%012d", prefix, n)
        }
    }

    /** Base vacía con el esquema actual. */
    fun freshRepo(prefix: String = "aaaaaaaa", clock: Clock = Clock()): SurveyRepository {
        val db = JdbcSql.memory()
        val uids = Uids(prefix)
        SurveySchema.create(db, clock.now, uids::next)
        return SurveyRepository(db, clock::tick, uids::next)
    }

    /** Esquema exacto de WiFiMapper 3.1 (versión 1) con datos de una jornada de campo. */
    fun createVersion1(db: Sql) {
        db.exec("CREATE TABLE puntos(id INTEGER PRIMARY KEY, referencia TEXT, sector TEXT, piso TEXT, lat REAL, lon REAL)")
        db.exec(
            """CREATE TABLE visitas(id INTEGER PRIMARY KEY, punto INTEGER, inicio INTEGER, fin INTEGER,
            ssid TEXT, meta INTEGER, lat REAL, lon REAL, origen TEXT, precision REAL, estado TEXT,
            referencia TEXT, sector TEXT, piso TEXT)"""
        )
        db.exec("CREATE TABLE escaneos(id INTEGER PRIMARY KEY, visita INTEGER, fecha INTEGER)")
        db.exec("CREATE TABLE detecciones(escaneo INTEGER, bssid TEXT, rssi INTEGER, frecuencia INTEGER, canal INTEGER)")

        db.exec("INSERT INTO puntos VALUES(1,'Puerta principal','Administración','Exterior',-15.8241,-70.0158)")
        db.exec("INSERT INTO puntos VALUES(2,'Biblioteca central, hall','Biblioteca','Piso 1',-15.8250,-70.0170)")
        db.exec("INSERT INTO puntos VALUES(3,'Comedor universitario','Bienestar','Exterior',-15.8262,-70.0181)")
        db.exec("INSERT INTO puntos VALUES(4,'=Laboratorio \"A\"','Ingenierías','Piso 2',-15.8270,-70.0190)")

        // Visita 1: detectada, ubicación GPS
        db.exec(
            "INSERT INTO visitas VALUES(1,1,?,?,'UNAP WIFI',3,-15.82412,-70.01581,'gps',6.0,'Detectada','Puerta principal','Administración','Exterior')",
            T0, T0 + 90_000,
        )
        db.exec("INSERT INTO escaneos VALUES(1,1,?)", T0 + 5_000)
        db.exec("INSERT INTO escaneos VALUES(2,1,?)", T0 + 35_000)
        db.exec("INSERT INTO escaneos VALUES(3,1,?)", T0 + 65_000)
        db.exec("INSERT INTO detecciones VALUES(1,'aa:bb:cc:00:00:01',-63,2437,6)")
        db.exec("INSERT INTO detecciones VALUES(1,'aa:bb:cc:00:00:02',-70,5180,36)")
        db.exec("INSERT INTO detecciones VALUES(2,'aa:bb:cc:00:00:01',-66,2437,6)")
        // Visita 2: completa sin detección, ubicación del plano
        db.exec(
            "INSERT INTO visitas VALUES(2,2,?,?,'UNAP WIFI',3,-15.8250,-70.0170,'plano',NULL,'No detectada','Biblioteca central, hall','Biblioteca','Piso 1')",
            T0 + 200_000, T0 + 290_000,
        )
        db.exec("INSERT INTO escaneos VALUES(4,2,?)", T0 + 205_000)
        db.exec("INSERT INTO escaneos VALUES(5,2,?)", T0 + 235_000)
        db.exec("INSERT INTO escaneos VALUES(6,2,?)", T0 + 265_000)
        // Visita 3: incompleta con una detección
        db.exec(
            "INSERT INTO visitas VALUES(3,3,?,?,'UNAP WIFI',3,-15.82621,-70.01812,'gps',8.5,'Incompleta','Comedor universitario','Bienestar','Exterior')",
            T0 + 400_000, T0 + 430_000,
        )
        db.exec("INSERT INTO escaneos VALUES(7,3,?)", T0 + 405_000)
        db.exec("INSERT INTO detecciones VALUES(7,'aa:bb:cc:00:00:09',-80,2412,1)")
        // Punto 4 queda pendiente (sin visitas)
    }

    /**
     * Recorrido de prueba creado con las mismas funciones que usa la app:
     * P01 detectada (GPS), P02 no detectada (plano), P03 incompleta, P04 pendiente,
     * P05 archivado con una visita detectada.
     */
    fun survey(repo: SurveyRepository): Map<String, Long> {
        val p1 = repo.createPoint("Puerta principal", "Administración", "Exterior", -15.8241, -70.0158)
        val p2 = repo.createPoint("Biblioteca, hall \"central\"", "Biblioteca", "Piso 1", -15.8250, -70.0170)
        val p3 = repo.createPoint("Comedor", "Bienestar", "Exterior", -15.8262, -70.0181)
        val p4 = repo.createPoint("Laboratorio de redes", "Ingenierías", "Piso 2", -15.8270, -70.0190)
        val p5 = repo.createPoint("Antiguo módulo", "Ingenierías", "Exterior", -15.8280, -70.0200)

        measure(repo, p1, LocationOrigin.GPS, -15.82412, -70.01581, 6.0, listOf(listOf(-63, -70), listOf(-66), emptyList()), goal = 3)
        measure(repo, p2, LocationOrigin.PLAN, -15.8250, -70.0170, null, listOf(emptyList(), emptyList(), emptyList()), goal = 3)
        measure(repo, p3, LocationOrigin.GPS, -15.82621, -70.01812, 8.5, listOf(listOf(-80)), goal = 3, rejectFirst = true)
        measure(repo, p5, LocationOrigin.GPS, -15.82801, -70.02001, 4.0, listOf(listOf(-58)), goal = 1)
        repo.archivePoint(p5)
        return mapOf("P01" to p1, "P02" to p2, "P03" to p3, "P04" to p4, "P05" to p5)
    }

    /** Simula una visita: cada lista interna es un escaneo válido con los RSSI del SSID objetivo. */
    fun measure(
        repo: SurveyRepository,
        pointId: Long,
        origin: String,
        lat: Double,
        lon: Double,
        accuracy: Double?,
        scans: List<List<Int>>,
        goal: Int,
        ssid: String = "UNAP WIFI",
        rejectFirst: Boolean = false,
    ): Long {
        val visit = repo.startVisit(pointId, ssid, goal, lat, lon, origin, accuracy)
        if (rejectFirst) repo.recordRequest(visit, accepted = false)
        scans.forEachIndexed { i, rssis ->
            repo.recordRequest(visit, accepted = true)
            val other = ScanSample("Otra red", "11:22:33:44:55:%02x".format(i), -75, 2462, 1_000L + i)
            val matches = rssis.mapIndexed { j, r -> ScanSample(ssid, "aa:bb:cc:dd:%02x:%02x".format(i, j), r, 2437, 1_000L + i) }
            repo.recordValidScan(visit, ScanEvaluation(listOf(other) + matches, matches), ssid, goal)
        }
        repo.finishVisit(visit, if (scans.size >= goal) VisitNote.GOAL_REACHED else VisitNote.ENDED_BY_USER)
        return visit
    }

    fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes()
            }
        }
        return out
    }

    fun zip(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(java.util.zip.ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Volcado completo de la base para comprobar que una operación fallida no cambió nada. */
    fun snapshot(db: Sql): String = buildString {
        for (table in listOf("puntos", "visitas", "escaneos", "detecciones", "eventos")) {
            append("## ").append(table).append('\n')
            for (r in db.query("SELECT * FROM $table ORDER BY rowid")) append(r.values.joinToString("|")).append('\n')
        }
    }

    class MemorySectors(var text: String? = null) : ProjectPackage.SectorsStore {
        var staged: String? = null
        var failOnCommit = false
        override fun read(): String? = text
        override fun stage(text: String) {
            staged = text
        }
        override fun commitStaged() {
            if (failOnCommit) throw java.io.IOException("Fallo simulado al guardar sectores")
            text = staged
            staged = null
        }
        override fun discardStaged() {
            staged = null
        }
    }

    const val SECTORS = """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"nombre":"Biblioteca","piso":"Piso 1"},
        "geometry":{"type":"Polygon","coordinates":[[[-70.0175,-15.8255],[-70.0165,-15.8255],[-70.0165,-15.8245],[-70.0175,-15.8245],[-70.0175,-15.8255]]]}}]}"""
}
