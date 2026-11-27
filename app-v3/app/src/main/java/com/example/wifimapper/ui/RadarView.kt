package com.example.wifimapper.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.example.wifimapper.R
import com.example.wifimapper.data.NetworkItem
import com.example.wifimapper.util.WifiUtils
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Radar de señal: cada red es un punto. La distancia al centro representa la
 * intensidad (anillos de −50, −70 y −90 dBm) y el color, la banda. El ángulo es
 * fijo por red (sale de su BSSID), así cada red conserva su lugar entre escaneos.
 * Mientras se escanea, un barrido gira y "revela" los puntos.
 */
class RadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private class Blip(
        val angleDeg: Float,
        val radiusFraction: Float,
        val color: Int,
        val active: Boolean,
        val sizeFactor: Float,
    )

    private val density = resources.displayMetrics.density
    private val sweepColor = ContextCompat.getColor(context, R.color.wm_radar_sweep)
    private val band24 = ContextCompat.getColor(context, R.color.wm_band_24)
    private val band5 = ContextCompat.getColor(context, R.color.wm_band_5)
    private val band6 = ContextCompat.getColor(context, R.color.wm_band_6)
    private val bandUnknown = ContextCompat.getColor(context, R.color.wm_band_unknown)

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.wm_radar_disc)
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = ContextCompat.getColor(context, R.color.wm_radar_ring)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.wm_radar_label)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f, resources.displayMetrics)
        typeface = loadFont(context)
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        color = sweepColor
    }
    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blipRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sweepColor }

    private val sweepMatrix = Matrix()
    private var sweepShader: SweepGradient? = null
    private var blips: List<Blip> = emptyList()
    private var sweepAngle = 270f
    private var scanning = false
    private var animator: ValueAnimator? = null

    fun setScanning(value: Boolean) {
        if (scanning == value) return
        scanning = value
        syncAnimator()
        invalidate()
    }

    fun setNetworks(items: List<NetworkItem>) {
        blips = items.map { n ->
            Blip(
                angleDeg = angleFor(n.bssid),
                radiusFraction = radiusFor(n.rssi),
                color = colorFor(n.band),
                active = n.inRange,
                sizeFactor = ((n.rssi + 95) / 50f).coerceIn(0f, 1f),
            )
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimator()
    }

    override fun onDetachedFromWindow() {
        stopAnimator()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimator()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val shader = SweepGradient(
            w / 2f, h / 2f,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, ColorUtils.setAlphaComponent(sweepColor, 0x70)),
            floatArrayOf(0f, 0.78f, 1f),
        )
        sweepShader = shader
        sweepPaint.shader = shader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = min(cx, cy) - ringPaint.strokeWidth
        if (r <= 0f) return

        canvas.drawCircle(cx, cy, r, discPaint)
        canvas.drawLine(cx - r, cy, cx + r, cy, ringPaint)
        canvas.drawLine(cx, cy - r, cx, cy + r, ringPaint)
        for (dbm in RING_DBM) {
            val rr = r * radiusFor(dbm)
            canvas.drawCircle(cx, cy, rr, ringPaint)
            val label = "−" + (-dbm)
            val tw = labelPaint.measureText(label)
            canvas.drawText(label, cx + rr - tw - 2f * density, cy - 3f * density, labelPaint)
        }
        canvas.drawCircle(cx, cy, r, ringPaint)

        if (scanning) {
            sweepMatrix.setRotate(sweepAngle, cx, cy)
            sweepShader?.setLocalMatrix(sweepMatrix)
            canvas.drawCircle(cx, cy, r, sweepPaint)
            val rad = Math.toRadians(sweepAngle.toDouble())
            canvas.drawLine(cx, cy, cx + r * cos(rad).toFloat(), cy + r * sin(rad).toFloat(), sweepLinePaint)
        }

        for (b in blips) {
            val rad = Math.toRadians(b.angleDeg.toDouble())
            val x = cx + r * b.radiusFraction * cos(rad).toFloat()
            val y = cy + r * b.radiusFraction * sin(rad).toFloat()
            val dotR = (2.2f + 1.8f * b.sizeFactor) * density
            if (b.active) {
                blipPaint.color = b.color
                blipPaint.alpha = if (scanning) phosphorAlpha(b.angleDeg) else 235
                canvas.drawCircle(x, y, dotR, blipPaint)
            } else {
                blipRingPaint.color = b.color
                blipRingPaint.alpha = 90
                canvas.drawCircle(x, y, dotR, blipRingPaint)
            }
        }
        canvas.drawCircle(cx, cy, 3f * density, centerPaint)
    }

    private fun syncAnimator() {
        val shouldRun = scanning && isAttachedToWindow && isShown
        if (shouldRun && animator == null) {
            val startAngle = sweepAngle
            animator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = SWEEP_MS
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    sweepAngle = ((a.animatedValue as Float) + startAngle) % 360f
                    invalidate()
                }
                start()
            }
        } else if (!shouldRun) {
            stopAnimator()
        }
    }

    private fun stopAnimator() {
        animator?.cancel()
        animator = null
    }

    /** Brillo tipo fósforo: el punto se apaga a medida que el barrido se aleja. */
    private fun phosphorAlpha(angle: Float): Int {
        val delta = ((sweepAngle - angle) % 360f + 360f) % 360f
        return (255f - delta / 360f * 160f).toInt().coerceIn(95, 255)
    }

    private fun colorFor(band: String): Int = when (band) {
        WifiUtils.BAND_24 -> band24
        WifiUtils.BAND_5 -> band5
        WifiUtils.BAND_6 -> band6
        else -> bandUnknown
    }

    companion object {
        private const val SWEEP_MS = 3200L
        private val RING_DBM = intArrayOf(-50, -70, -90)

        fun angleFor(bssid: String): Float = ((bssid.hashCode() and 0x7fffffff) % 360).toFloat()

        /** −30 dBm cerca del centro, −95 dBm en el borde. */
        fun radiusFor(rssi: Int): Float {
            val f = ((-rssi - 30) / 65f).coerceIn(0f, 1f)
            return 0.12f + 0.84f * f
        }

        private fun loadFont(context: Context): Typeface = try {
            ResourcesCompat.getFont(context, R.font.barlow_medium) ?: Typeface.DEFAULT
        } catch (e: Exception) {
            Typeface.DEFAULT
        }
    }
}
