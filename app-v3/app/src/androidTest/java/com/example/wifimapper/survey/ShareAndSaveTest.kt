package com.example.wifimapper.survey

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.intent.matcher.IntentMatchers.hasExtra
import androidx.test.espresso.intent.matcher.IntentMatchers.hasType
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.wifimapper.survey.data.PointsGeoJson
import com.example.wifimapper.survey.data.ProjectPackage
import com.example.wifimapper.survey.ui.ExchangeUi
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Escenario 6: «Guardar archivo» abre el selector de documentos de Android y «Compartir» la hoja
 * del sistema; en ambos casos el archivo recibido es válido. Usa una base aparte (no campus.db).
 */
@RunWith(AndroidJUnit4::class)
class ShareAndSaveTest {

    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: SurveyDb

    @Before
    fun setUp() {
        app.deleteDatabase(DB)
        db = SurveyDb(app, DB)
        SurveyDb.setInstanceForTests(db)
        db.repository.createPoint("Puerta principal", "Administración", "Exterior", -15.8241, -70.0158)
        db.repository.createPoint("Biblioteca", "Biblioteca", "Piso 1", -15.8250, -70.0170)
        Intents.init()
    }

    @After
    fun tearDown() {
        Intents.release()
        SurveyDb.setInstanceForTests(null)
        db.close()
        app.deleteDatabase(DB)
    }

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { "Tiempo de espera agotado" }
            SystemClock.sleep(100)
        }
    }

    @Test
    fun compartirEntregaUnArchivoValido() {
        intending(hasAction(Intent.ACTION_CHOOSER)).respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, null))
        ActivityScenario.launch(SurveyActivity::class.java).use { scenario ->
            scenario.onActivity { it.exchange.share(ExchangeUi.Kind.POINTS) }
            waitUntil { Intents.getIntents().any { it.action == Intent.ACTION_CHOOSER } }
            val chooser = Intents.getIntents().last { it.action == Intent.ACTION_CHOOSER }
            @Suppress("DEPRECATION")
            val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            assertNotNull(send)
            assertEquals(Intent.ACTION_SEND, send!!.action)
            assertEquals(PointsGeoJson.MIME, send.type)
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            @Suppress("DEPRECATION")
            val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertEquals("content", uri.scheme)
            val text = app.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            val points = PointsGeoJson.parse(text)
            assertEquals(2, points.size)
            assertEquals(setOf("P01", "P02"), points.mapNotNull { it.label }.toSet())
        }
    }

    @Test
    fun guardarArchivoUsaElSelectorDeAndroid() {
        val file = File(app.cacheDir, "exports/prueba-guardar/proyecto_wifi.zip")
        file.parentFile!!.mkdirs()
        file.delete()
        file.createNewFile()
        val uri = FileProvider.getUriForFile(app, app.packageName + ".fileprovider", file)
        intending(hasAction(Intent.ACTION_CREATE_DOCUMENT)).respondWith(
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        )
        ActivityScenario.launch(SurveyActivity::class.java).use { scenario ->
            scenario.onActivity { it.exchange.save(ExchangeUi.Kind.PROJECT) }
            intended(
                allOf(
                    hasAction(Intent.ACTION_CREATE_DOCUMENT),
                    hasType(ExchangeUi.MIME_ZIP),
                    hasExtra(Intent.EXTRA_TITLE, ProjectPackage.FILE_NAME),
                )
            )
            waitUntil { file.length() > 0 }
            SystemClock.sleep(500)
            val parsed = ProjectPackage.read(file.inputStream())
            assertEquals(2, parsed.points.size)
            assertEquals(0, parsed.visits.size)
        }
        file.parentFile!!.deleteRecursively()
    }

    companion object {
        private const val DB = "test-compartir.db"
    }
}
