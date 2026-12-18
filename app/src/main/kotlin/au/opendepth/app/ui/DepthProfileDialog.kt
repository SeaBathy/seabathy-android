package au.opendepth.app.ui

import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import au.opendepth.app.map.DepthProfile
import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.util.GeoMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Seabed profile": the seabed along a measured line, a route leg or a whole route, read once
 * from the depth layers shown when the panel opens (off the main thread; closing the panel stops
 * it). Survey depths as charted, with the boat's draft + margin as a red line (less the tide now
 * where the tide is added to depths), the layers read and their credits under it.
 */
class DepthProfileDialog(
    private val context: Context,
    private val panels: PanelDialogs,
    private val scope: CoroutineScope,
    private val source: Source
) {
    /** What the profile reads. Every call is on the main thread. */
    interface Source {
        fun units(): NavUnits
        /** The boat's draft + safety margin, metres. */
        fun minimumDepthM(): Double
        /** The depth layers shown, top first, with their names and credits. */
        fun depthLayers(): List<DepthProfile.Layer>
        /** The tide added to depths along [points] (see tideOverRoute), or null. */
        fun tideOver(points: List<RoutePoint>): Double?
        /** Where that tide comes from (its credit), or null. */
        fun tideCredit(): String?
    }

    private val palette = AppTheme.palette

    /** Opens the profile of the line through [points], titled [title]. */
    fun show(points: List<RoutePoint>, title: String) {
        // Two taps on the same spot make no line to draw.
        if (points.size < 2 || points.all { it.lat == points[0].lat && it.lng == points[0].lng }) return
        val units = source.units()
        val layers = source.depthLayers()
        val tide = source.tideOver(points)
        val tideCredit = if (tide != null) source.tideCredit() else null
        val minimum = source.minimumDepthM()
        val body = panels.body()
        body.addView(panels.caption("Reading the depths…", topPaddingDp = 0))
        var job: Job? = null
        val dialog = panels.showPanel(title, body, onDismiss = { job?.cancel() })
        if (layers.isEmpty()) {
            fill(body, null, emptyList(), units, minimum, tide, tideCredit)
            return
        }
        job = scope.launch {
            val used = BooleanArray(layers.size)
            val profile = withContext(Dispatchers.IO) {
                DepthProfile.build(points) { lat, lng -> DepthProfile.firstAnswer(layers, lat, lng, used) }
            }
            if (!dialog.isShowing) return@launch
            fill(body, profile, layers.filterIndexed { i, _ -> used[i] }, units, minimum, tide, tideCredit)
        }
    }

    private fun fill(
        body: LinearLayout,
        profile: DepthProfile?,
        layersUsed: List<DepthProfile.Layer>,
        units: NavUnits,
        minimum: Double,
        tide: Double?,
        tideCredit: String?
    ) {
        body.removeAllViews()
        val format = NavFormat(units)
        val summary = profile?.summary(units)
        if (profile == null || summary == null) {
            body.addView(text(MEASURE_NO_DEPTHS, 15f, bold = true).apply { setPadding(context.dp(2), context.dp(4), 0, context.dp(4)) })
            body.addView(
                panels.caption(
                    "Only depth layers turned on are read. Turn one on in Layers, or get seabed depths for this area in Settings.",
                    topPaddingDp = 0
                )
            )
            return
        }
        body.addView(text(summary, 15f, bold = true).apply { setPadding(context.dp(2), context.dp(2), 0, context.dp(2)) })

        // The boat's line: draft + margin, less the tide now when it is added (survey depths are below the datum).
        val limit = if (minimum > 0) minimum - (tide ?: 0.0) else null
        val graph = DepthProfileView(context).apply {
            depthUnit = units.depth
            distanceUnit = units.distance
            limitM = limit
            limitLabel = if (limit == null) "" else "${format.depth(minimum)} draft + margin" + if (tide != null) ", less tide" else ""
            this.profile = profile
            contentDescription = "Seabed profile along the line. Drag along it to read the depth at any place."
        }
        val shallowest = profile.shallowest!!
        val firstReadout = "Least ${format.depth(shallowest.depthM)} at ${format.distance(shallowest.distanceM / GeoMath.METRES_PER_NM)} along"
        val readout = text(firstReadout, 14f, bold = true).apply {
            setPadding(context.dp(2), context.dp(8), 0, context.dp(2))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        graph.onScrub = { i -> readout.text = profile.readout(i, units) }
        body.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(6)
        })
        body.addView(readout)

        // Where the seabed is above the boat's line.
        if (limit != null) {
            val spans = profile.shallowerThan(limit)
            if (spans.isNotEmpty()) {
                val where = if (spans.size == 1) "in 1 place" else "in ${spans.size} places"
                body.addView(text("⚠ Less water than your ${format.depth(minimum)} (draft + margin) $where.", 14f).apply {
                    setTextColor(WARNING)
                    setPadding(context.dp(2), context.dp(2), 0, context.dp(2))
                })
            }
        }
        val legs = profile.legEndsM.size
        body.addView(
            panels.caption(
                "Drag along the graph to read the depth." + if (legs > 1) " Ticks mark where each leg ends." else "",
                topPaddingDp = 2
            )
        )

        // What it comes from.
        val names = layersUsed.joinToString("; ") { l -> if (l.credit.isBlank()) l.name else "${l.name} (${l.credit})" }
        body.addView(panels.caption("Depths from the layers turned on: $names.", topPaddingDp = 6))
        val tideLine = when {
            limit == null -> "Survey depths, tide not added."
            tide == null -> "Survey depths, tide not added. The red line is your draft + margin."
            else -> "Survey depths. The red line is your draft + margin less the tide now, ${format.tideHeight(tide)}."
        }
        body.addView(panels.caption(tideLine, topPaddingDp = 0))
        // The tide's credit only where the tide is used (the red line).
        tideCredit?.takeIf { limit != null }?.let { body.addView(panels.caption(it, topPaddingDp = 0)) }
        if (profile.coveredFraction < FULL_COVERAGE) {
            body.addView(
                panels.caption(
                    "Only ${(profile.coveredFraction * 100).toInt()}% of the line has survey depths: shallower water may be missed in the gaps.",
                    topPaddingDp = 0
                )
            )
        }
        body.addView(panels.caption("A guide only, not for navigation.", topPaddingDp = 0))
    }

    private fun text(value: String, size: Float, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setTextColor(palette.primaryText)
    }

    private companion object {
        const val FULL_COVERAGE = 0.98
        const val WARNING = 0xFFFF6B6B.toInt()
        const val MEASURE_NO_DEPTHS = "No depth layer under the line"
    }
}
