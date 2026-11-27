package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class CsvTableTest {

    @Test
    fun idaYVueltaConComasComillasYSaltos() {
        val values = listOf("simple", "con, coma", "con \"comillas\"", "línea 1\nlínea 2", "", "=no es fórmula", null)
        val text = CsvTable.line(listOf("a", "b", "c", "d", "e", "f", "g")) + "\n" + CsvTable.line(values) + "\n"
        val t = CsvTable.parse(text)
        assertEquals(1, t.rows.size)
        assertEquals(values.map { it ?: "" }, t.rows.single())
    }

    @Test
    fun aceptaBomYFinesDeLineaWindows() {
        val t = CsvTable.parse("﻿a,b\r\n1,2\r\n3,4\r\n")
        assertEquals(listOf("a", "b"), t.header)
        assertEquals(listOf(listOf("1", "2"), listOf("3", "4")), t.rows)
    }

    @Test
    fun numerosSinNotacionCientifica() {
        assertEquals("0.00010", CsvTable.number(0.0001))
        assertEquals("-15.8241234", CsvTable.number(-15.8241234))
        assertEquals(0.0001, CsvTable.number(0.0001).toDouble(), 0.0)
        assertEquals("1", CsvTable.cell(true))
    }

    @Test
    fun detectaFilasMalFormadas() {
        for (bad in listOf("a,b\n1,2,3\n", "a,b\n\"sin cerrar,2\n", "a,a\n1,2\n")) {
            try {
                CsvTable.parse(bad)
                fail("Debió rechazar: $bad")
            } catch (e: CsvTable.MalformedCsv) {
                // esperado
            }
        }
    }
}
