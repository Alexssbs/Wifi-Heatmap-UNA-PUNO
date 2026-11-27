package com.example.wifimapper.survey.ui

import android.content.res.ColorStateList
import android.view.View
import androidx.core.content.ContextCompat
import com.example.wifimapper.R
import com.example.wifimapper.databinding.ItemDetailRowBinding
import com.example.wifimapper.databinding.ItemVisitEventBinding
import com.example.wifimapper.databinding.SheetVisitBinding
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.EventType
import com.example.wifimapper.survey.data.VisitState
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Detalle de una visita y su actividad: solicitudes aceptadas o rechazadas, resultados sin lecturas
 * nuevas y escaneos válidos. Solo se muestran hechos registrados, sin suponer causas.
 */
object VisitSheet {

    fun show(host: SurveyActivity, visitId: Long) {
        val summary = host.repo.visitSummary(visitId) ?: return
        val v = summary.visit
        val sheet = BottomSheetDialog(host)
        val b = SheetVisitBinding.inflate(host.layoutInflater)
        val label = summary.pointLabel ?: host.getString(R.string.results_no_point)

        b.ivVisitSheetState.setImageResource(SurveyUi.stateIcon(v.state))
        b.ivVisitSheetState.imageTintList = ColorStateList.valueOf(SurveyUi.stateColor(host, v.state))
        b.tvVisitSheetTitle.text = host.getString(R.string.point_title_line, label, v.reference.ifEmpty { "—" })
        b.tvVisitSheetSubtitle.text = host.getString(R.string.results_meta_line, SurveyUi.dateTime(v.startMs), v.ssid.ifEmpty { "—" })
        SurveyUi.applyState(
            b.tvVisitSheetState, v.state,
            if (summary.pointArchived) host.getString(R.string.visit_state_archived, SurveyUi.stateLabel(v.state)) else SurveyUi.stateLabel(v.state),
        )

        fun row(labelRes: Int, value: String) {
            val r = ItemDetailRowBinding.inflate(host.layoutInflater, b.visitDetailRows, true)
            r.tvLabel.setText(labelRes)
            r.tvValue.text = value
        }
        row(R.string.visit_detail_point, label)
        row(R.string.visit_detail_place, SurveyUi.place(v.sector, v.floor))
        val duration = if (v.startMs != null && v.endMs != null) SurveyUi.clock(v.endMs - v.startMs) else "—"
        row(R.string.visit_detail_time, host.getString(R.string.visit_time_value, SurveyUi.dateTime(v.startMs), SurveyUi.time(v.endMs), duration))
        row(R.string.visit_detail_ssid, v.ssid.ifEmpty { "—" })
        row(R.string.visit_detail_scans, host.getString(R.string.visit_scans_value, summary.validScans, v.goal, summary.detectedScans))
        row(
            R.string.visit_detail_rssi,
            when {
                summary.rssiMax != null -> host.getString(
                    R.string.visit_rssi_value, summary.rssiMax, summary.rssiMedian?.toString() ?: "—",
                )
                v.state == VisitState.NOT_DETECTED -> host.getString(R.string.visit_rssi_not_detected)
                else -> host.getString(R.string.rssi_none)
            },
        )
        row(R.string.visit_detail_location, host.getString(R.string.visit_location_value, SurveyUi.origin(host, v), SurveyUi.coordinates(v.lat, v.lon)))
        row(R.string.visit_detail_requests, host.getString(R.string.visit_requests_value, v.requests, v.rejected, v.noNewReadings))
        v.note?.let { row(R.string.visit_detail_note, it) }
        v.uid?.let { row(R.string.visit_detail_id, it) }

        val events = host.repo.visitEvents(visitId)
        if (events.isEmpty()) {
            // Visitas de la versión 3.1: solo se conocen los escaneos guardados
            b.tvVisitActivityNote.visibility = View.VISIBLE
            b.tvVisitActivityNote.setText(R.string.visit_activity_legacy)
            val scans = host.repo.visitScans(visitId)
            if (scans.isEmpty()) {
                addEvent(host, b, null, R.drawable.ic_info, R.color.wm_on_surface_variant, host.getString(R.string.visit_activity_no_scans))
            }
            scans.forEachIndexed { i, s ->
                val best = s.detections.mapNotNull { it.rssi }.maxOrNull()
                val text = if (best != null) {
                    host.getString(R.string.visit_activity_scan_detected, i + 1, s.detections.size, best)
                } else {
                    host.getString(R.string.visit_activity_scan_empty, i + 1, v.ssid)
                }
                addEvent(host, b, s.timeMs, R.drawable.ic_check, R.color.wm_good, text)
            }
        } else {
            b.tvVisitActivityNote.visibility = if (summary.validScans == 0 && v.state != VisitState.IN_PROGRESS) View.VISIBLE else View.GONE
            b.tvVisitActivityNote.setText(R.string.visit_activity_no_valid)
            for (e in events) {
                val (icon, color) = when (e.type) {
                    EventType.START -> R.drawable.ic_play to R.color.wm_primary
                    EventType.REQUEST_ACCEPTED -> R.drawable.ic_schedule to R.color.wm_on_surface_variant
                    EventType.REQUEST_REJECTED -> R.drawable.ic_warning to R.color.wm_warn
                    EventType.RESULTS_NOT_UPDATED, EventType.NO_NEW_READINGS -> R.drawable.ic_info to R.color.wm_warn
                    EventType.VALID_SCAN -> R.drawable.ic_check to R.color.wm_good
                    EventType.END -> SurveyUi.stateIcon(v.state) to 0
                    else -> R.drawable.ic_info to R.color.wm_on_surface_variant
                }
                addEvent(host, b, e.timeMs, icon, color, e.detail, if (e.type == EventType.END) v.state else null)
            }
        }

        b.btnVisitShowPoint.visibility = if (v.pointId != null && summary.pointArchived.not()) View.VISIBLE else View.GONE
        b.btnVisitShowPoint.setOnClickListener {
            sheet.dismiss()
            v.pointId?.let { host.showPointOnMap(it) }
        }
        b.btnVisitClose.setOnClickListener { sheet.dismiss() }
        sheet.setContentView(b.root)
        sheet.show()
    }

    private fun addEvent(
        host: SurveyActivity,
        b: SheetVisitBinding,
        timeMs: Long?,
        icon: Int,
        colorRes: Int,
        text: String,
        state: String? = null,
    ) {
        val r = ItemVisitEventBinding.inflate(host.layoutInflater, b.visitEventRows, true)
        r.tvEventTime.text = SurveyUi.time(timeMs)
        r.ivEventIcon.setImageResource(icon)
        val color = if (state != null) SurveyUi.stateColor(host, state) else ContextCompat.getColor(host, colorRes)
        r.ivEventIcon.imageTintList = ColorStateList.valueOf(color)
        r.tvEventText.text = text
    }
}
