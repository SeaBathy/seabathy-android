package au.opendepth.app

import au.opendepth.app.nav.DepthUnit
import java.util.Locale

/** The note on a waypoint dropped in the 3D view. Pure, unit-tested. */
object Terrain3DNote {
    /**
     * [levelM] is the seabed level tapped, in metres: negative below datum, positive above it
     * (a drying bank or reef top), as the 3D view reads it out. Written in the chosen [unit].
     */
    fun describe(levelM: Double, unit: DepthUnit): String {
        if (levelM.isNaN() || levelM.isInfinite()) return "Marked in 3D"
        val amount = String.format(Locale.US, "%.1f", kotlin.math.abs(levelM) * unit.perMetre)
        return when {
            amount == "0.0" -> "At datum (marked in 3D)"
            levelM < 0 -> "Depth $amount ${unit.label} (marked in 3D)"
            else -> "Dries $amount ${unit.label} above datum (marked in 3D)"
        }
    }
}
