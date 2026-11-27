package com.example.wifimapper.survey.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.wifimapper.R
import com.example.wifimapper.databinding.ItemVisitBinding
import com.example.wifimapper.databinding.ScreenResultsBinding
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.VisitFilter
import com.example.wifimapper.survey.data.VisitState
import com.example.wifimapper.survey.data.VisitSummary
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.divider.MaterialDividerItemDecoration
import java.util.Calendar

/**
 * Resultados: cada visita con punto, fecha, SSID, RSSI y estado; filtros por sector, fecha, red y
 * estado; y el menú de exportación agrupado por tarea.
 */
class ResultsScreen(private val host: SurveyActivity, parent: ViewGroup) {

    private val b = ScreenResultsBinding.inflate(host.layoutInflater, parent, false)
    val view: View get() = b.root

    private data class DateFilter(val label: String, val fromMs: Long, val toMs: Long)

    private var sector: String? = null
    private var ssid: String? = null
    private var state: String? = null
    private var date: DateFilter? = null
    private val adapter = VisitAdapter { host.showVisit(it.visit.id) }

    init {
        b.resultsToolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_results_exchange -> host.exchange.showSheet()
                R.id.action_results_archived -> host.points.showArchived()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        b.visitList.layoutManager = LinearLayoutManager(host)
        b.visitList.adapter = adapter
        val divider = MaterialDividerItemDecoration(host, LinearLayoutManager.VERTICAL)
        divider.dividerInsetStart = SurveyUi.dp(host, 62)
        divider.isLastItemDecorated = false
        b.visitList.addItemDecoration(divider)

        b.btnExportHeatmap.setOnClickListener { host.exchange.askSaveOrShare(ExchangeUi.Kind.HEATMAP) }
        b.chipFilterSector.setOnClickListener { chooseSector() }
        b.chipFilterDate.setOnClickListener { chooseDate() }
        b.chipFilterSsid.setOnClickListener { chooseSsid() }
        b.chipFilterState.setOnClickListener { chooseState() }
        b.chipFilterClear.setOnClickListener {
            sector = null
            ssid = null
            state = null
            date = null
            reload()
        }
        SurveyUi.applyState(b.tvLabelDetected, VisitState.DETECTED)
        SurveyUi.applyState(b.tvLabelNotDetected, VisitState.NOT_DETECTED)
        SurveyUi.applyState(b.tvLabelIncomplete, VisitState.INCOMPLETE)
        SurveyUi.applyState(b.tvLabelPending, VisitState.PENDING, host.getString(R.string.results_pending_points))
    }

    fun onShow() = reload()

    fun onHide() = Unit

    fun reload() {
        val filter = VisitFilter(sector = sector, ssid = ssid, state = state, fromMs = date?.fromMs, toMs = date?.toMs)
        val visits = host.repo.visitSummaries(filter)
        adapter.submitList(visits)
        val pending = host.repo.pointSummaries(archived = false, ssid = ssid ?: host.target).count { it.lastState == null }
        b.tvCountDetected.text = visits.count { it.visit.state == VisitState.DETECTED }.toString()
        b.tvCountNotDetected.text = visits.count { it.visit.state == VisitState.NOT_DETECTED }.toString()
        b.tvCountIncomplete.text = visits.count { it.visit.state == VisitState.INCOMPLETE }.toString()
        b.tvCountPending.text = pending.toString()
        val totals = host.repo.totals()
        b.resultsToolbar.subtitle = host.resources.getQuantityString(R.plurals.results_subtitle, visits.size, visits.size, totals.visits)
        b.tvResultsNote.text = host.getString(R.string.results_note, ssid ?: host.target)
        b.btnExportHeatmap.isEnabled = totals.visits > 0

        renderChip(b.chipFilterSector, sector?.let { host.getString(R.string.filter_sector_value, it) } ?: host.getString(R.string.filter_sector_all), sector != null)
        renderChip(b.chipFilterDate, date?.let { host.getString(R.string.filter_date_value, it.label) } ?: host.getString(R.string.filter_date_all), date != null)
        renderChip(b.chipFilterSsid, ssid?.let { host.getString(R.string.filter_ssid_value, it) } ?: host.getString(R.string.filter_ssid_all), ssid != null)
        renderChip(b.chipFilterState, state?.let { host.getString(R.string.filter_state_value, it) } ?: host.getString(R.string.filter_state_all), state != null)
        val anyFilter = !filter.isEmpty
        b.chipFilterClear.visibility = if (anyFilter) View.VISIBLE else View.GONE

        val empty = visits.isEmpty()
        b.resultsEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            b.tvResultsEmptyTitle.setText(if (anyFilter) R.string.results_empty_filtered_title else R.string.results_empty_title)
            b.tvResultsEmptyText.setText(if (anyFilter) R.string.results_empty_filtered_text else R.string.results_empty_text)
        }
    }

    /** Un chip de filtro queda marcado solo si el filtro está activo (el toque abre la lista). */
    private fun renderChip(chip: Chip, text: String, active: Boolean) {
        chip.text = text
        chip.isChecked = active
    }

    private fun choose(title: Int, options: List<Pair<String, Any?>>, current: Any?, apply: (Any?) -> Unit) {
        // El toque ya invirtió la marca del chip: se restaura hasta que el usuario elija
        reload()
        val labels = options.map { it.first }.toTypedArray()
        val selected = options.indexOfFirst { it.second == current }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(host)
            .setTitle(title)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                apply(options[which].second)
                dialog.dismiss()
                reload()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun chooseSector() {
        val options = listOf<Pair<String, Any?>>(host.getString(R.string.filter_all_option) to null) +
            host.repo.distinctSectors().map { it to it }
        choose(R.string.filter_sector_title, options, sector) { sector = it as String? }
    }

    private fun chooseSsid() {
        val names = LinkedHashSet<String>()
        names.add(host.target)
        names.addAll(host.repo.distinctSsids())
        val options = listOf<Pair<String, Any?>>(host.getString(R.string.filter_all_option) to null) + names.map { it to it }
        choose(R.string.filter_ssid_title, options, ssid) { ssid = it as String? }
    }

    private fun chooseState() {
        val options = listOf<Pair<String, Any?>>(host.getString(R.string.filter_all_option) to null) +
            listOf(VisitState.DETECTED, VisitState.NOT_DETECTED, VisitState.INCOMPLETE).map { it to it }
        choose(R.string.filter_state_title, options, state) { state = it as String? }
    }

    private fun chooseDate() {
        val now = System.currentTimeMillis()
        val today = startOfDay(now)
        val options = ArrayList<Pair<String, Any?>>()
        options.add(host.getString(R.string.filter_all_option) to null)
        options.add(host.getString(R.string.filter_date_today).let { it to DateFilter(it, today, addDays(today, 1)) })
        options.add(host.getString(R.string.filter_date_7days).let { it to DateFilter(it, addDays(today, -6), addDays(today, 1)) })
        options.add(host.getString(R.string.filter_date_30days).let { it to DateFilter(it, addDays(today, -29), addDays(today, 1)) })
        for (day in host.repo.visitDays()) {
            val label = host.getString(R.string.filter_date_day, SurveyUi.date(day.startMs), day.visits)
            options.add(label to DateFilter(SurveyUi.date(day.startMs), day.startMs, day.endMs))
        }
        choose(R.string.filter_date_title, options, date) { date = it as DateFilter? }
    }

    private fun startOfDay(ms: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = ms
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun addDays(ms: Long, days: Int): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = ms
        c.add(Calendar.DAY_OF_MONTH, days)
        return c.timeInMillis
    }

    // ------------------------------------------------------------------ lista

    private class VisitAdapter(private val onClick: (VisitSummary) -> Unit) :
        ListAdapter<VisitSummary, VisitAdapter.Holder>(DIFF) {

        class Holder(val b: ItemVisitBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemVisitBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = getItem(position)
            val v = item.visit
            val b = holder.b
            val c = b.root.context
            val stateText = SurveyUi.stateLabel(v.state)
            b.ivVisitState.setImageResource(SurveyUi.stateIcon(v.state))
            b.ivVisitState.imageTintList = ColorStateList.valueOf(SurveyUi.stateColor(c, v.state))
            val label = item.pointLabel ?: c.getString(R.string.results_no_point)
            b.tvVisitTitle.text = c.getString(R.string.point_title_line, label, v.reference.ifEmpty { "—" })
            b.tvVisitMeta.text = c.getString(R.string.results_meta_line, SurveyUi.dateTime(v.startMs), v.ssid.ifEmpty { "—" })
            SurveyUi.applyState(b.tvVisitState, v.state, stateText)
            b.tvVisitScans.text = c.getString(R.string.results_scans_line, item.validScans, v.goal)
            b.tvVisitArchived.visibility = if (item.pointArchived) View.VISIBLE else View.GONE
            b.tvVisitRssi.text = item.rssiMax?.toString() ?: "—"
            b.tvVisitRssiUnit.visibility = if (item.rssiMax != null) View.VISIBLE else View.INVISIBLE
            b.root.contentDescription = c.getString(
                R.string.results_row_description,
                label,
                v.reference,
                SurveyUi.dateTime(v.startMs),
                v.ssid,
                item.rssiMax?.let { c.getString(R.string.rssi_dbm, it) } ?: c.getString(R.string.rssi_none),
                stateText,
            )
            b.root.setOnClickListener { onClick(item) }
        }

        companion object {
            val DIFF = object : DiffUtil.ItemCallback<VisitSummary>() {
                override fun areItemsTheSame(oldItem: VisitSummary, newItem: VisitSummary) = oldItem.visit.id == newItem.visit.id
                override fun areContentsTheSame(oldItem: VisitSummary, newItem: VisitSummary) = oldItem == newItem
            }
        }
    }
}
