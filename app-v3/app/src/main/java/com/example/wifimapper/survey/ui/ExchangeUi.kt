package com.example.wifimapper.survey.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import com.example.wifimapper.BuildConfig
import com.example.wifimapper.R
import com.example.wifimapper.databinding.SheetSurveyExportBinding
import com.example.wifimapper.export.ExportManager
import com.example.wifimapper.survey.AndroidSql
import com.example.wifimapper.survey.SurveyActivity
import com.example.wifimapper.survey.data.CoverageKml
import com.example.wifimapper.survey.data.HeatmapExport
import com.example.wifimapper.survey.data.Legacy31
import com.example.wifimapper.survey.data.PointsGeoJson
import com.example.wifimapper.survey.data.ProjectPackage
import com.example.wifimapper.survey.data.SectorsGeoJson
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Exportar, compartir e importar el trabajo de campo.
 *  - «Guardar archivo» abre el selector de documentos de Android (ACTION_CREATE_DOCUMENT).
 *  - «Compartir» prepara una copia temporal y abre la hoja del sistema (WhatsApp, Telegram, Gmail…)
 *    con la misma lógica de Redes ([ExportManager.share] y su FileProvider).
 * Las importaciones validan el archivo completo y muestran una vista previa antes de guardar.
 */
class ExchangeUi(private val host: SurveyActivity) {

    enum class Kind(val fileName: String, val mime: String) {
        HEATMAP(HeatmapExport.FILE_NAME, MIME_ZIP),
        KML(CoverageKml.FILE_NAME, MIME_KML),
        POINTS(PointsGeoJson.FILE_NAME, MIME_GEOJSON),
        PROJECT(ProjectPackage.FILE_NAME, MIME_ZIP),
    }

    enum class ImportKind { POINTS, SECTORS, PROJECT }

    private val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "wifimapper-campo").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private var busy = false
    private var pendingSave: Kind? = null
    private var pendingSsid: String? = null
    private var pendingImport: ImportKind? = null
    private var sheet: BottomSheetDialog? = null
    private var sheetBinding: SheetSurveyExportBinding? = null
    private var kmlSsid: String? = null

    // ------------------------------------------------------------------ hoja agrupada por tarea

    fun showSheet() {
        val dialog = BottomSheetDialog(host)
        val b = SheetSurveyExportBinding.inflate(host.layoutInflater)
        sheet = dialog
        sheetBinding = b
        val totals = host.repo.totals()
        b.tvExchangeSummary.text = host.getString(
            R.string.exchange_summary, totals.points, totals.archivedPoints, totals.visits, totals.scans,
        )
        val ssids = LinkedHashSet<String>()
        ssids.add(host.target)
        ssids.addAll(host.repo.distinctSsids())
        val current = kmlSsid
        if (current == null || current !in ssids) kmlSsid = host.target
        renderEarthSubtitle(b)
        b.btnEarthSsid.visibility = if (ssids.size > 1) View.VISIBLE else View.GONE
        b.btnEarthSsid.setOnClickListener {
            val list = ssids.toList()
            MaterialAlertDialogBuilder(host)
                .setTitle(R.string.exchange_earth_choose_ssid)
                .setSingleChoiceItems(list.toTypedArray(), list.indexOf(kmlSsid).coerceAtLeast(0)) { d, which ->
                    kmlSsid = list[which]
                    renderEarthSubtitle(b)
                    d.dismiss()
                }
                .show()
        }
        b.btnHeatmapSave.setOnClickListener { save(Kind.HEATMAP) }
        b.btnHeatmapShare.setOnClickListener { share(Kind.HEATMAP) }
        b.btnEarthSave.setOnClickListener { save(Kind.KML, kmlSsid) }
        b.btnEarthShare.setOnClickListener { share(Kind.KML, kmlSsid) }
        b.btnPointsSave.setOnClickListener { save(Kind.POINTS) }
        b.btnPointsShare.setOnClickListener { share(Kind.POINTS) }
        b.btnPointsImport.setOnClickListener { startImport(ImportKind.POINTS) }
        b.btnProjectSave.setOnClickListener { save(Kind.PROJECT) }
        b.btnProjectShare.setOnClickListener { share(Kind.PROJECT) }
        b.btnProjectImport.setOnClickListener { startImport(ImportKind.PROJECT) }
        val noVisits = totals.visits == 0
        b.btnHeatmapSave.isEnabled = !noVisits
        b.btnHeatmapShare.isEnabled = !noVisits
        if (noVisits) b.tvHeatmapSubtitle.setText(R.string.exchange_heatmap_empty)
        dialog.setContentView(b.root)
        dialog.setOnDismissListener {
            if (sheet === dialog) {
                sheet = null
                sheetBinding = null
            }
        }
        dialog.show()
        setBusy(busy)
    }

    private fun renderEarthSubtitle(b: SheetSurveyExportBinding) {
        b.tvEarthSubtitle.text = host.getString(R.string.exchange_earth_subtitle, kmlSsid ?: host.target)
    }

    /** Botón principal de Resultados: elegir entre guardar y compartir el ZIP de mapa de calor. */
    fun askSaveOrShare(kind: Kind) {
        val options = arrayOf(host.getString(R.string.action_save_file), host.getString(R.string.action_share))
        MaterialAlertDialogBuilder(host)
            .setTitle(R.string.export_heatmap_button)
            .setItems(options) { _, which -> if (which == 0) save(kind) else share(kind) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ guardar y compartir

    fun save(kind: Kind, ssid: String? = null) {
        if (busy) return
        pendingSave = kind
        pendingSsid = ssid ?: host.target
        try {
            when (kind.mime) {
                MIME_GEOJSON -> host.saveGeoJsonLauncher.launch(kind.fileName)
                MIME_KML -> host.saveKmlLauncher.launch(kind.fileName)
                else -> host.saveZipLauncher.launch(kind.fileName)
            }
        } catch (e: ActivityNotFoundException) {
            pendingSave = null
            host.snack(host.getString(R.string.export_no_app))
        }
    }

    /** Destino elegido en el selector de Android (o null si se canceló). */
    fun onSaveTarget(uri: Uri?) {
        val kind = pendingSave ?: return
        val ssid = pendingSsid ?: host.target
        pendingSave = null
        if (uri == null) return
        runInBackground(
            task = {
                val out = host.contentResolver.openOutputStream(uri) ?: throw IOException(host.getString(R.string.export_destination_error))
                val summary = write(kind, ssid, out)
                ExportManager.displayName(host, uri) to summary
            },
            done = { result ->
                result.onSuccess { (name, summary) ->
                    host.snack(host.getString(R.string.exchange_saved, name, summary))
                }.onFailure { showError(R.string.export_failed_title, it) }
            },
        )
    }

    fun share(kind: Kind, ssid: String? = null) {
        if (busy) return
        val chosen = ssid ?: host.target
        runInBackground(
            task = {
                val file = shareFile(kind)
                write(kind, chosen, FileOutputStream(file))
                file
            },
            done = { result ->
                result.onSuccess { file ->
                    if (!ExportManager.share(host, file, kind.mime)) host.snack(host.getString(R.string.export_no_app))
                }.onFailure { showError(R.string.export_failed_title, it) }
            },
        )
    }

    /** Escribe el archivo pedido en [out] (y lo cierra). Devuelve un resumen corto. */
    private fun write(kind: Kind, ssid: String, out: OutputStream): String {
        val now = System.currentTimeMillis()
        val repo = host.repo
        return when (kind) {
            Kind.HEATMAP -> {
                val c = HeatmapExport.write(AndroidSql(host.db.writableDatabase), host.db.readSectors(), out)
                host.resources.getQuantityString(R.plurals.summary_visits, c.visits, c.visits)
            }
            Kind.KML -> {
                val entries = OutputStreamWriter(out, Charsets.UTF_8).use { w ->
                    CoverageKml.write(repo, ssid, BuildConfig.VERSION_NAME, now, w)
                }
                host.resources.getQuantityString(R.plurals.summary_points, entries.size, entries.size)
            }
            Kind.POINTS -> {
                repo.ensureIdentity()
                val points = repo.points(includeArchived = true)
                out.use { it.write(PointsGeoJson.write(points, BuildConfig.VERSION_NAME, now).toByteArray(Charsets.UTF_8)) }
                host.resources.getQuantityString(R.plurals.summary_points, points.size, points.size)
            }
            Kind.PROJECT -> {
                val s = ProjectPackage.write(repo, host.db.readSectors(), BuildConfig.VERSION_NAME, now, out)
                host.getString(R.string.exchange_project_summary, s.points, s.visits, s.scans)
            }
        }
    }

    /** Copia temporal para compartir (cache/exports, la carpeta que expone el FileProvider). */
    private fun shareFile(kind: Kind): File {
        val root = File(host.cacheDir, "exports")
        val now = System.currentTimeMillis()
        // Borra copias de más de una hora (otra app podría estar leyendo las recientes)
        root.listFiles()?.forEach { if (now - it.lastModified() > SHARE_MAX_AGE_MS) it.deleteRecursively() }
        val dir = File(root, "campo_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(now)))
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException(host.getString(R.string.export_destination_error))
        return File(dir, kind.fileName)
    }

    // ------------------------------------------------------------------ importar

    fun startImport(kind: ImportKind) {
        if (busy) return
        if (host.session.active != null) return
        pendingImport = kind
        try {
            host.openDocumentLauncher.launch(arrayOf("*/*"))
        } catch (e: ActivityNotFoundException) {
            pendingImport = null
            host.snack(host.getString(R.string.export_no_app))
        }
    }

    fun onOpenTarget(uri: Uri?) {
        val kind = pendingImport ?: return
        pendingImport = null
        if (uri == null) return
        when (kind) {
            ImportKind.POINTS -> previewPoints(uri)
            ImportKind.SECTORS -> previewSectors(uri)
            ImportKind.PROJECT -> previewProject(uri)
        }
    }

    private fun previewPoints(uri: Uri) {
        runInBackground(
            task = {
                val text = String(read(uri, MAX_TEXT_BYTES), Charsets.UTF_8)
                val incoming = PointsGeoJson.parse(text)
                incoming to PointsGeoJson.plan(host.repo, incoming)
            },
            done = { result ->
                result.onSuccess { (incoming, plan) -> confirmPoints(uri, incoming, plan) }
                    .onFailure { showError(R.string.import_points_invalid, it) }
            },
        )
    }

    private fun confirmPoints(uri: Uri, incoming: List<PointsGeoJson.IncomingPoint>, plan: PointsGeoJson.Plan) {
        val name = ExportManager.displayName(host, uri)
        if (plan.toAdd.isEmpty() && plan.conflicts.isEmpty()) {
            MaterialAlertDialogBuilder(host)
                .setTitle(R.string.import_points_title)
                .setMessage(host.getString(R.string.import_points_nothing, name, plan.identical.size))
                .setPositiveButton(R.string.action_close, null)
                .show()
            return
        }
        val message = StringBuilder()
        message.append(host.getString(R.string.import_points_summary, name, plan.total, plan.toAdd.size, plan.identical.size, plan.conflicts.size))
        if (plan.labelClashes.isNotEmpty()) {
            message.append("\n\n").append(
                host.getString(R.string.import_label_clash, plan.labelClashes.size, plan.labelClashes.mapNotNull { it.label }.take(5).joinToString(", "))
            )
        }
        if (plan.conflicts.isNotEmpty()) {
            message.append("\n\n").append(host.getString(R.string.import_conflicts_header))
            for (c in plan.conflicts.take(MAX_LISTED)) {
                message.append("\n• ").append(c.local.label).append(": ").append(c.differences.joinToString("; "))
            }
            if (plan.conflicts.size > MAX_LISTED) message.append("\n").append(host.getString(R.string.import_more, plan.conflicts.size - MAX_LISTED))
        }
        val builder = MaterialAlertDialogBuilder(host)
            .setTitle(R.string.import_points_title)
            .setMessage(message.toString())
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(if (plan.conflicts.isEmpty()) R.string.import_add else R.string.import_add_keep_mine) { _, _ ->
                applyPoints(incoming, replace = false)
            }
        if (plan.conflicts.isNotEmpty()) {
            builder.setNeutralButton(R.string.import_replace) { _, _ -> applyPoints(incoming, replace = true) }
        }
        builder.show()
    }

    private fun applyPoints(incoming: List<PointsGeoJson.IncomingPoint>, replace: Boolean) {
        runInBackground(
            task = { PointsGeoJson.apply(host.repo, incoming, replace) },
            done = { result ->
                result.onSuccess { o ->
                    host.refreshAll()
                    host.snack(host.getString(R.string.import_points_done, o.added, o.replaced, o.unchanged))
                }.onFailure { showError(R.string.import_failed_title, it) }
            },
        )
    }

    private fun previewSectors(uri: Uri) {
        runInBackground(
            task = {
                val text = String(read(uri, MAX_TEXT_BYTES), Charsets.UTF_8)
                text to SectorsGeoJson.parse(text)
            },
            done = { result ->
                result.onSuccess { (text, sectors) ->
                    val replacing = host.db.readSectors() != null
                    MaterialAlertDialogBuilder(host)
                        .setTitle(R.string.import_sectors_title)
                        .setMessage(
                            host.getString(
                                if (replacing) R.string.import_sectors_replace else R.string.import_sectors_new, sectors.size,
                            )
                        )
                        .setPositiveButton(R.string.import_add) { _, _ ->
                            try {
                                val store = host.db.sectorsStore()
                                store.stage(text)
                                store.commitStaged()
                                host.refreshSectors()
                                host.snack(host.getString(R.string.import_sectors_done, sectors.size))
                            } catch (e: IOException) {
                                showError(R.string.import_failed_title, e)
                            }
                        }
                        .setNegativeButton(R.string.action_cancel, null)
                        .show()
                }.onFailure { showError(R.string.import_sectors_invalid, it) }
            },
        )
    }

    /** Vista previa de un proyecto, o de la exportación para mapa de calor de 3.1 (se reconoce sola). */
    private class ProjectPreview(val parsed: ProjectPackage.Parsed, val plan: ProjectPackage.Plan, val legacy: Legacy31.Conversion?)

    private fun previewProject(uri: Uri) {
        runInBackground(
            task = {
                val entries = ProjectPackage.unzip(ByteArrayInputStream(read(uri, MAX_PROJECT_BYTES)))
                val legacy = if (Legacy31.isHeatmapExport(entries)) Legacy31.convert(host.repo, entries) else null
                val parsed = legacy?.parsed ?: ProjectPackage.read(entries)
                ProjectPreview(parsed, ProjectPackage.plan(host.repo, parsed, host.db.readSectors()), legacy)
            },
            done = { result ->
                result.onSuccess { p ->
                    if (p.legacy != null) confirmLegacy(uri, p.parsed, p.plan, p.legacy) else confirmProject(uri, p.parsed, p.plan)
                }.onFailure { showError(R.string.import_project_invalid, it) }
            },
        )
    }

    /** Recuperar el trabajo de 3.1 desde su ZIP de mapa de calor (ver [Legacy31]). */
    private fun confirmLegacy(uri: Uri, parsed: ProjectPackage.Parsed, plan: ProjectPackage.Plan, c: Legacy31.Conversion) {
        val name = ExportManager.displayName(host, uri)
        if (!plan.hasNewData && plan.conflictCount == 0) {
            MaterialAlertDialogBuilder(host)
                .setTitle(R.string.import_legacy_title)
                .setMessage(host.getString(R.string.import_legacy_nothing, name, c.visitsInFile))
                .setPositiveButton(R.string.action_close, null)
                .show()
            return
        }
        val m = StringBuilder()
        m.append(host.getString(R.string.import_legacy_header, name))
        m.append("\n\n").append(host.getString(R.string.import_legacy_visits, c.visitsInFile, plan.newVisits.size, c.visitsAlreadyHere))
        m.append("\n").append(host.getString(R.string.import_legacy_points, plan.newPoints.size, c.pointsAlreadyHere))
        m.append("\n").append(host.getString(R.string.import_legacy_scans, parsed.scanCount, parsed.detectionCount))
        m.append("\n").append(
            host.getString(
                when (plan.sectors) {
                    ProjectPackage.SectorsAction.NONE -> R.string.import_project_sectors_none
                    ProjectPackage.SectorsAction.NEW -> R.string.import_project_sectors_new
                    ProjectPackage.SectorsAction.SAME -> R.string.import_project_sectors_same
                    ProjectPackage.SectorsAction.CONFLICT -> R.string.import_project_sectors_conflict
                }
            )
        )
        if (plan.newPoints.isNotEmpty()) m.append("\n\n").append(host.getString(R.string.import_legacy_note))
        val builder = MaterialAlertDialogBuilder(host)
            .setTitle(R.string.import_legacy_title)
            .setMessage(m.toString())
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(if (plan.conflictCount == 0) R.string.import_legacy_action else R.string.import_add_keep_mine) { _, _ ->
                applyProject(parsed, replace = false)
            }
        // Con este archivo solo los sectores pueden diferir (las visitas que ya están no se tocan)
        if (plan.conflictCount > 0) {
            builder.setNeutralButton(R.string.import_replace) { _, _ -> applyProject(parsed, replace = true) }
        }
        builder.show()
    }

    private fun confirmProject(uri: Uri, parsed: ProjectPackage.Parsed, plan: ProjectPackage.Plan) {
        val name = ExportManager.displayName(host, uri)
        if (!plan.hasNewData && plan.conflictCount == 0) {
            MaterialAlertDialogBuilder(host)
                .setTitle(R.string.import_project_title)
                .setMessage(host.getString(R.string.import_project_nothing, name, parsed.points.size, parsed.visits.size))
                .setPositiveButton(R.string.action_close, null)
                .show()
            return
        }
        val m = StringBuilder()
        m.append(
            host.getString(
                R.string.import_project_header, name,
                parsed.exportedMs?.let { SurveyUi.dateTime(it) } ?: "—",
                parsed.appVersion.ifEmpty { "—" },
            )
        )
        m.append("\n\n").append(
            host.getString(R.string.import_project_points, plan.newPoints.size, plan.identicalPoints, plan.pointConflicts.size)
        )
        m.append("\n").append(
            host.getString(R.string.import_project_visits, plan.newVisits.size, plan.identicalVisits, plan.visitConflicts.size)
        )
        m.append("\n").append(host.getString(R.string.import_project_scans, parsed.scanCount, parsed.detectionCount))
        m.append("\n").append(
            host.getString(
                when (plan.sectors) {
                    ProjectPackage.SectorsAction.NONE -> R.string.import_project_sectors_none
                    ProjectPackage.SectorsAction.NEW -> R.string.import_project_sectors_new
                    ProjectPackage.SectorsAction.SAME -> R.string.import_project_sectors_same
                    ProjectPackage.SectorsAction.CONFLICT -> R.string.import_project_sectors_conflict
                }
            )
        )
        if (plan.labelClashes.isNotEmpty()) {
            m.append("\n\n").append(
                host.getString(R.string.import_label_clash, plan.labelClashes.size, plan.labelClashes.mapNotNull { it.label }.take(5).joinToString(", "))
            )
        }
        if (plan.conflictCount > 0) {
            m.append("\n\n").append(host.getString(R.string.import_conflicts_header))
            var listed = 0
            for (c in plan.pointConflicts) {
                if (listed++ >= MAX_LISTED) break
                m.append("\n• ").append(c.local.label).append(": ").append(c.differences.joinToString("; "))
            }
            for (c in plan.visitConflicts) {
                if (listed++ >= MAX_LISTED) break
                m.append("\n• ").append(host.getString(R.string.import_visit_conflict, c.localId)).append(": ")
                    .append(c.differences.joinToString("; "))
            }
            if (plan.sectors == ProjectPackage.SectorsAction.CONFLICT && listed < MAX_LISTED) {
                m.append("\n• ").append(host.getString(R.string.import_sectors_conflict_line))
            }
            if (plan.conflictCount > MAX_LISTED) m.append("\n").append(host.getString(R.string.import_more, plan.conflictCount - MAX_LISTED))
        }
        val builder = MaterialAlertDialogBuilder(host)
            .setTitle(R.string.import_project_title)
            .setMessage(m.toString())
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(if (plan.conflictCount == 0) R.string.import_add else R.string.import_add_keep_mine) { _, _ ->
                applyProject(parsed, replace = false)
            }
        if (plan.conflictCount > 0) {
            builder.setNeutralButton(R.string.import_replace) { _, _ -> applyProject(parsed, replace = true) }
        }
        builder.show()
    }

    private fun applyProject(parsed: ProjectPackage.Parsed, replace: Boolean) {
        runInBackground(
            task = { ProjectPackage.apply(host.repo, parsed, replace, host.db.sectorsStore()) },
            done = { result ->
                result.onSuccess { o ->
                    host.refreshSectors()
                    host.refreshAll()
                    host.snack(
                        host.getString(
                            R.string.import_project_done, o.pointsAdded, o.pointsReplaced, o.visitsAdded, o.visitsReplaced,
                        )
                    )
                }.onFailure { showError(R.string.import_failed_title, it) }
            },
        )
    }

    private fun read(uri: Uri, max: Long): ByteArray {
        val input = host.contentResolver.openInputStream(uri) ?: throw IOException(host.getString(R.string.import_read_error))
        input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                total += n
                if (total > max) throw IOException(host.getString(R.string.import_too_large))
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }

    // ------------------------------------------------------------------ utilidades

    private fun <T> runInBackground(task: () -> T, done: (Result<T>) -> Unit) {
        if (busy) return
        setBusy(true)
        io.execute {
            val result = runCatching(task)
            main.post {
                setBusy(false)
                if (!host.isFinishing && !host.isDestroyed) done(result)
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        val b = sheetBinding ?: return
        b.exchangeProgress.visibility = if (value) View.VISIBLE else View.GONE
        for (button in listOf(
            b.btnHeatmapSave, b.btnHeatmapShare, b.btnEarthSave, b.btnEarthShare, b.btnPointsSave, b.btnPointsShare,
            b.btnPointsImport, b.btnProjectSave, b.btnProjectShare, b.btnProjectImport,
        )) {
            button.alpha = if (value) 0.5f else 1f
            button.isClickable = !value
        }
    }

    private fun showError(title: Int, error: Throwable) {
        val message = when (error) {
            is PointsGeoJson.InvalidFile, is SectorsGeoJson.InvalidFile, is ProjectPackage.InvalidPackage -> error.message
            else -> host.getString(R.string.exchange_error_generic, error.localizedMessage ?: error.javaClass.simpleName)
        }
        MaterialAlertDialogBuilder(host)
            .setTitle(title)
            .setMessage(host.getString(R.string.exchange_error_message, message ?: ""))
            .setPositiveButton(R.string.action_close, null)
            .show()
    }

    fun saveState(out: Bundle) {
        pendingSave?.let { out.putString(STATE_SAVE, it.name) }
        pendingSsid?.let { out.putString(STATE_SSID, it) }
        pendingImport?.let { out.putString(STATE_IMPORT, it.name) }
        kmlSsid?.let { out.putString(STATE_KML_SSID, it) }
    }

    fun restoreState(state: Bundle?) {
        if (state == null) return
        pendingSave = state.getString(STATE_SAVE)?.let { n -> Kind.entries.firstOrNull { it.name == n } }
        pendingSsid = state.getString(STATE_SSID)
        pendingImport = state.getString(STATE_IMPORT)?.let { n -> ImportKind.entries.firstOrNull { it.name == n } }
        kmlSsid = state.getString(STATE_KML_SSID)
    }

    companion object {
        const val MIME_ZIP = "application/zip"
        const val MIME_GEOJSON = PointsGeoJson.MIME
        const val MIME_KML = CoverageKml.MIME
        private const val SHARE_MAX_AGE_MS = 60L * 60 * 1000
        private const val MAX_TEXT_BYTES = 20L * 1024 * 1024
        private const val MAX_PROJECT_BYTES = 120L * 1024 * 1024
        private const val MAX_LISTED = 12
        private const val STATE_SAVE = "exportar_pendiente"
        private const val STATE_SSID = "exportar_ssid"
        private const val STATE_IMPORT = "importar_pendiente"
        private const val STATE_KML_SSID = "kml_ssid"
    }
}
