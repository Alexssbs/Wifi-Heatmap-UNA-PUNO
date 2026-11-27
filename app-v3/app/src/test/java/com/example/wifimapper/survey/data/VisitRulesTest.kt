package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisitRulesTest {

    private val now = 100_000_000L

    private fun sample(ssid: String, bssid: String, level: Int, ageUs: Long) =
        ScanSample(ssid, bssid, level, 2437, now - ageUs)

    @Test
    fun soloCuentanLecturasNuevasYDistintas() {
        val cutoff = now - 5_000_000L // último escaneo válido hace 5 s
        val results = listOf(
            sample("UNAP WIFI", "aa:00", -60, 1_000_000), // nueva
            sample("UNAP WIFI", "AA:00", -61, 2_000_000), // mismo BSSID en mayúsculas: no se repite
            sample("UNAP WIFI", "aa:01", -70, 6_000_000), // anterior al último escaneo válido
            sample("Otra", "bb:00", -50, 500_000), // nueva, otra red
            sample("UNAP WIFI", "aa:02", -55, 20_000_000), // demasiado antigua
            sample("UNAP WIFI", "", -40, 100_000), // sin BSSID
        )
        val e = VisitRules.evaluate(results, "UNAP WIFI", cutoff, now)
        assertEquals(listOf("aa:00", "bb:00"), e.fresh.map { it.bssid })
        assertEquals(listOf("aa:00"), e.matches.map { it.bssid })
        assertEquals(-60, e.bestRssi)
        assertTrue(e.isValid)
    }

    @Test
    fun resultadosRepetidosNoSonValidos() {
        val cutoff = now - 1_000_000L
        val repeated = listOf(sample("UNAP WIFI", "aa:00", -60, 3_000_000))
        val e = VisitRules.evaluate(repeated, "UNAP WIFI", cutoff, now)
        assertFalse(e.isValid)
        assertNull(e.bestRssi)
    }

    @Test
    fun elSsidDebeCoincidirExactamente() {
        val e = VisitRules.evaluate(
            listOf(sample("UNAP WIFI 5G", "aa:00", -60, 100), sample("unap wifi", "aa:01", -60, 100)),
            "UNAP WIFI", 0, now,
        )
        assertTrue(e.isValid)
        assertTrue(e.matches.isEmpty())
    }

    @Test
    fun estadoFinalDistingueIncompletaDeNoDetectada() {
        assertEquals(VisitState.INCOMPLETE, VisitRules.finalState(0, 0, 3))
        assertEquals(VisitState.INCOMPLETE, VisitRules.finalState(0, 0, 1))
        assertEquals(VisitState.INCOMPLETE, VisitRules.finalState(2, 2, 3))
        assertEquals(VisitState.NOT_DETECTED, VisitRules.finalState(3, 0, 3))
        assertEquals(VisitState.DETECTED, VisitRules.finalState(3, 1, 3))
        assertEquals(VisitState.DETECTED, VisitRules.finalState(1, 1, 1))
        // Meta inválida (0) se trata como 1, nunca como «cumplida» sin escaneos
        assertEquals(VisitState.INCOMPLETE, VisitRules.finalState(0, 0, 0))
        assertEquals(VisitState.NOT_DETECTED, VisitRules.finalState(1, 0, 0))
    }

    @Test
    fun medianaIgualQueVersionAnterior() {
        assertEquals(-64.5, VisitRules.median(listOf(-63, -66))!!, 0.0)
        assertEquals(-70.0, VisitRules.median(listOf(-70))!!, 0.0)
        assertEquals(-66.0, VisitRules.median(listOf(-63, -66, -70))!!, 0.0)
        assertNull(VisitRules.median(emptyList()))
    }

    @Test
    fun etiquetasYNumeroDelPin() {
        assertEquals("P03", VisitRules.formatLabel(3))
        assertEquals("P120", VisitRules.formatLabel(120))
        assertEquals(12, VisitRules.labelNumber("p12"))
        assertNull(VisitRules.labelNumber("Biblioteca"))
        assertEquals("07", VisitRules.pinText("P07"))
        assertEquals("123", VisitRules.pinText("P123"))
        assertEquals("Bib", VisitRules.pinText("Biblioteca"))
    }
}
