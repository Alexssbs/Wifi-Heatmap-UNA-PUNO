package com.example.wifimapper.survey.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory

class CoverageKmlTest {

    private val ns = "http://www.opengis.net/kml/2.2"

    private fun parse(xml: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml.byteInputStream()).documentElement

    private fun Element.child(name: String): Element? =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().firstOrNull { it.localName == name }

    private fun data(pm: Element): Map<String, String> {
        val out = HashMap<String, String>()
        val list = pm.getElementsByTagNameNS(ns, "Data")
        for (i in 0 until list.length) {
            val d = list.item(i) as Element
            out[d.getAttribute("name")] = d.getElementsByTagNameNS(ns, "value").item(0).textContent
        }
        return out
    }

    @Test
    fun kmlConEstadosCoordenadasYRssi() {
        val repo = TestData.freshRepo()
        val ids = TestData.survey(repo)
        // P01 tiene dos visitas: la más reciente es incompleta y debe ser la mostrada
        TestData.measure(repo, ids.getValue("P01"), LocationOrigin.GPS, -15.82415, -70.01585, 9.0, listOf(listOf(-75)), goal = 3)
        // Una visita de otra red no cambia el KML de UNAP WIFI
        TestData.measure(repo, ids.getValue("P04"), LocationOrigin.GPS, -15.8271, -70.0191, 5.0, listOf(listOf(-50)), goal = 1, ssid = "eduroam")

        val writer = StringWriter()
        CoverageKml.write(repo, "UNAP WIFI", "3.2", TestData.T0, writer)
        val root = parse(writer.toString())
        assertEquals("kml", root.localName)
        val placemarks = root.getElementsByTagNameNS(ns, "Placemark")
        assertEquals(5, placemarks.length)
        val byLabel = (0 until placemarks.length).map { placemarks.item(it) as Element }
            .associateBy { it.child("name")!!.textContent }

        fun coords(label: String): List<Double> =
            byLabel.getValue(label).getElementsByTagNameNS(ns, "coordinates").item(0).textContent.trim().split(",").map { it.toDouble() }

        // Más reciente de UNAP WIFI en P01: incompleta, coordenada de esa visita, RSSI disponible
        val p1 = data(byLabel.getValue("P01"))
        assertEquals("Incompleta", p1["estado"])
        assertEquals("-75", p1["rssi_max_dbm"])
        assertEquals("1", p1["escaneos_validos"])
        assertEquals("2", p1["visitas_ssid"])
        assertEquals("visita", p1["coordenada"])
        assertEquals(listOf(-70.01585, -15.82415, 0.0), coords("P01"))
        assertEquals("#incompleta", byLabel.getValue("P01").child("styleUrl")!!.textContent)

        val p2 = data(byLabel.getValue("P02"))
        assertEquals("No detectada", p2["estado"])
        assertEquals("", p2["rssi_max_dbm"])
        assertEquals("3", p2["escaneos_validos"])
        assertEquals("plano", p2["origen"])

        // P04 solo tiene visitas de otra red: Pendiente en su coordenada planificada
        val p4 = data(byLabel.getValue("P04"))
        assertEquals("Pendiente", p4["estado"])
        assertEquals("planificada", p4["coordenada"])
        assertEquals(listOf(-70.0190, -15.8270, 0.0), coords("P04"))
        assertEquals("#pendiente", byLabel.getValue("P04").child("styleUrl")!!.textContent)

        // Archivado: presente, oculto al abrir
        val p5 = byLabel.getValue("P05")
        assertEquals("0", p5.child("visibility")!!.textContent)
        assertEquals("Detectada", data(p5)["estado"])
        assertEquals("-58", data(p5)["rssi_max_dbm"])

        // Leyenda y estilos con forma distinta por estado
        val description = root.getElementsByTagNameNS(ns, "description").item(0).textContent
        for (s in listOf("Detectada", "No detectada", "Incompleta", "Pendiente")) assertTrue(description.contains(s))
        val icons = (0 until root.getElementsByTagNameNS(ns, "href").length).map { root.getElementsByTagNameNS(ns, "href").item(it).textContent }
        assertEquals(4, icons.toSet().size)
    }

    @Test
    fun kmlDeOtraRedUsaSusVisitas() {
        val repo = TestData.freshRepo()
        val ids = TestData.survey(repo)
        TestData.measure(repo, ids.getValue("P04"), LocationOrigin.GPS, -15.8271, -70.0191, 5.0, listOf(listOf(-50)), goal = 1, ssid = "eduroam")
        val entries = CoverageKml.entries(repo, "eduroam").associateBy { it.point.label }
        assertEquals(VisitState.DETECTED, entries.getValue("P04").status)
        assertEquals(VisitState.PENDING, entries.getValue("P01").status)
        assertEquals(-70.0191, entries.getValue("P04").lon, 0.0)
    }
}
