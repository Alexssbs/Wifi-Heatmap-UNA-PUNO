package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SurveyRepositoryTest {

    @Test
    fun crearEditarEliminarYArchivarPuntos() {
        val repo = TestData.freshRepo()
        val a = repo.createPoint("Puerta", "Administración", "Exterior", -15.82, -70.01)
        val b = repo.createPoint("Biblioteca", "Biblioteca", "Piso 1", -15.83, -70.02)
        assertEquals("P01", repo.point(a)!!.label)
        assertEquals("P02", repo.point(b)!!.label)

        // Editar
        repo.updatePoint(a, "P01", "Puerta principal", "Administración", "Exterior", -15.821, -70.011)
        val edited = repo.point(a)!!
        assertEquals("Puerta principal", edited.reference)
        assertEquals(-15.821, edited.lat, 0.0)

        // Eliminar sin visitas
        repo.deletePoint(b)
        assertNull(repo.point(b))

        // Con visitas no se puede eliminar: se archiva
        TestData.measure(repo, a, LocationOrigin.GPS, -15.8211, -70.0111, 5.0, listOf(listOf(-60)), goal = 1)
        try {
            repo.deletePoint(a)
            fail("Debió impedir eliminar un punto con visitas")
        } catch (e: IllegalStateException) {
            // esperado
        }
        repo.archivePoint(a)
        assertTrue(repo.pointSummaries(archived = false).none { it.point.id == a })
        val archived = repo.pointSummaries(archived = true).single()
        assertEquals(1, archived.visits)
        assertEquals(VisitState.DETECTED, archived.status)
        // El historial sigue en Resultados
        assertEquals(1, repo.visitSummaries().count { it.visit.pointId == a && it.pointArchived })

        // Restaurar conserva el historial
        repo.restorePoint(a)
        val restored = repo.pointSummaries(archived = false).single { it.point.id == a }
        assertEquals(1, restored.visits)
        assertEquals(-60, restored.lastRssi)
        assertFalse(restored.point.archived)
    }

    @Test
    fun editarUnPuntoNoCambiaLasCoordenadasDeSusVisitas() {
        val repo = TestData.freshRepo()
        val p = repo.createPoint("Patio", "Central", "Exterior", -15.8200, -70.0100)
        val v = TestData.measure(repo, p, LocationOrigin.GPS, -15.82005, -70.01003, 4.0, listOf(listOf(-61)), goal = 1)
        repo.updatePoint(p, "P01", "Patio central", "Central", "Exterior", -15.9000, -70.9000)
        val visit = repo.visit(v)!!
        assertEquals(-15.82005, visit.lat!!, 0.0)
        assertEquals(-70.01003, visit.lon!!, 0.0)
        assertEquals("Patio", visit.reference) // la visita guarda la referencia que tenía al medir
        assertEquals("Patio central", repo.point(p)!!.reference)
    }

    @Test
    fun lasEtiquetasNoSeReutilizan() {
        val repo = TestData.freshRepo()
        repo.createPoint("A", "", "", 0.0, 0.0)
        val b = repo.createPoint("B", "", "", 0.0, 0.0)
        repo.deletePoint(b)
        val c = repo.createPoint("C", "", "", 0.0, 0.0)
        assertEquals("P03", repo.point(c)!!.label)
        assertNotNull(repo.pointWithLabel("p03"))
    }

    @Test
    fun visitaSinEscaneosValidosQuedaIncompleta() {
        val repo = TestData.freshRepo()
        val p = repo.createPoint("Patio", "", "", -15.82, -70.01)
        val v = repo.startVisit(p, "UNAP WIFI", 3, -15.82, -70.01, LocationOrigin.PLAN, null)
        repo.recordRequest(v, accepted = false)
        repo.recordRequest(v, accepted = true)
        repo.recordResultsNotUpdated(v)
        repo.recordRequest(v, accepted = true)
        repo.recordNoNewReadings(v, received = 12)
        assertEquals(VisitState.INCOMPLETE, repo.finishVisit(v, VisitNote.ENDED_BY_USER))

        val visit = repo.visit(v)!!
        assertEquals(3, visit.requests)
        assertEquals(1, visit.rejected)
        assertEquals(2, visit.noNewReadings)
        assertEquals(VisitNote.ENDED_BY_USER, visit.note)
        val types = repo.visitEvents(v).map { it.type }
        assertEquals(
            listOf(
                EventType.START, EventType.REQUEST_REJECTED, EventType.REQUEST_ACCEPTED, EventType.RESULTS_NOT_UPDATED,
                EventType.REQUEST_ACCEPTED, EventType.NO_NEW_READINGS, EventType.END,
            ),
            types,
        )
        // Los mensajes describen hechos, sin atribuir causas
        val texts = repo.visitEvents(v).joinToString(" ") { it.detail }
        assertTrue(texts.contains("Android rechazó la solicitud de escaneo"))
        assertFalse(texts.contains("limit", ignoreCase = true))
        assertFalse(texts.contains("apagad", ignoreCase = true))
    }

    @Test
    fun estadosDetectadaYNoDetectada() {
        val repo = TestData.freshRepo()
        val ids = TestData.survey(repo)
        val byLabel = repo.visitSummaries().associateBy { it.pointLabel }
        val p1 = byLabel.getValue("P01")
        assertEquals(VisitState.DETECTED, p1.visit.state)
        assertEquals(3, p1.validScans)
        assertEquals(2, p1.detectedScans)
        assertEquals(-63, p1.rssiMax)
        assertEquals(-64.5, p1.rssiMedian!!, 0.0)
        val p2 = byLabel.getValue("P02")
        assertEquals(VisitState.NOT_DETECTED, p2.visit.state)
        assertNull(p2.rssiMax)
        assertEquals(3, p2.validScans)
        val p3 = byLabel.getValue("P03")
        assertEquals(VisitState.INCOMPLETE, p3.visit.state)
        assertEquals(1, p3.visit.rejected)
        assertTrue(byLabel.getValue("P05").pointArchived)
        assertNull(byLabel["P04"])
        assertEquals(VisitState.PENDING, repo.pointSummary(ids.getValue("P04"))!!.status)
    }

    @Test
    fun visitasInterrumpidasSeCierranAlAbrir() {
        val repo = TestData.freshRepo()
        val p = repo.createPoint("Patio", "", "", -15.82, -70.01)
        val v = repo.startVisit(p, "UNAP WIFI", 3, -15.82, -70.01, LocationOrigin.PLAN, null)
        val other = repo.startVisit(p, "UNAP WIFI", 3, -15.82, -70.01, LocationOrigin.PLAN, null)
        assertEquals(1, repo.recoverInterruptedVisits(exceptVisitId = other))
        assertEquals(VisitState.INCOMPLETE, repo.visit(v)!!.state)
        assertEquals(VisitNote.RECOVERED, repo.visit(v)!!.note)
        assertEquals(VisitState.IN_PROGRESS, repo.visit(other)!!.state)
    }

    @Test
    fun filtrosDeResultados() {
        val repo = TestData.freshRepo()
        TestData.survey(repo)
        val p = repo.points().first { it.label == "P04" }
        TestData.measure(repo, p.id, LocationOrigin.GPS, p.lat, p.lon, 5.0, listOf(listOf(-50)), goal = 1, ssid = "eduroam")
        assertEquals(5, repo.visitSummaries().size)
        assertEquals(1, repo.visitSummaries(VisitFilter(ssid = "eduroam")).size)
        assertEquals(2, repo.visitSummaries(VisitFilter(sector = "Ingenierías")).size)
        assertEquals(1, repo.visitSummaries(VisitFilter(state = VisitState.NOT_DETECTED)).size)
        assertEquals(0, repo.visitSummaries(VisitFilter(fromMs = Long.MAX_VALUE - 1)).size)
        val day = repo.visitDays().first()
        assertEquals(5, repo.visitSummaries(VisitFilter(fromMs = day.startMs, toMs = day.endMs)).size)
        assertEquals(listOf("eduroam", "UNAP WIFI"), repo.distinctSsids()) // orden alfabético sin distinguir mayúsculas
        assertEquals(listOf("Administración", "Biblioteca", "Bienestar", "Ingenierías"), repo.distinctSectors())
    }
}
