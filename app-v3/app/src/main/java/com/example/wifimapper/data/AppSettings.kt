package com.example.wifimapper.data

import android.content.Context
import android.content.SharedPreferences

/** Preferencias del usuario guardadas en el teléfono. */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Segundos entre pedidos de escaneo. */
    var scanIntervalSec: Int
        get() = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL).coerceIn(5, 120)
        set(value) = prefs.edit().putInt(KEY_INTERVAL, value).apply()

    /** Precisión GPS máxima (m) para guardar la posición; 0 = sin límite. */
    var maxGpsAccuracyM: Int
        get() = prefs.getInt(KEY_ACCURACY, DEFAULT_ACCURACY).coerceAtLeast(0)
        set(value) = prefs.edit().putInt(KEY_ACCURACY, value).apply()

    var keepScreenOn: Boolean
        get() = prefs.getBoolean(KEY_SCREEN, true)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN, value).apply()

    /** Orden de la lista: ver [SORT_SIGNAL], [SORT_NAME], [SORT_CHANNEL], [SORT_RECENT]. */
    var sortMode: Int
        get() = prefs.getInt(KEY_SORT, SORT_SIGNAL)
        set(value) = prefs.edit().putInt(KEY_SORT, value).apply()

    companion object {
        private const val FILE = "ajustes"
        private const val KEY_INTERVAL = "intervalo_escaneo_s"
        private const val KEY_ACCURACY = "precision_gps_m"
        private const val KEY_SCREEN = "pantalla_encendida"
        private const val KEY_SORT = "orden_lista"

        const val DEFAULT_INTERVAL = 10
        const val DEFAULT_ACCURACY = 50

        const val SORT_SIGNAL = 0
        const val SORT_NAME = 1
        const val SORT_CHANNEL = 2
        const val SORT_RECENT = 3

        val INTERVAL_OPTIONS = intArrayOf(5, 10, 15, 30)
        val ACCURACY_OPTIONS = intArrayOf(10, 20, 50, 100, 0)
    }
}
