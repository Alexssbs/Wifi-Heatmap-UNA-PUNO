package com.example.wifimapper.survey

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.annotation.VisibleForTesting
import com.example.wifimapper.survey.data.HeatmapExport
import com.example.wifimapper.survey.data.ProjectPackage
import com.example.wifimapper.survey.data.SectorsGeoJson
import com.example.wifimapper.survey.data.SurveyRepository
import com.example.wifimapper.survey.data.SurveySchema
import java.io.File
import java.io.OutputStream

/**
 * Base de datos del estudio de campo (campus.db). La versión 2 solo agrega columnas y tablas a la
 * de WiFiMapper 3.1, de modo que los puntos, visitas y mediciones guardados se conservan.
 * Ver [SurveySchema].
 */
class SurveyDb(context: Context, databaseName: String = "campus.db") :
    SQLiteOpenHelper(context, databaseName, null, SurveySchema.VERSION) {

    val sectorsFile = File(context.filesDir, SectorsGeoJson.FILE_NAME)

    /** Repositorio sobre la conexión de escritura (SQLiteDatabase es seguro entre hilos). */
    val repository: SurveyRepository by lazy { SurveyRepository(AndroidSql(writableDatabase)) }

    override fun onCreate(db: SQLiteDatabase) = SurveySchema.create(AndroidSql(db))

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        SurveySchema.migrate(AndroidSql(db), oldVersion, newVersion)

    /** ZIP para mapas de calor (mismo formato que la versión 3.1). */
    fun export(out: OutputStream) {
        HeatmapExport.write(AndroidSql(writableDatabase), readSectors(), out)
    }

    fun readSectors(): String? = if (sectorsFile.exists()) sectorsFile.readText() else null

    fun sectorsStore(): ProjectPackage.SectorsStore = FileSectorsStore(sectorsFile)

    /** Escribe sectores.geojson en un archivo temporal y lo coloca en su lugar solo al confirmar. */
    class FileSectorsStore(private val file: File) : ProjectPackage.SectorsStore {
        private val staged = File(file.parentFile, file.name + ".nuevo")

        override fun read(): String? = if (file.exists()) file.readText() else null

        override fun stage(text: String) = staged.writeText(text)

        override fun commitStaged() {
            if (!staged.exists()) return
            if (!staged.renameTo(file)) {
                file.writeText(staged.readText())
                staged.delete()
            }
        }

        override fun discardStaged() {
            staged.delete()
        }
    }

    companion object {
        @Volatile
        private var shared: SurveyDb? = null

        /** Instancia única para la app (la usan la pantalla y la sesión de medición). */
        fun get(context: Context): SurveyDb =
            shared ?: synchronized(this) {
                shared ?: SurveyDb(context.applicationContext).also { shared = it }
            }

        /** Las pruebas de interfaz usan una base aparte para no tocar campus.db. */
        @VisibleForTesting
        fun setInstanceForTests(db: SurveyDb?) {
            synchronized(this) { shared = db }
        }
    }
}
