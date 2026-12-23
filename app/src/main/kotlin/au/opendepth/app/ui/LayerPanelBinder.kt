package au.opendepth.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import au.opendepth.app.map.OverlayLayerController
import au.opendepth.app.model.LayerKind
import au.opendepth.app.model.OverlayLayer
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlin.math.roundToInt

/**
 * Renders the overlay stack into the side panel.
 *
 * Rows are listed top-of-stack first, matching what is drawn on the map. A row shows what is used
 * most (on or off, and for depths 3D and the colours); the rest is in a drawer under MORE, which
 * every layer kind has: opacity, its other tools, ordering, about, rename and remove.
 */
class LayerPanelBinder(
    private val context: Context,
    private val container: LinearLayout,
    private val controller: OverlayLayerController,
    private val panels: PanelDialogs,
    private val onEditDepthColours: (OverlayLayer) -> Unit,
    private val onOpen3d: ((OverlayLayer) -> Unit)? = null,
    /** Contour lines for a depth layer: on or off, and how far apart. */
    private val onEditContours: ((OverlayLayer) -> Unit)? = null,
    /** Tapping a layer's name goes to it on the map. */
    private val onShowLayer: ((OverlayLayer) -> Unit)? = null,
    /** Looks for fishing structure in a depth layer's depths. */
    private val onFindStructure: ((OverlayLayer) -> Unit)? = null,
    /** A chart layer's settings, to make it again with changes. */
    private val onEditChart: ((OverlayLayer) -> Unit)? = null,
    /** Shares a chart layer as a GeoJSON file. */
    private val onShareChart: ((OverlayLayer) -> Unit)? = null,
    /** "About this layer": what it shows, where from, how fresh. */
    private val onAbout: ((OverlayLayer) -> Unit)? = null,
    /** What is newer for a layer's depths ("Newer depths: ..."), or null. */
    private val newerLine: (OverlayLayer) -> String? = { null },
    /** Downloads a layer's depths again, to have what is newer. */
    private val onUpdate: ((OverlayLayer) -> Unit)? = null
) {
    private val palette = AppTheme.palette

    /** The layer whose drawer is open: one at a time, so the list stays short. Kept as the list is built again. */
    private var openDrawer: String? = null

    /** Each row's drawer and its MORE chip, by layer id. */
    private val drawers = HashMap<String, Pair<View, TextView>>()

    fun rebuild() {
        container.removeAllViews()
        drawers.clear()

        val layers = controller.stackTopFirst
        val unavailable = controller.unavailableLayers
        if (layers.isEmpty() && unavailable.isEmpty()) {
            container.addView(emptyState())
            return
        }

        layers.forEach { layer -> container.addView(layerRow(layer), rowParams()) }
        // Listed last: they sit below the loaded layers in the saved stack.
        unavailable.forEach { layer -> container.addView(unavailableRow(layer), rowParams()) }
    }

    /** A saved layer that failed to load this session (see OverlayLayerController.unavailableLayers). */
    private fun unavailableRow(layer: OverlayLayer): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = context.roundedBackground(palette.surface, palette.border, UiRadius.ROW)
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
        tag = layer.id

        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = layer.name
                        textSize = 13f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.secondaryText)
                    }
                )
                addView(
                    TextView(context).apply {
                        text = "Couldn't load — will try again next launch"
                        textSize = 10f
                        setTextColor(palette.secondaryText)
                    }
                )
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        addView(
            chip("REMOVE", "Remove ${layer.name}", destructive = true) {
                panels.confirm(
                    title = "Remove ${layer.name}?",
                    message = "Remove this layer from the map? Your original file is not deleted.",
                    confirmLabel = "Remove"
                ) { controller.remove(layer.id) }
            }
        )
    }

    private fun rowParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = context.dp(8) }

    private fun emptyState(): View = TextView(context).apply {
        text = if (controller.isOpeningSaved) "Opening your layers…" else "No map layers loaded yet"
        textSize = 12f
        setTextColor(palette.secondaryText)
        setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
    }

    private fun layerRow(layer: OverlayLayer): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = context.roundedBackground(palette.surface, palette.border, UiRadius.ROW)
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(12))
        tag = layer.id

        // Shared with the slider so the "NN%" in it tracks the thumb live;
        // nothing else rebuilds this row while a drag is in progress.
        val subtitle = TextView(context).apply {
            text = subtitleFor(layer)
            textSize = 10f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.secondaryText)
        }

        addView(titleRow(layer, subtitle))
        val more = chip(MORE, "") { toggleDrawer(layer.id) }
        addView(mainRow(layer, more))
        val newer = newerLine(layer)
        if (newer != null && onUpdate != null) addView(updateRow(layer, newer, onUpdate))
        val drawer = drawer(layer, subtitle)
        addView(drawer)
        drawers[layer.id] = drawer to more
        showDrawer(layer.id, openDrawer == layer.id)
    }

    /** What is used most, in the row itself: 3D and the colours of depths, a made chart's settings, and MORE. */
    private fun mainRow(layer: OverlayLayer, more: TextView): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(4), 0, 0)
        if (controller.isDepthLayer(layer)) {
            onOpen3d?.let { open -> addView(mainChip(chip("3D", "Show ${layer.name} in 3D") { open(layer) })) }
            addView(mainChip(chip("COLOURS", "Depth colours for ${layer.name}") { onEditDepthColours(layer) }))
        } else if (layer.kind == LayerKind.CHART) {
            onEditChart?.let { edit -> addView(mainChip(chip("CHART SETTINGS", "Change the settings of ${layer.name}") { edit(layer) })) }
        }
        more.tag = layer.name
        addView(mainChip(more, last = true))
    }

    /** Depths newer than this layer's are out: what, and the button that gets them. */
    private fun updateRow(layer: OverlayLayer, newer: String, update: (OverlayLayer) -> Unit): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(8), 0, 0)
        addView(
            TextView(context).apply {
                text = newer
                textSize = 11f
                setTextColor(palette.primaryText)
                setPadding(0, 0, context.dp(8), 0)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        addView(chip("UPDATE", "Update the depths of ${layer.name}") { update(layer) }.apply {
            minHeight = context.dp(34)
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        })
    }

    private fun mainChip(view: TextView, last: Boolean = false): TextView = wideChip(view, last).apply {
        minHeight = context.dp(34)
        maxLines = 1
    }

    /** Opens the layer's drawer, closing any other, or closes it. */
    private fun toggleDrawer(id: String) {
        val before = openDrawer
        openDrawer = if (before == id) null else id
        before?.let { showDrawer(it, false) }
        openDrawer?.let { showDrawer(it, true) }
    }

    private fun showDrawer(id: String, open: Boolean) {
        val (drawer, more) = drawers[id] ?: return
        drawer.visibility = if (open) View.VISIBLE else View.GONE
        more.text = if (open) LESS else MORE
        more.contentDescription = if (open) "Hide the other settings of ${more.tag}" else "More settings for ${more.tag}"
    }

    /** The rest of a layer's controls, under MORE. */
    private fun drawer(layer: OverlayLayer, subtitle: TextView): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, context.dp(8), 0, 0)
        addView(TextView(context).apply {
            text = "Opacity"
            textSize = 11f
            setTextColor(palette.secondaryText)
        })
        // Explicit MATCH_PARENT: a bare SeekBar added with no LayoutParams
        // gets LinearLayout's default WRAP_CONTENT width — its narrow
        // intrinsic width — so most of a drag across the row would land
        // outside the actual track and the thumb would appear to stick.
        addView(
            opacitySlider(layer, subtitle),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        addView(controlRow(layer))
    }

    private fun titleRow(layer: OverlayLayer, subtitle: TextView): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL

        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = layer.name
                        textSize = 13f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.primaryText)
                    }
                )
                addView(subtitle)
                onShowLayer?.let { show ->
                    contentDescription = "Go to ${layer.name} on the map"
                    setOnClickListener { show(layer) }
                }
            },
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        )

        addView(
            SwitchMaterial(context).apply {
                isChecked = layer.visible
                contentDescription = "Show ${layer.name}"
                setOnCheckedChangeListener { _, checked ->
                    // A hidden survey's file is closed: it takes a moment to open before it shows.
                    if (checked && controller.isAsleep(layer.id)) {
                        android.widget.Toast.makeText(context, "Opening ${layer.name}", android.widget.Toast.LENGTH_SHORT).show()
                    }
                    controller.setVisible(layer.id, checked)
                }
            }
        )
    }

    private fun opacitySlider(layer: OverlayLayer, subtitle: TextView): View = SeekBar(context).apply {
        max = OPACITY_STEPS
        progress = (layer.sanitisedOpacity * OPACITY_STEPS).roundToInt()
        contentDescription = "Opacity for ${layer.name}"
        progressTintList = ColorStateList.valueOf(palette.accent)
        thumbTintList = ColorStateList.valueOf(palette.accent)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val opacity = progress.toFloat() / OPACITY_STEPS
                    controller.setOpacity(layer.id, opacity, persistNow = false)
                    subtitle.text = subtitleFor(layer, opacity)
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit

            // Only write to storage once the drag finishes, not per pixel.
            override fun onStopTrackingTouch(bar: SeekBar) {
                controller.setOpacity(
                    layer.id,
                    bar.progress.toFloat() / OPACITY_STEPS,
                    persistNow = true
                )
            }
        })
    }

    /**
     * The drawer's chips: the layer's own tools, then ordering, about, rename and remove. All on
     * one row need more than the 300dp side panel, and pushed the last off the edge of the card.
     */
    private fun controlRow(layer: OverlayLayer): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL

        // Depth layers' other tools (a hidden one's too, though its file is closed).
        if (controller.isDepthLayer(layer) && (onEditContours != null || onFindStructure != null)) {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(6), 0, 0)
                onEditContours?.let { edit ->
                    addView(wideChip(chip("CONTOURS", "Contour lines for ${layer.name}") { edit(layer) }, last = onFindStructure == null))
                }
                onFindStructure?.let { find ->
                    addView(wideChip(chip("STRUCTURE", "Find fishing structure in ${layer.name}") { find(layer) }, last = true))
                }
            })
        }

        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(6), 0, 0)

            // Up and down only when there's somewhere to go: none with one layer, and the top
            // layer's ▲ and the bottom layer's ▼ are dimmed.
            val stack = controller.stackTopFirst
            val index = stack.indexOfFirst { it.id == layer.id }
            val labels = topRowLabels(stack.size, onAbout != null)
            for (label in labels) {
                addTopChip(label, layer, index, stack.size)
            }
        })

        // A chart made on the phone can be shared as a file (its settings are in the row itself).
        if (layer.kind == LayerKind.CHART && onShareChart != null) {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(6), 0, 0)
                addView(wideChip(chip("SHARE", "Share ${layer.name} as a GeoJSON file") { onShareChart.invoke(layer) }, last = true))
            })
        }
    }

    /** One chip of a layer's first row ([topRowLabels]). */
    private fun LinearLayout.addTopChip(label: String, layer: OverlayLayer, index: Int, stackSize: Int) {
        when (label) {
            UP -> addView(chip(UP, "Move ${layer.name} up") { controller.move(layer.id, 1) }.apply { setUsable(index > 0) })
            DOWN -> addView(chip(DOWN, "Move ${layer.name} down") { controller.move(layer.id, -1) }.apply { setUsable(index < stackSize - 1) })
            ABOUT -> addView(chip(ABOUT, "About ${layer.name}") { onAbout?.invoke(layer) }.share())
            RENAME -> addView(chip(RENAME, "Rename ${layer.name}") { renameLayer(layer) }.share())
            REMOVE -> addView(
                chip(REMOVE, "Remove ${layer.name}", destructive = true) {
                    panels.confirm(
                        title = "Remove ${layer.name}?",
                        message = "Remove this layer from the map? Your original file is not deleted.",
                        confirmLabel = "Remove"
                    ) { controller.remove(layer.id) }
                }.share(last = true)
            )
        }
    }

    /** The words share what the arrows leave of the row, so the last one is never cut off, on one line each. */
    private fun TextView.share(last: Boolean = false): TextView = wideChip(this, last).apply {
        maxLines = 1
        setPadding(context.dp(4), paddingTop, context.dp(4), paddingBottom)
    }

    /** A chip that can't do anything right now: dimmed and not tappable. */
    private fun TextView.setUsable(usable: Boolean) {
        isEnabled = usable
        alpha = if (usable) 1f else 0.35f
    }

    /**
     * Gives a layer a name of the user's own. Only the name shown in the app changes: the file
     * keeps its name, so nothing on the phone's storage is touched.
     */
    private fun renameLayer(layer: OverlayLayer) {
        val body = panels.body()
        val input = panels.input {
            setText(layer.name)
            setSingleLine(true)
            selectAll()
            hint = "Layer name"
            filters = arrayOf(android.text.InputFilter.LengthFilter(MAX_NAME_LENGTH))
        }
        panels.addRow(body, input)
        lateinit var dialog: android.app.Dialog
        dialog = panels.showPanel("Rename layer", body, actionLabel = "Save", onAction = {
            val name = input.text.toString().trim()
            if (name.isNotEmpty() && name != layer.name) controller.rename(layer.id, name)
            dialog.dismiss()
        })
        input.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** Stretches a depth-tool chip to share its row equally, for a bigger touch target. */
    private fun wideChip(view: TextView, last: Boolean = false): TextView = view.apply {
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = if (last) 0 else context.dp(5)
        }
    }

    private fun chip(
        label: String,
        description: String,
        destructive: Boolean = false,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 10f
        gravity = Gravity.CENTER
        contentDescription = description
        minWidth = context.dp(38)
        minHeight = context.dp(28)
        setTextColor(if (destructive) palette.destructive else palette.primaryText)
        background = context.roundedBackground(palette.raised, palette.border, 8)
        setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = context.dp(5) }
        setOnClickListener { onClick() }
    }

    private fun subtitleFor(
        layer: OverlayLayer,
        opacityFraction: Float = layer.sanitisedOpacity
    ): String {
        val opacity = formatOpacity(opacityFraction)
        return when (layer.kind) {
            LayerKind.MBTILES -> "MBTiles • $opacity"

            LayerKind.GEOTIFF -> {
                val ramp = layer.ramp
                if (controller.isDepthLayer(layer) && ramp != null) {
                    "Depth GeoTIFF • ${ramp.shallowMetres.roundToInt()} to " +
                        "${ramp.deepMetres.roundToInt()} m • $opacity"
                } else {
                    "Image GeoTIFF • $opacity"
                }
            }

            LayerKind.XYZ -> "Online tiles • $opacity"

            LayerKind.CHART -> "Chart from ${layer.chart?.fromLayerName?.ifBlank { null } ?: "a depth layer"} • $opacity"
        }
    }

    internal companion object {
        const val OPACITY_STEPS = 100
        const val MAX_NAME_LENGTH = 60
        const val UP = "▲"
        const val DOWN = "▼"
        const val MORE = "MORE ▾"
        const val LESS = "LESS ▴"
        const val ABOUT = "ABOUT"
        const val RENAME = "RENAME"
        const val REMOVE = "REMOVE"

        /**
         * The chips on a layer's first row, left to right: up and down when there is more than
         * one layer, then (after a gap) ABOUT when it can be shown, RENAME and REMOVE.
         */
        fun topRowLabels(stackSize: Int, about: Boolean): List<String> = buildList {
            if (stackSize > 1) {
                add(UP)
                add(DOWN)
            }
            if (about) add(ABOUT)
            add(RENAME)
            add(REMOVE)
        }

        fun formatOpacity(fraction: Float): String =
            "${(fraction.coerceIn(0f, 1f) * 100).roundToInt()}%"
    }
}
