package com.example.wifimapper.survey

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SurveySectionsTest {
    @Test fun navigateThroughFourSections() {
        ActivityScenario.launch(SurveyActivity::class.java).use {
            onView(withText("Medición por punto")).check(matches(isDisplayed()))
            onView(withContentDescription("Mapa")).perform(click())
            onView(withText("Mapa del campus")).check(matches(isDisplayed()))
            onView(withContentDescription("Redes")).perform(click())
            onView(withId(com.example.wifimapper.R.id.radar)).check(matches(isDisplayed()))
            onView(withContentDescription("Resultados")).perform(click())
            onView(withText("Exportar para mapa de calor")).check(matches(isDisplayed()))
        }
    }
}
