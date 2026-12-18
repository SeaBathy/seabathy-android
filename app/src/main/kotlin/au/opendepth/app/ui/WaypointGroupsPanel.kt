package au.opendepth.app.ui

import android.app.Dialog
import au.opendepth.app.data.WaypointGroups
import au.opendepth.app.data.WaypointStore
import au.opendepth.app.model.Waypoint
import au.opendepth.app.settings.AppSettingsRepository

/**
 * Waypoint groups and the list's order: which groups are hidden on the chart, which one the list
 * shows, how it is sorted, and the panels to choose them, rename or remove a group, and pick a
 * waypoint's group. The hidden groups, the order and the last group used are settings (so they
 * are backed up); the group listed lasts until the app is closed.
 */
class WaypointGroupsPanel(
    private val panels: PanelDialogs,
    private val settings: AppSettingsRepository,
    private val store: WaypointStore,
    /** Waypoints or the hidden groups changed: draw, list and save them again. */
    private val onChanged: () -> Unit
) {
    /** The groups left off the chart, the 3D view and the plotter export. */
    var hidden: Set<String> = settings.loadHiddenWaypointGroups()
        private set

    var sort: WaypointSort = WaypointSort.byId(settings.loadWaypointSort())
        private set

    /** Which waypoints the list shows. */
    var listFilter: WaypointGroups.Filter = WaypointGroups.Filter.All
        private set

    /** The group a new waypoint starts in: the one the last was saved in. */
    var lastGroup: String?
        get() = settings.loadLastWaypointGroup()
        set(value) = settings.saveLastWaypointGroup(WaypointGroups.clean(value))

    /** [waypoints] without those in hidden groups. */
    fun visible(waypoints: List<Waypoint>): List<Waypoint> = WaypointGroups.visible(waypoints, hidden)

    fun isHidden(group: String?): Boolean = WaypointGroups.isHidden(group, hidden)

    fun sortLabel(): String = "Sort: ${sort.label}"

    fun filterLabel(): String = when (val filter = listFilter) {
        WaypointGroups.Filter.All -> "Group: All"
        WaypointGroups.Filter.NoGroup -> "Group: None"
        is WaypointGroups.Filter.Named -> "Group: ${filter.name}"
    }

    /** "Group: Reef ▸", "Group: Reef (hidden on chart) ▸" or "Group: None ▸": the row that opens [pickGroup]. */
    fun groupRowLabel(group: String?): String {
        val name = WaypointGroups.clean(group) ?: return "Group: None ▸"
        return if (isHidden(name)) "Group: $name (hidden on chart) ▸" else "Group: $name ▸"
    }

    fun showSort(onChosen: () -> Unit) {
        val choices = WaypointSort.values().toList()
        panels.showChoicePanel("Sort waypoints", choices.map { it.label }, choices.indexOf(sort)) { index ->
            sort = choices[index]
            settings.saveWaypointSort(sort.id)
            onChosen()
        }
    }

    /** All waypoints, each group with its count and whether it is on the chart, and those in none. */
    fun showGroups(onListChanged: () -> Unit) {
        val waypoints = store.all
        val groups = WaypointGroups.groupsOf(waypoints)
        // A hidden group whose waypoints have all gone is forgotten, so a new one of that name shows.
        WaypointGroups.inUse(hidden, groups).takeIf { it.size != hidden.size }?.let { kept ->
            hidden = kept
            settings.saveHiddenWaypointGroups(kept)
        }
        val body = panels.body()
        lateinit var dialog: Dialog
        fun list(filter: WaypointGroups.Filter) {
            listFilter = filter
            dialog.dismiss()
            onListChanged()
        }
        fun listed(filter: WaypointGroups.Filter) = if (listFilter == filter) "Listed now" else ""

        panels.addRow(body, panels.row("All waypoints (${waypoints.size})", listed(WaypointGroups.Filter.All)) {
            list(WaypointGroups.Filter.All)
        })
        for (group in groups) {
            val state = if (isHidden(group.name)) "hidden on chart" else "shown on chart"
            val shownNow = (listFilter as? WaypointGroups.Filter.Named)?.let { WaypointGroups.key(it.name) == WaypointGroups.key(group.name) } == true
            panels.addRow(body, panels.row("${group.name} (${group.count})", if (shownNow) "$state · listed now" else state) {
                dialog.dismiss()
                showGroup(group, onListChanged)
            })
        }
        panels.addRow(body, panels.row("No group (${WaypointGroups.ungroupedCount(waypoints)})", listed(WaypointGroups.Filter.NoGroup)) {
            list(WaypointGroups.Filter.NoGroup)
        })
        body.addView(panels.caption(
            if (groups.isEmpty()) "No groups yet. Choose one with Group when you make or edit a waypoint."
            else "Tap a group to list only it, hide it on the chart, rename or remove it."
        ))
        dialog = panels.showPanel("Waypoint groups", body)
    }

    private fun showGroup(group: WaypointGroups.Group, onListChanged: () -> Unit) {
        val hiddenNow = isHidden(group.name)
        val options = listOf(
            "List only this group",
            if (hiddenNow) "Show on the chart" else "Hide on the chart",
            "Rename group",
            "Remove group (keeps the waypoints)"
        )
        panels.showChoicePanel(group.name, options) { index ->
            when (index) {
                0 -> {
                    listFilter = WaypointGroups.Filter.Named(group.name)
                    onListChanged()
                }
                1 -> setHidden(group.name, !hiddenNow)
                2 -> rename(group.name)
                else -> remove(group)
            }
        }
    }

    private fun setHidden(name: String, hide: Boolean) {
        val rest = WaypointGroups.without(hidden, name)
        hidden = if (hide) rest + (WaypointGroups.clean(name) ?: return) else rest
        settings.saveHiddenWaypointGroups(hidden)
        onChanged()
    }

    private fun rename(name: String) {
        val body = panels.body()
        val input = panels.input {
            setText(name)
            setSingleLine(true)
            hint = "Group name"
            selectAll()
        }
        panels.addRow(body, input)
        body.addView(panels.caption("Every waypoint in the group moves to the new name. A name already used joins the two groups."))
        lateinit var dialog: Dialog
        dialog = panels.showPanel("Rename group", body, actionLabel = "Save", onAction = {
            val typed = WaypointGroups.clean(input.text.toString())
            if (typed == null) {
                input.error = "Enter a name"
                return@showPanel
            }
            dialog.dismiss()
            val fromKey = WaypointGroups.key(name)
            val joining = WaypointGroups.key(typed) != fromKey &&
                store.all.any { WaypointGroups.key(it.group) == WaypointGroups.key(typed) }
            WaypointGroups.renameGroup(store.all, name, typed, System.currentTimeMillis())
            val renamed = WaypointGroups.canonical(store.all, typed) ?: typed
            // Joining a group takes that group's place on the chart; a new name keeps this one's.
            hidden = if (joining) WaypointGroups.without(hidden, name) else WaypointGroups.renamedIn(hidden, name, renamed)
            settings.saveHiddenWaypointGroups(hidden)
            if ((listFilter as? WaypointGroups.Filter.Named)?.let { WaypointGroups.key(it.name) } == fromKey) {
                listFilter = WaypointGroups.Filter.Named(renamed)
            }
            if (WaypointGroups.key(lastGroup) == fromKey) lastGroup = renamed
            onChanged()
        })
        input.requestFocus()
    }

    private fun remove(group: WaypointGroups.Group) {
        val waypoints = if (group.count == 1) "Its waypoint stays" else "Its ${group.count} waypoints stay"
        panels.confirm(
            title = "Remove group ${group.name}?",
            message = "$waypoints, in no group.",
            confirmLabel = "Remove"
        ) {
            val key = WaypointGroups.key(group.name)
            WaypointGroups.clearGroup(store.all, group.name, System.currentTimeMillis())
            hidden = WaypointGroups.without(hidden, group.name)
            settings.saveHiddenWaypointGroups(hidden)
            if ((listFilter as? WaypointGroups.Filter.Named)?.let { WaypointGroups.key(it.name) } == key) {
                listFilter = WaypointGroups.Filter.All
            }
            if (WaypointGroups.key(lastGroup) == key) lastGroup = null
            onChanged()
        }
    }

    /**
     * Asks which group a waypoint goes in: one in use, none, or a new one typed in. [onPicked]
     * gets the group's name (the spelling in use when it exists), or null for none.
     */
    fun pickGroup(current: String?, onPicked: (String?) -> Unit) {
        val currentKey = WaypointGroups.key(current)
        val names = WaypointGroups.groupsOf(store.all).map { it.name }.toMutableList()
        // A new group chosen but not saved yet is offered too.
        if (currentKey != null && names.none { WaypointGroups.key(it) == currentKey }) names.add(0, WaypointGroups.clean(current)!!)
        val labels = names + listOf("No group", "New group…")
        val selected = if (currentKey == null) names.size else names.indexOfFirst { WaypointGroups.key(it) == currentKey }
        panels.showChoicePanel("Group", labels, selected) { index ->
            when {
                index < names.size -> onPicked(names[index])
                index == names.size -> onPicked(null)
                else -> newGroup(onPicked)
            }
        }
    }

    private fun newGroup(onPicked: (String?) -> Unit) {
        val body = panels.body()
        val input = panels.input {
            setSingleLine(true)
            hint = "Group name, like Reef or Ramps"
        }
        panels.addRow(body, input)
        lateinit var dialog: Dialog
        dialog = panels.showPanel("New group", body, actionLabel = "Save", onAction = {
            val name = WaypointGroups.canonical(store.all, input.text.toString())
            if (name == null) {
                input.error = "Enter a name"
            } else {
                dialog.dismiss()
                onPicked(name)
            }
        })
        input.requestFocus()
    }
}
