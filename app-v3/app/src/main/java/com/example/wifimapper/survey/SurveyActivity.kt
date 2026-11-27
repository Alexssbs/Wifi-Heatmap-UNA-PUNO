package com.example.wifimapper.survey

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.wifimapper.BuildConfig
import com.example.wifimapper.R
import com.example.wifimapper.data.GeoFix
import com.example.wifimapper.databinding.ActivitySurveyBinding
import com.example.wifimapper.databinding.DialogFieldSettingsBinding
import com.example.wifimapper.scan.LocationTracker
import com.example.wifimapper.survey.data.LocationOrigin
import com.example.wifimapper.survey.data.SurveyPoint
import com.example.wifimapper.survey.data.SurveyRepository
import com.example.wifimapper.survey.data.VisitNote
import com.example.wifimapper.survey.data.VisitRules
import com.example.wifimapper.survey.ui.ExchangeUi
import com.example.wifimapper.survey.ui.MapScreen
import com.example.wifimapper.survey.ui.MeasureScreen
import com.example.wifimapper.survey.ui.PointUi
import com.example.wifimapper.survey.ui.ResultsScreen
import com.example.wifimapper.survey.ui.SurveyUi
import com.example.wifimapper.survey.ui.VisitSheet
import com.example.wifimapper.ui.AppNavigation
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import org.osmdroid.config.Configuration
import java.io.File
import kotlin.math.roundToInt

/**
 * Medir, Mapa y Resultados en una sola actividad. Cada pestaña es una vista que se crea una vez
 * y se conserva: al volver al mapa siguen el zoom, la cámara, los filtros y los pines.
 * Redes es [com.example.wifimapper.ui.MainActivity] y comparte la misma barra de navegación.
 */
class SurveyActivity : AppCompatActivity(), FieldSession.Listener {

    enum class Tab { MEASURE, MAP, RESULTS }

    data class LocationStatus(val kind: Kind, val fix: GeoFix?, val ageMs: Long) {
        enum class Kind { NO_PERMISSION, LOCATION_OFF, WAITING, STALE, OK }
    }

    private lateinit var binding: ActivitySurveyBinding
    lateinit var db: SurveyDb
        private set
    lateinit var session: FieldSession
        private set
    lateinit var exchange: ExchangeUi
        private set
    lateinit var points: PointUi
        private set
    private lateinit var tracker: LocationTracker

    val repo: SurveyRepository get() = db.repository
    val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    private var tab = Tab.MEASURE
    private var measure: MeasureScreen? = null
    private var map: MapScreen? = null
    private var results: ResultsScreen? = null
    private var started = false
    private var mapState: Bundle? = null

    private val wifi by lazy { applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager }
    private val locationManager by lazy { applicationContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager }

    // ------------------------------------------------------------------ ajustes de campo

    val target: String
        get() = prefs.getString(PREF_SSID, VisitRules.DEFAULT_SSID)?.takeIf { it.isNotBlank() } ?: VisitRules.DEFAULT_SSID
    val goal: Int
        get() = prefs.getInt(PREF_GOAL, VisitRules.DEFAULT_GOAL).coerceIn(VisitRules.MIN_GOAL, VisitRules.MAX_GOAL)
    val gpsLimit: Int
        get() = prefs.getInt(PREF_GPS, VisitRules.DEFAULT_GPS_LIMIT_M).coerceIn(1, 100)
    var selectedPointId: Long
        get() = prefs.getLong(PREF_POINT, 0L)
        set(value) = prefs.edit().putLong(PREF_POINT, value).apply()

    // ------------------------------------------------------------------ resultados de otras pantallas

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsResult() }

    val saveZipLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(ExchangeUi.MIME_ZIP)) { uri ->
        exchange.onSaveTarget(uri)
    }
    val saveGeoJsonLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(ExchangeUi.MIME_GEOJSON)) { uri ->
        exchange.onSaveTarget(uri)
    }
    val saveKmlLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument(ExchangeUi.MIME_KML)) { uri ->
        exchange.onSaveTarget(uri)
    }
    val openDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        exchange.onOpenTarget(uri)
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (session.active != null) confirmFinishEarly() else showTab(Tab.MEASURE)
        }
    }

    // ------------------------------------------------------------------ ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Configuración de OpenStreetMap que resolvió el bloqueo de teselas en la versión 3.1:
        // identificación propia, caché en la app y vigencia extendida. Va antes de crear el mapa.
        Configuration.getInstance().apply {
            userAgentValue = "WiFiMapper-UNA-Puno/${BuildConfig.VERSION_NAME} (Android; campus Wi-Fi survey)"
            osmdroidBasePath = File(cacheDir, "cartografia")
            osmdroidTileCache = File(osmdroidBasePath, "teselas")
            expirationExtendedDuration = 7L * 24 * 60 * 60 * 1000
        }
        binding = ActivitySurveyBinding.inflate(layoutInflater)
        setContentView(binding.root)
        AppNavigation.applyEdgeToEdge(this)
        ViewCompat.setOnApplyWindowInsetsListener(binding.surveyRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            insets
        }

        db = SurveyDb.get(this)
        session = FieldSession.get(this)
        tracker = LocationTracker(this) { fix -> onFix(fix) }
        exchange = ExchangeUi(this)
        points = PointUi(this)
        onBackPressedDispatcher.addCallback(this, backCallback)

        // Una visita que quedó abierta porque la app se cerró pasa a Incompleta
        repo.recoverInterruptedVisits(exceptVisitId = FieldSession.activeVisitId())

        mapState = savedInstanceState?.getBundle(STATE_MAP)
        exchange.restoreState(savedInstanceState)
        val initial = when {
            session.active != null -> Tab.MEASURE
            savedInstanceState != null -> Tab.entries.getOrNull(savedInstanceState.getInt(STATE_TAB)) ?: Tab.MEASURE
            else -> tabFor(intent.getStringExtra(AppNavigation.EXTRA_SECTION))
        }
        AppNavigation.setup(binding.bottomNav, itemFor(initial))
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_networks -> {
                    AppNavigation.openNetworks(this)
                    false
                }
                R.id.nav_map -> {
                    showTab(Tab.MAP)
                    true
                }
                R.id.nav_results -> {
                    showTab(Tab.RESULTS)
                    true
                }
                else -> {
                    showTab(Tab.MEASURE)
                    true
                }
            }
        }
        showTab(initial)
        updateCaptureChrome()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (session.active == null) showTab(tabFor(intent.getStringExtra(AppNavigation.EXTRA_SECTION)))
    }

    override fun onStart() {
        super.onStart()
        started = true
        session.addListener(this)
        updateTracker()
        when (tab) {
            Tab.MEASURE -> measure?.onShow()
            Tab.MAP -> map?.onShow()
            Tab.RESULTS -> results?.onShow()
        }
        updateCaptureChrome()
    }

    override fun onStop() {
        // Android limita los escaneos en segundo plano: una visita que deja el primer plano queda Incompleta
        if (session.active != null && !isChangingConfigurations) session.stop(VisitNote.LEFT_FOREGROUND)
        session.removeListener(this)
        started = false
        tracker.stop()
        measure?.onHide()
        map?.onHide()
        results?.onHide()
        super.onStop()
    }

    override fun onDestroy() {
        map?.destroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab.ordinal)
        val m = map
        if (m != null) outState.putBundle(STATE_MAP, m.saveState()) else mapState?.let { outState.putBundle(STATE_MAP, it) }
        exchange.saveState(outState)
    }

    // ------------------------------------------------------------------ pestañas

    fun showTab(newTab: Tab) {
        if (session.active != null && newTab != Tab.MEASURE) return
        val container = binding.screenContainer
        if (newTab != tab || currentView() == null) {
            when (tab) {
                Tab.MEASURE -> measure?.onHide()
                Tab.MAP -> map?.onHide()
                Tab.RESULTS -> results?.onHide()
            }
            tab = newTab
            for (i in 0 until container.childCount) container.getChildAt(i).visibility = View.GONE
            val view = when (newTab) {
                Tab.MEASURE -> (measure ?: MeasureScreen(this, container).also { measure = it; container.addView(it.view) }).view
                Tab.MAP -> (map ?: MapScreen(this, container, mapState).also { map = it; container.addView(it.view) }).view
                Tab.RESULTS -> (results ?: ResultsScreen(this, container).also { results = it; container.addView(it.view) }).view
            }
            view.visibility = View.VISIBLE
            if (started) {
                when (newTab) {
                    Tab.MEASURE -> measure?.onShow()
                    Tab.MAP -> map?.onShow()
                    Tab.RESULTS -> results?.onShow()
                }
            }
        }
        val item = itemFor(newTab)
        if (binding.bottomNav.selectedItemId != item) binding.bottomNav.selectedItemId = item
        backCallback.isEnabled = tab != Tab.MEASURE || session.active != null
        updateTracker()
    }

    private fun currentView(): View? = when (tab) {
        Tab.MEASURE -> measure?.view
        Tab.MAP -> map?.view
        Tab.RESULTS -> results?.view
    }

    private fun tabFor(section: String?): Tab = when (section) {
        AppNavigation.SECTION_MAP -> Tab.MAP
        AppNavigation.SECTION_RESULTS -> Tab.RESULTS
        else -> Tab.MEASURE
    }

    private fun itemFor(t: Tab): Int = when (t) {
        Tab.MEASURE -> R.id.nav_measure
        Tab.MAP -> R.id.nav_map
        Tab.RESULTS -> R.id.nav_results
    }

    /** Vuelve a leer la base en todas las pestañas creadas (tras editar, importar o medir). */
    fun refreshAll() {
        measure?.render()
        map?.refreshPins()
        results?.reload()
    }

    fun refreshSectors() {
        map?.refreshSectors()
    }

    fun showPointOnMap(pointId: Long) {
        if (session.active != null) return
        showTab(Tab.MAP)
        repo.point(pointId)?.let { map?.centerOn(it) }
    }

    fun showVisit(visitId: Long) = VisitSheet.show(this, visitId)

    // ------------------------------------------------------------------ medición

    fun selectPoint(pointId: Long) {
        selectedPointId = pointId
        session.clearLastFinished()
        measure?.render()
        map?.refreshPins()
    }

    /** «Medir aquí»: selecciona el punto y abre Medir. */
    fun measureHere(pointId: Long) {
        selectPoint(pointId)
        showTab(Tab.MEASURE)
    }

    fun choosePoint() {
        val list = repo.pointSummaries(archived = false, ssid = target)
        if (list.isEmpty()) {
            snack(getString(R.string.measure_no_points_yet), getString(R.string.measure_go_to_map)) { showTab(Tab.MAP) }
            return
        }
        val labels = list.map { s ->
            getString(R.string.point_choice_line, s.point.label, s.point.reference, SurveyUi.stateLabel(s.status))
        }.toTypedArray()
        val current = list.indexOfFirst { it.point.id == selectedPointId }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.measure_choose_point)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                selectPoint(list[which].point.id)
                dialog.dismiss()
            }
            .setNeutralButton(R.string.measure_go_to_map) { _, _ -> showTab(Tab.MAP) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    fun startMeasurement() {
        if (session.active != null) return
        val point = repo.point(selectedPointId)?.takeIf { !it.archived }
        when {
            point == null ->
                snack(getString(R.string.measure_need_point), getString(R.string.measure_go_to_map)) { showTab(Tab.MAP) }
            !hasFineLocation() -> requestLocationPermission()
            !isLocationEnabled() -> showLocationOffDialog()
            !isWifiEnabled() -> showWifiOffDialog(point)
            else -> chooseVisitLocation(point)
        }
    }

    private fun chooseVisitLocation(point: SurveyPoint) {
        val fix = tracker.currentFix(GPS_MAX_AGE_MS)
        val usable = fix?.takeIf { it.accuracyM <= gpsLimit }
        val gpsLine = when {
            usable != null -> getString(R.string.visit_location_gps_ok, usable.accuracyM.roundToInt(), gpsLimit)
            fix != null -> getString(R.string.visit_location_gps_weak, fix.accuracyM.roundToInt(), gpsLimit)
            else -> getString(R.string.visit_location_gps_none)
        }
        val message = getString(
            R.string.visit_location_message, point.label, SurveyUi.coordinates(point.lat, point.lon), gpsLine,
        )
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.visit_location_title)
            .setMessage(message)
            .setNeutralButton(R.string.visit_location_plan) { _, _ ->
                beginVisit(point, LocationOrigin.PLAN, point.lat, point.lon, null)
            }
            .setNegativeButton(R.string.action_cancel, null)
        if (usable != null) {
            builder.setPositiveButton(getString(R.string.visit_location_gps, usable.accuracyM.roundToInt())) { _, _ ->
                beginVisit(point, LocationOrigin.GPS, usable.lat, usable.lon, usable.accuracyM.toDouble())
            }
        }
        builder.show()
    }

    private fun beginVisit(point: SurveyPoint, origin: String, lat: Double, lon: Double, accuracy: Double?) {
        try {
            session.start(repo, point.id, point.label, target, goal, lat, lon, origin, accuracy)
        } catch (e: Exception) {
            snack(getString(R.string.measure_start_failed, e.localizedMessage ?: e.javaClass.simpleName))
            return
        }
        showTab(Tab.MEASURE)
        updateCaptureChrome()
        measure?.render()
    }

    fun confirmFinishEarly() {
        val s = session.active ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.capture_finish_title)
            .setMessage(getString(R.string.capture_finish_message, s.valid, s.goal))
            .setPositiveButton(R.string.capture_finish_confirm) { _, _ -> session.stop(VisitNote.ENDED_BY_USER) }
            .setNegativeButton(R.string.capture_continue, null)
            .show()
    }

    override fun onSessionChanged(state: FieldSession.State) {
        measure?.render()
        if (state.isFinished) {
            updateCaptureChrome()
            map?.refreshPins()
            results?.reload()
            val text = getString(R.string.capture_finished_snack, state.pointLabel, state.finishedState ?: "")
            snack(text, getString(R.string.measure_view_activity)) { showVisit(state.visitId) }
        }
    }

    /** Pantalla encendida y pestañas bloqueadas mientras hay una captura. */
    private fun updateCaptureChrome() {
        val capturing = session.active != null
        if (capturing) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val menu = binding.bottomNav.menu
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            item.isEnabled = !capturing || item.itemId == R.id.nav_measure
        }
        backCallback.isEnabled = tab != Tab.MEASURE || capturing
        updateTracker()
    }

    fun showFieldSettings() {
        if (session.active != null) return
        val b = DialogFieldSettingsBinding.inflate(layoutInflater)
        b.etSettingsSsid.setText(target)
        b.etSettingsGoal.setText(goal.toString())
        b.etSettingsGps.setText(gpsLimit.toString())
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.field_settings_title)
            .setView(b.root)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val ssid = b.etSettingsSsid.text?.toString().orEmpty()
            val k = b.etSettingsGoal.text?.toString()?.trim()?.toIntOrNull()
            val a = b.etSettingsGps.text?.toString()?.trim()?.toIntOrNull()
            b.tilSettingsSsid.error = if (ssid.isBlank()) getString(R.string.field_settings_ssid_error) else null
            b.tilSettingsGoal.error =
                if (k == null || k !in VisitRules.MIN_GOAL..VisitRules.MAX_GOAL) getString(R.string.field_settings_goal_error) else null
            b.tilSettingsGps.error = if (a == null || a !in 1..100) getString(R.string.field_settings_gps_error) else null
            if (ssid.isNotBlank() && k != null && k in VisitRules.MIN_GOAL..VisitRules.MAX_GOAL && a != null && a in 1..100) {
                // El SSID se guarda exacto (sin recortar espacios internos): debe coincidir con la red
                prefs.edit().putString(PREF_SSID, ssid).putInt(PREF_GOAL, k).putInt(PREF_GPS, a).apply()
                dialog.dismiss()
                refreshAll()
                snack(getString(R.string.settings_saved))
            }
        }
    }

    // ------------------------------------------------------------------ ubicación

    private fun onFix(fix: GeoFix) {
        map?.onLocation(fix)
        measure?.onLocation()
    }

    /** La escucha de ubicación solo está activa con la app visible y en Medir o Mapa (nunca duplicada). */
    private fun updateTracker() {
        val wanted = started && hasFineLocation() && (tab != Tab.RESULTS || session.active != null)
        if (wanted) tracker.start() else tracker.stop()
    }

    fun locationStatus(): LocationStatus {
        if (!hasFineLocation()) return LocationStatus(LocationStatus.Kind.NO_PERMISSION, null, 0L)
        if (!isLocationEnabled()) return LocationStatus(LocationStatus.Kind.LOCATION_OFF, tracker.lastFix(), 0L)
        val fix = tracker.lastFix() ?: return LocationStatus(LocationStatus.Kind.WAITING, null, 0L)
        val age = (SystemClock.elapsedRealtime() - fix.elapsedRealtimeMs).coerceAtLeast(0L)
        val kind = if (age > STALE_FIX_MS) LocationStatus.Kind.STALE else LocationStatus.Kind.OK
        return LocationStatus(kind, fix, age)
    }

    fun onLocationChipClicked() {
        when (locationStatus().kind) {
            LocationStatus.Kind.NO_PERMISSION -> requestLocationPermission()
            LocationStatus.Kind.LOCATION_OFF -> showLocationOffDialog()
            else -> Unit
        }
    }

    fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isLocationEnabled(): Boolean = try {
        LocationManagerCompat.isLocationEnabled(locationManager)
    } catch (e: Exception) {
        true
    }

    private fun isWifiEnabled(): Boolean = try {
        wifi.isWifiEnabled
    } catch (e: Exception) {
        true
    }

    fun requestLocationPermission() {
        if (ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.perm_title)
                .setMessage(R.string.perm_rationale)
                .setPositiveButton(R.string.perm_continue) { _, _ -> launchPermissionRequest() }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        } else {
            launchPermissionRequest()
        }
    }

    private fun launchPermissionRequest() {
        try {
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } catch (e: ActivityNotFoundException) {
            openAppSettings()
        }
    }

    private fun onPermissionsResult() {
        updateTracker()
        measure?.render()
        map?.onPermissionChanged()
        if (hasFineLocation()) return
        val onlyCoarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val canAskAgain = ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.perm_title)
            .setMessage(if (onlyCoarse) R.string.perm_precise_needed else R.string.perm_denied)
            .setNegativeButton(R.string.action_cancel, null)
        if (canAskAgain) {
            builder.setPositiveButton(R.string.perm_continue) { _, _ -> launchPermissionRequest() }
        } else {
            builder.setPositiveButton(R.string.perm_open_settings) { _, _ -> openAppSettings() }
        }
        builder.show()
    }

    fun showLocationOffDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.location_off_title)
            .setMessage(R.string.location_off_text)
            .setPositiveButton(R.string.location_off_action) { _, _ -> safeStart(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Wi-Fi apagado: se avisa, pero se puede medir igual (Android escanea si la búsqueda de redes está activa). */
    private fun showWifiOffDialog(point: SurveyPoint) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.measure_wifi_off_title)
            .setMessage(R.string.measure_wifi_off_text)
            .setNeutralButton(R.string.measure_wifi_continue) { _, _ -> chooseVisitLocation(point) }
            .setPositiveButton(R.string.action_enable) { _, _ ->
                // Panel de Wi-Fi en Android 10+ (Settings.Panel.ACTION_WIFI); ajustes clásicos antes
                val intent = if (Build.VERSION.SDK_INT >= 29) Intent(ACTION_WIFI_PANEL) else Intent(Settings.ACTION_WIFI_SETTINGS)
                safeStart(intent)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun openAppSettings() {
        safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    fun safeStart(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        snack(getString(R.string.export_no_app))
        false
    } catch (e: SecurityException) {
        snack(getString(R.string.export_no_app))
        false
    }

    // ------------------------------------------------------------------ mensajes

    fun snack(text: CharSequence, action: CharSequence? = null, onAction: (() -> Unit)? = null) {
        val bar = Snackbar.make(binding.screenContainer, text, Snackbar.LENGTH_LONG)
        bar.anchorView = binding.bottomNav
        if (action != null && onAction != null) bar.setAction(action) { onAction() }
        bar.show()
    }

    // ------------------------------------------------------------------ pruebas

    /** Ubicación simulada para pruebas: recorre el mismo camino que una lectura real del GPS. */
    @VisibleForTesting
    fun simulateLocation(location: Location) = tracker.offerForTest(location)

    /** Ignora las lecturas reales del teléfono o emulador durante una prueba. */
    @VisibleForTesting
    fun useOnlySimulatedLocations() {
        tracker.acceptRealUpdates = false
    }

    @VisibleForTesting
    val mapScreenForTest: MapScreen?
        get() = map

    @VisibleForTesting
    val isLocationTrackingForTest: Boolean
        get() = tracker.isRunning

    companion object {
        const val PREFS = "campo"
        const val PREF_SSID = "ssid"
        const val PREF_GOAL = "meta"
        const val PREF_GPS = "gps"
        const val PREF_POINT = "punto"
        private const val STATE_TAB = "pestana"
        private const val STATE_MAP = "mapa"
        const val STALE_FIX_MS = 30_000L
        const val GPS_MAX_AGE_MS = 15_000L
        private const val ACTION_WIFI_PANEL = "android.settings.panel.action.WIFI"
    }
}
