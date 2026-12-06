package au.opendepth.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.TextView
import au.opendepth.app.model.MapCredits
import au.opendepth.app.settings.SavedBasemap
import au.opendepth.app.settings.XyzTilePreset
import au.opendepth.app.settings.XyzTilePresets

/**
 * Shown when "Custom" is picked as the basemap: your saved map links, a
 * ready-made tile source, or a new link of your own, applied at once along
 * with its credit. New links are kept in the saved list until deleted.
 */
class CustomBasemapDialog(
    private val context: Context,
    private val panels: PanelDialogs
) {
    private val palette = AppTheme.palette

    data class Callbacks(
        val onPresetChosen: (XyzTilePreset) -> Unit,
        val onCustomLinkChosen: (name: String, url: String, attribution: String) -> Unit,
        val onSavedChosen: (SavedBasemap) -> Unit,
        val onSavedDeleted: (SavedBasemap) -> Unit
    )

    /**
     * [saved] are the person's own links, newest first; [inUseUrl] is the one shown now, if any.
     * [onDismissed] fires however the picker closes, including a plain cancel.
     */
    fun show(callbacks: Callbacks, saved: List<SavedBasemap>, inUseUrl: String?, onDismissed: () -> Unit = {}) {
        val body = panels.body()
        lateinit var dialog: Dialog

        if (saved.isNotEmpty()) {
            body.addView(panels.sectionHeader("YOUR SAVED MAPS"))
            saved.forEach { map ->
                val inUse = map.url == inUseUrl
                panels.addRow(
                    body,
                    savedMapRow(
                        context, palette, map, inUse,
                        onUse = {
                            dialog.dismiss()
                            if (!inUse) callbacks.onSavedChosen(map)
                        },
                        onDelete = {
                            val what = (if (inUse) "It is the basemap now: the default map takes its place. " else "You can add it again from its link. ") +
                                "Areas of it saved offline stay in your offline maps."
                            panels.confirm("Delete ${map.name}?", what) {
                                dialog.dismiss()
                                callbacks.onSavedDeleted(map)
                            }
                        }
                    )
                )
            }
        }

        body.addView(panels.sectionHeader("READY-MADE"))
        body.addView(
            panels.caption(
                "Its credit is shown on the map for you.",
                topPaddingDp = 0
            )
        )

        XyzTilePresets.BASEMAPS.forEach { preset ->
            panels.addRow(
                body,
                tilePresetRow(context, palette, preset, actionLabel = "USE") {
                    dialog.dismiss()
                    callbacks.onPresetChosen(preset)
                }
            )
        }

        body.addView(panels.sectionHeader("ADD YOUR OWN TILE LINK"))
        body.addView(
            panels.caption(
                "A link with {z}, {x} and {y} in it (with your own key, if the service gives you one). " + MapCredits.OWN_MAP_NOTE,
                topPaddingDp = 0
            )
        )

        body.addView(panels.caption("Name", topPaddingDp = 10))
        val nameInput = panels.input {
            hint = "For example: Fishing chart"
            setSingleLine(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(60))
        }
        panels.addRow(body, nameInput)

        body.addView(panels.caption("Tile URL template", topPaddingDp = 10))
        val urlInput = panels.input {
            hint = "https://example.com/tiles/{z}/{x}/{y}.png"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(false)
            minLines = 2
            typeface = Typeface.MONOSPACE
        }
        panels.addRow(body, urlInput)

        body.addView(panels.caption("Credit shown on the map", topPaddingDp = 10))
        val attributionInput = panels.input {
            hint = "The credit the map's owner asks for"
            setSingleLine(false)
            minLines = 2
        }
        panels.addRow(body, attributionInput)

        val errorLabel = TextView(context).apply {
            textSize = 12f
            setTextColor(palette.destructive)
            visibility = View.GONE
            setPadding(context.dp(2), 0, 0, context.dp(6))
        }
        body.addView(errorLabel)

        panels.addRow(
            body,
            Button(context).apply {
                text = "Save and use"
                applyPrimaryStyle(palette)
                setOnClickListener {
                    val url = urlInput.text.toString().trim()
                    val error = XyzTilePresets.validationError(url)
                    if (error != null) {
                        errorLabel.text = error
                        errorLabel.visibility = View.VISIBLE
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    callbacks.onCustomLinkChosen(nameInput.text.toString().trim(), url, attributionInput.text.toString().trim())
                }
            }
        )
        val savedNote = panels.caption(
            "Saved maps stay at the top of this panel until you delete them. Saving the same link again changes its name and credit.",
            topPaddingDp = 4
        )
        body.addView(savedNote)

        dialog = panels.showPanel("Custom basemap", body)
        // A panel draws any text that reads like "delete" as a warning; this note is not one.
        savedNote.setTextColor(palette.secondaryText)
        dialog.setOnDismissListener { onDismissed() }
    }
}
