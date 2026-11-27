package com.example.wifimapper.survey.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PointsGeoJsonTest {

    private fun exported(repo: SurveyRepository): String =
        PointsGeoJson.write(repo.points(includeArchived = true), "3.2", TestData.T0)

    @Test
    fun exportaFeatureCollectionConPendientesYArchivados() {
        val repo = TestData.freshRepo()
        TestData.survey(repo)
        val root = JSONObject(exported(repo))
        assertEquals("FeatureCollection", root.getString("type"))
        val features = root.getJSONArray("features")
        assertEquals(5, features.length())
        val byLabel = (0 until features.length()).map { features.getJSONObject(it) }
            .associateBy { it.getJSONObject("properties").getString("etiqueta") }
        val p4 = byLabel.getValue("P04")
        val coords = p4.getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals("Point", p4.getJSONObject("geometry").getString("type"))
        assertEquals(-70.0190, coords.getDouble(0), 0.0) // longitud primero
        assertEquals(-15.8270, coords.getDouble(1), 0.0)
        val props = p4.getJSONObject("properties")
        for (key in listOf("uid", "etiqueta", "referencia", "sector", "piso", "archivado")) assertTrue(key, props.has(key))
        assertFalse(props.getBoolean("archivado"))
        assertTrue(byLabel.getValue("P05").getJSONObject("properties").getBoolean("archivado"))
        assertEquals(props.getString("uid"), p4.getString("id"))
    }

    @Test
    fun importarEnOtroTelefonoEsIdempotente() {
        val origin = TestData.freshRepo("aaaaaaaa")
        TestData.survey(origin)
        val text = exported(origin)

        val other = TestData.freshRepo("cccccccc")
        val parsed = PointsGeoJson.parse(text)
        val plan = PointsGeoJson.plan(other, parsed)
        assertEquals(5, plan.toAdd.size)
        assertEquals(0, plan.identical.size)
        val first = PointsGeoJson.apply(other, parsed, replaceConflicts = false)
        assertEquals(5, first.added)
        val afterFirst = TestData.snapshot(other.db)

        val again = PointsGeoJson.plan(other, PointsGeoJson.parse(text))
        assertEquals(0, again.toAdd.size)
        assertEquals(5, again.identical.size)
        assertEquals(0, again.conflicts.size)
        PointsGeoJson.apply(other, PointsGeoJson.parse(text), replaceConflicts = true)
        assertEquals(afterFirst, TestData.snapshot(other.db))

        val imported = other.points().associateBy { it.uid }
        for (p in origin.points()) {
            val q = imported.getValue(p.uid)
            assertEquals(p.label, q.label)
            assertEquals(p.reference, q.reference)
            assertEquals(p.lat, q.lat, 0.0)
            assertEquals(p.lon, q.lon, 0.0)
            assertEquals(p.archived, q.archived)
        }
    }

    @Test
    fun mismaEtiquetaConDistintoUidNoSeFusiona() {
        val a = TestData.freshRepo("aaaaaaaa")
        a.createPoint("Puerta A", "", "", -15.80, -70.00)
        a.createPoint("Patio A", "", "", -15.81, -70.01)
        a.createPoint("Torre A", "", "", -15.82, -70.02)
        val b = TestData.freshRepo("dddddddd")
        b.createPoint("Puerta B", "", "", -15.90, -70.10)
        b.createPoint("Patio B", "", "", -15.91, -70.11)
        b.createPoint("Torre B", "", "", -15.92, -70.12)

        val parsed = PointsGeoJson.parse(exported(a))
        val plan = PointsGeoJson.plan(b, parsed)
        assertEquals(3, plan.toAdd.size)
        assertEquals(3, plan.labelClashes.size)
        PointsGeoJson.apply(b, parsed, replaceConflicts = false)
        val p03 = b.points().filter { it.label == "P03" }
        assertEquals(2, p03.size)
        assertEquals(setOf("Torre A", "Torre B"), p03.map { it.reference }.toSet())
        // Un punto nuevo en B no reutiliza números ya vistos
        assertEquals("P07", b.nextLabel())
    }

    @Test
    fun conflictosSeMuestranAntesDeReemplazar() {
        val a = TestData.freshRepo("aaaaaaaa")
        val id = a.createPoint("Puerta", "Administración", "Exterior", -15.80, -70.00)
        val b = TestData.freshRepo("dddddddd")
        PointsGeoJson.apply(b, PointsGeoJson.parse(exported(a)), replaceConflicts = false)

        a.updatePoint(id, "P01", "Puerta principal", "Administración", "Exterior", -15.8001, -70.0001)
        val parsed = PointsGeoJson.parse(exported(a))
        val plan = PointsGeoJson.plan(b, parsed)
        assertEquals(1, plan.conflicts.size)
        assertTrue(plan.conflicts.single().differences.any { it.startsWith("referencia") })
        assertTrue(plan.conflicts.single().differences.any { it.startsWith("coordenadas") })

        val keep = PointsGeoJson.apply(b, parsed, replaceConflicts = false)
        assertEquals(0, keep.replaced)
        assertEquals("Puerta", b.points().single().reference)
        val replace = PointsGeoJson.apply(b, parsed, replaceConflicts = true)
        assertEquals(1, replace.replaced)
        assertEquals("Puerta principal", b.points().single().reference)
        assertEquals(1, b.points().size)
    }

    @Test
    fun archivoDeOtraHerramientaSinUidNoDuplica() {
        val text = """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"name":"Puerta norte","piso":null},"geometry":{"type":"Point","coordinates":[-70.015,-15.824]}},
            {"type":"Feature","properties":null,"geometry":{"type":"Point","coordinates":[-70.016,-15.825,3812.0]}}]}"""
        val parsed = PointsGeoJson.parse(text)
        assertEquals("Puerta norte", parsed[0].reference)
        assertEquals("", parsed[0].floor) // null de JSON no se convierte en «null»
        assertTrue(parsed.all { it.uidDerived })
        assertEquals(parsed.map { it.uid }, PointsGeoJson.parse(text).map { it.uid })
        val repo = TestData.freshRepo()
        PointsGeoJson.apply(repo, parsed, replaceConflicts = false)
        PointsGeoJson.apply(repo, PointsGeoJson.parse(text), replaceConflicts = false)
        assertEquals(2, repo.points().size)
        assertEquals(listOf("P01", "P02"), repo.points().map { it.label })
    }

    @Test
    fun rechazaArchivosInvalidos() {
        fun expectInvalid(text: String, fragment: String) {
            try {
                PointsGeoJson.parse(text)
                fail("Debió rechazar: $text")
            } catch (e: PointsGeoJson.InvalidFile) {
                assertTrue("«${e.message}» debía contener «$fragment»", e.message!!.contains(fragment))
            }
        }
        expectInvalid("no es json", "GeoJSON válido")
        expectInvalid("""{"type":"Feature"}""", "FeatureCollection")
        expectInvalid("""{"type":"FeatureCollection","features":[]}""", "no contiene puntos")
        expectInvalid(
            """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"Polygon","coordinates":[]}}]}""",
            "Importar sectores",
        )
        expectInvalid(
            """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[200,10]}}]}""",
            "fuera de rango",
        )
        expectInvalid(
            """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":["a","b"]}}]}""",
            "no son números",
        )
        val dup = """{"type":"Feature","properties":{"uid":"x1"},"geometry":{"type":"Point","coordinates":[-70,-15]}}"""
        expectInvalid("""{"type":"FeatureCollection","features":[$dup,$dup]}""", "más de una vez")
    }

    @Test
    fun sectoresDistinguenPuntosDePoligonos() {
        assertEquals(1, SectorsGeoJson.parse(TestData.SECTORS).size)
        assertEquals("Biblioteca", SectorsGeoJson.parse(TestData.SECTORS).single().name)
        try {
            SectorsGeoJson.parse(exported(TestData.freshRepo().also { it.createPoint("A", "", "", 0.0, 0.0) }))
            fail("Un archivo de puntos no es de sectores")
        } catch (e: SectorsGeoJson.InvalidFile) {
            assertTrue(e.message!!.contains("Importar puntos"))
        }
    }
}
