package au.opendepth.app.tides

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.cos

/**
 * The nearest named place to a spot, from the built-in list (GeoNames, CC BY 4.0), to suggest a
 * name for a new tide spot. Works offline and sends nothing anywhere. The list is built by
 * tools/build_place_names.py: towns, suburbs, bays, reefs, islands, points and the like in
 * Australia and New Zealand, and towns of 1,000 people or more elsewhere.
 */
object PlaceNames {
    const val ASSET = "placenames/placenames.bin"
    const val CREDIT = "Suggested name from GeoNames (CC BY 4.0)"

    /** Further than this from every named place, no name is suggested. */
    const val MAX_KM = 20.0

    private const val MAGIC = 0x5342504E // "SBPN"

    /** The name of the place nearest [lat]/[lng] within [maxKm], or null. Reads [input] and closes it. */
    fun nearest(input: InputStream, lat: Double, lng: Double, maxKm: Double = MAX_KM): String? {
        if (!lat.isFinite() || !lng.isFinite()) return null
        DataInputStream(BufferedInputStream(input, 1 shl 16)).use { d ->
            try {
                if (d.readInt() != MAGIC || d.readInt() != 1) return null
                val count = d.readInt()
                val band = maxKm / 110.0 // degrees of latitude
                val kmPerLngDegree = 111.32 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
                val buf = ByteArray(255)
                var best: String? = null
                var bestKm2 = maxKm * maxKm
                for (i in 0 until count) {
                    val pLat = d.readInt() / 1e4
                    val pLng = d.readInt() / 1e4
                    val len = d.readUnsignedByte()
                    d.readFully(buf, 0, len)
                    if (pLat > lat + band) break // sorted by latitude: none nearer from here on
                    if (pLat < lat - band) continue
                    var dLng = abs(pLng - lng)
                    if (dLng > 180) dLng = 360 - dLng // across the 180° line
                    val dx = dLng * kmPerLngDegree
                    val dy = (pLat - lat) * 110.57
                    val km2 = dx * dx + dy * dy
                    if (km2 < bestKm2) {
                        bestKm2 = km2
                        best = String(buf, 0, len, Charsets.UTF_8)
                    }
                }
                return best
            } catch (_: EOFException) {
                return null
            }
        }
    }
}
