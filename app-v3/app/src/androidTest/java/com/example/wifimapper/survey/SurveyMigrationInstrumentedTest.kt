package com.example.wifimapper.survey

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.wifimapper.survey.data.HeatmapExport
import com.example.wifimapper.survey.data.SurveySchema
import com.example.wifimapper.survey.data.VisitState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Actualización desde WiFiMapper 3.1 con la SQLite real del teléfono: se crea campus.db en
 * versión 1 con el esquema exacto de 3.1 y se abre con la versión actual.
 */
@RunWith(AndroidJUnit4::class)
class SurveyMigrationInstrumentedTest {

    private fun tables(sql: AndroidSql): Map<String, String> {
        val out = ByteArrayOutputStream()
        HeatmapExport.write(sql, null, out)
        val map = LinkedHashMap<String, String>()
        ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                map[e.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return map
    }

    @Test
    fun actualizarDesde31ConservaElHistorial() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-migracion-31.db"
        app.deleteDatabase(name)
        val path = app.getDatabasePath(name)
        path.parentFile?.mkdirs()

        // Base tal como la dejaba la versión 3.1
        val old = SQLiteDatabase.openOrCreateDatabase(path, null)
        old.execSQL("CREATE TABLE puntos(id INTEGER PRIMARY KEY, referencia TEXT, sector TEXT, piso TEXT, lat REAL, lon REAL)")
        old.execSQL(
            """CREATE TABLE visitas(id INTEGER PRIMARY KEY, punto INTEGER, inicio INTEGER, fin INTEGER,
            ssid TEXT, meta INTEGER, lat REAL, lon REAL, origen TEXT, precision REAL, estado TEXT,
            referencia TEXT, sector TEXT, piso TEXT)"""
        )
        old.execSQL("CREATE TABLE escaneos(id INTEGER PRIMARY KEY, visita INTEGER, fecha INTEGER)")
        old.execSQL("CREATE TABLE detecciones(escaneo INTEGER, bssid TEXT, rssi INTEGER, frecuencia INTEGER, canal INTEGER)")
        old.execSQL("INSERT INTO puntos VALUES(1,'Puerta principal','Administración','Exterior',-15.8241,-70.0158)")
        old.execSQL("INSERT INTO puntos VALUES(2,'Biblioteca','Biblioteca','Piso 1',-15.8250,-70.0170)")
        old.execSQL("INSERT INTO puntos VALUES(3,'Comedor','Bienestar','Exterior',-15.8262,-70.0181)")
        old.execSQL("INSERT INTO visitas VALUES(1,1,1000,91000,'UNAP WIFI',3,-15.82412,-70.01581,'gps',6.0,'Detectada','Puerta principal','Administración','Exterior')")
        old.execSQL("INSERT INTO visitas VALUES(2,2,2000,92000,'UNAP WIFI',3,-15.8250,-70.0170,'plano',NULL,'No detectada','Biblioteca','Biblioteca','Piso 1')")
        old.execSQL("INSERT INTO escaneos VALUES(1,1,5000),(2,1,35000),(3,1,65000),(4,2,6000),(5,2,36000),(6,2,66000)")
        old.execSQL("INSERT INTO detecciones VALUES(1,'aa:bb:cc:00:00:01',-63,2437,6),(2,'aa:bb:cc:00:00:01',-66,2437,6)")
        old.version = 1
        val before = tables(AndroidSql(old))
        old.close()

        val store = SurveyDb(app, name)
        try {
            val db = store.writableDatabase
            assertEquals(SurveySchema.VERSION, db.version)
            assertEquals(before, tables(AndroidSql(db)))
            val repo = store.repository
            assertEquals(listOf("P01", "P02", "P03"), repo.points().map { it.label })
            assertTrue(repo.points().all { it.uid.isNotBlank() })
            val summaries = repo.pointSummaries(archived = false).associateBy { it.point.label }
            assertEquals(VisitState.DETECTED, summaries.getValue("P01").status)
            assertEquals(VisitState.NOT_DETECTED, summaries.getValue("P02").status)
            assertEquals(VisitState.PENDING, summaries.getValue("P03").status)
            val v1 = repo.visitSummary(1)!!
            assertEquals(3, v1.validScans)
            assertEquals(2, v1.detectedScans)
            assertEquals(-63, v1.rssiMax)
            assertEquals(-64.5, v1.rssiMedian!!, 0.0)
            assertEquals(-15.82412, v1.visit.lat!!, 0.0)
            assertEquals(2, repo.db.query("SELECT count(*) n FROM visitas WHERE uid IS NOT NULL").first().long("n")?.toInt())
        } finally {
            store.close()
            app.deleteDatabase(name)
        }
    }
}
