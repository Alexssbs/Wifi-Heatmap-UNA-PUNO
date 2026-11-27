package com.example.wifimapper.survey

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.wifimapper.survey.data.LocationOrigin
import com.example.wifimapper.survey.data.ProjectPackage
import com.example.wifimapper.survey.data.ScanEvaluation
import com.example.wifimapper.survey.data.ScanSample
import com.example.wifimapper.survey.data.SurveyRepository
import com.example.wifimapper.survey.data.VisitNote
import com.example.wifimapper.survey.data.VisitState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Exportar e importar proyecto_wifi.zip con la SQLite real: puntos pendientes, visitas con señal,
 * sin detección e incompletas; importación repetida sin duplicados; paquete inválido sin cambios.
 */
@RunWith(AndroidJUnit4::class)
class SurveyProjectInstrumentedTest {

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var a: SurveyDb
    private lateinit var b: SurveyDb
    private lateinit var dir: File

    @Before
    fun setUp() {
        app.deleteDatabase(DB_A)
        app.deleteDatabase(DB_B)
        a = SurveyDb(app, DB_A)
        b = SurveyDb(app, DB_B)
        dir = File(app.cacheDir, "prueba-proyecto").apply { deleteRecursively(); mkdirs() }
    }

    @After
    fun tearDown() {
        a.close()
        b.close()
        app.deleteDatabase(DB_A)
        app.deleteDatabase(DB_B)
        dir.deleteRecursively()
    }

    private fun measure(repo: SurveyRepository, point: Long, scans: List<List<Int>>, goal: Int) {
        val v = repo.startVisit(point, "UNAP WIFI", goal, -15.82, -70.01, LocationOrigin.GPS, 5.0)
        scans.forEachIndexed { i, rssis ->
            repo.recordRequest(v, true)
            val matches = rssis.mapIndexed { j, r -> ScanSample("UNAP WIFI", "aa:00:00:00:%02x:%02x".format(i, j), r, 2437, 1L) }
            val other = ScanSample("Otra", "bb:00:00:00:00:%02x".format(i), -80, 2412, 1L)
            repo.recordValidScan(v, ScanEvaluation(matches + other, matches), "UNAP WIFI", goal)
        }
        repo.finishVisit(v, if (scans.size >= goal) VisitNote.GOAL_REACHED else VisitNote.ENDED_BY_USER)
    }

    private fun snapshot(store: SurveyDb): String = buildString {
        for (t in listOf("puntos", "visitas", "escaneos", "detecciones", "eventos")) {
            for (r in store.repository.db.query("SELECT * FROM $t ORDER BY rowid")) append(t).append(r.values).append('\n')
        }
    }

    @Test
    fun proyectoSeRestauraSinDuplicarYUnPaqueteInvalidoNoCambiaNada() {
        val repo = a.repository
        val p1 = repo.createPoint("Puerta", "Administración", "Exterior", -15.8241, -70.0158)
        val p2 = repo.createPoint("Biblioteca", "Biblioteca", "Piso 1", -15.8250, -70.0170)
        val p3 = repo.createPoint("Comedor", "Bienestar", "Exterior", -15.8262, -70.0181)
        repo.createPoint("Laboratorio", "Ingenierías", "Piso 2", -15.8270, -70.0190) // pendiente
        val p5 = repo.createPoint("Módulo antiguo", "Ingenierías", "Exterior", -15.8280, -70.0200)
        measure(repo, p1, listOf(listOf(-63), listOf(-66), emptyList()), 3)
        measure(repo, p2, listOf(emptyList(), emptyList(), emptyList()), 3)
        measure(repo, p3, listOf(listOf(-80)), 3)
        measure(repo, p5, listOf(listOf(-58)), 1)
        repo.archivePoint(p5)

        val sectors = File(dir, "sectores.geojson")
        val out = ByteArrayOutputStream()
        ProjectPackage.write(repo, null, "3.2", System.currentTimeMillis(), out)
        val bytes = out.toByteArray()

        val target = b.repository
        val store = SurveyDb.FileSectorsStore(sectors)
        val first = ProjectPackage.apply(target, ProjectPackage.read(ByteArrayInputStream(bytes)), false, store)
        assertEquals(5, first.pointsAdded)
        assertEquals(4, first.visitsAdded)
        val states = target.visitSummaries().map { it.visit.state }.sorted()
        assertEquals(listOf(VisitState.DETECTED, VisitState.DETECTED, VisitState.INCOMPLETE, VisitState.NOT_DETECTED), states)
        assertEquals(1, target.pointSummaries(archived = true).size)
        assertEquals(VisitState.PENDING, target.pointSummaries(archived = false).single { it.point.label == "P04" }.status)

        // Importar otra vez: nada cambia
        val once = snapshot(b)
        val plan = ProjectPackage.plan(target, ProjectPackage.read(ByteArrayInputStream(bytes)), null)
        assertFalse(plan.hasNewData)
        assertEquals(0, plan.conflictCount)
        ProjectPackage.apply(target, ProjectPackage.read(ByteArrayInputStream(bytes)), true, store)
        assertEquals(once, snapshot(b))

        // Paquete dañado: se rechaza antes de tocar la base
        val broken = bytes.copyOf(bytes.size / 2)
        try {
            ProjectPackage.apply(target, ProjectPackage.read(ByteArrayInputStream(broken)), true, store)
            fail("Debió rechazar el paquete dañado")
        } catch (e: ProjectPackage.InvalidPackage) {
            assertTrue(e.message!!.isNotBlank())
        }
        assertEquals(once, snapshot(b))
        assertFalse(File(dir, "sectores.geojson.nuevo").exists())
    }

    companion object {
        private const val DB_A = "test-proyecto-a.db"
        private const val DB_B = "test-proyecto-b.db"
    }
}
