package com.example.wifimapper.survey

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class SurveyExportTest {
    @Test fun exportsBothAbsenceAndNumericSignal() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        val testName="test-survey-export.db"
        app.deleteDatabase(testName)
        val store=SurveyDb(app,testName)
        try {
            val db=store.writableDatabase
            db.execSQL("INSERT INTO visitas(id,estado) VALUES(1,'Detectada'),(2,'No detectada')")
            db.execSQL("INSERT INTO escaneos VALUES(10,1,100),(20,2,200)")
            db.execSQL("INSERT INTO detecciones VALUES(10,'radio',-68,2412,1)")
            val bytes=ByteArrayOutputStream()
            store.export(bytes)
            val tables=mutableMapOf<String,String>()
            ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
                while(true) {
                    val entry=zip.nextEntry ?: break
                    tables[entry.name]=zip.readBytes().toString(Charsets.UTF_8)
                }
            }
            val rows=tables.getValue("puntos_medidos.csv").lines()
            assertTrue(rows[1].endsWith("Detectada,1,1,-68,-68.0"))
            assertTrue(rows[2].endsWith("No detectada,1,0,,"))
            assertTrue(tables.getValue("detecciones.csv").contains("10,radio,-68,2412,1"))
            assertTrue(tables.getValue("escaneos.csv").contains("20,2,200"))
        } finally { store.close() }
    }
}
