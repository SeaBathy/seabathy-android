package au.opendepth.app.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import au.opendepth.app.settings.XyzTilePreset

/**
 * A tappable row describing an [XyzTilePreset], shared by the overlay
 * quick-add list and the custom base map picker.
 */
internal fun tilePresetRow(
    context: Context,
    palette: UiPalette,
    preset: XyzTilePreset,
    actionLabel: String,
    /** A "?" before the action that says what the map is ("About this layer"); none when null. */
    onInfo: (() -> Unit)? = null,
    onChoose: () -> Unit
): View = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    background = context.roundedBackground(palette.raised, palette.border, UiRadius.ROW)
    setPadding(context.dp(14), context.dp(11), context.dp(10), context.dp(11))
    isClickable = true
    setOnClickListener { onChoose() }

    addView(
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = preset.label
                    textSize = 14f
                    setTextColor(palette.primaryText)
                    typeface = Typeface.DEFAULT_BOLD
                }
            )
            addView(
                TextView(context).apply {
                    text = preset.description
                    textSize = 11f
                    setTextColor(palette.secondaryText)
                }
            )
            addView(
                TextView(context).apply {
                    text = tileCategoryLabel(preset.category)
                    textSize = 10f
                    setTextColor(palette.accent)
                }
            )
        },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    )

    onInfo?.let { info ->
        addView(
            TextView(context).apply {
                text = "?"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                contentDescription = "About ${preset.label}"
                setTextColor(palette.primaryText)
                background = context.roundedBackground(palette.surface, palette.border, UiRadius.CONTROL)
                setOnClickListener { info() }
            },
            LinearLayout.LayoutParams(context.dp(36), context.dp(36)).apply { marginEnd = context.dp(8) }
        )
    }

    addView(
        TextView(context).apply {
            text = actionLabel
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(palette.onAccent)
            background = context.roundedBackground(palette.accent, null, UiRadius.CONTROL)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            setOnClickListener { onChoose() }
        }
    )
}

/** A saved map link: its name and link, then USE (IN USE for the one shown) and DELETE. */
internal fun savedMapRow(
    context: Context,
    palette: UiPalette,
    map: au.opendepth.app.settings.SavedBasemap,
    inUse: Boolean,
    onUse: () -> Unit,
    onDelete: () -> Unit
): View = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    background = context.roundedBackground(palette.raised, if (inUse) palette.accent else palette.border, UiRadius.ROW)
    setPadding(context.dp(14), context.dp(11), context.dp(10), context.dp(11))
    isClickable = true
    setOnClickListener { onUse() }

    addView(
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = map.name
                    textSize = 14f
                    setTextColor(palette.primaryText)
                    typeface = Typeface.DEFAULT_BOLD
                }
            )
            addView(
                TextView(context).apply {
                    text = map.url
                    textSize = 11f
                    setTextColor(palette.secondaryText)
                    typeface = Typeface.MONOSPACE
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                }
            )
        },
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
    )

    addView(
        TextView(context).apply {
            text = if (inUse) "IN USE" else "USE"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(palette.onAccent)
            background = context.roundedBackground(palette.accent, null, UiRadius.CONTROL)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            setOnClickListener { onUse() }
        }
    )
    addView(
        TextView(context).apply {
            text = "DELETE"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(palette.destructive)
            background = context.roundedBackground(palette.raised, palette.destructive, UiRadius.CONTROL)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
            setOnClickListener { onDelete() }
        },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        }
    )
}

internal fun tileCategoryLabel(category: XyzTilePreset.Category): String = when (category) {
    XyzTilePreset.Category.SATELLITE -> "Satellite imagery"
    XyzTilePreset.Category.TOPOGRAPHIC -> "Topographic"
    XyzTilePreset.Category.STREET -> "Street map"
    XyzTilePreset.Category.NAUTICAL -> "Nautical"
}
