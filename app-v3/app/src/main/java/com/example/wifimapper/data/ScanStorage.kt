package com.example.wifimapper.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Guarda y lee los escaneos en la memoria interna de la app (carpeta wifi_logs).
 *
 * Todo el acceso a disco pasa por UN solo hilo de fondo: así la interfaz nunca se
 * congela y una exportación siempre ve los escaneos que se estaban guardando.
 */
object ScanStorage {

    private const val TAG = "ScanStorage"
    private const val DIR_NAME = "wifi_logs"
    private const val HEAD_CHARS = 2048

    private val io: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "wifimapper-io").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    data class Summary(
        val scans: Int,
        val scansWithGps: Int,
        val bytes: Long,
    )

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    /** Ejecuta [task] en el hilo de disco. */
    fun runIo(task: () -> Unit) {
        io.execute {
            try {
                task()
            } catch (e: Throwable) {
                Log.e(TAG, "Error en tarea de disco", e)
            }
        }
    }

    /** Publica [task] en el hilo principal. */
    fun postMain(task: () -> Unit) {
        main.post(task)
    }

    /** Guarda un escaneo como JSON (primero en un temporal y luego lo renombra). */
    fun save(context: Context, record: ScanRecord) {
        val app = context.applicationContext
        runIo {
            val folder = dir(app)
            val name = "scan_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(record.timeMs)) + ".json"
            val target = uniqueFile(folder, name)
            val tmp = File(folder, target.name + ".tmp")
            tmp.writeText(ScanJson.toJson(record).toString(2), Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** Archivos de escaneo ordenados por nombre (= por fecha). Llamar desde el hilo de disco. */
    fun scanFiles(context: Context): List<File> {
        val files = dir(context).listFiles { f ->
            f.isFile && f.name.startsWith("scan_") && f.name.endsWith(".json")
        } ?: return emptyList()
        return files.sortedBy { it.name }
    }

    /** Cuenta escaneos guardados y cuántos tienen GPS; responde en el hilo principal. */
    fun summarize(context: Context, callback: (Summary) -> Unit) {
        val app = context.applicationContext
        runIo {
            val files = scanFiles(app)
            var withGps = 0
            var bytes = 0L
            val buffer = CharArray(HEAD_CHARS)
            for (f in files) {
                bytes += f.length()
                // "location" se escribe antes que "results": basta con leer el comienzo del archivo
                val head = try {
                    f.bufferedReader(Charsets.UTF_8).use { r ->
                        val n = r.read(buffer)
                        if (n > 0) String(buffer, 0, n) else ""
                    }
                } catch (e: Exception) {
                    continue
                }
                if (head.contains("\"location\"") && head.contains("\"lat\"")) withGps++
            }
            val summary = Summary(files.size, withGps, bytes)
            postMain { callback(summary) }
        }
    }

    /** Borra todos los escaneos guardados; responde con la cantidad borrada. */
    fun clearAll(context: Context, callback: (Int) -> Unit) {
        val app = context.applicationContext
        runIo {
            var deleted = 0
            dir(app).listFiles()?.forEach { f ->
                if (f.isFile && f.delete()) deleted++
            }
            val count = deleted
            postMain { callback(count) }
        }
    }

    private fun uniqueFile(folder: File, name: String): File {
        var candidate = File(folder, name)
        var n = 1
        while (candidate.exists()) {
            candidate = File(folder, name.removeSuffix(".json") + "_$n.json")
            n++
        }
        return candidate
    }
}
