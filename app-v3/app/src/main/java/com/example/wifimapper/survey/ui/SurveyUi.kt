package com.example.wifimapper.survey.ui

import android.content.Context
import android.content.res.ColorStateList
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.example.wifimapper.R
import com.example.wifimapper.survey.data.LocationOrigin
import com.example.wifimapper.survey.data.VisitRecord
import com.example.wifimapper.survey.data.VisitState
import com.google.android.material.chip.Chip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Presentación común de estados, fechas y chips (mismo lenguaje visual que Redes). */
object SurveyUi {

    const val LEVEL_NEUTRAL = 0
    const val LEVEL_GOOD = 1
    const val LEVEL_WARN = 2
    const val LEVEL_BAD = 3

    /** Ícono con la forma de cada estado: círculo, cuadrado, triángulo y rombo. */
    fun stateIcon(state: String?): Int = when (state) {
        VisitState.DETECTED -> R.drawable.ic_state_detected
        VisitState.NOT_DETECTED -> R.drawable.ic_state_not_detected
        VisitState.INCOMPLETE -> R.drawable.ic_state_incomplete
        VisitState.IN_PROGRESS -> R.drawable.ic_schedule
        else -> R.drawable.ic_state_pending
    }

    /** Color del ícono del estado; el texto siempre va en tinta neutra para mantener el contraste. */
    fun stateColor(context: Context, state: String?): Int = ContextCompat.getColor(
        context,
        when (state) {
            VisitState.DETECTED -> R.color.wm_good
            VisitState.NOT_DETECTED -> R.color.wm_risk
            VisitState.INCOMPLETE -> R.color.wm_warn
            VisitState.IN_PROGRESS -> R.color.wm_on_surface_variant
            else -> R.color.wm_primary
        },
    )

    fun stateLabel(state: String?): String = state?.takeIf { it.isNotBlank() } ?: VisitState.PENDING

    /** Etiqueta «ícono + texto» de un estado. */
    fun applyState(view: TextView, state: String?, text: CharSequence = stateLabel(state)) {
        view.text = text
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(stateIcon(state), 0, 0, 0)
        view.compoundDrawablePadding = dp(view.context, 6)
        TextViewCompat.setCompoundDrawableTintList(view, ColorStateList.valueOf(stateColor(view.context, state)))
    }

    /** Chip de estado con el mismo estilo que los de Redes (GPS, Wi-Fi). */
    fun setStatusChip(chip: Chip, text: String, icon: Int, level: Int) {
        val key = "$text|$icon|$level"
        if (chip.tag == key) return
        chip.tag = key
        val c = chip.context
        val surface = ContextCompat.getColor(c, R.color.wm_surface_container_high)
        val onSurface = ContextCompat.getColor(c, R.color.wm_on_surface)
        val background: Int
        val foreground: Int
        val iconTint: Int
        when (level) {
            LEVEL_GOOD -> {
                background = surface; foreground = onSurface; iconTint = ContextCompat.getColor(c, R.color.wm_good)
            }
            LEVEL_WARN -> {
                background = surface; foreground = onSurface; iconTint = ContextCompat.getColor(c, R.color.wm_warn)
            }
            LEVEL_BAD -> {
                background = ContextCompat.getColor(c, R.color.wm_error_container)
                foreground = ContextCompat.getColor(c, R.color.wm_on_error_container)
                iconTint = foreground
            }
            else -> {
                background = surface
                foreground = ContextCompat.getColor(c, R.color.wm_on_surface_variant)
                iconTint = foreground
            }
        }
        if (chip.text.toString() != text) chip.text = text
        chip.setChipIconResource(icon)
        chip.chipBackgroundColor = ColorStateList.valueOf(background)
        chip.chipStrokeColor = ColorStateList.valueOf(
            if (level == LEVEL_BAD) background else ContextCompat.getColor(c, R.color.wm_outline_variant)
        )
        chip.chipIconTint = ColorStateList.valueOf(iconTint)
        chip.setTextColor(foreground)
    }

    fun dateTime(ms: Long?): String =
        if (ms == null || ms <= 0L) "—" else SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(Date(ms))

    fun date(ms: Long): String = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(ms))

    fun time(ms: Long?): String =
        if (ms == null || ms <= 0L) "—" else SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ms))

    /** Duración en mm:ss (o h:mm:ss). */
    fun clock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun coordinates(lat: Double?, lon: Double?): String =
        if (lat == null || lon == null) "—" else String.format(Locale.US, "%.6f, %.6f", lat, lon)

    /** «GPS ±6 m» o «punto del plano». */
    fun origin(context: Context, visit: VisitRecord): String =
        if (visit.origin == LocationOrigin.GPS) {
            visit.accuracyM?.let { context.getString(R.string.origin_gps_accuracy, it.roundToInt()) }
                ?: context.getString(R.string.origin_gps)
        } else {
            context.getString(R.string.origin_plan)
        }

    fun place(sector: String, floor: String): String =
        listOf(sector, floor).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "—" }

    fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()
}
