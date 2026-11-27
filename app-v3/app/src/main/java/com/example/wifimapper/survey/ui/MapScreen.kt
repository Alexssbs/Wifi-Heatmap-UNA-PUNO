package com.example.wifimapper.survey.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.wifimapper.R
import com.example.wifimapper.data.GeoFix
import com.example.wifimapper.databinding.ScreenMapBinding
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.SectorsGeoJson
import com.example.wifimapper.survey.data.SurveyPoint
import com.example.wifimapper.survey.data.VisitState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import kotlin.math.roundToInt

/**
 * Mapa del campus. Se crea una sola vez y se conserva al cambiar de pestaña. Una posición nueva
 * mueve solo el punto azul (y la cámara si «Seguir» está activo): no se recrean el mapa, los pines
 * ni los filtros. Arrastrar el mapa con un dedo desactiva el seguimiento.
 */
class MapScreen(private val host: SurveyActivity, parent: ViewGroup, savedState: Bundle?) {

    private val b = ScreenMapBinding.inflate(host.layoutInflater, parent, false)
    val view: View get() = b.root

    private val handler = Handler(Looper.getMainLooper())
    private val density = host.resources.displayMetrics.density
    private var visible = false
    private var lastStale: Boolean? = null

    /** El mapa existe desde la creación de la pantalla hasta [destroy]. */
    val mapView: MapView = MapView(host)

    private val dot: LocationDotOverlay
    private val events: MapEventsOverlay
    private var polygons: List<Polygon> = emptyList()
    private var markers: List<Marker> = emptyList()

    var isFollowing: Boolean = false
        private set
    private var floorFilter: String? = null
    private var legendVisible = false

    /** Posición mostrada por el punto azul (para pruebas y diagnósticos). */
    val dotFix: GeoFix? get() = dot.fix

    private val ticker = object : Runnable {
        override fun run() {
            renderLocationState()
            handler.postDelayed(this, 1_000L)
        }
    }

    init {
        // Teselas oficiales de OpenStreetMap con identificación de la app (configurada en SurveyActivity)
        mapView.setTileSource(
            XYTileSource("UNA-OSM-standard", 0, 19, 256, ".png", arrayOf("https://tile.openstreetmap.org/"))
        )
        mapView.setMultiTouchControls(true)
        mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        mapView.setMinZoomLevel(4.0)
        mapView.setMaxZoomLevel(19.0)
        b.mapHolder.addView(mapView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        events = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean = false

            override fun longPressHelper(p: GeoPoint): Boolean {
                host.points.createAt(p.latitude, p.longitude, floorFilter)
                return true
            }
        })
        dot = LocationDotOverlay(density, LocationDotOverlay.touchSlop(mapView)) { onUserPan() }

        restoreCamera(savedState)
        isFollowing = savedState?.getBoolean(STATE_FOLLOW) ?: false
        floorFilter = savedState?.getString(STATE_FLOOR)
        legendVisible = savedState?.getBoolean(STATE_LEGEND) ?: false

        b.mapToolbar.setOnMenuItemClickListener { item -> onMenu(item.itemId) }
        b.fabMyLocation.setOnClickListener { centerOnMyLocation() }
        b.fabFollow.setOnClickListener { setFollowing(!isFollowing, userAction = true) }
        b.chipMapLocation.setOnClickListener {
            if (host.locationStatus().kind == SurveyActivity.LocationStatus.Kind.OK ||
                host.locationStatus().kind == SurveyActivity.LocationStatus.Kind.STALE
            ) {
                centerOnMyLocation()
            } else {
                host.onLocationChipClicked()
            }
        }
        b.chipMapFloor.setOnClickListener { chooseFloor() }
        b.tvMapAttribution.setOnClickListener {
            host.safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/copyright")))
        }
        buildLegend()
        b.mapLegendCard.visibility = if (legendVisible) View.VISIBLE else View.GONE
        refreshSectors()
        refreshPins()
        renderFollow()
    }

    // ------------------------------------------------------------------ ciclo de vida

    fun onShow() {
        visible = true
        mapView.onResume()
        refreshPins()
        renderLocationState()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    fun onHide() {
        if (visible) mapView.onPause()
        visible = false
        handler.removeCallbacks(ticker)
        saveCamera()
    }

    fun destroy() {
        handler.removeCallbacks(ticker)
        mapView.onDetach()
    }

    fun saveState(): Bundle {
        val out = Bundle()
        val center = mapView.mapCenter
        out.putDouble(STATE_LAT, center.latitude)
        out.putDouble(STATE_LON, center.longitude)
        out.putDouble(STATE_ZOOM, mapView.zoomLevelDouble)
        out.putBoolean(STATE_FOLLOW, isFollowing)
        out.putString(STATE_FLOOR, floorFilter)
        out.putBoolean(STATE_LEGEND, legendVisible)
        return out
    }

    fun onPermissionChanged() = renderLocationState()

    // ------------------------------------------------------------------ ubicación en vivo

    /** Nueva posición: se mueve el punto existente; la cámara solo si se está siguiendo. */
    fun onLocation(fix: GeoFix) {
        dot.fix = fix
        dot.stale = false
        if (!visible) return
        if (isFollowing) mapView.controller.animateTo(GeoPoint(fix.lat, fix.lon))
        mapView.invalidate()
        renderLocationState()
    }

    private fun renderLocationState() {
        val status = host.locationStatus()
        val chip = b.chipMapLocation
        when (status.kind) {
            SurveyActivity.LocationStatus.Kind.NO_PERMISSION ->
                SurveyUi.setStatusChip(chip, host.getString(R.string.loc_no_permission), R.drawable.ic_gps_off, SurveyUi.LEVEL_BAD)
            SurveyActivity.LocationStatus.Kind.LOCATION_OFF ->
                SurveyUi.setStatusChip(chip, host.getString(R.string.loc_off), R.drawable.ic_location_off, SurveyUi.LEVEL_BAD)
            SurveyActivity.LocationStatus.Kind.WAITING ->
                SurveyUi.setStatusChip(chip, host.getString(R.string.loc_waiting), R.drawable.ic_gps_searching, SurveyUi.LEVEL_NEUTRAL)
            SurveyActivity.LocationStatus.Kind.STALE ->
                SurveyUi.setStatusChip(
                    chip, host.getString(R.string.loc_stale, SurveyUi.clock(status.ageMs)), R.drawable.ic_gps_searching, SurveyUi.LEVEL_WARN,
                )
            SurveyActivity.LocationStatus.Kind.OK -> {
                val acc = status.fix!!.accuracyM
                val level = if (acc <= host.gpsLimit) SurveyUi.LEVEL_GOOD else SurveyUi.LEVEL_WARN
                SurveyUi.setStatusChip(chip, host.getString(R.string.loc_ok, acc.roundToInt()), R.drawable.ic_gps_fixed, level)
            }
        }
        val stale = status.kind != SurveyActivity.LocationStatus.Kind.OK
        if (status.fix != null && dot.fix == null) dot.fix = status.fix
        if (status.kind == SurveyActivity.LocationStatus.Kind.NO_PERMISSION) dot.fix = null
        if (stale != lastStale || dot.stale != stale) {
            dot.stale = stale
            lastStale = stale
            mapView.invalidate()
        }
    }

    private fun centerOnMyLocation() {
        val status = host.locationStatus()
        when (status.kind) {
            SurveyActivity.LocationStatus.Kind.NO_PERMISSION -> host.requestLocationPermission()
            SurveyActivity.LocationStatus.Kind.LOCATION_OFF -> host.showLocationOffDialog()
            SurveyActivity.LocationStatus.Kind.WAITING -> host.snack(host.getString(R.string.map_no_location_yet))
            else -> {
                val fix = status.fix ?: return
                if (mapView.zoomLevelDouble < 16.0) mapView.controller.setZoom(17.5)
                mapView.controller.animateTo(GeoPoint(fix.lat, fix.lon))
                if (status.kind == SurveyActivity.LocationStatus.Kind.STALE) {
                    host.snack(host.getString(R.string.map_location_is_old, SurveyUi.clock(status.ageMs)))
                }
            }
        }
    }

    private fun setFollowing(follow: Boolean, userAction: Boolean) {
        isFollowing = follow
        renderFollow()
        if (follow && userAction) {
            val status = host.locationStatus()
            when (status.kind) {
                SurveyActivity.LocationStatus.Kind.NO_PERMISSION -> host.requestLocationPermission()
                SurveyActivity.LocationStatus.Kind.LOCATION_OFF -> host.showLocationOffDialog()
                SurveyActivity.LocationStatus.Kind.WAITING -> host.snack(host.getString(R.string.map_follow_waiting))
                else -> status.fix?.let {
                    if (mapView.zoomLevelDouble < 16.0) mapView.controller.setZoom(17.5)
                    mapView.controller.animateTo(GeoPoint(it.lat, it.lon))
                }
            }
        }
    }

    /** El usuario arrastró el mapa: se desactiva el seguimiento y el control queda visible para reactivarlo. */
    private fun onUserPan() {
        if (!isFollowing) return
        isFollowing = false
        renderFollow()
        host.snack(host.getString(R.string.map_follow_paused))
    }

    private fun renderFollow() {
        val fab = b.fabFollow
        if (isFollowing) {
            fab.setText(R.string.map_follow_on)
            fab.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(host, R.color.wm_primary))
            val ink = ContextCompat.getColor(host, R.color.wm_on_primary)
            fab.setTextColor(ink)
            fab.iconTint = ColorStateList.valueOf(ink)
            fab.contentDescription = host.getString(R.string.map_follow_on_description)
        } else {
            fab.setText(R.string.map_follow_off)
            fab.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(host, R.color.wm_surface_container_high))
            val ink = ContextCompat.getColor(host, R.color.wm_primary)
            fab.setTextColor(ink)
            fab.iconTint = ColorStateList.valueOf(ink)
            fab.contentDescription = host.getString(R.string.map_follow_off_description)
        }
    }

    // ------------------------------------------------------------------ pines, sectores y filtros

    fun refreshPins() {
        val selected = host.selectedPointId
        val all = host.repo.pointSummaries(archived = false, ssid = host.target)
        val shown = all.filter { floorFilter == null || it.point.floor == floorFilter }
        markers = shown.map { s ->
            Marker(mapView).apply {
                position = GeoPoint(s.point.lat, s.point.lon)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = PinIcons.pin(host, s.point.label, s.status, s.point.id == selected)
                title = host.getString(R.string.point_choice_line, s.point.label, s.point.reference, SurveyUi.stateLabel(s.status))
                relatedObject = s.point.id
                setOnMarkerClickListener { _, _ ->
                    host.points.showSheet(s.point.id)
                    true
                }
            }
        }
        rebuildOverlays()
        b.tvMapEmpty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        renderFloorChip()
    }

    fun refreshSectors() {
        val text = host.db.readSectors()
        polygons = if (text == null) {
            emptyList()
        } else {
            try {
                SectorsGeoJson.parse(text)
                    .filter { floorFilter == null || it.floor == null || it.floor == floorFilter }
                    .map { sector ->
                        Polygon().apply {
                            setPoints(sector.rings.first().map { GeoPoint(it.lat, it.lon) })
                            setHoles(sector.rings.drop(1).map { ring -> ring.map { GeoPoint(it.lat, it.lon) } })
                            fillPaint.color = 0x22006874
                            outlinePaint.color = 0xAA006874.toInt()
                            outlinePaint.strokeWidth = 2f * density
                            title = sector.name
                            subDescription = sector.floor
                        }
                    }
            } catch (e: SectorsGeoJson.InvalidFile) {
                emptyList()
            }
        }
        rebuildOverlays()
    }

    /** Orden fijo: gestos, sectores, punto azul y pines encima. La cámara no cambia. */
    private fun rebuildOverlays() {
        val overlays: MutableList<Overlay> = mapView.overlays
        overlays.clear()
        overlays.add(events)
        overlays.addAll(polygons)
        overlays.add(dot)
        overlays.addAll(markers)
        mapView.invalidate()
    }

    fun centerOn(point: SurveyPoint) {
        if (isFollowing) {
            isFollowing = false
            renderFollow()
        }
        if (floorFilter != null && point.floor != floorFilter) {
            floorFilter = null
            refreshSectors()
            refreshPins()
        }
        if (mapView.zoomLevelDouble < 17.0) mapView.controller.setZoom(18.0)
        mapView.controller.animateTo(GeoPoint(point.lat, point.lon))
    }

    private fun chooseFloor() {
        val floors = LinkedHashSet<String>()
        floors.addAll(host.repo.floors())
        host.db.readSectors()?.let { text ->
            try {
                SectorsGeoJson.parse(text).mapNotNullTo(floors) { it.floor }
            } catch (e: SectorsGeoJson.InvalidFile) {
                // Sectores inválidos: no aportan pisos
            }
        }
        val options = listOf<String?>(null) + floors.sortedWith(String.CASE_INSENSITIVE_ORDER)
        val labels = options.map { it ?: host.getString(R.string.map_floor_all_option) }.toTypedArray()
        MaterialAlertDialogBuilder(host)
            .setTitle(R.string.map_floor_title)
            .setSingleChoiceItems(labels, options.indexOf(floorFilter).coerceAtLeast(0)) { dialog, which ->
                floorFilter = options[which]
                dialog.dismiss()
                refreshSectors()
                refreshPins()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun renderFloorChip() {
        val chip = b.chipMapFloor
        val f = floorFilter
        chip.text = if (f == null) host.getString(R.string.map_floor_all) else host.getString(R.string.map_floor_value, f)
        chip.contentDescription = host.getString(R.string.map_floor_description, f ?: host.getString(R.string.map_floor_all_option))
    }

    private fun buildLegend() {
        val rows = b.mapLegendRows
        rows.removeAllViews()
        for (state in VisitState.DISPLAY_ORDER) {
            rows.addView(legendRow(PinIcons.legend(host, state), legendText(state)))
        }
        val blue = ImageView(host).apply {
            setImageResource(R.drawable.ic_state_detected)
            imageTintList = ColorStateList.valueOf(LocationDotOverlay.BLUE)
        }
        rows.addView(legendRow(null, host.getString(R.string.map_legend_location), blue))
    }

    private fun legendText(state: String): String = when (state) {
        VisitState.DETECTED -> host.getString(R.string.map_legend_detected)
        VisitState.NOT_DETECTED -> host.getString(R.string.map_legend_not_detected)
        VisitState.INCOMPLETE -> host.getString(R.string.map_legend_incomplete)
        else -> host.getString(R.string.map_legend_pending)
    }

    private fun legendRow(icon: android.graphics.drawable.Drawable?, text: String, custom: ImageView? = null): View {
        val row = LinearLayout(host)
        row.orientation = LinearLayout.HORIZONTAL
        row.setGravity(Gravity.CENTER_VERTICAL)
        row.minimumHeight = (32 * density).roundToInt()
        val image = custom ?: ImageView(host).apply { setImageDrawable(icon) }
        image.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val size = (24 * density).roundToInt()
        row.addView(image, LinearLayout.LayoutParams(size, size))
        val label = TextView(host)
        label.text = text
        label.setTextAppearance(R.style.TextAppearance_WifiMapper_Tag)
        label.setTextColor(ContextCompat.getColor(host, R.color.wm_on_surface))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginStart = (10 * density).roundToInt()
        row.addView(label, lp)
        return row
    }

    private fun onMenu(id: Int): Boolean {
        when (id) {
            R.id.action_map_legend -> {
                legendVisible = !legendVisible
                b.mapLegendCard.visibility = if (legendVisible) View.VISIBLE else View.GONE
            }
            R.id.action_map_import_points -> host.exchange.startImport(ExchangeUi.ImportKind.POINTS)
            R.id.action_map_export_points_save -> host.exchange.save(ExchangeUi.Kind.POINTS)
            R.id.action_map_export_points_share -> host.exchange.share(ExchangeUi.Kind.POINTS)
            R.id.action_map_archived -> host.points.showArchived()
            R.id.action_map_import_sectors -> host.exchange.startImport(ExchangeUi.ImportKind.SECTORS)
            R.id.action_map_exchange -> host.exchange.showSheet()
            R.id.action_map_export_points -> return false
            else -> return false
        }
        return true
    }

    // ------------------------------------------------------------------ cámara

    private fun restoreCamera(saved: Bundle?) {
        val prefs = host.prefs
        val lat: Double
        val lon: Double
        val zoom: Double
        val selected = host.repo.point(host.selectedPointId)
        when {
            saved != null && saved.containsKey(STATE_LAT) -> {
                lat = saved.getDouble(STATE_LAT)
                lon = saved.getDouble(STATE_LON)
                zoom = saved.getDouble(STATE_ZOOM, DEFAULT_ZOOM)
            }
            prefs.contains(PREF_CAMERA_LAT) -> {
                lat = prefs.getFloat(PREF_CAMERA_LAT, DEFAULT_LAT.toFloat()).toDouble()
                lon = prefs.getFloat(PREF_CAMERA_LON, DEFAULT_LON.toFloat()).toDouble()
                zoom = prefs.getFloat(PREF_CAMERA_ZOOM, DEFAULT_ZOOM.toFloat()).toDouble()
            }
            selected != null -> {
                lat = selected.lat
                lon = selected.lon
                zoom = DEFAULT_ZOOM
            }
            else -> {
                lat = DEFAULT_LAT
                lon = DEFAULT_LON
                zoom = DEFAULT_ZOOM
            }
        }
        mapView.controller.setZoom(zoom)
        mapView.controller.setCenter(GeoPoint(lat, lon))
    }

    private fun saveCamera() {
        val center = mapView.mapCenter
        host.prefs.edit()
            .putFloat(PREF_CAMERA_LAT, center.latitude.toFloat())
            .putFloat(PREF_CAMERA_LON, center.longitude.toFloat())
            .putFloat(PREF_CAMERA_ZOOM, mapView.zoomLevelDouble.toFloat())
            .apply()
    }

    companion object {
        private const val STATE_LAT = "lat"
        private const val STATE_LON = "lon"
        private const val STATE_ZOOM = "zoom"
        private const val STATE_FOLLOW = "seguir"
        private const val STATE_FLOOR = "piso"
        private const val STATE_LEGEND = "leyenda"
        private const val PREF_CAMERA_LAT = "mapa_lat"
        private const val PREF_CAMERA_LON = "mapa_lon"
        private const val PREF_CAMERA_ZOOM = "mapa_zoom"
        const val DEFAULT_LAT = -15.824
        const val DEFAULT_LON = -70.016
        const val DEFAULT_ZOOM = 17.0
    }
}
