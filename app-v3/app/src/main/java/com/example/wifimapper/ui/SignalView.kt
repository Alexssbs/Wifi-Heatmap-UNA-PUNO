package com.example.wifimapper.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.example.wifimapper.R
import kotlin.math.min

/**
 * Ícono de intensidad Wi-Fi dibujado a mano: un punto y tres arcos.
 * La cantidad de arcos encendidos (0-4) indica la señal; así la forma comunica
 * el dato y el color queda libre para la banda y la seguridad.
 */
class SignalView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val onPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.wm_primary)
    }
    private val offPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.wm_radar_signal_off)
    }
    private val dotOn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = onPaint.color }
    private val dotOff = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = offPaint.color }
    private val arcRect = RectF()

    /** Nivel de 0 a 4. */
    var level: Int = 0
        set(value) {
            val v = value.coerceIn(0, 4)
            if (field != v) {
                field = v
                invalidate()
            }
        }

    var activeColor: Int
        get() = onPaint.color
        set(value) {
            onPaint.color = value
            dotOn.color = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        if (size <= 0f) return
        val cx = paddingLeft + (width - paddingLeft - paddingRight) / 2f
        val baseY = paddingTop + (height - paddingTop - paddingBottom) / 2f + size * 0.30f
        val stroke = size * 0.095f
        onPaint.strokeWidth = stroke
        offPaint.strokeWidth = stroke

        // Punto central
        canvas.drawCircle(cx, baseY, stroke * 0.85f, if (level >= 1) dotOn else dotOff)

        // Tres arcos de 90° (de 225° a 315°)
        val radii = floatArrayOf(size * 0.24f, size * 0.44f, size * 0.64f)
        for (i in radii.indices) {
            val r = radii[i]
            arcRect.set(cx - r, baseY - r, cx + r, baseY + r)
            val paint = if (level >= i + 2) onPaint else offPaint
            canvas.drawArc(arcRect, 225f, 90f, false, paint)
        }
    }
}
