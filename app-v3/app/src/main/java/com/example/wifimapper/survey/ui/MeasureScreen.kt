package com.example.wifimapper.survey.ui

import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import com.example.wifimapper.R
import com.example.wifimapper.databinding.ScreenMeasureBinding
import com.example.wifimapper.survey.FieldSession
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.VisitState
import kotlin.math.roundToInt

/**
 * Medir. Antes de la visita destaca el punto, la red objetivo, la ubicación y el botón Iniciar
 * medición. Durante la captura muestra «2 de 3 escaneos válidos», el tiempo, la hora del último
 * escaneo válido, cuántos detectaron la red y el estado de la última solicitud a Android.
 */
class MeasureScreen(private val host: SurveyActivity, parent: ViewGroup) {

    private val b = ScreenMeasureBinding.inflate(host.layoutInflater, parent, false)
    val view: View get() = b.root

    private val handler = Handler(Looper.getMainLooper())
    private var visible = false
    private val ticker = object : Runnable {
        override fun run() {
            renderLive()
            handler.postDelayed(this, 1_000L)
        }
    }

    init {
        b.measureToolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_field_settings) {
                host.showFieldSettings()
                true
            } else {
                false
            }
        }
        b.btnChoosePoint.setOnClickListener { host.choosePoint() }
        b.btnEmptyChoose.setOnClickListener { host.choosePoint() }
        b.btnShowOnMap.setOnClickListener { host.showPointOnMap(host.selectedPointId) }
        b.btnEmptyMap.setOnClickListener { host.showTab(SurveyActivity.Tab.MAP) }
        b.btnEditTarget.setOnClickListener { host.showFieldSettings() }
        b.btnStartMeasure.setOnClickListener { host.startMeasurement() }
        b.btnFinishEarly.setOnClickListener { host.confirmFinishEarly() }
        b.chipMeasureLocation.setOnClickListener { host.onLocationChipClicked() }
        b.btnResultActivity.setOnClickListener { host.session.lastFinished?.let { host.showVisit(it.visitId) } }
        b.btnResultDismiss.setOnClickListener {
            host.session.clearLastFinished()
            render()
        }
    }

    fun onShow() {
        visible = true
        render()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    fun onHide() {
        visible = false
        handler.removeCallbacks(ticker)
    }

    fun onLocation() {
        if (visible && host.session.active == null) renderLocation()
    }

    fun render() {
        val s = host.session.active
        b.idleGroup.visibility = if (s == null) View.VISIBLE else View.GONE
        b.captureGroup.visibility = if (s == null) View.GONE else View.VISIBLE
        b.measureToolbar.menu.findItem(R.id.action_field_settings)?.isVisible = s == null
        if (s == null) {
            b.measureToolbar.setTitle(R.string.measure_title)
            renderIdle()
        } else {
            b.measureToolbar.title = host.getString(R.string.capture_title, s.pointLabel)
            renderCapture(s)
        }
        renderLive()
    }

    // ------------------------------------------------------------------ antes de medir

    private fun renderIdle() {
        val summary = host.repo.pointSummary(host.selectedPointId, host.target)?.takeIf { !it.point.archived }
        b.pointSelectedGroup.visibility = if (summary != null) View.VISIBLE else View.GONE
        b.pointEmptyGroup.visibility = if (summary == null) View.VISIBLE else View.GONE
        b.btnStartMeasure.isEnabled = summary != null
        if (summary != null) {
            val p = summary.point
            b.ivSelectedPin.setImageDrawable(PinIcons.pin(host, p.label, summary.status))
            b.tvSelectedLabel.text = p.label
            SurveyUi.applyState(b.tvSelectedState, summary.status)
            b.tvSelectedReference.text = p.reference
            b.tvSelectedPlace.text = SurveyUi.place(p.sector, p.floor)
            b.tvSelectedLast.text = when {
                summary.lastVisitMs != null -> host.getString(
                    R.string.measure_last_visit,
                    SurveyUi.dateTime(summary.lastVisitMs),
                    summary.lastRssi?.let { host.getString(R.string.rssi_dbm, it) } ?: host.getString(R.string.rssi_none),
                )
                summary.visits > 0 -> host.getString(R.string.measure_other_networks, summary.visits, host.target)
                else -> host.getString(R.string.measure_never_visited)
            }
        }
        b.tvTargetSsid.text = host.target
        b.tvTargetGoal.text = host.resources.getQuantityString(R.plurals.measure_goal, host.goal, host.goal)

        val finished = host.session.lastFinished
        b.cardResult.visibility = if (finished != null) View.VISIBLE else View.GONE
        if (finished != null) {
            val state = finished.finishedState ?: VisitState.INCOMPLETE
            b.ivResultState.setImageResource(SurveyUi.stateIcon(state))
            b.ivResultState.imageTintList = ColorStateList.valueOf(SurveyUi.stateColor(host, state))
            b.tvResultTitle.text = host.getString(R.string.measure_result_title, finished.pointLabel, state)
            b.tvResultDetail.text = host.getString(
                R.string.measure_result_detail,
                finished.valid,
                finished.goal,
                finished.detected,
                finished.target,
                finished.finishedNote ?: "",
            )
        }
        renderLocation()
    }

    private fun renderLocation() {
        val status = host.locationStatus()
        val limit = host.gpsLimit
        val chip = b.chipMeasureLocation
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
                val level = if (acc <= limit) SurveyUi.LEVEL_GOOD else SurveyUi.LEVEL_WARN
                SurveyUi.setStatusChip(chip, host.getString(R.string.loc_ok, acc.roundToInt()), R.drawable.ic_gps_fixed, level)
            }
        }
        val fix = status.fix
        b.tvMeasureCoords.text = if (fix == null) {
            host.getString(R.string.coords_none)
        } else {
            SurveyUi.coordinates(fix.lat, fix.lon)
        }
        b.tvMeasureLocationHelp.text = host.getString(R.string.measure_location_help, limit)
    }

    // ------------------------------------------------------------------ durante la captura

    private fun renderCapture(s: FieldSession.State) {
        b.tvCapturePoint.text = host.repo.point(s.pointId)?.let {
            host.getString(R.string.capture_point_line, it.label, it.reference)
        } ?: s.pointLabel
        b.tvCaptureProgress.text = host.getString(R.string.capture_progress, s.valid, s.goal)
        b.tvCaptureProgressLabel.text = host.resources.getQuantityString(R.plurals.capture_valid_scans_label, s.goal)
        b.progressCapture.max = s.goal
        b.progressCapture.setProgressCompat(s.valid.coerceAtMost(s.goal), true)
        b.tvCaptureDetected.text = s.detected.toString()
        b.tvCaptureDetectedLabel.text = host.getString(R.string.capture_with_target, s.target)
        b.tvCaptureLastValid.text = SurveyUi.time(s.lastValidWallMs)
        b.tvCaptureLastScan.text = when {
            s.lastValidWallMs == null -> host.getString(R.string.capture_no_valid_yet)
            s.lastMatches > 0 -> host.getString(
                R.string.capture_last_scan_detected, s.lastFreshReadings, s.target, s.lastMatches, s.lastBestRssi ?: 0,
            )
            else -> host.getString(R.string.capture_last_scan_not_detected, s.lastFreshReadings, s.target)
        }
        b.tvCaptureLocation.text = host.repo.visit(s.visitId)?.let { v ->
            host.getString(R.string.capture_location_line, SurveyUi.origin(host, v), SurveyUi.coordinates(v.lat, v.lon))
        } ?: ""
        b.cardProgress.contentDescription =
            host.getString(R.string.capture_progress_description, s.valid, s.goal, s.detected, s.target)
    }

    /** Partes que cambian solas con el tiempo (cada segundo). */
    private fun renderLive() {
        val s = host.session.active
        if (s == null) {
            renderLocation()
            return
        }
        val now = SystemClock.elapsedRealtime()
        b.tvCaptureElapsed.text = SurveyUi.clock(now - s.startedElapsedMs)
        val since = ((now - s.statusSinceElapsedMs) / 1000).coerceAtLeast(0)
        val next = ((s.nextRequestElapsedMs - now + 999) / 1000).coerceAtLeast(0)
        val (icon, colorRes, title, detail) = when (s.status) {
            FieldSession.RequestStatus.STARTING -> Quad(
                R.drawable.ic_schedule, R.color.wm_on_surface_variant,
                host.getString(R.string.scan_status_starting), host.getString(R.string.scan_status_starting_detail),
            )
            FieldSession.RequestStatus.WAITING_RESULTS -> Quad(
                R.drawable.ic_schedule, R.color.wm_primary,
                host.getString(R.string.scan_status_waiting), host.getString(R.string.scan_status_waiting_detail, since, next),
            )
            FieldSession.RequestStatus.REJECTED -> Quad(
                R.drawable.ic_warning, R.color.wm_warn,
                host.getString(R.string.scan_status_rejected), host.getString(R.string.scan_status_rejected_detail, next),
            )
            FieldSession.RequestStatus.RESULTS_NOT_UPDATED -> Quad(
                R.drawable.ic_info, R.color.wm_warn,
                host.getString(R.string.scan_status_not_updated), host.getString(R.string.scan_status_next, next),
            )
            FieldSession.RequestStatus.NO_NEW_READINGS -> Quad(
                R.drawable.ic_info, R.color.wm_warn,
                host.getString(R.string.scan_status_no_new), host.getString(R.string.scan_status_no_new_detail, next),
            )
            FieldSession.RequestStatus.VALID_SCAN -> Quad(
                R.drawable.ic_check, R.color.wm_good,
                host.getString(R.string.scan_status_valid), host.getString(R.string.scan_status_next, next),
            )
        }
        b.ivScanStatus.setImageResource(icon)
        b.ivScanStatus.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(host, colorRes))
        if (b.tvScanStatusTitle.text.toString() != title) b.tvScanStatusTitle.text = title
        b.tvScanStatusDetail.text = detail
        if (s.rejected > 0) {
            b.tvScanStatusDetail.append("\n" + host.getString(R.string.scan_status_counts, s.requests, s.rejected))
        }
    }

    private data class Quad(val icon: Int, val color: Int, val title: String, val detail: String)
}
