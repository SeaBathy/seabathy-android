package au.opendepth.app.ui

import android.content.Context
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.util.DataSources
import au.opendepth.app.util.DataSources.State
import au.opendepth.app.util.DisplayTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Settings > Data sources: every free service the app gets data from, what it is used for, its
 * licence, and whether it is working now ([DataSources]). Checked when the page is opened and
 * with "Check again"; never in the background.
 */
class DataSourcesPanel(private val context: Context, private val panels: PanelDialogs, private val scope: CoroutineScope) {

    private var results: Map<DataSources.Source, DataSources.Status> = emptyMap()
    private var checkedAt = 0L
    private var job: Job? = null

    fun show() {
        val palette = AppTheme.palette
        val body = panels.body()
        val summary = panels.caption("", topPaddingDp = 0)
        body.addView(summary)
        val rows = LinkedHashMap<DataSources.Source, TextView>()
        DataSources.Group.entries.forEach { group ->
            body.addView(panels.sectionHeader(group.title))
            DataSources.ALL.filter { it.group == group }.forEach { source ->
                val row = panels.caption("", topPaddingDp = 4)
                rows[source] = row
                body.addView(row)
            }
        }
        body.addView(panels.caption(
            "These are run by other people, free of charge. When one is down only what it is used for stops; what you have already downloaded keeps working.",
            topPaddingDp = 14
        ))

        fun fill(checking: Boolean) {
            rows.forEach { (source, view) ->
                val status = results[source]
                val (word, colour) = when {
                    status == null -> (if (checking) "Checking…" else "Not checked") to palette.secondaryText
                    status.state == State.WORKING -> "Working" to WORKING
                    status.state == State.NO_INTERNET && DataSources.offline(results.values) -> "No internet" to palette.secondaryText
                    else -> "Down" to palette.destructive
                }
                val text = SpannableStringBuilder("●  ${source.name}: $word\n")
                text.setSpan(ForegroundColorSpan(colour), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val from = text.indexOf(": $word") + 2
                text.setSpan(ForegroundColorSpan(colour), from, from + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(ForegroundColorSpan(palette.primaryText), 1, from, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (word == "Down" && status != null && status.detail.isNotEmpty()) text.append("${status.detail}. ")
                text.append("${source.uses}. ${source.licence}.")
                view.text = text
            }
            summary.text = if (checking) "Checking ${results.size} of ${rows.size}…"
                else DataSources.summary(results.values) + (if (checkedAt > 0) " Checked at ${DisplayTime.format("HH:mm", checkedAt)}." else "")
        }

        fun check() {
            if (job?.isActive == true) return
            results = emptyMap()
            fill(checking = true)
            job = scope.launch {
                // A few at a time: kind to a slow connection, and to the services that share a server.
                val gate = Semaphore(AT_ONCE)
                DataSources.ALL.map { source ->
                    async {
                        val status = gate.withPermit {
                            kotlinx.coroutines.withContext(Dispatchers.IO) { DataSources.check(source) }
                        }
                        results = results + (source to status)
                        fill(checking = true)
                    }
                }.awaitAll()
                checkedAt = System.currentTimeMillis()
                fill(checking = false)
                DiagnosticLog.log(TAG, "data sources: " + DataSources.summary(results.values) + " " +
                    results.filterValues { it.state != State.WORKING }.entries.joinToString { "${it.key.name} (${it.value.detail})" })
            }
        }

        panels.showPanel("Data sources", body, actionLabel = "Check again", onAction = { check() }, onDismiss = { job?.cancel(); job = null })
        if (results.size == DataSources.ALL.size && System.currentTimeMillis() - checkedAt < FRESH_MS) fill(checking = false) else check()
    }

    private companion object {
        const val TAG = "DataSources"
        const val AT_ONCE = 6
        /** Opened again within this, the last results are shown as they are. */
        const val FRESH_MS = 5 * 60_000L
        val WORKING = Color.parseColor("#22C55E")
    }
}
