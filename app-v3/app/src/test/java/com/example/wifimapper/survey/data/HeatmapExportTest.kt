package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class HeatmapExportTest {

    private fun tables(db: Sql, sectors: String? = null): Map<String, String> {
        val out = ByteArrayOutputStream()
        HeatmapExport.write(db, sectors, out)
        return TestData.unzip(out.toByteArray()).mapValues { String(it.value, Charsets.UTF_8) }
    }

    private fun csv(text: String): List<Map<String, String>> {
        val t = CsvTable.parse(text)
        return t.rows.map { r -> t.header.associateWith { t.value(r, it) } }
    }

    /** Misma comprobación que la prueba instrumentada de la versión 3.1. */
    @Test
    fun conservaFormatoDeLaVersionAnterior() {
        val db = JdbcSql.memory()
        SurveySchema.create(db)
        db.exec("INSERT INTO visitas(id,estado) VALUES(1,'Detectada'),(2,'No detectada')")
        db.exec("INSERT INTO escaneos VALUES(10,1,100),(20,2,200)")
        db.exec("INSERT INTO detecciones VALUES(10,'radio',-68,2412,1)")
        val t = tables(db)
        val rows = t.getValue("puntos_medidos.csv").lines()
        assertEquals(HeatmapExport.POINTS_HEADER.joinToString(","), rows[0])
        assertTrue(rows[1].endsWith("Detectada,1,1,-68,-68.0"))
        assertTrue(rows[2].endsWith("No detectada,1,0,,"))
        assertTrue(t.getValue("detecciones.csv").contains("10,radio,-68,2412,1"))
        assertTrue(t.getValue("escaneos.csv").contains("20,2,200"))
        assertFalse(t.containsKey("sectores.geojson"))
    }

    @Test
    fun relacionesYConteosCoinciden() {
        val repo = TestData.freshRepo()
        TestData.survey(repo)
        val t = tables(repo.db, TestData.SECTORS)
        assertEquals(TestData.SECTORS, t.getValue("sectores.geojson"))
        val points = csv(t.getValue("puntos_medidos.csv"))
        val scans = csv(t.getValue("escaneos.csv"))
        val detections = csv(t.getValue("detecciones.csv"))
        assertEquals(4, points.size) // una fila por visita, incluida la del punto archivado
        val scanIds = scans.map { it.getValue("escaneo_id") }.toSet()
        assertTrue(detections.all { it.getValue("escaneo_id") in scanIds })
        val visitIds = points.map { it.getValue("visita_id") }.toSet()
        assertTrue(scans.all { it.getValue("visita_id") in visitIds })
        for (p in points) {
            val own = scans.filter { it["visita_id"] == p["visita_id"] }
            assertEquals(own.size.toString(), p.getValue("escaneos_validos"))
            val withDetection = own.count { s -> detections.any { it["escaneo_id"] == s["escaneo_id"] } }
            assertEquals(withDetection.toString(), p.getValue("escaneos_con_deteccion"))
        }
        val notDetected = points.single { it["estado"] == "No detectada" }
        assertEquals("", notDetected.getValue("rssi_max_dbm"))
        assertEquals("", notDetected.getValue("rssi_mediana_dbm"))
        assertEquals("-15.825", notDetected.getValue("lat"))
        assertEquals("-70.017", notDetected.getValue("lon"))
        assertEquals("plano", notDetected.getValue("origen"))
        val detected = points.single { it["estado"] == "Detectada" && it["referencia"] == "Puerta principal" }
        assertEquals("-63", detected.getValue("rssi_max_dbm"))
        assertEquals("-64.5", detected.getValue("rssi_mediana_dbm"))
        assertEquals("6.0", detected.getValue("precision_gps_m"))
        // Texto con comillas se exporta entre comillas, como en 3.1
        assertTrue(t.getValue("puntos_medidos.csv").contains("\"Biblioteca, hall \"\"central\"\"\""))
    }

    @Test
    fun formatoDeRealesComoSqlite() {
        assertEquals("-15.8241234", HeatmapExport.sqliteReal(-15.8241234))
        assertEquals("6.0", HeatmapExport.sqliteReal(6.0))
        assertEquals("0.0001", HeatmapExport.sqliteReal(0.0001))
        assertEquals("1.0e-05", HeatmapExport.sqliteReal(0.00001))
        assertEquals("-15.824123456789", HeatmapExport.sqliteReal(-15.824123456789012))
        assertEquals("0.0", HeatmapExport.sqliteReal(0.0))
    }

    @Test
    fun realesIgualesQueSqlite() {
        val db = JdbcSql.memory()
        db.exec("CREATE TABLE t(x REAL)")
        for (v in listOf(-15.8241234, 6.0, 0.0001, -70.016012345678901, 3.25, 123456.789)) {
            db.exec("DELETE FROM t")
            db.exec("INSERT INTO t VALUES(?)", v)
            val sqliteText = db.query("SELECT CAST(x AS TEXT) s FROM t").first().text("s")
            assertEquals(sqliteText, HeatmapExport.sqliteReal(v))
        }
    }
}
