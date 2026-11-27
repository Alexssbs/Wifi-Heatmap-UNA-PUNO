package com.example.wifimapper.survey.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/**
 * puntos.geojson: recorrido planificado reutilizable entre teléfonos y con QGIS.
 *
 * FeatureCollection de geometrías Point en orden [longitud, latitud] (WGS84). Cada entidad trae
 * en properties: uid (identificador estable), etiqueta (visible, p. ej. P03), referencia, sector,
 * piso y archivado. También se aceptan archivos hechos en otra herramienta: si una entidad no trae
 * uid se le asigna uno derivado de su contenido, así importar el mismo archivo dos veces no duplica.
 */
object PointsGeoJson {

    const val FORMAT = "wifimapper-puntos"
    const val VERSION = 1
    const val FILE_NAME = "puntos.geojson"
    const val MIME = "application/geo+json"

    class InvalidFile(message: String) : Exception(message)

    data class IncomingPoint(
        val uid: String,
        val label: String?,
        val reference: String,
        val sector: String,
        val floor: String,
        val lat: Double,
        val lon: Double,
        val archived: Boolean,
        /** true si el archivo no traía uid y se derivó del contenido. */
        val uidDerived: Boolean,
    )

    data class Conflict(val incoming: IncomingPoint, val local: SurveyPoint, val differences: List<String>)

    data class Plan(
        val toAdd: List<IncomingPoint>,
        val identical: List<IncomingPoint>,
        val conflicts: List<Conflict>,
        /** Puntos nuevos cuya etiqueta ya usa otro punto de este teléfono (no se fusionan). */
        val labelClashes: List<IncomingPoint>,
    ) {
        val total: Int get() = toAdd.size + identical.size + conflicts.size
    }

    data class Outcome(val added: Int, val replaced: Int, val unchanged: Int)

    // ------------------------------------------------------------------ exportar

    fun write(points: List<SurveyPoint>, appVersion: String, nowMs: Long): String {
        val features = JSONArray()
        for (p in points) {
            val props = JSONObject()
            props.put("uid", p.uid)
            props.put("etiqueta", p.label)
            props.put("referencia", p.reference)
            props.put("sector", p.sector)
            props.put("piso", p.floor)
            props.put("archivado", p.archived)
            props.put("id_local", p.id)
            val coords = JSONArray()
            coords.put(p.lon)
            coords.put(p.lat)
            val geometry = JSONObject()
            geometry.put("type", "Point")
            geometry.put("coordinates", coords)
            val feature = JSONObject()
            feature.put("type", "Feature")
            feature.put("id", p.uid)
            feature.put("geometry", geometry)
            feature.put("properties", props)
            features.put(feature)
        }
        val info = JSONObject()
        info.put("formato", FORMAT)
        info.put("version_formato", VERSION)
        info.put("version_app", appVersion)
        info.put("exportado_unix_ms", nowMs)
        info.put("puntos", points.size)
        val root = JSONObject()
        root.put("type", "FeatureCollection")
        root.put("name", "puntos")
        root.put("wifimapper", info)
        root.put("features", features)
        return root.toString(1)
    }

    // ------------------------------------------------------------------ leer y validar

    fun parse(text: String): List<IncomingPoint> {
        val root = try {
            JSONObject(text.removePrefix("﻿"))
        } catch (e: JSONException) {
            throw InvalidFile("El archivo no es un GeoJSON válido")
        }
        if (root.optStringOrNull("type") != "FeatureCollection") {
            throw InvalidFile("El archivo debe ser una FeatureCollection de GeoJSON")
        }
        val features = root.optJSONArray("features") ?: throw InvalidFile("El archivo no tiene la lista «features»")
        if (features.length() == 0) throw InvalidFile("El archivo no contiene puntos")

        val result = ArrayList<IncomingPoint>()
        val seen = HashSet<String>()
        for (i in 0 until features.length()) {
            val n = i + 1
            val feature = features.optJSONObject(i) ?: throw InvalidFile("La entidad $n no es un objeto GeoJSON")
            if (feature.optStringOrNull("type") != "Feature") throw InvalidFile("La entidad $n no es de tipo Feature")
            val geometry = feature.optJSONObject("geometry") ?: throw InvalidFile("La entidad $n no tiene geometría")
            val type = geometry.optStringOrNull("type")
            if (type != "Point") {
                val hint = if (type == "Polygon" || type == "MultiPolygon") " Parece un archivo de sectores: usa Importar sectores." else ""
                throw InvalidFile("La entidad $n es de tipo ${type ?: "desconocido"}; se esperaba Point.$hint")
            }
            val coords = geometry.optJSONArray("coordinates")
            if (coords == null || coords.length() < 2) throw InvalidFile("La entidad $n no tiene coordenadas [longitud, latitud]")
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lon.isNaN() || lat.isNaN()) throw InvalidFile("La entidad $n tiene coordenadas que no son números")
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                throw InvalidFile("La entidad $n está fuera de rango (lat $lat, lon $lon). El orden debe ser [longitud, latitud].")
            }
            val props = feature.optJSONObject("properties") ?: JSONObject()
            val label = props.optStringOrNull("etiqueta")?.trim()?.takeIf { it.isNotEmpty() }
            val reference = (props.optStringOrNull("referencia") ?: props.optStringOrNull("nombre") ?: props.optStringOrNull("name"))
                ?.trim().orEmpty()
            val sector = props.optStringOrNull("sector")?.trim().orEmpty()
            val floor = props.optStringOrNull("piso")?.trim().orEmpty()
            val archived = props.optFlag("archivado")
            val explicitUid = (props.optStringOrNull("uid") ?: feature.optStringOrNull("id"))?.trim()?.takeIf { it.isNotEmpty() }
            if (explicitUid != null && (explicitUid.length > 100 || explicitUid.any { it < ' ' })) {
                throw InvalidFile("La entidad $n tiene un identificador no válido")
            }
            val uid = explicitUid ?: derivedUid(lon, lat, label, reference, sector, floor)
            if (!seen.add(uid)) throw InvalidFile("El identificador $uid aparece más de una vez")
            result.add(
                IncomingPoint(
                    uid = uid,
                    label = label,
                    reference = reference.ifEmpty { label ?: "Punto importado" },
                    sector = sector,
                    floor = floor,
                    lat = lat,
                    lon = lon,
                    archived = archived,
                    uidDerived = explicitUid == null,
                )
            )
        }
        return result
    }

    private fun derivedUid(lon: Double, lat: Double, label: String?, reference: String, sector: String, floor: String): String {
        val key = String.format(Locale.US, "wifimapper-punto|%.7f|%.7f|%s|%s|%s|%s", lon, lat, label.orEmpty(), reference, sector, floor)
        return UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
    }

    // ------------------------------------------------------------------ planificar y aplicar

    fun plan(repo: SurveyRepository, incoming: List<IncomingPoint>): Plan {
        val toAdd = ArrayList<IncomingPoint>()
        val identical = ArrayList<IncomingPoint>()
        val conflicts = ArrayList<Conflict>()
        val clashes = ArrayList<IncomingPoint>()
        for (p in incoming) {
            val local = repo.pointByUid(p.uid)
            if (local == null) {
                toAdd.add(p)
                if (p.label != null && repo.pointWithLabel(p.label) != null) clashes.add(p)
            } else {
                val diff = differences(p, local)
                if (diff.isEmpty()) identical.add(p) else conflicts.add(Conflict(p, local, diff))
            }
        }
        return Plan(toAdd, identical, conflicts, clashes)
    }

    /**
     * Aplica la importación en una sola transacción. Se vuelve a planificar dentro de ella para
     * trabajar con el estado actual de la base.
     */
    fun apply(repo: SurveyRepository, incoming: List<IncomingPoint>, replaceConflicts: Boolean, nowMs: Long = System.currentTimeMillis()): Outcome =
        repo.db.transaction {
            val plan = plan(repo, incoming)
            for (p in plan.toAdd) {
                val label = p.label ?: repo.nextLabel()
                repo.db.insert(
                    "INSERT INTO puntos(uid,etiqueta,referencia,sector,piso,lat,lon,archivado,creado,modificado) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    p.uid, label, p.reference, p.sector, p.floor, p.lat, p.lon, if (p.archived) 1 else 0, nowMs, nowMs,
                )
                repo.rememberLabel(label)
            }
            var replaced = 0
            if (replaceConflicts) {
                for (c in plan.conflicts) {
                    val p = c.incoming
                    repo.db.exec(
                        "UPDATE puntos SET etiqueta=?,referencia=?,sector=?,piso=?,lat=?,lon=?,archivado=?,modificado=? WHERE id=?",
                        p.label ?: c.local.label, p.reference, p.sector, p.floor, p.lat, p.lon, if (p.archived) 1 else 0, nowMs, c.local.id,
                    )
                    p.label?.let { repo.rememberLabel(it) }
                    replaced++
                }
            }
            Outcome(added = plan.toAdd.size, replaced = replaced, unchanged = plan.identical.size + plan.conflicts.size - replaced)
        }

    fun differences(p: IncomingPoint, local: SurveyPoint): List<String> {
        val out = ArrayList<String>()
        if (p.label != null && p.label != local.label) out.add("etiqueta: ${local.label} → ${p.label}")
        if (p.reference != local.reference) out.add("referencia: «${local.reference}» → «${p.reference}»")
        if (p.sector != local.sector) out.add("sector: «${local.sector}» → «${p.sector}»")
        if (p.floor != local.floor) out.add("piso: «${local.floor}» → «${p.floor}»")
        if (!sameCoordinate(p.lat, local.lat) || !sameCoordinate(p.lon, local.lon)) {
            out.add(String.format(Locale.US, "coordenadas: %.6f, %.6f → %.6f, %.6f", local.lat, local.lon, p.lat, p.lon))
        }
        if (p.archived != local.archived) out.add(if (p.archived) "archivado en el archivo" else "activo en el archivo")
        return out
    }

    fun sameCoordinate(a: Double, b: Double): Boolean = abs(a - b) < 1e-9
}

/** Texto de una propiedad, o null si falta o es JSON null (Android devolvería "null"). */
internal fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return when (val v = opt(key)) {
        is String -> v
        is Number, is Boolean -> v.toString()
        else -> null
    }
}

internal fun JSONObject.optFlag(key: String): Boolean {
    if (!has(key) || isNull(key)) return false
    return when (val v = opt(key)) {
        is Boolean -> v
        is Number -> v.toInt() != 0
        is String -> v.trim().lowercase(Locale.ROOT) in setOf("true", "1", "si", "sí", "yes")
        else -> false
    }
}
