package au.opendepth.app.map

import au.opendepth.app.model.ChartColours
import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import au.opendepth.app.model.OverlayLayer
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import java.net.URI

/**
 * Draws a chart layer ([au.opendepth.app.model.LayerKind.CHART]) from the
 * GeoJSON file [ChartBuilder] wrote: the coloured water, the contour lines
 * (fine, bold and the safety contour), the depths along them and the
 * soundings. MapLibre reads the file itself, so the chart takes no room in
 * the app's own memory, hidden or shown.
 *
 * All of a chart's map layers go in its place in the stack, its colour
 * areas ([MapLayerIds.layerFor]) lowest, so like every overlay it is above
 * the basemap and below the route, the boat, waypoints and the fishing
 * marks. Main thread only.
 */
object ChartLayers {

    /** The zoom fine lines (and their colour steps) appear from, or null for always. */
    fun fineZoom(fineLines: ChartFineLines): Float? = when (fineLines) {
        ChartFineLines.ALWAYS -> null
        ChartFineLines.MEDIUM -> 12f
        ChartFineLines.CLOSE -> 14f
    }

    fun attach(style: Style, layer: OverlayLayer, below: String) {
        val spec = (layer.chart?.spec ?: ChartSpec()).normalised()
        val id = layer.id
        val sourceId = MapLayerIds.sourceFor(id)
        style.addSource(GeoJsonSource(sourceId, URI("file://" + layer.source)))
        val fine = fineZoom(spec.fineLines)
        val colours = ChartLevels.styleColours(spec.colours)
        val dusk = spec.colours == ChartColours.PAPER_DUSK
        val opacity = layer.sanitisedOpacity

        fun add(mapLayer: Layer) = style.addLayerBelow(mapLayer, below)

        // Areas drawn at every zoom, then (for fine lines that wait) the sets for zoomed out and zoomed in.
        add(FillLayer(MapLayerIds.layerFor(id), sourceId).withFilter(area(ChartBuilder.ALL_ZOOMS)).withProperties(*fill(opacity)))
        add(
            FillLayer(MapLayerIds.chartFillOutFor(id), sourceId).withFilter(area(ChartBuilder.ZOOMED_OUT)).withProperties(*fill(opacity))
                .apply { if (fine != null) maxZoom = fine }
        )
        add(
            FillLayer(MapLayerIds.chartFillInFor(id), sourceId).withFilter(area(ChartBuilder.ZOOMED_IN)).withProperties(*fill(opacity))
                .apply { if (fine != null) minZoom = fine }
        )

        add(
            LineLayer(MapLayerIds.chartFineLineFor(id), sourceId)
                .withFilter(Expression.all(isKind("l"), flag("f", true), flag("s", false)))
                .withProperties(
                    PropertyFactory.lineColor(ChartLevels.hex(colours.fineLine)),
                    PropertyFactory.lineWidth(0.7f),
                    PropertyFactory.lineOpacity(opacity),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                )
                .apply { if (fine != null) minZoom = fine }
        )
        add(
            LineLayer(MapLayerIds.chartLineFor(id), sourceId)
                .withFilter(Expression.all(isKind("l"), flag("f", false), flag("s", false)))
                .withProperties(
                    PropertyFactory.lineColor(
                        Expression.switchCase(
                            flag("b", true), Expression.literal(ChartLevels.hex(colours.boldLine)),
                            Expression.literal(ChartLevels.hex(colours.fineLine))
                        )
                    ),
                    PropertyFactory.lineWidth(Expression.switchCase(flag("b", true), Expression.literal(1.1f), Expression.literal(0.7f))),
                    PropertyFactory.lineOpacity(opacity),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                )
        )
        add(
            LineLayer(MapLayerIds.chartSafetyFor(id), sourceId)
                .withFilter(Expression.all(isKind("l"), flag("s", true)))
                .withProperties(
                    PropertyFactory.lineColor(if (dusk) "#D8D8D8" else ChartLevels.hex(ChartLevels.SAFETY_LINE)),
                    PropertyFactory.lineWidth(2.4f),
                    PropertyFactory.lineOpacity(opacity),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
                )
        )
        if (spec.labels) {
            add(label(style, MapLayerIds.chartLabelFor(id), sourceId, fineOnes = false, dusk, opacity))
            add(label(style, MapLayerIds.chartFineLabelFor(id), sourceId, fineOnes = true, dusk, opacity).apply { if (fine != null) minZoom = fine })
        }
        if (spec.soundings) {
            add(
                SymbolLayer(MapLayerIds.chartSoundingFor(id), sourceId)
                    .withFilter(isKind("s"))
                    .withProperties(
                        PropertyFactory.textField(Expression.get("t")),
                        PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                        PropertyFactory.textSize(10f),
                        // Sparse when zoomed out, as on a small-scale chart; closer together zoomed in.
                        PropertyFactory.textPadding(
                            Expression.interpolate(
                                Expression.linear(), Expression.zoom(),
                                Expression.stop(12, 22f), Expression.stop(15, 8f), Expression.stop(17, 2f)
                            )
                        ),
                        // Where they crowd, the shallowest are kept.
                        PropertyFactory.symbolSortKey(Expression.get("d")),
                        PropertyFactory.textColor(if (dusk) "#E6E6E6" else "#333333"),
                        PropertyFactory.textHaloColor(if (dusk) "#202020" else "#FFFFFF"),
                        PropertyFactory.textHaloWidth(1f),
                        PropertyFactory.textOpacity(opacity)
                    )
            )
        }
    }

    /** Takes all of a chart's map layers and its source off [style]; nothing to do for a layer with none. */
    fun detach(style: Style, id: String) {
        MapLayerIds.chartExtrasFor(id).forEach { runCatching { style.removeLayer(it) } }
    }

    /** The chart follows its layer's opacity. */
    fun applyPaint(style: Style, layer: OverlayLayer) {
        val id = layer.id
        val opacity = layer.sanitisedOpacity
        listOf(MapLayerIds.layerFor(id), MapLayerIds.chartFillOutFor(id), MapLayerIds.chartFillInFor(id)).forEach {
            (style.getLayer(it) as? FillLayer)?.setProperties(PropertyFactory.fillOpacity(opacity))
        }
        listOf(MapLayerIds.chartFineLineFor(id), MapLayerIds.chartLineFor(id), MapLayerIds.chartSafetyFor(id)).forEach {
            (style.getLayer(it) as? LineLayer)?.setProperties(PropertyFactory.lineOpacity(opacity))
        }
        listOf(MapLayerIds.chartLabelFor(id), MapLayerIds.chartFineLabelFor(id), MapLayerIds.chartSoundingFor(id)).forEach {
            (style.getLayer(it) as? SymbolLayer)?.setProperties(PropertyFactory.textOpacity(opacity))
        }
    }

    private fun fill(opacity: Float) = arrayOf(
        PropertyFactory.fillColor(Expression.get("c")),
        PropertyFactory.fillOpacity(opacity)
    )

    private fun label(style: Style, id: String, sourceId: String, fineOnes: Boolean, dusk: Boolean, opacity: Float): SymbolLayer =
        SymbolLayer(id, sourceId)
            // The 0 line is the water's edge: a "0" every few millimetres along the shore says nothing.
            .withFilter(Expression.all(isKind("l"), flag("f", fineOnes), Expression.neq(Expression.get("d"), Expression.literal(0))))
            .withProperties(
                PropertyFactory.symbolPlacement(Property.SYMBOL_PLACEMENT_LINE),
                PropertyFactory.symbolSpacing(320f),
                PropertyFactory.textField(Expression.get("t")),
                PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                PropertyFactory.textSize(10.5f),
                PropertyFactory.textPadding(3f),
                PropertyFactory.textColor(if (dusk) "#E6E6E6" else "#333333"),
                PropertyFactory.textHaloColor(if (dusk) "#202020" else "#FFFFFF"),
                PropertyFactory.textHaloWidth(1.2f),
                PropertyFactory.textKeepUpright(true),
                PropertyFactory.textMaxAngle(30f),
                PropertyFactory.textOpacity(opacity)
            )

    private fun isKind(kind: String): Expression = Expression.eq(Expression.get("k"), Expression.literal(kind))

    private fun flag(name: String, value: Boolean): Expression = Expression.eq(Expression.get(name), Expression.literal(value))

    private fun area(zoom: Int): Expression =
        Expression.all(isKind("a"), Expression.eq(Expression.get("z"), Expression.literal(zoom)))
}
