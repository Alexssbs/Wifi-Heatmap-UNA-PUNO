package com.example.wifimapper.survey.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.example.wifimapper.data.GeoFix
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.hypot

/**
 * «Tu ubicación»: punto azul con borde blanco y un círculo con la precisión estimada. Se actualiza
 * en el sitio (sin recrear el mapa) y se vuelve gris si la posición es antigua.
 *
 * También detecta cuando el usuario arrastra el mapa con un dedo, para desactivar el seguimiento.
 * Un gesto de zoom con dos dedos no cuenta como arrastre.
 */
class LocationDotOverlay(
    private val density: Float,
    touchSlopPx: Int,
    private val onUserPan: () -> Unit,
) : Overlay() {

    var fix: GeoFix? = null
    var stale: Boolean = false

    private val slop = touchSlopPx.toFloat()
    private val center = Point()
    private val edge = Point()
    private var downX = 0f
    private var downY = 0f
    private var panning = false
    private var multiTouch = false

    private val accuracyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val accuracyStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
        setShadowLayer(3f * density, 0f, 1f * density, 0x66000000)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun draw(c: Canvas, osmv: MapView, shadow: Boolean) {
        if (shadow) return
        val f = fix ?: return
        val color = if (stale) STALE else BLUE
        val projection = osmv.projection
        projection.toPixels(GeoPoint(f.lat, f.lon), center)
        // Radio de precisión en píxeles: distancia en pantalla hasta un punto «precisión» metros al norte
        projection.toPixels(GeoPoint(f.lat + f.accuracyM / METERS_PER_DEGREE, f.lon), edge)
        val radius = hypot((edge.x - center.x).toFloat(), (edge.y - center.y).toFloat())
        val dotRadius = 7.5f * density
        val cx = center.x.toFloat()
        val cy = center.y.toFloat()
        if (radius > dotRadius * 1.6f) {
            accuracyFill.color = (color and 0x00FFFFFF) or 0x2E000000
            accuracyStroke.color = (color and 0x00FFFFFF) or 0x80000000.toInt()
            c.drawCircle(cx, cy, radius, accuracyFill)
            c.drawCircle(cx, cy, radius, accuracyStroke)
        }
        c.drawCircle(cx, cy, dotRadius + 3f * density, border)
        dot.color = color
        c.drawCircle(cx, cy, dotRadius, dot)
    }

    override fun onTouchEvent(event: MotionEvent, mapView: MapView): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                panning = false
                multiTouch = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> multiTouch = true
            MotionEvent.ACTION_MOVE -> {
                if (!panning && !multiTouch && event.pointerCount == 1 && hypot(event.x - downX, event.y - downY) > slop) {
                    panning = true
                    onUserPan()
                }
            }
        }
        return false
    }

    companion object {
        const val BLUE = 0xFF1A73E8.toInt()
        const val STALE = 0xFF7A8590.toInt()
        private const val METERS_PER_DEGREE = 111_320.0

        fun touchSlop(mapView: MapView): Int = ViewConfiguration.get(mapView.context).scaledTouchSlop
    }
}
