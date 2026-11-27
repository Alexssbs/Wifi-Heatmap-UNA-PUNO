package com.example.wifimapper.survey.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.res.ResourcesCompat
import com.example.wifimapper.R
import com.example.wifimapper.survey.data.VisitRules
import com.example.wifimapper.survey.data.VisitState

/**
 * Pines numerados del mapa. Cada estado tiene una forma propia además del color, para que se
 * distingan sin depender del color (y en blanco y negro):
 *  - Detectada: círculo verde;
 *  - No detectada: cuadrado rojo;
 *  - Incompleta: triángulo ámbar;
 *  - Pendiente: rombo blanco con borde turquesa.
 * Los colores son fijos porque las teselas de OpenStreetMap son claras también en tema oscuro.
 */
object PinIcons {

    const val COLOR_DETECTED = 0xFF1E7F4F.toInt()
    const val COLOR_NOT_DETECTED = 0xFFBA1A1A.toInt()
    const val COLOR_INCOMPLETE = 0xFF8F5A00.toInt()
    const val COLOR_PENDING = 0xFF006874.toInt()

    private val cache = HashMap<String, Bitmap>()
    private var typeface: Typeface? = null

    fun pin(context: Context, label: String, state: String?, selected: Boolean = false): Drawable {
        val text = VisitRules.pinText(label)
        val normalized = normalize(state)
        val key = "$text|$normalized|$selected"
        val bitmap = cache[key] ?: draw(context, text, normalized, selected).also {
            if (cache.size > 300) cache.clear()
            cache[key] = it
        }
        return BitmapDrawable(context.resources, bitmap)
    }

    /** Ícono sin número, para la leyenda. */
    fun legend(context: Context, state: String?): Drawable = pin(context, "", state, false)

    private fun normalize(state: String?): String = when (state) {
        VisitState.DETECTED, VisitState.NOT_DETECTED, VisitState.INCOMPLETE -> state
        else -> VisitState.PENDING
    }

    private fun draw(context: Context, text: String, state: String, selected: Boolean): Bitmap {
        val density = context.resources.displayMetrics.density
        val body = 34f * density
        val margin = (if (selected) 9f else 4f) * density
        val size = (body + 2 * margin).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val c = size / 2f
        val r = body / 2f

        if (selected) {
            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3f * density
                color = COLOR_PENDING
            }
            val outer = Paint(halo).apply { color = Color.WHITE; strokeWidth = 6f * density }
            canvas.drawCircle(c, c, r + 5.5f * density, outer)
            canvas.drawCircle(c, c, r + 5.5f * density, halo)
        }

        val path = shape(state, c, r, density)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = when (state) {
                VisitState.DETECTED -> COLOR_DETECTED
                VisitState.NOT_DETECTED -> COLOR_NOT_DETECTED
                VisitState.INCOMPLETE -> COLOR_INCOMPLETE
                else -> Color.WHITE
            }
            setShadowLayer(2.5f * density, 0f, 1f * density, 0x55000000)
        }
        canvas.drawPath(path, fill)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            if (state == VisitState.PENDING) {
                color = COLOR_PENDING
                strokeWidth = 3f * density
            } else {
                color = Color.WHITE
                strokeWidth = 2f * density
            }
        }
        canvas.drawPath(path, stroke)

        if (text.isNotEmpty()) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (state == VisitState.PENDING) COLOR_PENDING else Color.WHITE
                textAlign = Paint.Align.CENTER
                textSize = (if (text.length >= 3) 11.5f else 13.5f) * density
                typeface = font(context)
            }
            val metrics = paint.fontMetrics
            // El triángulo tiene más espacio abajo: el número se baja un poco
            val shift = if (state == VisitState.INCOMPLETE) r * 0.28f else 0f
            val baseline = c + shift - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText(text, c, baseline, paint)
        }
        return bitmap
    }

    private fun shape(state: String, c: Float, r: Float, density: Float): Path {
        val p = Path()
        when (state) {
            VisitState.DETECTED -> p.addCircle(c, c, r * 0.92f, Path.Direction.CW)
            VisitState.NOT_DETECTED -> {
                val h = r * 0.84f
                p.addRoundRect(RectF(c - h, c - h, c + h, c + h), 4f * density, 4f * density, Path.Direction.CW)
            }
            VisitState.INCOMPLETE -> {
                p.moveTo(c, c - r)
                p.lineTo(c + r * 1.0f, c + r * 0.78f)
                p.lineTo(c - r * 1.0f, c + r * 0.78f)
                p.close()
            }
            else -> {
                p.moveTo(c, c - r)
                p.lineTo(c + r, c)
                p.lineTo(c, c + r)
                p.lineTo(c - r, c)
                p.close()
            }
        }
        return p
    }

    private fun font(context: Context): Typeface {
        typeface?.let { return it }
        val t = try {
            ResourcesCompat.getFont(context, R.font.barlow_semibold)
        } catch (e: Exception) {
            null
        } ?: Typeface.DEFAULT_BOLD
        typeface = t
        return t
    }
}
