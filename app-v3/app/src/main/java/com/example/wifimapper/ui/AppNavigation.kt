package com.example.wifimapper.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.core.view.MenuItemCompat
import androidx.core.view.WindowCompat
import com.example.wifimapper.R
import com.example.wifimapper.survey.SurveyActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView

/**
 * Navegación común de las cuatro pestañas (Medir, Mapa, Redes y Resultados). Redes es otra
 * actividad: se abre y se cierra sin animación para que se sienta como una pestaña más.
 */
object AppNavigation {

    const val EXTRA_SECTION = "section"
    const val SECTION_MEASURE = "Medir"
    const val SECTION_MAP = "Mapa"
    const val SECTION_RESULTS = "Resultados"

    private const val LEGACY_NAV_SCRIM = 0x66000000

    fun setup(nav: BottomNavigationView, selectedItemId: Int) {
        nav.labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
        for (i in 0 until nav.menu.size()) {
            val item = nav.menu.getItem(i)
            MenuItemCompat.setContentDescription(item, item.title)
        }
        nav.selectedItemId = selectedItemId
    }

    fun sectionFor(itemId: Int): String? = when (itemId) {
        R.id.nav_measure -> SECTION_MEASURE
        R.id.nav_map -> SECTION_MAP
        R.id.nav_results -> SECTION_RESULTS
        else -> null
    }

    fun openNetworks(activity: Activity) {
        activity.startActivity(
            Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
    }

    fun openSurvey(activity: Activity, section: String) {
        activity.startActivity(
            Intent(activity, SurveyActivity::class.java)
                .setFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                .putExtra(EXTRA_SECTION, section)
        )
    }

    /** Pantalla de borde a borde con barras del sistema transparentes (igual en todas las pestañas). */
    fun applyEdgeToEdge(activity: Activity) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        // Antes de Android 8.1 los botones de navegación son siempre blancos: se oscurece su fondo
        @Suppress("DEPRECATION")
        window.navigationBarColor =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 || night) Color.TRANSPARENT else LEGACY_NAV_SCRIM
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1
    }
}
