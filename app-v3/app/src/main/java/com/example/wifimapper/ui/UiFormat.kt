package com.example.wifimapper.ui

import android.content.Context
import com.example.wifimapper.R
import com.example.wifimapper.util.WifiUtils
import java.util.Locale

/** Textos y colores que se repiten en varias pantallas. */
object UiFormat {

    fun ssid(context: Context, ssid: String): String =
        ssid.ifEmpty { context.getString(R.string.hidden_network) }

    fun bandLabel(context: Context, band: String): String = when (band) {
        WifiUtils.BAND_24 -> context.getString(R.string.band_24)
        WifiUtils.BAND_5 -> context.getString(R.string.band_5)
        WifiUtils.BAND_6 -> context.getString(R.string.band_6)
        else -> context.getString(R.string.band_unknown)
    }

    fun bandColorRes(band: String): Int = when (band) {
        WifiUtils.BAND_24 -> R.color.wm_band_24
        WifiUtils.BAND_5 -> R.color.wm_band_5
        WifiUtils.BAND_6 -> R.color.wm_band_6
        else -> R.color.wm_band_unknown
    }

    fun securityLabel(context: Context, security: String): String =
        if (security == WifiUtils.SEC_OPEN) context.getString(R.string.security_open) else security

    fun securityDescription(context: Context, security: String): String = context.getString(
        when (security) {
            WifiUtils.SEC_OPEN -> R.string.security_desc_open
            WifiUtils.SEC_WEP -> R.string.security_desc_wep
            WifiUtils.SEC_WPA -> R.string.security_desc_wpa
            WifiUtils.SEC_WPA2 -> R.string.security_desc_wpa2
            WifiUtils.SEC_WPA2_WPA3 -> R.string.security_desc_wpa2_wpa3
            WifiUtils.SEC_WPA3 -> R.string.security_desc_wpa3
            WifiUtils.SEC_OWE -> R.string.security_desc_owe
            WifiUtils.SEC_WAPI -> R.string.security_desc_wapi
            else -> R.string.security_desc_enterprise
        }
    )

    /** "12 s", "4 min", "2 h". */
    fun duration(context: Context, ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return when {
            s < 60 -> context.getString(R.string.time_seconds, s.toInt())
            s < 3600 -> context.getString(R.string.time_minutes, (s / 60).toInt())
            else -> context.getString(R.string.time_hours, (s / 3600).toInt())
        }
    }

    /** Cronómetro "00:12:34". */
    fun clock(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    }

    fun coordinate(value: Double): String = String.format(Locale.US, "%.6f", value)

    /** Tamaño legible: "850 KB", "1,2 MB". */
    fun bytes(size: Long): String = when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> String.format(WifiUtils.SPANISH, "%.0f KB", size / 1024.0)
        else -> String.format(WifiUtils.SPANISH, "%.1f MB", size / (1024.0 * 1024.0))
    }
}
