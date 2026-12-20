package au.opendepth.app.ui

import android.app.Dialog
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.tiles.WebMercatorTiles
import au.opendepth.app.util.CoordinateFormatter

/**
 * The download screen for an area already chosen (the box drawn on the
 * chart, or the area shown in 3D): pick zooms, then "Assess" (nothing is
 * fetched before that) and "Download". Download pressed before an estimate
 * for the zooms shown (none yet, or the zooms changed since) checks the
 * size first, the same way, and starts once that passes: it was greyed out
 * until Assess, and a press on it seemed to do nothing. The download always
 * matches the estimate shown.
 */
class DownloadZoneDialog(
    private val context: Context,
    private val panels: PanelDialogs
) {
    private val palette = AppTheme.palette

    fun show(
        sourceName: String,
        bounds: GeoBounds,
        defaultMinZoom: Int,
        defaultMaxZoom: Int,
        /** What the area is and how to change it, shown above its corners. */
        areaNote: String,
        onAssess: (zoomRange: IntRange, onSuccess: (String) -> Unit, onFailure: (String) -> Unit) -> Unit,
        onConfirm: (zoomRange: IntRange) -> Unit
    ) {
        val body = panels.body()
        lateinit var dialog: Dialog

        body.addView(panels.sectionHeader("AREA"))
        body.addView(
            panels.caption(
                "$areaNote\n\n" +
                    "$sourceName\n" +
                    "West ${CoordinateFormatter.formatLongitude(bounds.west)}   East ${CoordinateFormatter.formatLongitude(bounds.east)}\n" +
                    "South ${CoordinateFormatter.formatLatitude(bounds.south)}   North ${CoordinateFormatter.formatLatitude(bounds.north)}",
                topPaddingDp = 0
            )
        )

        body.addView(panels.caption("You're responsible for having the right to save this map offline: check its licence."))

        body.addView(panels.sectionHeader("ZOOM RANGE"))
        body.addView(
            panels.caption(
                "A higher max zoom has more detail, but many more tiles.",
                topPaddingDp = 0
            )
        )
        val minZoomInput = zoomInput("Min zoom", defaultMinZoom)
        val maxZoomInput = zoomInput("Max zoom", defaultMaxZoom)
        val zoomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(minZoomInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                maxZoomInput,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(8)
                }
            )
        }
        body.addView(zoomRow)

        body.addView(panels.sectionHeader("SIZE ESTIMATE"))
        val statusLabel = TextView(context).apply {
            textSize = 13f
            setTextColor(palette.secondaryText)
            text = "Tap Assess to see how big the download is, or Download to check that and start. Nothing is downloaded yet."
            setPadding(0, 0, 0, context.dp(12))
        }
        body.addView(statusLabel)

        lateinit var confirmButton: Button
        lateinit var assessButton: Button

        // The range the shown estimate is for: Download only ever starts this range.
        var assessedRange: IntRange? = null

        fun resetToUnassessed() {
            assessedRange = null
            statusLabel.setTextColor(palette.secondaryText)
            statusLabel.text = "Zoom range changed. Tap Assess to see the size again, or Download to check it and start."
        }

        val zoomChangedWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = resetToUnassessed()
        }
        minZoomInput.addTextChangedListener(zoomChangedWatcher)
        maxZoomInput.addTextChangedListener(zoomChangedWatcher)

        fun start(zoomRange: IntRange) {
            dialog.dismiss()
            onConfirm(zoomRange)
        }

        /** Checks the size for [zoomRange]; with [thenDownload] the download starts once it passes. */
        fun assess(zoomRange: IntRange, thenDownload: Boolean) {
            assessButton.isEnabled = false
            confirmButton.isEnabled = false
            assessButton.text = "Assessing…"
            statusLabel.setTextColor(palette.secondaryText)
            statusLabel.text = if (thenDownload) "Checking the size before downloading…" else "Checking a few tiles…"
            onAssess(
                zoomRange,
                { message ->
                    assessButton.isEnabled = true
                    confirmButton.isEnabled = true
                    // The fields changed while sampling: this estimate is for a range no longer shown.
                    if (readZoomRange(minZoomInput.text.toString(), maxZoomInput.text.toString()) != zoomRange) {
                        assessButton.text = "Assess"
                        return@onAssess
                    }
                    assessedRange = zoomRange
                    assessButton.text = "Re-assess"
                    statusLabel.setTextColor(palette.secondaryText)
                    statusLabel.text = message
                    // Not if the screen was closed while checking: that was a change of mind.
                    if (thenDownload && dialog.isShowing) start(zoomRange)
                },
                { message ->
                    assessButton.isEnabled = true
                    confirmButton.isEnabled = true
                    assessButton.text = "Assess"
                    statusLabel.setTextColor(palette.destructive)
                    statusLabel.text = message
                }
            )
        }

        fun press(download: Boolean) {
            val shown = readZoomRange(minZoomInput.text.toString(), maxZoomInput.text.toString())
            when (val action = pressAction(download, assessedRange, shown)) {
                PressAction.BadZooms -> {
                    statusLabel.setTextColor(palette.destructive)
                    statusLabel.text = "Zooms run 0–${WebMercatorTiles.MAX_SANE_ZOOM}, min no higher than max."
                }
                is PressAction.Start -> start(action.zooms)
                is PressAction.Assess -> assess(action.zooms, action.thenDownload)
            }
        }

        assessButton = Button(context).apply {
            text = "Assess"
            applySecondaryStyle(palette)
            setOnClickListener { press(download = false) }
        }

        // Shown faded only while a check is running: otherwise a press always does something.
        confirmButton = object : AppCompatButton(context) {
            override fun setEnabled(enabled: Boolean) {
                super.setEnabled(enabled)
                alpha = if (enabled) 1f else DISABLED_ALPHA
            }
        }.apply {
            text = "Download"
            applyPrimaryStyle(palette)
            setOnClickListener { press(download = true) }
        }

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                assessButton,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(
                confirmButton,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(8)
                }
            )
        }
        body.addView(buttonRow)

        dialog = panels.showPanel("Download an offline map", body)
    }

    private fun zoomInput(hintText: String, defaultValue: Int) = panels.input {
        hint = hintText
        setText(defaultValue.toString())
        inputType = InputType.TYPE_CLASS_NUMBER
        setSingleLine(true)
    }

    /** What a press on Assess or Download does. */
    sealed interface PressAction {
        /** The zoom fields don't make a range: say so. */
        data object BadZooms : PressAction
        /** Check the size for [zooms], and with [thenDownload] start once it passes. */
        data class Assess(val zooms: IntRange, val thenDownload: Boolean) : PressAction
        /** The estimate shown is for [zooms]: start. */
        data class Start(val zooms: IntRange) : PressAction
    }

    companion object {
        /**
         * What a press does: Download with an estimate for the zooms [shown] starts; Download
         * without one (never assessed, or the zooms changed since) checks the size first and
         * then starts; Assess always checks. [shown] is null when the fields aren't a range.
         */
        fun pressAction(download: Boolean, assessed: IntRange?, shown: IntRange?): PressAction = when {
            shown == null -> PressAction.BadZooms
            download && assessed == shown -> PressAction.Start(shown)
            else -> PressAction.Assess(shown, thenDownload = download)
        }

        internal fun readZoomRange(minText: String, maxText: String): IntRange? {
            val min = minText.trim().toIntOrNull() ?: return null
            val max = maxText.trim().toIntOrNull() ?: return null
            if (min < 0 || max > WebMercatorTiles.MAX_SANE_ZOOM || min > max) return null
            return min..max
        }
    }
}

/** How a disabled Download button is shown. */
private const val DISABLED_ALPHA = 0.4f
