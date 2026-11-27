package com.example.wifimapper.export

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import com.example.wifimapper.BuildConfig
import com.example.wifimapper.R
import com.example.wifimapper.data.ScanJson
import com.example.wifimapper.data.ScanStorage
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exportación de los escaneos. Corrige la versión 1, que dejaba el ZIP escondido en
 * Android/data (inaccesible desde Android 11) y lo generaba en el hilo de la pantalla.
 *
 * Ahora se puede:
 *  - guardar el ZIP en Descargas/WiFiMapper,
 *  - guardarlo donde el usuario elija (incluido Google Drive),
 *  - compartirlo (WhatsApp, Gmail, Bluetooth…),
 *  - compartir solo la tabla CSV o el KML para Google Earth.
 */
object ExportManager {

    const val MIME_ZIP = "application/zip"
    const val MIME_CSV = "text/csv"
    const val MIME_KML = "application/vnd.google-earth.kml+xml"

    private const val SHARE_MAX_AGE_MS = 60L * 60 * 1000

    enum class Kind(val extension: String, val mime: String) {
        ZIP("zip", MIME_ZIP),
        CSV("csv", MIME_CSV),
        KML("kml", MIME_KML),
    }

    sealed class Outcome {
        /** Guardado en un destino permanente (Descargas o el elegido por el usuario). */
        data class Saved(val displayName: String, val uri: Uri, val inDownloads: Boolean, val scans: Int) : Outcome()

        /** Archivo temporal listo para compartir. */
        data class ReadyToShare(val file: File, val mime: String, val scans: Int) : Outcome()

        object NoData : Outcome()

        data class Failed(val reason: String) : Outcome()
    }

    private class NoDataException : Exception()

    private data class Counts(val scans: Int, val scansWithGps: Int, val networks: Int)

    fun suggestedName(kind: Kind): String =
        "wifimapper_" + SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date()) + "." + kind.extension

    /** Guarda el ZIP en Descargas/WiFiMapper (Android 10 o superior). */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun saveZipToDownloads(context: Context, callback: (Outcome) -> Unit) {
        val app = context.applicationContext
        val name = suggestedName(Kind.ZIP)
        ScanStorage.runIo {
            val outcome = runCatchingOutcome {
                val resolver = app.contentResolver
                val values = ContentValues()
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                values.put(MediaStore.MediaColumns.MIME_TYPE, MIME_ZIP)
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/WiFiMapper")
                values.put(MediaStore.MediaColumns.IS_PENDING, 1)
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("Android no pudo crear el archivo en Descargas")
                try {
                    val out = resolver.openOutputStream(uri) ?: throw IOException("No se pudo abrir el archivo")
                    val counts = writeZip(app, out)
                    val done = ContentValues()
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(uri, done, null, null)
                    Outcome.Saved(name, uri, true, counts.scans)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            }
            ScanStorage.postMain { callback(outcome) }
        }
    }

    /** Guarda el ZIP en el destino que el usuario eligió con el selector de archivos. */
    fun saveZipToUri(context: Context, uri: Uri, callback: (Outcome) -> Unit) {
        val app = context.applicationContext
        ScanStorage.runIo {
            val outcome = runCatchingOutcome {
                val out = app.contentResolver.openOutputStream(uri) ?: throw IOException("No se pudo abrir el destino")
                val counts = writeZip(app, out)
                Outcome.Saved(displayName(app, uri), uri, false, counts.scans)
            }
            ScanStorage.postMain { callback(outcome) }
        }
    }

    /** Prepara un ZIP, CSV o KML temporal para compartir con otra app. */
    fun prepareForSharing(context: Context, kind: Kind, callback: (Outcome) -> Unit) {
        val app = context.applicationContext
        ScanStorage.runIo {
            val outcome = runCatchingOutcome {
                val dir = File(app.cacheDir, "exports").apply { mkdirs() }
                // Borra exportaciones viejas, sin tocar las recientes (otra app podría estar leyéndolas)
                val now = System.currentTimeMillis()
                dir.listFiles()?.forEach { if (now - it.lastModified() > SHARE_MAX_AGE_MS) it.delete() }
                val file = File(dir, suggestedName(kind))
                when (kind) {
                    Kind.ZIP -> {
                        val counts = writeZip(app, FileOutputStream(file))
                        Outcome.ReadyToShare(file, kind.mime, counts.scans)
                    }
                    Kind.CSV -> {
                        val agg = aggregate(app)
                        OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8).use { Csv.writeNetworks(agg, it) }
                        Outcome.ReadyToShare(file, kind.mime, agg.scans)
                    }
                    Kind.KML -> {
                        val agg = aggregate(app)
                        OutputStreamWriter(FileOutputStream(file), Charsets.UTF_8).use { Kml.write(agg, kmlTitle(), it) }
                        Outcome.ReadyToShare(file, kind.mime, agg.scans)
                    }
                }
            }
            ScanStorage.postMain { callback(outcome) }
        }
    }

    /** Abre el menú de compartir de Android. Devuelve false si ninguna app puede recibirlo. */
    fun share(activity: Activity, file: File, mime: String): Boolean {
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
        send.type = mime
        send.putExtra(Intent.EXTRA_STREAM, uri)
        send.putExtra(Intent.EXTRA_SUBJECT, file.name)
        send.clipData = ClipData.newRawUri(file.name, uri)
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, activity.getString(R.string.export_chooser))
        return try {
            activity.startActivity(chooser)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    private inline fun runCatchingOutcome(block: () -> Outcome): Outcome =
        try {
            block()
        } catch (e: NoDataException) {
            Outcome.NoData
        } catch (e: Exception) {
            Outcome.Failed(e.message ?: e.javaClass.simpleName)
        }

    private fun aggregate(context: Context): ExportAggregator {
        val files = ScanStorage.scanFiles(context)
        if (files.isEmpty()) throw NoDataException()
        val agg = ExportAggregator()
        for (f in files) {
            val scan = ScanJson.parse(f.readText(Charsets.UTF_8), f.lastModified()) ?: continue
            agg.add(scan)
        }
        if (agg.scans == 0) throw NoDataException()
        return agg
    }

    /** Escribe el ZIP completo en [output] (y lo cierra). */
    private fun writeZip(context: Context, output: OutputStream): Counts {
        val files = ScanStorage.scanFiles(context)
        if (files.isEmpty()) {
            output.close()
            throw NoDataException()
        }
        val agg = ExportAggregator()
        val zip = ZipOutputStream(BufferedOutputStream(output))
        try {
            val writer = OutputStreamWriter(zip, Charsets.UTF_8)

            // 1) Escaneos originales: es lo que lee el generador de mapas
            for (f in files) {
                val bytes = f.readBytes()
                val entry = ZipEntry(f.name)
                entry.time = f.lastModified()
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
                ScanJson.parse(String(bytes, Charsets.UTF_8), f.lastModified())?.let { agg.add(it) }
            }

            // 2) Tabla de redes
            zip.putNextEntry(ZipEntry("redes.csv"))
            Csv.writeNetworks(agg, writer)
            writer.flush()
            zip.closeEntry()

            // 3) Tabla de detecciones (se relee cada archivo para no llenar la memoria)
            zip.putNextEntry(ZipEntry("detecciones.csv"))
            Csv.writeDetectionsHeader(writer)
            for (f in files) {
                val scan = ScanJson.parse(f.readText(Charsets.UTF_8), f.lastModified()) ?: continue
                Csv.writeDetections(scan, writer)
            }
            writer.flush()
            zip.closeEntry()

            // 4) KML para Google Earth
            zip.putNextEntry(ZipEntry("mapa_redes.kml"))
            Kml.write(agg, kmlTitle(), writer)
            writer.flush()
            zip.closeEntry()

            // 5) Resumen y guía
            zip.putNextEntry(ZipEntry("resumen.json"))
            writer.write(summaryJson(agg).toString(2))
            writer.flush()
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("LEEME.txt"))
            writer.write(readme(agg))
            writer.flush()
            zip.closeEntry()

            zip.finish()
        } finally {
            zip.close()
        }
        return Counts(agg.scans, agg.scansWithGps, agg.networks.size)
    }

    private fun kmlTitle(): String =
        "WiFi Mapper " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())

    private fun summaryJson(agg: ExportAggregator): JSONObject {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val o = JSONObject()
        o.put("app", "WiFi Mapper")
        o.put("app_version", BuildConfig.VERSION_NAME)
        o.put("format_version", ScanJson.FORMAT_VERSION)
        o.put("exported_at", iso.format(Date()))
        o.put("device", Build.MANUFACTURER + " " + Build.MODEL)
        o.put("android_sdk", Build.VERSION.SDK_INT)
        o.put("scans", agg.scans)
        o.put("scans_with_gps", agg.scansWithGps)
        o.put("networks", agg.networks.size)
        o.put("detections", agg.detections)
        if (agg.scans > 0) {
            o.put("first_scan", iso.format(Date(agg.firstMs)))
            o.put("last_scan", iso.format(Date(agg.lastMs)))
        }
        return o
    }

    private fun readme(agg: ExportAggregator): String {
        val date = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date())
        return """
            |WiFi Mapper - exportación del $date
            |
            |${agg.scans} escaneos (${agg.scansWithGps} con posición GPS) y ${agg.networks.size} redes distintas.
            |
            |Contenido del ZIP
            |- scan_*.json: un archivo por escaneo (posición GPS + redes detectadas).
            |  Es lo que lee el generador de mapas (MapCreator/Wifi_map_generator.py).
            |- redes.csv: una fila por red con su mejor señal y la posición donde se midió.
            |- detecciones.csv: una fila por cada red en cada escaneo.
            |- mapa_redes.kml: ábrelo con Google Earth o impórtalo en Google My Maps.
            |- resumen.json: totales de esta exportación.
            |
            |Cómo generar el mapa interactivo
            |1. Copia este ZIP en la carpeta MapCreator del proyecto.
            |2. Ejecuta: python Wifi_map_generator.py
            |3. Abre resultados/mapa_wifi.html en el navegador.
            |""".trimMargin().replace("\n", "\r\n")
    }

    /** Nombre visible de un documento elegido con el selector de Android. */
    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrEmpty()) return name
                }
            }
        } catch (e: Exception) {
            // Algunos proveedores no informan el nombre: se usa el del Uri
        }
        return uri.lastPathSegment ?: "wifimapper.zip"
    }
}
