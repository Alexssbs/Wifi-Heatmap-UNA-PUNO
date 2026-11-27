package com.example.wifimapper.survey.ui

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.view.View
import com.example.wifimapper.R
import com.example.wifimapper.databinding.DialogPointBinding
import com.example.wifimapper.databinding.ItemArchivedPointBinding
import com.example.wifimapper.databinding.ItemDetailRowBinding
import com.example.wifimapper.databinding.SheetArchivedBinding
import com.example.wifimapper.databinding.SheetPointBinding
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.PointSummary
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * Gestión de los puntos del recorrido: hoja del punto (Medir aquí, Editar, Quitar del mapa),
 * creación y edición, eliminación (sin visitas) o archivado (con visitas) y la vista Archivados.
 */
class PointUi(private val host: SurveyActivity) {

    private var archivedSheet: BottomSheetDialog? = null
    private var archivedBinding: SheetArchivedBinding? = null

    // ------------------------------------------------------------------ hoja del punto

    fun showSheet(pointId: Long) {
        val summary = host.repo.pointSummary(pointId, host.target) ?: return
        val p = summary.point
        val sheet = BottomSheetDialog(host)
        val b = SheetPointBinding.inflate(host.layoutInflater)
        b.ivPointPin.setImageDrawable(PinIcons.pin(host, p.label, summary.status))
        b.tvPointLabel.text = p.label
        SurveyUi.applyState(b.tvPointState, summary.status, stateLine(summary))

        fun row(label: Int, value: String) {
            val r = ItemDetailRowBinding.inflate(host.layoutInflater, b.pointDetailRows, true)
            r.tvLabel.setText(label)
            r.tvValue.text = value
        }
        row(R.string.point_detail_label, p.label)
        row(R.string.point_detail_reference, p.reference.ifEmpty { "—" })
        row(R.string.point_detail_sector, p.sector.ifEmpty { "—" })
        row(R.string.point_detail_floor, p.floor.ifEmpty { "—" })
        row(R.string.point_detail_state, stateLine(summary))
        row(R.string.point_detail_visits, host.resources.getQuantityString(R.plurals.visit_count, summary.visits, summary.visits))
        row(R.string.point_detail_coordinates, SurveyUi.coordinates(p.lat, p.lon))
        row(R.string.point_detail_id, p.uid)

        b.btnPointMeasure.setOnClickListener {
            sheet.dismiss()
            host.measureHere(p.id)
        }
        b.btnPointEdit.setOnClickListener {
            sheet.dismiss()
            edit(p.id)
        }
        val hasVisits = summary.visits > 0
        // Siempre «Quitar del mapa»: con visitas se archiva y sin visitas se elimina (el diálogo lo explica)
        (b.btnPointRemove as? MaterialButton)?.setIconResource(if (hasVisits) R.drawable.ic_archive else R.drawable.ic_delete)
        b.btnPointRemove.contentDescription = host.getString(
            if (hasVisits) R.string.point_archive_description else R.string.point_delete_description, p.label,
        )
        b.btnPointRemove.setOnClickListener {
            sheet.dismiss()
            remove(summary)
        }
        sheet.setContentView(b.root)
        sheet.show()
    }

    private fun stateLine(s: PointSummary): String {
        val state = SurveyUi.stateLabel(s.status)
        return if (s.lastVisitMs != null) {
            host.getString(
                R.string.point_state_line, state, SurveyUi.dateTime(s.lastVisitMs),
                s.lastRssi?.let { host.getString(R.string.rssi_dbm, it) } ?: host.getString(R.string.rssi_none),
            )
        } else {
            host.getString(R.string.point_state_pending_line, state, host.target)
        }
    }

    // ------------------------------------------------------------------ crear y editar

    fun createAt(lat: Double, lon: Double, floor: String?) =
        showEditor(null, lat, lon, floor ?: host.getString(R.string.point_default_floor))

    fun edit(pointId: Long) {
        val p = host.repo.point(pointId) ?: return
        showEditor(pointId, p.lat, p.lon, p.floor)
    }

    private fun showEditor(pointId: Long?, lat: Double, lon: Double, floor: String) {
        val existing = pointId?.let { host.repo.point(it) }
        val b = DialogPointBinding.inflate(host.layoutInflater)
        b.etPointLabel.setText(existing?.label ?: host.repo.nextLabel())
        b.etPointReference.setText(existing?.reference.orEmpty())
        b.etPointSector.setText(existing?.sector.orEmpty())
        b.etPointFloor.setText(existing?.floor ?: floor)
        b.etPointLat.setText(String.format(Locale.US, "%.7f", lat))
        b.etPointLon.setText(String.format(Locale.US, "%.7f", lon))
        val visits = pointId?.let { host.repo.visitCount(it) } ?: 0
        b.tvPointEditNote.visibility = if (visits > 0) View.VISIBLE else View.GONE

        val dialog = MaterialAlertDialogBuilder(host)
            .setTitle(if (existing == null) R.string.point_new_title else R.string.point_edit_title)
            .setView(b.root)
            .setPositiveButton(R.string.action_save, null)
            .setNegativeButton(R.string.action_cancel, null)
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val label = b.etPointLabel.text?.toString()?.trim().orEmpty()
            val reference = b.etPointReference.text?.toString()?.trim().orEmpty()
            val sector = b.etPointSector.text?.toString()?.trim().orEmpty()
            val floorText = b.etPointFloor.text?.toString()?.trim().orEmpty()
            val y = b.etPointLat.text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()
            val x = b.etPointLon.text?.toString()?.trim()?.replace(',', '.')?.toDoubleOrNull()
            b.tilPointReference.error = if (reference.isEmpty()) host.getString(R.string.point_reference_error) else null
            b.tilPointLat.error = if (y == null || y !in -90.0..90.0) host.getString(R.string.point_lat_error) else null
            b.tilPointLon.error = if (x == null || x !in -180.0..180.0) host.getString(R.string.point_lon_error) else null
            val clash = label.takeIf { it.isNotEmpty() }?.let { host.repo.pointWithLabel(it, exceptId = pointId) }
            b.tilPointLabel.error = clash?.let { host.getString(R.string.point_label_in_use, it.label, it.reference) }
            if (reference.isEmpty() || y == null || y !in -90.0..90.0 || x == null || x !in -180.0..180.0 || clash != null) {
                return@setOnClickListener
            }
            if (pointId == null) {
                val id = host.repo.createPoint(reference, sector, floorText, y, x, label)
                if (host.repo.point(host.selectedPointId) == null) host.selectedPointId = id
                host.snack(host.getString(R.string.point_created, host.repo.point(id)?.label ?: label))
            } else {
                host.repo.updatePoint(pointId, label, reference, sector, floorText, y, x)
                host.snack(host.getString(R.string.point_updated, label.ifEmpty { existing?.label ?: "" }))
            }
            dialog.dismiss()
            host.refreshAll()
        }
    }

    // ------------------------------------------------------------------ quitar del mapa

    /** Sin visitas: eliminar tras confirmar. Con visitas: archivar (se conserva el historial). */
    fun remove(summary: PointSummary) {
        val p = summary.point
        val visits = host.repo.visitCount(p.id)
        if (visits == 0) {
            MaterialAlertDialogBuilder(host)
                .setTitle(host.getString(R.string.point_delete_title, p.label))
                .setMessage(host.getString(R.string.point_delete_message, p.label, p.reference))
                .setPositiveButton(R.string.action_delete) { _, _ ->
                    try {
                        host.repo.deletePoint(p.id)
                        if (host.selectedPointId == p.id) host.selectedPointId = 0L
                        host.snack(host.getString(R.string.point_deleted, p.label))
                    } catch (e: IllegalStateException) {
                        host.snack(e.message ?: host.getString(R.string.point_delete_blocked))
                    }
                    host.refreshAll()
                    refreshArchivedSheet()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        } else {
            MaterialAlertDialogBuilder(host)
                .setTitle(host.getString(R.string.point_archive_title, p.label))
                .setMessage(
                    host.getString(
                        R.string.point_archive_message, p.label,
                        host.resources.getQuantityString(R.plurals.visit_count, visits, visits),
                    )
                )
                .setPositiveButton(R.string.point_archive) { _, _ ->
                    host.repo.archivePoint(p.id)
                    host.refreshAll()
                    host.snack(host.getString(R.string.point_archived, p.label), host.getString(R.string.action_undo)) {
                        host.repo.restorePoint(p.id)
                        host.refreshAll()
                    }
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }
    }

    // ------------------------------------------------------------------ archivados

    fun showArchived() {
        val sheet = BottomSheetDialog(host)
        val b = SheetArchivedBinding.inflate(host.layoutInflater)
        sheet.setContentView(b.root)
        sheet.setOnDismissListener {
            if (archivedSheet === sheet) {
                archivedSheet = null
                archivedBinding = null
            }
        }
        archivedSheet = sheet
        archivedBinding = b
        fillArchived(b)
        sheet.show()
    }

    /** Si la vista Archivados está abierta, vuelve a leer la lista. */
    private fun refreshArchivedSheet() {
        archivedBinding?.let { fillArchived(it) }
    }

    private fun fillArchived(b: SheetArchivedBinding) {
        val list = host.repo.pointSummaries(archived = true, ssid = host.target)
        b.archivedRows.removeAllViews()
        b.tvArchivedEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        for (s in list) {
            val r = ItemArchivedPointBinding.inflate(host.layoutInflater, b.archivedRows, true)
            r.ivArchivedState.setImageResource(SurveyUi.stateIcon(s.status))
            r.ivArchivedState.imageTintList = ColorStateList.valueOf(SurveyUi.stateColor(host, s.status))
            r.tvArchivedTitle.text = host.getString(R.string.point_title_line, s.point.label, s.point.reference)
            r.tvArchivedMeta.text = host.getString(
                R.string.archived_meta,
                host.resources.getQuantityString(R.plurals.visit_count, s.visits, s.visits),
                SurveyUi.place(s.point.sector, s.point.floor),
                SurveyUi.stateLabel(s.status),
            )
            r.btnArchivedDelete.visibility = if (s.visits == 0) View.VISIBLE else View.GONE
            r.btnArchivedRestore.contentDescription = host.getString(R.string.archived_restore_description, s.point.label)
            r.btnArchivedRestore.setOnClickListener {
                host.repo.restorePoint(s.point.id)
                host.refreshAll()
                host.snack(
                    host.getString(
                        R.string.point_restored, s.point.label,
                        host.resources.getQuantityString(R.plurals.visit_count, s.visits, s.visits),
                    )
                )
                fillArchived(b)
            }
            r.btnArchivedDelete.setOnClickListener {
                archivedSheet?.dismiss()
                remove(s)
            }
        }
    }
}
