package com.example.wifimapper.survey.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * sectores.geojson: polígonos de los sectores del campus (FeatureCollection de Polygon o
 * MultiPolygon en WGS84, con propiedades opcionales nombre y piso). Se guarda tal cual en
 * filesDir/sectores.geojson, como en la versión 3.1.
 */
object SectorsGeoJson {

    const val FILE_NAME = "sectores.geojson"

    class InvalidFile(message: String) : Exception(message)

    data class LatLon(val lat: Double, val lon: Double)

    /** Un polígono: el primer anillo es el borde y los siguientes, huecos. */
    data class Sector(val name: String?, val floor: String?, val rings: List<List<LatLon>>)

    fun parse(text: String): List<Sector> {
        val root = try {
            JSONObject(text.removePrefix("﻿"))
        } catch (e: JSONException) {
            throw InvalidFile("El archivo no es un GeoJSON válido")
        }
        val features = root.optJSONArray("features") ?: throw InvalidFile("Se requiere una FeatureCollection de polígonos")
        val out = ArrayList<Sector>()
        for (i in 0 until features.length()) {
            val n = i + 1
            val feature = features.optJSONObject(i) ?: throw InvalidFile("La entidad $n no es un objeto")
            val geometry = feature.optJSONObject("geometry") ?: throw InvalidFile("La entidad $n no tiene geometría")
            val props = feature.optJSONObject("properties")
            val name = props?.optStringOrNull("nombre")?.trim()?.takeIf { it.isNotEmpty() }
            val floor = props?.optStringOrNull("piso")?.trim()?.takeIf { it.isNotEmpty() }
            when (val type = geometry.optStringOrNull("type")) {
                "Polygon" -> out.add(Sector(name, floor, rings(geometry.optJSONArray("coordinates"), n)))
                "MultiPolygon" -> {
                    val polys = geometry.optJSONArray("coordinates") ?: throw InvalidFile("La entidad $n no tiene coordenadas")
                    for (j in 0 until polys.length()) out.add(Sector(name, floor, rings(polys.optJSONArray(j), n)))
                }
                "Point" -> throw InvalidFile("La entidad $n es un punto. Para cargar puntos usa Importar puntos.")
                else -> throw InvalidFile("La entidad $n es de tipo ${type ?: "desconocido"}; se esperaba Polygon")
            }
        }
        if (out.isEmpty()) throw InvalidFile("El archivo debe contener polígonos de sectores")
        return out
    }

    private fun rings(array: JSONArray?, n: Int): List<List<LatLon>> {
        if (array == null || array.length() == 0) throw InvalidFile("La entidad $n no tiene anillos")
        return (0 until array.length()).map { j ->
            val ring = array.optJSONArray(j) ?: throw InvalidFile("La entidad $n tiene un anillo inválido")
            if (ring.length() < 4) throw InvalidFile("Cada anillo de la entidad $n necesita al menos 4 posiciones")
            (0 until ring.length()).map { k ->
                val xy = ring.optJSONArray(k) ?: throw InvalidFile("La entidad $n tiene una posición inválida")
                val lon = xy.optDouble(0, Double.NaN)
                val lat = xy.optDouble(1, Double.NaN)
                if (lat.isNaN() || lon.isNaN() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                    throw InvalidFile("La entidad $n tiene coordenadas fuera de rango")
                }
                LatLon(lat, lon)
            }
        }
    }
}
