package com.example.wifimapper.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.example.wifimapper.BuildConfig
import com.example.wifimapper.R
import com.example.wifimapper.data.AppSettings
import com.example.wifimapper.data.GeoFix
import com.example.wifimapper.data.NetworkItem
import com.example.wifimapper.data.ScanState
import com.example.wifimapper.data.ScanStorage
import com.example.wifimapper.databinding.ActivityMainBinding
import com.example.wifimapper.databinding.DialogSettingsBinding
import com.example.wifimapper.databinding.ItemChoiceChipBinding
import com.example.wifimapper.databinding.ItemDetailRowBinding
import com.example.wifimapper.databinding.SheetExportBinding
import com.example.wifimapper.databinding.SheetNetworkBinding
import com.example.wifimapper.export.ExportManager
import com.example.wifimapper.scan.ScanRepository
import com.example.wifimapper.scan.ScanService
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.VisitRules
import com.example.wifimapper.survey.ui.SurveyUi
import com.example.wifimapper.util.WifiUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDividerItemDecoration
import com.google.android.material.snackbar.Snackbar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), ScanRepository.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settings: AppSettings
    private lateinit var adapter: NetworkAdapter

    private val handler = Handler(Looper.getMainLooper())
    private val wifiManager by lazy { applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager }
    private val locationManager by lazy { applicationContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager }

    private var state = ScanState()
    private var onlyTarget = false
    private var query = ""
    private var filter = FILTER_ALL
    private var lastErrorShown = 0L
    private var wasScanning = false
    private var tick = 0

    private var exportSheet: BottomSheetDialog? = null
    private var exportBinding: SheetExportBinding? = null
    private var exporting = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsResult() }

    private val createDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(ExportManager.MIME_ZIP)) { uri ->
            if (uri != null) runExport { done -> ExportManager.saveZipToUri(this, uri, done) }
        }

    private val ticker = object : Runnable {
        override fun run() {
            renderLive()
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Misma barra inferior que Medir, Mapa y Resultados
        AppNavigation.setup(binding.bottomNav, R.id.nav_networks)
        binding.bottomNav.setOnItemSelectedListener { item ->
            val section = AppNavigation.sectionFor(item.itemId)
            if (section != null) {
                AppNavigation.openSurvey(this, section)
                finish()
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            item.itemId == R.id.nav_networks
        }
        settings = AppSettings(this)

        setupEdgeToEdge()
        setupToolbar()
        setupList()
        setupFilters()

        binding.fabScan.setOnClickListener { onScanButton() }
        binding.chipGps.setOnClickListener { onGpsChipClicked() }
        binding.chipWifi.setOnClickListener { openWifiSettings() }
        binding.btnSort.setOnClickListener { showSortMenu(it) }
    }

    override fun onStart() {
        super.onStart()
        binding.btnShowTarget.text = targetSsid()
        ScanRepository.addListener(this)
        handler.post(ticker)
    }

    override fun onStop() {
        ScanRepository.removeListener(this)
        handler.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onScanStateChanged(state: ScanState) {
        this.state = state
        render()
    }

    // ------------------------------------------------------------------ preparación

    private fun setupEdgeToEdge() {
        AppNavigation.applyEdgeToEdge(this)
        val listBottom = binding.networkList.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            binding.root.setPadding(bars.left, bars.top, bars.right, 0)
            // La barra de navegación inferior ya deja el espacio del sistema; solo se suma el teclado
            binding.networkList.setPadding(0, 0, 0, listBottom + max(0, ime.bottom - bars.bottom))
            insets
        }
    }

    private fun setupToolbar() {
        binding.toolbar.setOnMenuItemClickListener { item -> onMenuItem(item.itemId) }
        // Selector visible entre todas las redes y el SSID objetivo de la medición por punto
        binding.btnShowTarget.text = targetSsid()
        binding.targetToggle.check(if (onlyTarget) R.id.btn_show_target else R.id.btn_show_all)
        binding.targetToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                onlyTarget = checkedId == R.id.btn_show_target
                renderList()
                binding.networkList.scrollToPosition(0)
            }
        }
        val searchView = binding.toolbar.menu.findItem(R.id.action_search)?.actionView as? SearchView
        if (searchView != null) {
            searchView.queryHint = getString(R.string.search_hint)
            searchView.maxWidth = Int.MAX_VALUE
            searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(text: String?): Boolean {
                    searchView.clearFocus()
                    return true
                }

                override fun onQueryTextChange(text: String?): Boolean {
                    query = text?.trim() ?: ""
                    renderList()
                    return true
                }
            })
        }
    }

    private fun setupList() {
        adapter = NetworkAdapter { showNetworkDetail(it) }
        binding.networkList.layoutManager = LinearLayoutManager(this)
        binding.networkList.adapter = adapter
        (binding.networkList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        val divider = MaterialDividerItemDecoration(this, LinearLayoutManager.VERTICAL)
        divider.dividerInsetStart = dp(66)
        divider.isLastItemDecorated = false
        binding.networkList.addItemDecoration(divider)

        // El botón se achica al bajar por la lista y vuelve a crecer al subir
        binding.networkList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 8 && binding.fabScan.isExtended) binding.fabScan.shrink()
                else if (dy < -8 && !binding.fabScan.isExtended) binding.fabScan.extend()
            }
        })
    }

    private fun setupFilters() {
        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            filter = when (checkedIds.firstOrNull()) {
                R.id.chip_filter_in_range -> FILTER_IN_RANGE
                R.id.chip_filter_24 -> FILTER_24
                R.id.chip_filter_5 -> FILTER_5
                R.id.chip_filter_6 -> FILTER_6
                R.id.chip_filter_open -> FILTER_OPEN
                else -> FILTER_ALL
            }
            renderList()
            binding.networkList.scrollToPosition(0)
        }
        updateFilterLabels(emptyList())
    }

    // ------------------------------------------------------------------ dibujo

    private fun render() {
        val s = state
        if (s.scanning) {
            binding.fabScan.setText(R.string.action_stop)
            binding.fabScan.setIconResource(R.drawable.ic_stop)
        } else {
            binding.fabScan.setText(R.string.action_start)
            binding.fabScan.setIconResource(R.drawable.ic_play)
        }
        binding.radar.setScanning(s.scanning)
        binding.radar.setNetworks(s.networks)
        binding.tvStatNetworks.text = s.networks.size.toString()
        binding.tvStatScans.text = s.scanCount.toString()
        binding.tvStatOpen.text = s.networks.count { WifiUtils.isOpen(it.security) }.toString()

        updateFilterLabels(s.networks)
        renderList()
        renderLive()
        applyKeepScreenOn()

        val error = s.errorMessage
        if (error != null && s.errorId != lastErrorShown) {
            lastErrorShown = s.errorId
            snack(error)
        }
        if (wasScanning && !s.scanning) {
            snack(getString(R.string.scan_stopped, s.savedWithGps + s.savedWithoutGps))
        }
        wasScanning = s.scanning
    }

    /** Partes que cambian solas con el tiempo (se actualizan cada segundo). */
    private fun renderLive() {
        val now = System.currentTimeMillis()
        val s = state
        val elapsed = when {
            s.scanning -> now - s.sessionStartMs
            s.sessionStartMs > 0L && s.sessionEndMs > 0L -> s.sessionEndMs - s.sessionStartMs
            else -> 0L
        }
        binding.tvStatTime.text = UiFormat.clock(elapsed)

        val wifiOn = isWifiEnabled()
        val locationOn = isLocationEnabled()
        renderGpsChip(s, locationOn)
        if (wifiOn) {
            setStatusChip(binding.chipWifi, getString(R.string.wifi_on), R.drawable.ic_wifi, LEVEL_GOOD)
        } else {
            setStatusChip(binding.chipWifi, getString(R.string.wifi_off), R.drawable.ic_wifi_off, LEVEL_BAD)
        }

        val fix = s.fix
        binding.tvCoords.text = if (fix == null) {
            getString(R.string.coords_none)
        } else {
            getString(
                R.string.coords_line,
                UiFormat.coordinate(fix.lat),
                UiFormat.coordinate(fix.lon),
                UiFormat.duration(this, fixAgeMs(fix)),
            )
        }

        binding.tvHint.setText(
            when {
                !locationOn -> R.string.hint_location_off
                !wifiOn -> R.string.hint_wifi_off
                !s.scanning -> R.string.hint_idle
                s.savedWithGps == 0 && s.savedWithoutGps >= 2 -> R.string.hint_no_gps
                s.requestsRejected >= 2 && s.requestsRejected > s.requestsAccepted -> R.string.hint_throttled
                else -> R.string.hint_scanning
            }
        )

        tick++
        if (tick % 15 == 0) adapter.refreshTimes(now)
    }

    private fun renderGpsChip(s: ScanState, locationOn: Boolean) {
        val chip = binding.chipGps
        val fix = s.fix
        when {
            !hasFineLocation() ->
                setStatusChip(chip, getString(R.string.gps_no_permission), R.drawable.ic_gps_off, LEVEL_BAD)
            !locationOn ->
                setStatusChip(chip, getString(R.string.gps_location_off), R.drawable.ic_location_off, LEVEL_BAD)
            !s.scanning ->
                setStatusChip(chip, getString(R.string.gps_waiting), R.drawable.ic_gps_searching, LEVEL_NEUTRAL)
            fix == null || fixAgeMs(fix) > STALE_FIX_MS ->
                setStatusChip(chip, getString(R.string.gps_searching), R.drawable.ic_gps_searching, LEVEL_WARN)
            else -> {
                val limit = settings.maxGpsAccuracyM.takeIf { it > 0 } ?: AppSettings.DEFAULT_ACCURACY
                val accuracy = fix.accuracyM.roundToInt()
                if (fix.accuracyM <= limit) {
                    setStatusChip(chip, getString(R.string.gps_good, accuracy), R.drawable.ic_gps_fixed, LEVEL_GOOD)
                } else {
                    setStatusChip(chip, getString(R.string.gps_weak, accuracy), R.drawable.ic_gps_searching, LEVEL_WARN)
                }
            }
        }
    }

    /** Mismo estilo de chip de estado en todas las pestañas (ver [SurveyUi.setStatusChip]). Se llama cada segundo. */
    private fun setStatusChip(chip: Chip, text: String, icon: Int, level: Int) =
        SurveyUi.setStatusChip(chip, text, icon, level)

    private fun renderList() {
        val q = query.lowercase(Locale.ROOT)
        val target = targetSsid()
        val filtered = state.networks.asSequence().filter { !onlyTarget || it.ssid == target }
            .filter { n ->
                when (filter) {
                    FILTER_IN_RANGE -> n.inRange
                    FILTER_24 -> n.band == WifiUtils.BAND_24
                    FILTER_5 -> n.band == WifiUtils.BAND_5
                    FILTER_6 -> n.band == WifiUtils.BAND_6
                    FILTER_OPEN -> WifiUtils.isOpen(n.security)
                    else -> true
                }
            }
            .filter { n -> q.isEmpty() || n.ssid.lowercase(Locale.ROOT).contains(q) || n.bssid.contains(q) }
            .toList()

        val sorted = when (settings.sortMode) {
            AppSettings.SORT_NAME ->
                filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { n: NetworkItem -> UiFormat.ssid(this, n.ssid) })
            AppSettings.SORT_CHANNEL ->
                filtered.sortedWith(compareBy<NetworkItem> { it.channel }.thenByDescending { it.rssi })
            AppSettings.SORT_RECENT ->
                filtered.sortedByDescending { it.lastSeenMs }
            else ->
                filtered.sortedWith(compareByDescending<NetworkItem> { it.inRange }.thenByDescending { it.rssi })
        }
        adapter.nowMs = System.currentTimeMillis()
        adapter.submitList(sorted)

        val empty = sorted.isEmpty()
        binding.emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            if (state.networks.isEmpty()) {
                binding.tvEmptyTitle.visibility = View.VISIBLE
                binding.tvEmptyText.setText(R.string.empty_text)
            } else {
                binding.tvEmptyTitle.visibility = View.GONE
                binding.tvEmptyText.setText(R.string.empty_filtered)
            }
        }
    }

    private fun updateFilterLabels(list: List<NetworkItem>) {
        binding.chipFilterAll.text = getString(R.string.filter_all, list.size)
        binding.chipFilterInRange.text = getString(R.string.filter_in_range, list.count { it.inRange })
        binding.chipFilter24.text = getString(R.string.filter_24, list.count { it.band == WifiUtils.BAND_24 })
        binding.chipFilter5.text = getString(R.string.filter_5, list.count { it.band == WifiUtils.BAND_5 })
        binding.chipFilter6.text = getString(R.string.filter_6, list.count { it.band == WifiUtils.BAND_6 })
        binding.chipFilterOpen.text = getString(R.string.filter_open, list.count { WifiUtils.isOpen(it.security) })
    }

    private fun applyKeepScreenOn() {
        if (state.scanning && settings.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ------------------------------------------------------------------ escaneo y permisos

    private fun onScanButton() {
        if (state.scanning) {
            ScanService.stop(this)
        } else {
            startScanningIfReady()
        }
    }

    private fun startScanningIfReady() {
        when {
            !hasFineLocation() -> requestLocationPermission()
            !isLocationEnabled() -> showLocationOffDialog()
            else -> {
                if (!isWifiEnabled()) {
                    Snackbar.make(binding.coordinator, R.string.hint_wifi_off, Snackbar.LENGTH_LONG)
                        .setAnchorView(binding.fabScan)
                        .setAction(R.string.action_enable) { openWifiSettings() }
                        .show()
                }
                ScanService.start(this)
            }
        }
    }

    private fun requestLocationPermission() {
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
        val permissions = arrayListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    private fun onPermissionsResult() {
        if (hasFineLocation()) {
            startScanningIfReady()
            return
        }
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

    private fun onGpsChipClicked() {
        when {
            !hasFineLocation() -> requestLocationPermission()
            !isLocationEnabled() -> showLocationOffDialog()
        }
    }

    private fun showLocationOffDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.location_off_title)
            .setMessage(R.string.location_off_text)
            .setPositiveButton(R.string.location_off_action) { _, _ ->
                safeStart(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun hasFineLocation(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isLocationEnabled(): Boolean = try {
        LocationManagerCompat.isLocationEnabled(locationManager)
    } catch (e: Exception) {
        true
    }

    private fun isWifiEnabled(): Boolean = try {
        wifiManager.isWifiEnabled
    } catch (e: Exception) {
        true
    }

    private fun fixAgeMs(fix: GeoFix): Long =
        (SystemClock.elapsedRealtime() - fix.elapsedRealtimeMs).coerceAtLeast(0L)

    // ------------------------------------------------------------------ menú

    private fun onMenuItem(id: Int): Boolean {
        when (id) {
            R.id.action_export -> showExportSheet()
            R.id.action_settings -> showSettings()
            R.id.action_help -> showHelp()
            R.id.action_clear -> confirmClear()
            R.id.action_about -> showAbout()
            else -> return false
        }
        return true
    }

    private fun showSortMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.menu_sort, popup.menu)
        val checked = when (settings.sortMode) {
            AppSettings.SORT_NAME -> R.id.sort_name
            AppSettings.SORT_CHANNEL -> R.id.sort_channel
            AppSettings.SORT_RECENT -> R.id.sort_recent
            else -> R.id.sort_signal
        }
        popup.menu.findItem(checked)?.isChecked = true
        popup.setOnMenuItemClickListener { item ->
            settings.sortMode = when (item.itemId) {
                R.id.sort_name -> AppSettings.SORT_NAME
                R.id.sort_channel -> AppSettings.SORT_CHANNEL
                R.id.sort_recent -> AppSettings.SORT_RECENT
                else -> AppSettings.SORT_SIGNAL
            }
            renderList()
            binding.networkList.scrollToPosition(0)
            true
        }
        popup.show()
    }

    private fun showNetworkDetail(item: NetworkItem) {
        val sheet = BottomSheetDialog(this)
        val b = SheetNetworkBinding.inflate(layoutInflater)

        b.tvDetailTitle.text = UiFormat.ssid(this, item.ssid)
        b.tvDetailBssid.text = item.bssid
        b.detailSignal.level = if (item.inRange) WifiUtils.signalLevel(item.rssi) else 0

        val risky = WifiUtils.isRisky(item.security)
        val noteColor = color(if (risky) R.color.wm_risk else R.color.wm_good)
        val noteIcon = when {
            WifiUtils.isOpen(item.security) -> R.drawable.ic_lock_open
            risky -> R.drawable.ic_warning
            else -> R.drawable.ic_lock
        }
        b.tvDetailSecurityNote.text = getString(
            R.string.network_security_note,
            UiFormat.securityLabel(this, item.security),
            UiFormat.securityDescription(this, item.security),
        )
        b.tvDetailSecurityNote.setCompoundDrawablesRelativeWithIntrinsicBounds(noteIcon, 0, 0, 0)
        TextViewCompat.setCompoundDrawableTintList(b.tvDetailSecurityNote, ColorStateList.valueOf(noteColor))

        fun row(label: Int, value: String) {
            val r = ItemDetailRowBinding.inflate(layoutInflater, b.detailRows, true)
            r.tvLabel.setText(label)
            r.tvValue.text = value
        }
        val time = SimpleDateFormat("HH:mm:ss", Locale.US)
        row(R.string.detail_signal, getString(R.string.detail_signal_value, item.rssi, WifiUtils.signalQuality(item.rssi)))
        row(R.string.detail_best_avg, getString(R.string.detail_best_avg_value, item.bestRssi, item.avgRssi))
        row(R.string.detail_frequency, getString(R.string.detail_frequency_value, item.frequency, item.channel, item.channelWidthMhz))
        row(R.string.detail_band, UiFormat.bandLabel(this, item.band))
        row(R.string.detail_security, UiFormat.securityLabel(this, item.security))
        row(R.string.detail_standard, item.standard ?: getString(R.string.detail_unknown))
        row(R.string.detail_distance, getString(R.string.detail_distance_value, WifiUtils.formatDistance(item.distanceM)))
        row(
            R.string.detail_seen,
            getString(R.string.detail_seen_value, item.timesSeen, time.format(Date(item.firstSeenMs)), time.format(Date(item.lastSeenMs))),
        )
        if (item.capabilities.isNotEmpty()) row(R.string.detail_capabilities, item.capabilities)

        b.btnCopyBssid.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("BSSID", item.bssid))
            // Android 13+ ya muestra su propio aviso al copiar
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(this, R.string.copied_bssid, Toast.LENGTH_SHORT).show()
            }
        }
        b.btnCloseDetail.setOnClickListener { sheet.dismiss() }
        sheet.setContentView(b.root)
        sheet.show()
    }

    // ------------------------------------------------------------------ exportación

    private fun showExportSheet() {
        val sheet = BottomSheetDialog(this)
        val b = SheetExportBinding.inflate(layoutInflater)
        exportSheet = sheet
        exportBinding = b

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            b.tvDownloadsSubtitle.setText(R.string.export_downloads_subtitle_legacy)
        }
        b.rowDownloads.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runExport { done -> ExportManager.saveZipToDownloads(this, done) }
            } else {
                launchCreateDocument()
            }
        }
        b.rowShare.setOnClickListener {
            runExport { done -> ExportManager.prepareForSharing(this, ExportManager.Kind.ZIP, done) }
        }
        b.rowSaveAs.setOnClickListener { launchCreateDocument() }
        b.rowCsv.setOnClickListener {
            runExport { done -> ExportManager.prepareForSharing(this, ExportManager.Kind.CSV, done) }
        }
        b.rowKml.setOnClickListener {
            runExport { done -> ExportManager.prepareForSharing(this, ExportManager.Kind.KML, done) }
        }

        sheet.setContentView(b.root)
        sheet.setOnDismissListener {
            if (exportSheet === sheet) {
                exportSheet = null
                exportBinding = null
            }
        }
        sheet.show()
        setExportBusy(exporting)

        ScanStorage.summarize(this) { summary ->
            b.tvExportSummary.text = if (summary.scans == 0) {
                getString(R.string.export_summary_empty)
            } else {
                getString(R.string.export_summary, summary.scans, summary.scansWithGps, UiFormat.bytes(summary.bytes))
            }
        }
    }

    private fun launchCreateDocument() {
        try {
            createDocumentLauncher.launch(ExportManager.suggestedName(ExportManager.Kind.ZIP))
        } catch (e: ActivityNotFoundException) {
            snack(R.string.export_no_app)
        }
    }

    /** Ejecuta una exportación mostrando el progreso y evitando dos a la vez. */
    private fun runExport(start: ((ExportManager.Outcome) -> Unit) -> Unit) {
        if (exporting) return
        exporting = true
        setExportBusy(true)
        start { outcome ->
            exporting = false
            setExportBusy(false)
            handleExportOutcome(outcome)
        }
    }

    private fun setExportBusy(busy: Boolean) {
        val b = exportBinding ?: return
        b.exportProgress.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) b.tvExportSummary.setText(R.string.export_working)
        for (row in listOf(b.rowDownloads, b.rowShare, b.rowSaveAs, b.rowCsv, b.rowKml)) {
            row.isEnabled = !busy
            row.alpha = if (busy) 0.5f else 1f
        }
    }

    private fun handleExportOutcome(outcome: ExportManager.Outcome) {
        if (isFinishing || isDestroyed) return
        exportSheet?.dismiss()
        when (outcome) {
            is ExportManager.Outcome.Saved -> snack(
                if (outcome.inDownloads) getString(R.string.export_done_downloads, outcome.displayName)
                else getString(R.string.export_done_file, outcome.displayName)
            )
            is ExportManager.Outcome.ReadyToShare -> {
                if (!ExportManager.share(this, outcome.file, outcome.mime)) snack(R.string.export_no_app)
            }
            is ExportManager.Outcome.NoData -> snack(R.string.export_no_data)
            is ExportManager.Outcome.Failed -> snack(getString(R.string.export_failed, outcome.reason))
        }
    }

    // ------------------------------------------------------------------ diálogos

    private fun showSettings() {
        val b = DialogSettingsBinding.inflate(layoutInflater)
        addChoices(b.chipsInterval, AppSettings.INTERVAL_OPTIONS, settings.scanIntervalSec) { v ->
            getString(R.string.settings_seconds, v)
        }
        addChoices(b.chipsAccuracy, AppSettings.ACCURACY_OPTIONS, settings.maxGpsAccuracyM) { v ->
            if (v == 0) getString(R.string.settings_no_limit) else getString(R.string.settings_meters, v)
        }
        b.switchKeepScreen.isChecked = settings.keepScreenOn

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_settings)
            .setView(b.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                selectedValue(b.chipsInterval)?.let { settings.scanIntervalSec = it }
                selectedValue(b.chipsAccuracy)?.let { settings.maxGpsAccuracyM = it }
                settings.keepScreenOn = b.switchKeepScreen.isChecked
                applyKeepScreenOn()
                snack(R.string.settings_saved)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun addChoices(group: ChipGroup, values: IntArray, current: Int, label: (Int) -> String) {
        for (value in values) {
            val chip = ItemChoiceChipBinding.inflate(layoutInflater, group, false).root
            chip.id = View.generateViewId()
            chip.text = label(value)
            chip.tag = value
            group.addView(chip)
            if (value == current) chip.isChecked = true
        }
    }

    private fun selectedValue(group: ChipGroup): Int? =
        group.findViewById<Chip>(group.checkedChipId)?.tag as? Int

    private fun showHelp() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_help)
            .setMessage(R.string.help_text)
            .setPositiveButton(R.string.action_close, null)
            .setNeutralButton(R.string.help_dev_options) { _, _ -> openDeveloperOptions() }
            .show()
    }

    private fun openDeveloperOptions() {
        val enabled = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        if (enabled && safeStart(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), quiet = true)) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.help_dev_options)
            .setMessage(R.string.dev_options_unavailable)
            .setPositiveButton(R.string.perm_open_settings) { _, _ -> safeStart(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun confirmClear() {
        if (state.scanning) {
            snack(R.string.clear_while_scanning)
            return
        }
        ScanStorage.summarize(this) { summary ->
            if (isFinishing || isDestroyed) return@summarize
            if (summary.scans == 0) {
                snack(R.string.clear_nothing)
                return@summarize
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_title)
                .setMessage(getString(R.string.clear_message, summary.scans))
                .setPositiveButton(R.string.clear_confirm) { _, _ ->
                    ScanStorage.clearAll(this) { deleted ->
                        if (!isFinishing && !isDestroyed) snack(getString(R.string.clear_done, deleted))
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    private fun showAbout() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_about)
            .setMessage(getString(R.string.about_text, BuildConfig.VERSION_NAME))
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    // ------------------------------------------------------------------ utilidades

    private fun openWifiSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        safeStart(intent)
    }

    private fun openAppSettings() {
        safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    /** Abre otra pantalla del sistema sin cerrar la app si no existe en este teléfono. */
    private fun safeStart(intent: Intent, quiet: Boolean = false): Boolean = try {
        startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        if (!quiet) snack(R.string.export_no_app)
        false
    } catch (e: SecurityException) {
        if (!quiet) snack(R.string.export_no_app)
        false
    }

    private fun snack(text: CharSequence) {
        Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG)
            .setAnchorView(binding.fabScan)
            .show()
    }

    private fun snack(textRes: Int) = snack(getString(textRes))

    private fun color(res: Int): Int = ContextCompat.getColor(this, res)

    private fun targetSsid(): String =
        getSharedPreferences(SurveyActivity.PREFS, MODE_PRIVATE).getString(SurveyActivity.PREF_SSID, VisitRules.DEFAULT_SSID)
            ?.takeIf { it.isNotBlank() } ?: VisitRules.DEFAULT_SSID

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_IN_RANGE = 1
        private const val FILTER_24 = 2
        private const val FILTER_5 = 3
        private const val FILTER_6 = 4
        private const val FILTER_OPEN = 5

        private const val LEVEL_NEUTRAL = SurveyUi.LEVEL_NEUTRAL
        private const val LEVEL_GOOD = SurveyUi.LEVEL_GOOD
        private const val LEVEL_WARN = SurveyUi.LEVEL_WARN
        private const val LEVEL_BAD = SurveyUi.LEVEL_BAD

        private const val STALE_FIX_MS = 30_000L
    }
}
