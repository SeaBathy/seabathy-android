package au.opendepth.app.ui

import android.app.Dialog
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import au.opendepth.app.map.ChartLevels
import au.opendepth.app.model.ChartColours
import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import au.opendepth.app.nav.DepthUnit
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.Locale

/**
 * The chart maker's settings: a chart drawn from a depth layer to the
 * user's own settings, with the same choices as AT5 Chart Maker's depth
 * charts (colour style, white-from depth, drying strip, safety depth,
 * highlight, line spacing or list, bold lines, when fine lines appear,
 * line depths, colouring the water or not, land) less what only suits a
 * plotter file, plus labels, soundings, smoothing and leaving out small
 * dips. The defaults are AT5's soft chart style, so one tap makes a chart.
 *
 * Depths are typed and shown in the chart's unit ([ChartSpec.unit]).
 */
class ChartMakerDialog(private val context: Context, private val panels: PanelDialogs) {

    private val palette = AppTheme.palette

    /** Where the chart is made of. */
    enum class Area { WHOLE, SCREEN, SAME }

    /**
     * Shows the settings for a chart of [layerName]. [editing] is true for
     * a chart being made again, [hadArea] when it was made of what was on
     * screen then. [onMake] gets the settings and the area once the user
     * presses Make chart; [onCancel] runs instead when the sheet is closed
     * without.
     */
    fun show(
        layerName: String,
        initial: ChartSpec,
        editing: Boolean,
        hadArea: Boolean,
        onCancel: () -> Unit = {},
        onMake: (ChartSpec, Area) -> Unit
    ) {
        var spec = initial.normalised()
        var area = if (editing && spec.onScreen && hadArea) Area.SAME else if (spec.onScreen) Area.SCREEN else Area.WHOLE
        val unit = spec.unit
        val body = panels.body()
        val refreshers = ArrayList<() -> Unit>()
        fun refresh() = refreshers.forEach { it() }
        fun depth(v: Double) = "${ChartLevels.label(v)} ${unit.label}"

        fun valueRow(title: String, value: () -> String, shown: () -> Boolean = { true }, onClick: (TextView) -> Unit): TextView {
            lateinit var row: TextView
            row = panels.row(title, value()) { onClick(row) }
            refreshers += {
                row.text = "$title\n${value()}"
                row.visibility = if (shown()) View.VISIBLE else View.GONE
            }
            panels.addRow(body, row)
            return row
        }

        fun switchRow(title: String, detail: String, checked: () -> Boolean, shown: () -> Boolean = { true }, onChange: (Boolean) -> Unit) {
            val row = switchRowView(title, detail, checked()) { on ->
                onChange(on)
                refresh()
            }
            refreshers += { row.visibility = if (shown()) View.VISIBLE else View.GONE }
            panels.addRow(body, row)
        }

        body.addView(panels.sectionHeader("FROM"))
        body.addView(panels.caption(layerName, topPaddingDp = 0))
        body.addView(
            panels.caption(
                "A chart drawn on your phone from your own depth file, to your settings. Not for navigation: " +
                    "always carry official charts."
            )
        )

        // ------------------------------------------------------------ look
        body.addView(panels.sectionHeader("LOOK"))
        val styles = listOf(
            ChartColours.SOFT to "Soft chart style (recommended)",
            ChartColours.PAPER to "Paper chart",
            ChartColours.PAPER_DUSK to "Paper chart, dusk",
            ChartColours.SOFT_BLUE to "Soft blue",
            ChartColours.CUSTOM to "Your own colours"
        )
        valueRow("Colours", { styles.first { it.first == spec.colours }.second }) {
            panels.showChoicePanel("Colours", styles.map { it.second }, styles.indexOfFirst { it.first == spec.colours }) { i ->
                spec = spec.copy(colours = styles[i].first)
                refresh()
            }
        }
        valueRow(
            "White from",
            { "Water deeper than ${depth(spec.whiteFrom)} is white; shallower gets a blue step at each line" },
            shown = { spec.areas && (spec.colours == ChartColours.SOFT || spec.colours == ChartColours.SOFT_BLUE) }
        ) {
            editNumber("White from", unit.label, spec.whiteFrom, allowZero = false) { v ->
                spec = spec.copy(whiteFrom = v)
                refresh()
            }
        }
        valueRow("Your colours", { spec.customColours }, shown = { spec.areas && spec.colours == ChartColours.CUSTOM }) {
            editText(
                "Your colours",
                "Start depth : colour, for example\nmin:83B295, 0:73B6EF, 2:98C5F2, 5:BAD5E1\nmin is the drying strip. Each colour runs to the next depth.",
                spec.customColours
            ) { text ->
                try {
                    ChartLevels.parseCustom(text)
                    spec = spec.copy(customColours = text)
                    refresh()
                    true
                } catch (error: ChartLevels.SpecError) {
                    toast(error.message ?: "Those colours can't be read")
                    false
                }
            }
        }
        switchRow("Colour the water", "Off draws the lines only", { spec.areas }) { on -> spec = spec.copy(areas = on) }
        switchRow("Land", "Ground above the depth file's zero is drawn as land", { spec.land }, shown = { spec.areas }) { on ->
            spec = spec.copy(land = on)
        }
        valueRow(
            "Drying strip",
            { if (spec.dryingStrip > 0) "Green where shallower than ${depth(spec.dryingStrip)}, as it dries at low tide" else "Off" },
            shown = { spec.areas }
        ) {
            editNumber(
                "Drying strip", unit.label, spec.dryingStrip, allowZero = true,
                note = "Water shallower than this is green, as it dries at low tide. Most surveys are from mean sea level: " +
                    "use about half the spring tide range. 0 for none."
            ) { v ->
                spec = spec.copy(dryingStrip = v)
                refresh()
            }
        }

        // ------------------------------------------------------------ lines
        body.addView(panels.sectionHeader("LINES"))
        valueRow("Lines every", { linesText(spec) }) {
            val steps = when (unit) {
                DepthUnit.METRES -> listOf("0.5", "1", "2", "5", "10", "20")
                DepthUnit.FEET -> listOf("1", "2", "5", "10", "20", "50")
                DepthUnit.FATHOMS -> listOf("0.5", "1", "2", "5", "10")
            }
            val labels = listOf("Auto: ${depth(ChartLevels.autoStep(unit))} in the shallows, wider deeper") +
                steps.map { "$it ${unit.label}" } + listOf("Your own depths…")
            val selected = when {
                spec.lines.equals(ChartSpec.AUTO, ignoreCase = true) -> 0
                steps.contains(spec.lines.trim()) -> steps.indexOf(spec.lines.trim()) + 1
                else -> labels.size - 1
            }
            panels.showChoicePanel("Lines every", labels, selected) { i ->
                when (i) {
                    0 -> spec = spec.copy(lines = ChartSpec.AUTO)
                    labels.size - 1 -> {
                        editText(
                            "Your own depths",
                            "Depths in ${unit.label}, for example 2, 5, 10, 20, 50 for exactly those lines, or one number for a line every that many.",
                            if (spec.lines.equals(ChartSpec.AUTO, true)) "" else spec.lines
                        ) { text ->
                            val trial = spec.copy(lines = text.ifBlank { ChartSpec.AUTO })
                            try {
                                ChartLevels.readLines(trial.lines, unit)
                                spec = trial
                                refresh()
                                true
                            } catch (error: ChartLevels.SpecError) {
                                toast(error.message ?: "Those depths can't be read")
                                false
                            }
                        }
                        return@showChoicePanel
                    }
                    else -> spec = spec.copy(lines = steps[i - 1])
                }
                refresh()
            }
        }
        switchRow(
            "Wider in deep water", "Like a paper chart: wider spacing past ${widerNote(unit)}", { spec.widerInDeep },
            shown = { isSpacing(spec) }
        ) { on -> spec = spec.copy(widerInDeep = on) }
        valueRow("Bold lines every", { depth(spec.boldEvery) }, shown = { isSpacing(spec) }) {
            editNumber("Bold lines every", unit.label, spec.boldEvery, allowZero = false) { v ->
                spec = spec.copy(boldEvery = v)
                refresh()
            }
        }
        val fineChoices = listOf(
            ChartFineLines.CLOSE to "When zoomed in close",
            ChartFineLines.MEDIUM to "From medium zoom",
            ChartFineLines.ALWAYS to "Always"
        )
        valueRow(
            "Lines between the bold ones",
            { "Show " + fineChoices.first { it.first == spec.fineLines }.second.lowercase(Locale.ROOT) + "; the colours step with them" },
            shown = { isSpacing(spec) }
        ) {
            panels.showChoicePanel("Lines between the bold ones", fineChoices.map { it.second }, fineChoices.indexOfFirst { it.first == spec.fineLines }) { i ->
                spec = spec.copy(fineLines = fineChoices[i].first)
                refresh()
            }
        }
        valueRow("Line depths", { rangeText(spec.linesFrom, spec.linesTo, unit.label) }) {
            editText(
                "Line depths",
                "Lines only between two depths, for example 0-50 for the reef and shallows or 20-200 offshore. Empty for every depth.",
                if (spec.linesTo > 0) "${ChartLevels.label(spec.linesFrom)}-${ChartLevels.label(spec.linesTo)}" else ""
            ) { text ->
                val range = readRange(text)
                if (range == null) {
                    toast("Type two depths such as 0-50, or leave it empty for every depth")
                    false
                } else {
                    spec = spec.copy(linesFrom = range.first, linesTo = range.second)
                    refresh()
                    true
                }
            }
        }
        switchRow(
            "Leave out water outside these depths", "It is left clear, so the map below shows; the drying strip and land still show",
            { spec.onlyWithinLines }, shown = { spec.areas && spec.linesTo > 0 }
        ) { on -> spec = spec.copy(onlyWithinLines = on) }
        switchRow("Depths on the lines", "Each line's depth written along it", { spec.labels }) { on -> spec = spec.copy(labels = on) }
        switchRow("Soundings", "The shallowest depth in each patch of seabed, as a number", { spec.soundings }) { on ->
            spec = spec.copy(soundings = on)
        }

        // ------------------------------------------------------------ safety and highlight
        body.addView(panels.sectionHeader("SAFETY AND HIGHLIGHT"))
        valueRow(
            "Safety depth",
            { if (spec.safetyDepth > 0) "Shallower than ${depth(spec.safetyDepth)} is red, with a bold line" else "Off" }
        ) {
            editNumber(
                "Safety depth", unit.label, spec.safetyDepth, allowZero = true,
                note = "Water shallower than this is red, with a bold line, like a plotter's safety contour. It only colours " +
                    "the depths in your file: it is not a safety feature. 0 for none."
            ) { v ->
                spec = spec.copy(safetyDepth = v)
                refresh()
            }
        }
        valueRow(
            "Highlight",
            { if (spec.highlightTo > spec.highlightFrom) "${rangeText(spec.highlightFrom, spec.highlightTo, unit.label)} in its own colour" else "Off" }
        ) {
            editText(
                "Highlight",
                "A depth range in a stand-out colour, for example 10-20 for a favourite fishing depth. Empty for none.",
                if (spec.highlightTo > spec.highlightFrom) "${ChartLevels.label(spec.highlightFrom)}-${ChartLevels.label(spec.highlightTo)}" else ""
            ) { text ->
                val range = readRange(text)
                if (range == null) {
                    toast("Type two depths such as 10-20, or leave it empty for none")
                    false
                } else {
                    spec = spec.copy(highlightFrom = range.first, highlightTo = range.second)
                    refresh()
                    true
                }
            }
        }
        val highlightColours = listOf(0xFFB347 to "Orange", 0xFFE14D to "Yellow", 0xC49BE8 to "Purple", 0xF58BC0 to "Pink")
        valueRow(
            "Highlight colour",
            { highlightColours.firstOrNull { it.first == spec.highlightColour }?.second ?: ChartLevels.hex(spec.highlightColour) },
            shown = { spec.areas && spec.highlightTo > spec.highlightFrom }
        ) {
            panels.showChoicePanel(
                "Highlight colour", highlightColours.map { it.second },
                highlightColours.indexOfFirst { it.first == spec.highlightColour }
            ) { i ->
                spec = spec.copy(highlightColour = highlightColours[i].first)
                refresh()
            }
        }

        // ------------------------------------------------------------ detail
        body.addView(panels.sectionHeader("DETAIL"))
        val areas = buildList {
            add(Area.WHOLE to "The whole layer")
            add(Area.SCREEN to "What's on screen now (more detail for a big survey)")
            if (editing && hadArea) add(Area.SAME to "The same area as before")
        }
        valueRow("Area", { areas.first { it.first == area }.second }) {
            panels.showChoicePanel("Area", areas.map { it.second }, areas.indexOfFirst { it.first == area }) { i ->
                area = areas[i].first
                refresh()
            }
        }
        val smoothings = listOf("Off", "Light (recommended)", "Strong")
        valueRow("Smoothing", { smoothings[spec.smoothing] + ". Never makes water deeper than the file says" }) {
            panels.showChoicePanel("Smoothing", smoothings, spec.smoothing) { i ->
                spec = spec.copy(smoothing = i)
                refresh()
            }
        }
        val dips = listOf(0.0, 25.0, 50.0, 100.0)
        valueRow(
            "Small holes",
            { if (spec.leaveOutDipsMetres > 0) "Deeper patches under ${spec.leaveOutDipsMetres.toInt()} m across left out" else "All kept" }
        ) {
            panels.showChoicePanel(
                "Small holes",
                listOf("Keep all") + dips.drop(1).map { "Leave out deeper patches under ${it.toInt()} m across" },
                dips.indexOfFirst { it == spec.leaveOutDipsMetres }
            ) { i ->
                spec = spec.copy(leaveOutDipsMetres = dips[i])
                refresh()
            }
        }
        body.addView(
            panels.caption(
                "Shallow patches are always kept. Depths are from your file's own zero, often mean sea level rather than " +
                    "the lowest tide, so there can be less water than the chart shows. Depths in ${unit.label}."
            )
        )

        refresh()
        lateinit var dialog: Dialog
        var made = false
        dialog = panels.showPanel(
            if (editing) "Chart settings" else "Make a chart",
            body,
            actionLabel = if (editing) "Make again" else "Make chart",
            onAction = {
                made = true
                dialog.dismiss()
                onMake(spec.copy(onScreen = area != Area.WHOLE), area)
            },
            onDismiss = { if (!made) onCancel() }
        )
    }

    private fun isSpacing(spec: ChartSpec): Boolean =
        runCatching { ChartLevels.readLines(spec.lines, spec.unit) is ChartLevels.LinesSetting.Every }.getOrDefault(true)

    private fun linesText(spec: ChartSpec): String = when (val setting = runCatching { ChartLevels.readLines(spec.lines, spec.unit) }.getOrNull()) {
        null -> spec.lines
        is ChartLevels.LinesSetting.Depths -> "At ${setting.depths.joinToString(", ") { ChartLevels.label(it) }} ${spec.unit.label}"
        is ChartLevels.LinesSetting.Every ->
            if (spec.lines.equals(ChartSpec.AUTO, ignoreCase = true)) "Auto: ${ChartLevels.label(setting.step)} ${spec.unit.label} in the shallows, wider deeper"
            else "${ChartLevels.label(setting.step)} ${spec.unit.label}"
    }

    private fun widerNote(unit: DepthUnit): String = when (unit) {
        DepthUnit.METRES -> "50, 200, 500 and 1000 m"
        DepthUnit.FEET -> "150, 600, 1500 and 3000 ft"
        DepthUnit.FATHOMS -> "25, 100, 250 and 500 fm"
    }

    private fun rangeText(from: Double, to: Double, unit: String): String =
        if (to > 0) "${ChartLevels.label(from)} to ${ChartLevels.label(to)} $unit" else "Every depth"

    /** "10-20" or "20" (0 to 20) as two depths, (0, 0) for empty, or null when it can't be read. */
    private fun readRange(text: String): Pair<Double, Double>? {
        val t = text.trim().lowercase(Locale.ROOT).replace(" ", "").trimEnd('m', 'f', 't')
        if (t.isEmpty() || t == "all") return 0.0 to 0.0
        val dash = t.indexOf('-', 1)
        val (a, b) = if (dash < 0) (0.0 to t.toDoubleOrNull()) else (t.substring(0, dash).toDoubleOrNull() to t.substring(dash + 1).toDoubleOrNull())
        if (a == null || b == null || !a.isFinite() || !b.isFinite() || a < 0 || b < 0) return null
        val lo = minOf(a, b)
        val hi = maxOf(a, b)
        return if (hi - lo < 0.01) null else lo to hi
    }

    private fun editNumber(title: String, unit: String, current: Double, allowZero: Boolean, note: String? = null, onDone: (Double) -> Unit) {
        val body = panels.body()
        note?.let { body.addView(panels.caption(it)) }
        val input = panels.input {
            setText(ChartLevels.label(current))
            setSingleLine(true)
            selectAll()
            hint = unit
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        panels.addRow(body, input)
        lateinit var dialog: Dialog
        dialog = panels.showPanel(title, body, actionLabel = "Save", onAction = {
            val value = input.text.toString().trim().replace(',', '.').toDoubleOrNull()
            when {
                value == null || !value.isFinite() || value < 0 -> toast("Type a depth in $unit")
                value == 0.0 && !allowZero -> toast("Type a depth more than 0")
                else -> {
                    onDone(value)
                    dialog.dismiss()
                }
            }
        })
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** A text box; [onDone] says whether the text was taken (the panel then closes). */
    private fun editText(title: String, note: String, current: String, onDone: (String) -> Boolean) {
        val body = panels.body()
        body.addView(panels.caption(note))
        val input = panels.input {
            setText(current)
            setSingleLine(true)
            selectAll()
        }
        panels.addRow(body, input)
        lateinit var dialog: Dialog
        dialog = panels.showPanel(title, body, actionLabel = "Save", onAction = {
            if (onDone(input.text.toString().trim())) dialog.dismiss()
        })
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    private fun toast(message: String) = android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()

    /** A row like [PanelDialogs.row], with a switch at its end (as in the contour lines panel). */
    private fun switchRowView(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = context.roundedBackground(palette.raised, palette.border, UiRadius.ROW)
            setPadding(context.dp(16), context.dp(10), context.dp(12), context.dp(10))
            minimumHeight = context.dp(56)

            val switch = SwitchMaterial(context).apply {
                isChecked = checked
                contentDescription = title
                setOnCheckedChangeListener { _, on -> onChange(on) }
            }
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(
                        TextView(context).apply {
                            text = title
                            textSize = 14f
                            setTextColor(palette.primaryText)
                        }
                    )
                    addView(
                        TextView(context).apply {
                            text = detail
                            textSize = 12f
                            setTextColor(palette.secondaryText)
                        }
                    )
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(switch)
            setOnClickListener { switch.toggle() }
        }
}
