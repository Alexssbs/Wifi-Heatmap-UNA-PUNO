package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Recuperar el trabajo de 3.1 desde su exportación para mapa de calor (cuando no se puede instalar
 * 3.2 encima de 3.1) y coherencia con la actualización sobre la instalación anterior.
 */
class Legacy31Test {

    /** Base de 3.1 tal como la deja la versión anterior (esquema 1), con sectores importados. */
    private fun version1(): JdbcSql = JdbcSql.memory().also { TestData.createVersion1(it) }

    private fun heatmapZip(db: Sql, sectors: String? = TestData.SECTORS): ByteArray =
        ByteArrayOutputStream().also { HeatmapExport.write(db, sectors, it) }.toByteArray()

    private fun entries(zip: ByteArray) = ProjectPackage.unzip(ByteArrayInputStream(zip))

    private fun recover(repo: SurveyRepository, zip: ByteArray, sectors: TestData.MemorySectors): ProjectPackage.Outcome {
        val conversion = Legacy31.convert(repo, entries(zip))
        return ProjectPackage.apply(repo, conversion.parsed, false, sectors, TestData.T0)
    }

    @Test
    fun recuperarExportacionDe31ReproduceElHistorial() {
        val old = version1()
        val zip = heatmapZip(old)
        assertTrue(Legacy31.isHeatmapExport(entries(zip)))

        val repo = TestData.freshRepo("cccccccc")
        val sectors = TestData.MemorySectors()
        val conversion = Legacy31.convert(repo, entries(zip))
        assertEquals(3, conversion.visitsInFile)
        assertEquals(0, conversion.visitsAlreadyHere)
        assertEquals(3, conversion.pointsInFile)
        val plan = ProjectPackage.plan(repo, conversion.parsed, null)
        assertEquals(3, plan.newPoints.size)
        assertEquals(3, plan.newVisits.size)
        assertEquals(ProjectPackage.SectorsAction.NEW, plan.sectors)

        val outcome = ProjectPackage.apply(repo, conversion.parsed, false, sectors, TestData.T0)
        assertEquals(3, outcome.pointsAdded)
        assertEquals(3, outcome.visitsAdded)
        assertEquals(7, outcome.scansAdded)
        assertTrue(outcome.sectorsWritten)

        // El mapa de calor del teléfono nuevo es idéntico al de 3.1, byte a byte
        val before = TestData.unzip(zip)
        val after = TestData.unzip(heatmapZip(repo.db, sectors.text))
        assertEquals(before.keys, after.keys)
        for (name in before.keys) assertEquals(name, String(before.getValue(name)), String(after.getValue(name)))

        // Se conservan las etiquetas de 3.1 y los estados
        val summaries = repo.pointSummaries(archived = false).associateBy { it.point.label }
        assertEquals(setOf("P01", "P02", "P03"), summaries.keys)
        assertEquals(VisitState.DETECTED, summaries.getValue("P01").status)
        assertEquals(VisitState.NOT_DETECTED, summaries.getValue("P02").status)
        assertEquals(VisitState.INCOMPLETE, summaries.getValue("P03").status)
        // P02 se midió con la ubicación del plano: esa es su coordenada planificada
        assertEquals(-15.8250, summaries.getValue("P02").point.lat, 1e-12)
        assertEquals("Biblioteca central, hall", summaries.getValue("P02").point.reference)
        // La numeración continúa después de las etiquetas recuperadas
        assertEquals("P04", repo.nextLabel())
    }

    @Test
    fun recuperarDosVecesNoDuplica() {
        val zip = heatmapZip(version1())
        val repo = TestData.freshRepo("dddddddd")
        val sectors = TestData.MemorySectors()
        recover(repo, zip, sectors)
        val snapshot = TestData.snapshot(repo.db)

        val again = Legacy31.convert(repo, entries(zip))
        assertEquals(3, again.visitsAlreadyHere)
        assertEquals(3, again.pointsAlreadyHere)
        val plan = ProjectPackage.plan(repo, again.parsed, sectors.text)
        assertFalse(plan.hasNewData)
        assertEquals(0, plan.conflictCount)

        val outcome = ProjectPackage.apply(repo, again.parsed, false, sectors, TestData.T0)
        assertEquals(0, outcome.pointsAdded)
        assertEquals(0, outcome.visitsAdded)
        assertEquals(snapshot, TestData.snapshot(repo.db))
    }

    @Test
    fun actualizarEnElSitioYRecuperarDanLosMismosIdentificadores() {
        // Teléfono A: actualiza 3.1 → 3.2 sobre la instalación anterior
        val a = version1()
        val zip = heatmapZip(a)
        SurveySchema.migrate(a, 1, SurveySchema.VERSION, TestData.T0, TestData.Uids("aaaaaaaa")::next)
        val repoA = SurveyRepository(a)
        // Teléfono B: tuvo que desinstalar y recupera la exportación de 3.1
        val repoB = TestData.freshRepo("bbbbbbbb")
        recover(repoB, zip, TestData.MemorySectors())

        val visitsA = a.query("SELECT uid FROM visitas ORDER BY id").map { it.text("uid") }
        val visitsB = repoB.db.query("SELECT uid FROM visitas ORDER BY id").map { it.text("uid") }
        assertEquals(visitsA, visitsB)
        val pointsA = repoA.points().filter { repoA.visitCount(it.id) > 0 }.map { it.uid }
        val pointsB = repoB.points().map { it.uid }
        assertEquals(pointsA, pointsB)

        // Recuperar el ZIP en A (ya actualizado) no agrega nada
        val sameOnA = Legacy31.convert(repoA, entries(zip))
        assertEquals(3, sameOnA.visitsAlreadyHere)
        val planA = ProjectPackage.plan(repoA, sameOnA.parsed, TestData.SECTORS)
        assertTrue(planA.newPoints.isEmpty() && planA.newVisits.isEmpty())

        // Proyecto de A importado en B: las visitas son las mismas; solo P04 (sin visitas) es nuevo y
        // las coordenadas planificadas de P01 y P03 (medidos por GPS) se muestran como diferencias
        val project = ByteArrayOutputStream().also { ProjectPackage.write(repoA, null, "3.2", TestData.T0, it) }.toByteArray()
        val plan = ProjectPackage.plan(repoB, ProjectPackage.read(ByteArrayInputStream(project)), null)
        assertEquals(3, plan.identicalVisits)
        assertTrue(plan.newVisits.isEmpty())
        assertEquals(listOf("P04"), plan.newPoints.map { it.label })
        assertEquals(setOf("P01", "P03"), plan.pointConflicts.map { it.local.label }.toSet())
        assertTrue(plan.pointConflicts.all { c -> c.differences.all { it.startsWith("coordenadas") } })
    }

    @Test
    fun exportacionDe32NoDuplicaLoQueYaLlegoPorProyecto() {
        // Un teléfono con visitas de 3.2 (uid aleatorio) comparte su proyecto y también su ZIP de mapa de calor
        val source = TestData.freshRepo("eeeeeeee")
        TestData.survey(source)
        val project = ByteArrayOutputStream().also { ProjectPackage.write(source, null, "3.2", TestData.T0, it) }.toByteArray()
        val zip = heatmapZip(source.db, null)

        val target = TestData.freshRepo("ffffffff")
        val sectors = TestData.MemorySectors()
        ProjectPackage.apply(target, ProjectPackage.read(ByteArrayInputStream(project)), false, sectors, TestData.T0)
        val snapshot = TestData.snapshot(target.db)

        val conversion = Legacy31.convert(target, entries(zip))
        assertEquals(conversion.visitsInFile, conversion.visitsAlreadyHere)
        ProjectPackage.apply(target, conversion.parsed, false, sectors, TestData.T0)
        assertEquals(snapshot, TestData.snapshot(target.db))
    }

    @Test
    fun textosProtegidosContraFormulasSeRecuperanTalCual() {
        val old = version1()
        old.exec(
            "INSERT INTO visitas VALUES(4,4,?,?,'UNAP WIFI',1,-15.8270,-70.0190,'plano',NULL,'Detectada','=Laboratorio \"A\"','+Ingenierías','-1')",
            TestData.T0 + 600_000, TestData.T0 + 640_000,
        )
        old.exec("INSERT INTO escaneos VALUES(8,4,?)", TestData.T0 + 605_000)
        old.exec("INSERT INTO detecciones VALUES(8,'aa:bb:cc:00:00:10',-71,5200,40)")
        val zip = heatmapZip(old)
        assertTrue(String(TestData.unzip(zip).getValue("puntos_medidos.csv")).contains("'=Laboratorio"))

        val repo = TestData.freshRepo("abababab")
        recover(repo, zip, TestData.MemorySectors())
        val lab = repo.pointWithLabel("P04")!!
        assertEquals("=Laboratorio \"A\"", lab.reference)
        assertEquals("+Ingenierías", lab.sector)
        assertEquals("-1", lab.floor)
        assertEquals("=Laboratorio \"A\"", repo.visitSummaries().first { it.visit.pointId == lab.id }.visit.reference)
    }

    @Test
    fun etiquetaOcupadaRecibeLaSiguienteLibre() {
        val zip = heatmapZip(version1())
        val repo = TestData.freshRepo("acacacac")
        repo.createPoint("Punto creado aquí", "Rectorado", "Exterior", -15.82, -70.01) // ocupa P01
        recover(repo, zip, TestData.MemorySectors())
        val labels = repo.points().map { it.label }
        assertEquals(labels.size, labels.toSet().size)
        assertEquals(listOf("P01", "P02", "P03", "P04"), labels.sorted())
        // El punto 1 de 3.1 no se fusiona con el P01 local: queda con otra etiqueta y su visita
        val recovered = repo.points().first { it.reference == "Puerta principal" }
        assertEquals("P04", recovered.label)
        assertEquals(1, repo.visitCount(recovered.id))
    }

    @Test
    fun archivosIncompletosOMezcladosSeRechazanSinTocarLaBase() {
        val good = TestData.unzip(heatmapZip(version1()))
        val repo = TestData.freshRepo("adadadad")
        val snapshot = TestData.snapshot(repo.db)

        fun expectInvalid(files: Map<String, ByteArray>, fragment: String) {
            try {
                Legacy31.convert(repo, entries(TestData.zip(files)))
                fail("Se esperaba un archivo inválido: $fragment")
            } catch (e: ProjectPackage.InvalidPackage) {
                assertTrue("«${e.message}» debería mencionar «$fragment»", e.message!!.contains(fragment))
            }
        }
        expectInvalid(good - "detecciones.csv", "detecciones.csv")
        val scans = String(good.getValue("escaneos.csv"))
        expectInvalid(good + ("escaneos.csv" to (scans + "99,42,1\n").toByteArray()), "la visita 42 no existe")
        expectInvalid(good + ("escaneos.csv" to scans.lines().filterNot { it.startsWith("3,") }.joinToString("\n").toByteArray()), "escaneos válidos")
        val visits = String(good.getValue("puntos_medidos.csv"))
        expectInvalid(good + ("puntos_medidos.csv" to visits.replace("Detectada", "Excelente").toByteArray()), "estado desconocido")
        expectInvalid(good + ("sectores.geojson" to "{\"type\":\"FeatureCollection\"".toByteArray()), "sectores.geojson")
        assertEquals(snapshot, TestData.snapshot(repo.db))

        // Un proyecto no se confunde con una exportación para mapa de calor
        val source = TestData.freshRepo("aeaeaeae")
        TestData.survey(source)
        val project = ByteArrayOutputStream().also { ProjectPackage.write(source, null, "3.2", TestData.T0, it) }.toByteArray()
        assertFalse(Legacy31.isHeatmapExport(entries(project)))
    }
}
