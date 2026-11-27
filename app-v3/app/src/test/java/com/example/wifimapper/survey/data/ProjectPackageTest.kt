package com.example.wifimapper.survey.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ProjectPackageTest {

    private fun export(repo: SurveyRepository, sectors: String? = TestData.SECTORS): ByteArray {
        val out = ByteArrayOutputStream()
        ProjectPackage.write(repo, sectors, "3.2", TestData.T0, out)
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray) = ProjectPackage.read(ByteArrayInputStream(bytes))

    private fun counts(db: Sql): List<Long> = listOf("puntos", "visitas", "escaneos", "detecciones", "eventos").map {
        db.query("SELECT count(*) n FROM $it").first().long("n")!!
    }

    @Test
    fun exportarEImportarRecuperaRecorridoEHistorial() {
        val origin = TestData.freshRepo("aaaaaaaa")
        TestData.survey(origin)
        val bytes = export(origin)
        val files = TestData.unzip(bytes)
        assertEquals(
            setOf("manifest.json", "puntos.csv", "visitas.csv", "escaneos.csv", "detecciones.csv", "eventos.csv", "sectores.geojson"),
            files.keys,
        )
        val manifest = JSONObject(String(files.getValue("manifest.json"), Charsets.UTF_8))
        assertEquals(ProjectPackage.FORMAT, manifest.getString("formato"))
        assertEquals(1, manifest.getInt("version_formato"))
        assertEquals(5, manifest.getJSONObject("archivos").getJSONObject("puntos.csv").getInt("filas"))
        assertTrue(manifest.getJSONObject("relaciones").getJSONObject("visitas.csv").getString("punto_uid").contains("puntos.csv"))

        val target = TestData.freshRepo("eeeeeeee")
        val sectors = TestData.MemorySectors()
        val parsed = read(bytes)
        val plan = ProjectPackage.plan(target, parsed, sectors.read())
        assertEquals(5, plan.newPoints.size)
        assertEquals(4, plan.newVisits.size)
        assertEquals(ProjectPackage.SectorsAction.NEW, plan.sectors)
        val outcome = ProjectPackage.apply(target, parsed, replaceConflicts = false, sectorsStore = sectors)
        assertEquals(5, outcome.pointsAdded)
        assertEquals(4, outcome.visitsAdded)
        assertTrue(outcome.sectorsWritten)
        assertEquals(TestData.SECTORS, sectors.text)
        assertEquals(counts(origin.db), counts(target.db))

        // Mismo contenido visita por visita (los id locales cambian, los uid no)
        fun describe(repo: SurveyRepository) = repo.visitSummaries().map {
            listOf(
                it.visit.uid, it.pointLabel, it.pointArchived, it.visit.state, it.visit.lat, it.visit.lon, it.visit.origin,
                it.visit.accuracyM, it.validScans, it.detectedScans, it.rssiMax, it.rssiMedian, it.visit.requests, it.visit.rejected,
                repo.visitEvents(it.visit.id).map { e -> e.type },
            )
        }.sortedBy { it[0].toString() }
        assertEquals(describe(origin), describe(target))
        val pending = target.pointSummaries(archived = false).single { it.point.label == "P04" }
        assertEquals(VisitState.PENDING, pending.status)
        val archived = target.pointSummaries(archived = true).single()
        assertEquals("P05", archived.point.label)
        assertEquals(1, archived.visits)
    }

    @Test
    fun importarDosVecesNoDuplica() {
        val origin = TestData.freshRepo("aaaaaaaa")
        TestData.survey(origin)
        val bytes = export(origin)
        val target = TestData.freshRepo("eeeeeeee")
        val sectors = TestData.MemorySectors()
        ProjectPackage.apply(target, read(bytes), replaceConflicts = false, sectorsStore = sectors)
        val once = TestData.snapshot(target.db)

        val plan = ProjectPackage.plan(target, read(bytes), sectors.read())
        assertEquals(0, plan.newPoints.size)
        assertEquals(0, plan.newVisits.size)
        assertEquals(5, plan.identicalPoints)
        assertEquals(4, plan.identicalVisits)
        assertEquals(0, plan.conflictCount)
        assertEquals(ProjectPackage.SectorsAction.SAME, plan.sectors)
        assertFalse(plan.hasNewData)
        ProjectPackage.apply(target, read(bytes), replaceConflicts = true, sectorsStore = sectors)
        assertEquals(once, TestData.snapshot(target.db))

        // Volver a importar en el teléfono de origen tampoco cambia nada
        val before = TestData.snapshot(origin.db)
        ProjectPackage.apply(origin, read(bytes), replaceConflicts = false, sectorsStore = TestData.MemorySectors(TestData.SECTORS))
        assertEquals(before, TestData.snapshot(origin.db))
    }

    @Test
    fun dosTelefonosConP03DistintoConservanAmbos() {
        val a = TestData.freshRepo("aaaaaaaa")
        TestData.survey(a)
        val b = TestData.freshRepo("bbbbbbbb")
        b.createPoint("Punto B1", "", "", -15.70, -69.90)
        b.createPoint("Punto B2", "", "", -15.71, -69.91)
        b.createPoint("Punto B3", "", "", -15.72, -69.92)
        val plan = ProjectPackage.plan(b, read(export(a, null)), null)
        assertEquals(3, plan.labelClashes.size)
        ProjectPackage.apply(b, read(export(a, null)), replaceConflicts = false, sectorsStore = TestData.MemorySectors())
        assertEquals(8, b.points().size)
        assertEquals(2, b.points().count { it.label == "P03" })
        // Las visitas importadas quedan en los puntos importados, no en los de B
        val localP03 = b.points().first { it.reference == "Punto B3" }
        assertEquals(0, b.visitCount(localP03.id))
    }

    @Test
    fun conflictoNoReemplazaSinConfirmacion() {
        val a = TestData.freshRepo("aaaaaaaa")
        val ids = TestData.survey(a)
        val b = TestData.freshRepo("bbbbbbbb")
        ProjectPackage.apply(b, read(export(a)), replaceConflicts = false, sectorsStore = TestData.MemorySectors())

        // En el teléfono A se edita un punto y se mide de nuevo P04
        a.updatePoint(ids.getValue("P01"), "P01", "Puerta principal (rejas)", "Administración", "Exterior", -15.8241, -70.0158)
        TestData.measure(a, ids.getValue("P04"), LocationOrigin.GPS, -15.82702, -70.01902, 7.0, listOf(listOf(-72)), goal = 1)
        val bytes = export(a, TestData.SECTORS.replace("Biblioteca", "Biblioteca central"))
        val sectorsB = TestData.MemorySectors(TestData.SECTORS)
        val plan = ProjectPackage.plan(b, read(bytes), sectorsB.read())
        assertEquals(1, plan.pointConflicts.size)
        assertEquals(1, plan.newVisits.size)
        assertEquals(ProjectPackage.SectorsAction.CONFLICT, plan.sectors)
        assertEquals(2, plan.conflictCount)

        val keep = ProjectPackage.apply(b, read(bytes), replaceConflicts = false, sectorsStore = sectorsB)
        assertEquals(1, keep.visitsAdded)
        assertEquals(0, keep.pointsReplaced)
        assertFalse(keep.sectorsWritten)
        assertEquals("Puerta principal", b.points().first { it.label == "P01" }.reference)
        assertEquals(TestData.SECTORS, sectorsB.text)

        val replace = ProjectPackage.apply(b, read(bytes), replaceConflicts = true, sectorsStore = sectorsB)
        assertEquals(1, replace.pointsReplaced)
        assertEquals(0, replace.visitsAdded)
        assertTrue(replace.sectorsWritten)
        assertEquals("Puerta principal (rejas)", b.points().first { it.label == "P01" }.reference)
        assertTrue(sectorsB.text!!.contains("Biblioteca central"))
    }

    @Test
    fun visitaConMismoUidYDatosDistintosEsConflicto() {
        val a = TestData.freshRepo("aaaaaaaa")
        TestData.survey(a)
        val bytes = export(a)
        val b = TestData.freshRepo("bbbbbbbb")
        ProjectPackage.apply(b, read(bytes), replaceConflicts = false, sectorsStore = TestData.MemorySectors())
        // Alguien alteró la visita en B
        val uid = b.db.query("SELECT uid FROM visitas WHERE estado='No detectada'").first().text("uid")
        b.db.exec("UPDATE visitas SET estado='Incompleta' WHERE uid=?", uid)
        val plan = ProjectPackage.plan(b, read(bytes), TestData.SECTORS)
        assertEquals(1, plan.visitConflicts.size)
        assertTrue(plan.visitConflicts.single().differences.any { it.startsWith("estado") })
        ProjectPackage.apply(b, read(bytes), replaceConflicts = true, sectorsStore = TestData.MemorySectors(TestData.SECTORS))
        assertEquals(VisitState.NOT_DETECTED, b.db.query("SELECT estado FROM visitas WHERE uid=?", uid).first().text("estado"))
        assertEquals(counts(a.db), counts(b.db))
    }

    @Test
    fun paqueteInvalidoNoCambiaLaBase() {
        val a = TestData.freshRepo("aaaaaaaa")
        TestData.survey(a)
        val good = TestData.unzip(export(a))
        val b = TestData.freshRepo("bbbbbbbb")
        b.createPoint("Punto previo", "", "", -15.7, -69.9)
        val before = TestData.snapshot(b.db)

        fun expectInvalid(files: Map<String, ByteArray>, fragment: String) {
            try {
                val parsed = read(TestData.zip(files))
                ProjectPackage.apply(b, parsed, replaceConflicts = true, sectorsStore = TestData.MemorySectors())
                fail("Debió rechazar el paquete ($fragment)")
            } catch (e: ProjectPackage.InvalidPackage) {
                assertTrue("«${e.message}» debía contener «$fragment»", e.message!!.contains(fragment))
            }
            assertEquals(before, TestData.snapshot(b.db))
        }

        expectInvalid(good - "manifest.json", "Falta manifest.json")
        expectInvalid(good - "visitas.csv", "visitas.csv")
        expectInvalid(good + ("visitas.csv" to (String(good.getValue("visitas.csv")) + "x,y\n").toByteArray()), "suma de verificación")
        expectInvalid(good + ("manifest.json" to "{roto".toByteArray()), "dañado")
        val newer = JSONObject(String(good.getValue("manifest.json"))).put("version_formato", 9).toString().toByteArray()
        expectInvalid(good + ("manifest.json" to newer), "más nuevo")

        // Relación rota: una visita apunta a un punto que no está en el paquete (con suma de verificación coherente)
        val visits = String(good.getValue("visitas.csv")).lines().toMutableList()
        val header = visits.first().split(",")
        val col = header.indexOf("punto_uid")
        val row = visits[1].split(",").toMutableList()
        row[col] = "no-existe"
        visits[1] = row.joinToString(",")
        val broken = visits.joinToString("\n").toByteArray()
        val manifest = JSONObject(String(good.getValue("manifest.json")))
        manifest.getJSONObject("archivos").getJSONObject("visitas.csv").put("sha256", ProjectPackage.sha256(broken))
        expectInvalid(good + ("visitas.csv" to broken) + ("manifest.json" to manifest.toString().toByteArray()), "no existe en puntos.csv")

        // Un archivo que no es ZIP
        try {
            read("hola".toByteArray())
            fail("Debió rechazar un archivo que no es ZIP")
        } catch (e: ProjectPackage.InvalidPackage) {
            // esperado
        }
        assertEquals(before, TestData.snapshot(b.db))
    }

    @Test
    fun falloDuranteLaImportacionRevierteTodo() {
        val a = TestData.freshRepo("aaaaaaaa")
        TestData.survey(a)
        val b = TestData.freshRepo("bbbbbbbb")
        val before = TestData.snapshot(b.db)
        val sectors = TestData.MemorySectors().apply { failOnCommit = true }
        try {
            ProjectPackage.apply(b, read(export(a)), replaceConflicts = false, sectorsStore = sectors)
            fail("Debió propagar el fallo")
        } catch (e: java.io.IOException) {
            // esperado
        }
        assertEquals(before, TestData.snapshot(b.db))
        assertEquals(null, sectors.text)
        assertEquals(null, sectors.staged)
    }

    @Test
    fun paqueteDentroDeUnaCarpetaTambienSeLee() {
        val a = TestData.freshRepo("aaaaaaaa")
        TestData.survey(a)
        val nested = TestData.unzip(export(a)).mapKeys { "proyecto_wifi/${it.key}" }
        val parsed = read(TestData.zip(nested))
        assertEquals(5, parsed.points.size)
        assertEquals(4, parsed.visits.size)
    }
}
