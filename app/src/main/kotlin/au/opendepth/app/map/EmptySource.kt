package au.opendepth.app.map

import org.maplibre.android.style.sources.GeoJsonSource
import java.net.URI

/**
 * A source with nothing in it yet that can be pointed at a bundled file at any time (`setUri`).
 *
 * It starts on a bundled empty file, never on empty GeoJSON text: the map engine hands text over
 * a moment later but takes an address at once, so empty text given here landed after the address
 * and stopped the real file loading. The marine zones, ramps, names and buoys then never drew.
 */
internal fun emptySource(id: String): GeoJsonSource = GeoJsonSource(id, URI("asset://empty.geojson"))
