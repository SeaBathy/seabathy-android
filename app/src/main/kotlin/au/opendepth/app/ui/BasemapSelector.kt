package au.opendepth.app.ui

import android.content.Context
import au.opendepth.app.map.MapStyleCoordinator
import au.opendepth.app.settings.BasemapType

/** Drives the basemap spinner at the foot of the layers panel. */
class BasemapSelector(
    private val context: Context,
    private val views: MainViews,
    private val styleCoordinator: MapStyleCoordinator,
    private val customBasemapDialog: CustomBasemapDialog
) {
    fun bind() {
        views.basemapSpinner.adapter =
            PaletteSpinnerAdapter(context, OPTIONS.map { it.second })
        sync()

        // Picks only: sync()'s setSelection(index, false) also fires a posted
        // onItemSelected, which opened the Custom panel unasked.
        views.basemapSpinner.onUserPick = { position ->
            val selected = OPTIONS[position].first

            // Always opens the picker, even if a custom basemap is
            // already configured, so it can also be used to switch
            // between presets or edit the saved link.
            if (selected == BasemapType.CUSTOM) {
                openCustomBasemapPicker()
            } else if (selected != styleCoordinator.currentType) {
                styleCoordinator.rebuild(selected)
            }
        }
    }

    /** Puts the spinner back in step with the coordinator's current basemap. */
    fun sync() {
        val index = OPTIONS
            .indexOfFirst { it.first == styleCoordinator.currentType }
            .coerceAtLeast(0)
        views.basemapSpinner.setSelection(index, false)
    }

    private fun openCustomBasemapPicker() {
        customBasemapDialog.show(
            CustomBasemapDialog.Callbacks(
                onPresetChosen = { preset ->
                    styleCoordinator.saveCustomBasemap(preset.urlTemplate, preset.attribution)
                    styleCoordinator.rebuild(BasemapType.CUSTOM)
                    sync()
                },
                onCustomLinkChosen = { name, url, attribution ->
                    styleCoordinator.saveAndUseOwn(name, url, attribution)
                    sync()
                },
                onSavedChosen = { map ->
                    styleCoordinator.useSaved(map)
                    sync()
                },
                onSavedDeleted = { map ->
                    styleCoordinator.deleteSaved(map)
                    sync()
                    // Back to the panel, with the list as it is now.
                    openCustomBasemapPicker()
                }
            ),
            saved = styleCoordinator.savedBasemaps,
            inUseUrl = styleCoordinator.savedInUse?.url,
            onDismissed = { sync() }
        )
    }

    private companion object {
        /** Basemap key paired with its spinner label. */
        val OPTIONS = listOf(
            BasemapType.DARK to "Dark",
            BasemapType.OSM to "OpenStreetMap",
            BasemapType.CUSTOM to "Custom",
            BasemapType.NONE to "None"
        )
    }
}
