package au.opendepth.app.nav

/**
 * Free names for waypoints added many at a time (a GPX or KML import), the same ones
 * [au.opendepth.app.data.WaypointStore] would give one by one: the name itself, else
 * "Name (2)", "Name (3)"…, and "WPT n" for a waypoint without one. Names are told apart
 * ignoring case, as [au.opendepth.app.data.WaypointStore.isNameTaken] does.
 *
 * Each name is looked up in a set, and the numbers carry on from the last one given, so a
 * file of thousands of marks all called "Mark" (or with no names) takes no time. Before,
 * every number tried meant reading through the whole waypoint list on the main thread,
 * long enough for Android to report the app as not responding.
 */
class WaypointNames(existing: Iterable<String>) {

    private val taken = HashSet<String>()
    /** The next number to try after each name (by [key]), so it doesn't start again from 2. */
    private val nextNumber = HashMap<String, Int>()
    private var nextDefault = 1

    init {
        existing.forEach { taken += key(it) }
    }

    /** The first free "WPT n" (not yet taken: [unique] takes it). */
    fun nextDefaultName(): String {
        while (key("WPT $nextDefault") in taken) nextDefault++
        return "WPT $nextDefault"
    }

    /** [base], or [base] with the first free number after it; taken from now on. */
    fun unique(base: String): String {
        val baseKey = key(base)
        val name = if (baseKey !in taken) base else {
            var n = nextNumber[baseKey] ?: 2
            while (key("$base ($n)") in taken) n++
            nextNumber[baseKey] = n + 1
            "$base ($n)"
        }
        taken += key(name)
        return name
    }

    companion object {
        /**
         * The same text for names that are equal ignoring case, as String.equals(ignoreCase)
         * tells them apart: letter by letter, upper-cased and then lower-cased.
         */
        fun key(name: String): String {
            val text = StringBuilder(name.length)
            name.forEach { text.append(it.uppercaseChar().lowercaseChar()) }
            return text.toString()
        }
    }
}
