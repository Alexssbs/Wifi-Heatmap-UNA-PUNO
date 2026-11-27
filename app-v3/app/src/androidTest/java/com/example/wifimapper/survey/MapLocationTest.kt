package com.example.wifimapper.survey

import android.Manifest
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.swipeLeft
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.example.wifimapper.R
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Escenario 1: ubicación simulada con la pestaña Mapa visible. El punto azul se actualiza sin
 * cambiar de pestaña; «Seguir» mueve la cámara; arrastrar el mapa lo desactiva y el control queda
 * visible; cambiar de pestaña detiene y reanuda la escucha sin duplicarla y conserva la cámara.
 */
@RunWith(AndroidJUnit4::class)
class MapLocationTest {

    @get:Rule
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    private fun fix(lat: Double, lon: Double, accuracy: Float) = Location(LocationManager.GPS_PROVIDER).apply {
        latitude = lat
        longitude = lon
        this.accuracy = accuracy
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    @Test
    fun ubicacionEnVivoYSeguimiento() {
        ActivityScenario.launch(SurveyActivity::class.java).use { scenario ->
            onView(withContentDescription("Mapa")).perform(click())
            onView(withText("Mapa del campus")).check(matches(isDisplayed()))

            var zoom = 0.0
            scenario.onActivity { a ->
                a.useOnlySimulatedLocations()
                val map = a.mapScreenForTest!!
                assertTrue(a.isLocationTrackingForTest)
                map.mapView.controller.setZoom(18.0)
                zoom = map.mapView.zoomLevelDouble
                a.simulateLocation(fix(-15.8240, -70.0160, 6f))
                assertEquals(-15.8240, map.dotFix!!.lat, 1e-9)
                assertFalse(map.isFollowing)
            }

            // Seguir ubicación: la cámara acompaña la nueva posición y conserva el zoom
            onView(withId(R.id.fab_follow)).perform(click())
            scenario.onActivity { a ->
                assertTrue(a.mapScreenForTest!!.isFollowing)
                a.simulateLocation(fix(-15.8250, -70.0170, 5f))
            }
            SystemClock.sleep(2_500)
            scenario.onActivity { a ->
                val map = a.mapScreenForTest!!
                assertEquals(-15.8250, map.dotFix!!.lat, 1e-9)
                assertEquals(-15.8250, map.mapView.mapCenter.latitude, 3e-4)
                assertEquals(-70.0170, map.mapView.mapCenter.longitude, 3e-4)
                assertEquals(zoom, map.mapView.zoomLevelDouble, 0.01)
            }

            // Arrastrar el mapa desactiva el seguimiento; el control queda visible para reactivarlo
            onView(withId(R.id.map_holder)).perform(swipeLeft())
            scenario.onActivity { a -> assertFalse(a.mapScreenForTest!!.isFollowing) }
            onView(withId(R.id.fab_follow)).check(matches(allOf(isDisplayed(), withText("Seguir"))))

            // Sin seguimiento, una posición nueva mueve el punto pero no la cámara
            var lat = 0.0
            var lon = 0.0
            scenario.onActivity { a ->
                val map = a.mapScreenForTest!!
                lat = map.mapView.mapCenter.latitude
                lon = map.mapView.mapCenter.longitude
                a.simulateLocation(fix(-15.8260, -70.0180, 5f))
                assertEquals(-15.8260, map.dotFix!!.lat, 1e-9)
            }
            SystemClock.sleep(1_500)
            scenario.onActivity { a ->
                val map = a.mapScreenForTest!!
                assertEquals(lat, map.mapView.mapCenter.latitude, 1e-7)
                assertEquals(lon, map.mapView.mapCenter.longitude, 1e-7)
            }

            // Otra pestaña: la escucha se detiene; al volver se reanuda y la cámara sigue igual
            onView(withContentDescription("Resultados")).perform(click())
            scenario.onActivity { a -> assertFalse(a.isLocationTrackingForTest) }
            onView(withContentDescription("Mapa")).perform(click())
            scenario.onActivity { a ->
                val map = a.mapScreenForTest!!
                assertTrue(a.isLocationTrackingForTest)
                assertEquals(lat, map.mapView.mapCenter.latitude, 1e-7)
                assertEquals(lon, map.mapView.mapCenter.longitude, 1e-7)
                assertEquals(zoom, map.mapView.zoomLevelDouble, 0.01)
                assertEquals(-15.8260, map.dotFix!!.lat, 1e-9)
            }
        }
    }
}
