package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Actualización desde WiFiMapper 3.1 (campus.db versión 1) con datos ya guardados. */
class SurveyMigrationTest {

    private fun heatmapTables(db: Sql): Map<String, String> {
        val out = ByteArrayOutputStream()
        HeatmapExport.write(db, null, out)
        return TestData.unzip(out.toByteArray()).mapValues { String(it.value, Charsets.UTF_8) }
    }

    @Test
    fun migracionConservaHistorialYExportacionAnterior() {
        val db = JdbcSql.memory()
        TestData.createVersion1(db)
        val before = heatmapTables(db)
        val pointsBefore = db.query("SELECT id,referencia,sector,piso,lat,lon FROM puntos ORDER BY id").map { it.values }
        val visitsBefore = db.query("SELECT * FROM visitas ORDER BY id").map { it.values }

        val uids = TestData.Uids("bbbbbbbb")
        SurveySchema.migrate(db, 1, SurveySchema.VERSION, TestData.T0, uids::next)

        // El mapa de calor sale idéntico byte a byte
        assertEquals(before, heatmapTables(db))
        // Datos originales intactos
        assertEquals(pointsBefore, db.query("SELECT id,referencia,sector,piso,lat,lon FROM puntos ORDER BY id").map { it.values })
        assertEquals(
            visitsBefore,
            db.query(
                "SELECT id,punto,inicio,fin,ssid,meta,lat,lon,origen,precision,estado,referencia,sector,piso FROM visitas ORDER BY id"
            ).map { it.values },
        )
        assertEquals(7L, db.query("SELECT count(*) n FROM escaneos").first().long("n"))
        assertEquals(4L, db.query("SELECT count(*) n FROM detecciones").first().long("n"))

        val repo = SurveyRepository(db)
        val points = repo.points()
        assertEquals(listOf("P01", "P02", "P03", "P04"), points.map { it.label })
        assertTrue(points.all { it.uid.isNotBlank() && !it.archived })
        assertEquals(4, points.map { it.uid }.toSet().size)
        val visitUids = db.query("SELECT uid FROM visitas").map { it.text("uid") }
        assertEquals(3, visitUids.toSet().size)
        assertTrue(visitUids.all { it.isNotBlank() })

        // Estados y resumen siguen igual
        val summaries = repo.pointSummaries(archived = false).associateBy { it.point.label }
        assertEquals(VisitState.DETECTED, summaries.getValue("P01").status)
        assertEquals(VisitState.NOT_DETECTED, summaries.getValue("P02").status)
        assertEquals(VisitState.INCOMPLETE, summaries.getValue("P03").status)
        assertEquals(VisitState.PENDING, summaries.getValue("P04").status)
        assertEquals(-63, summaries.getValue("P01").lastRssi)

        val visit1 = repo.visitSummaries().first { it.visit.id == 1L }
        assertEquals(3, visit1.validScans)
        assertEquals(2, visit1.detectedScans)
        assertEquals(-63, visit1.rssiMax)
        assertEquals(-64.5, visit1.rssiMedian!!, 0.0)

        // Una visita de 3.1 no tiene registro de solicitudes: contadores en cero, sin inventar datos
        assertEquals(0, visit1.visit.requests)
        assertTrue(repo.visitEvents(1).isEmpty())

        // La siguiente etiqueta continúa la numeración
        assertEquals("P05", repo.nextLabel())
        assertTrue(repo.deviceUid().isNotBlank())
    }

    @Test
    fun migracionRecuperaPuntosDeVisitasHuerfanas() {
        val db = JdbcSql.memory()
        TestData.createVersion1(db)
        db.exec("INSERT INTO visitas VALUES(9,77,1,2,'UNAP WIFI',3,-15.83,-70.03,'gps',5.0,'Incompleta','Caseta','Seguridad','Exterior')")
        SurveySchema.migrate(db, 1, SurveySchema.VERSION)
        val repo = SurveyRepository(db)
        val recovered = repo.point(77)!!
        assertTrue(recovered.archived)
        assertEquals("Caseta", recovered.reference)
        assertEquals(1, repo.visitCount(77))
    }

    @Test
    fun migrarDosVecesNoFalla() {
        val db = JdbcSql.memory()
        TestData.createVersion1(db)
        SurveySchema.migrate(db, 1, 2)
        val snapshot = TestData.snapshot(db)
        SurveySchema.migrate(db, 1, 2) // columnas existentes: no se duplican
        assertEquals(snapshot, TestData.snapshot(db))
    }

    @Test
    fun instalacionNuevaTieneElMismoEsquema() {
        val fresh = JdbcSql.memory()
        SurveySchema.create(fresh)
        val migrated = JdbcSql.memory()
        TestData.createVersion1(migrated)
        SurveySchema.migrate(migrated, 1, 2)
        for (table in listOf("puntos", "visitas", "escaneos", "detecciones", "eventos", "meta")) {
            val a = fresh.query("PRAGMA table_info($table)").map { it.text("name") }
            val b = migrated.query("PRAGMA table_info($table)").map { it.text("name") }
            assertEquals(table, a, b)
            assertFalse(table, a.isEmpty())
        }
    }
}
