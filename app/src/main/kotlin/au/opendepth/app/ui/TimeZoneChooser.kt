package au.opendepth.app.ui

import au.opendepth.app.util.DisplayTime

/**
 * Settings > Tides and sea conditions > Time zone for times shown: this phone's zone, UTC,
 * or a zone picked by region, then city, in the app's usual choice panels.
 */
class TimeZoneChooser(private val panels: PanelDialogs) {

    /** Asks for the zone; [onChosen] gets [DisplayTime.PHONE], [DisplayTime.UTC] or a zone id. */
    fun show(current: String, onChosen: (String) -> Unit) {
        val now = System.currentTimeMillis()
        // "This phone's zone (Australia/Sydney, UTC+11)"
        val phone = DisplayTime.choiceLabel(DisplayTime.PHONE, now).replaceFirst("This phone's", "This phone's zone")
        val selected = when {
            current == DisplayTime.UTC -> 1
            DisplayTime.isZone(current) -> 2
            else -> 0
        }
        panels.showChoicePanel(TITLE, listOf(phone, "UTC", "Choose a zone…"), selected) { i ->
            when (i) {
                0 -> onChosen(DisplayTime.PHONE)
                1 -> onChosen(DisplayTime.UTC)
                else -> pickRegion(current, now, onChosen)
            }
        }
    }

    private fun pickRegion(current: String, now: Long, onChosen: (String) -> Unit) {
        val regions = DisplayTime.REGIONS
        val selected = regions.indexOfFirst { current.startsWith(it.first + "/") }
        panels.showChoicePanel("Choose a region", regions.map { it.second }, selected) { i ->
            val (region, name) = regions[i]
            val zones = DisplayTime.zonesIn(region, now)
            if (zones.isEmpty()) return@showChoicePanel
            panels.showChoicePanel(name, zones.map { it.label }, zones.indexOfFirst { it.id == current }) { j ->
                onChosen(zones[j].id)
            }
        }
    }

    companion object {
        const val TITLE = "Time zone for times shown"
    }
}
