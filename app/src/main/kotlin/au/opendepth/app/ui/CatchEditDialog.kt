package au.opendepth.app.ui

import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import au.opendepth.app.R
import au.opendepth.app.fishing.CatchRecords
import au.opendepth.app.model.Catch
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.util.CoordinateFormatter
import au.opendepth.app.util.DisplayTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

/**
 * Edits a catch: species (with the ones named lately a tap away), pelagic or demersal, kept or
 * released, notes, when and where it was caught, and its photo; and shows what the sea, tide,
 * moon and depth were then. Built like [WaypointEditDialog]: the fields scroll, the Delete, Jump
 * and Save buttons stay in view.
 */
class CatchEditDialog(
    private val context: Context,
    private val panels: PanelDialogs,
    private val coordinateEditor: CoordinateEditorDialog,
    /** Where photos are kept. */
    private val photosDir: File
) {
    private val palette = AppTheme.palette

    /** What the editor does with a catch; the catch log saves, draws and reads again. */
    class Actions(
        val units: () -> NavUnits,
        val recentSpecies: () -> List<String>,
        /** True while the record is being read for the catch's time and place. */
        val isReading: (Catch) -> Boolean,
        /** Species, kind, kept, notes or photo changed. */
        val onChanged: (Catch) -> Unit,
        /** Its time or place changed from [fromLat]/[fromLng] at [fromMillis]: the record is read again. */
        val onMoved: (c: Catch, fromLat: Double, fromLng: Double, fromMillis: Long) -> Unit,
        val onJumpTo: (Catch) -> Unit,
        val onDelete: (Catch) -> Unit,
        val onAddPhoto: (Catch) -> Unit,
        val onSeaAndTide: (Catch) -> Unit
    )

    /** The editor on screen: its record is shown again once read ([recordChanged]). */
    class Handle internal constructor(val catchId: String, private val dialog: Dialog, private val refresh: () -> Unit) {
        val isShowing: Boolean get() = dialog.isShowing
        fun recordChanged() {
            if (dialog.isShowing) refresh()
        }
        fun dismiss() = dialog.dismiss()
    }

    fun show(c: Catch, actions: Actions): Handle {
        val dialog = Dialog(context, R.style.Theme_SeaBathy_Dialog).apply {
            setCancelable(true)
            setCanceledOnTouchOutside(false)
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(context.dp(ROOT_PADDING_DP), context.dp(ROOT_PADDING_DP), context.dp(ROOT_PADDING_DP), context.dp(ROOT_PADDING_DP))
        }
        val frame = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = context.roundedBackground(palette.panel, palette.border, UiRadius.CARD)
            setPadding(context.dp(CARD_PADDING_DP), context.dp(16), context.dp(CARD_PADDING_DP), context.dp(16))
        }
        root.addView(frame)
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        frame.addView(
            ScrollView(context).apply {
                isFillViewport = false
                addView(card, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        card.addView(TextView(context).apply {
            text = "Catch"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.primaryText)
        })

        // Where and when: tap either to change it; the record is read again for the new one.
        val place = panels.caption("", topPaddingDp = 6)
        card.addView(place)
        val coordinates = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(palette.accent)
            setPadding(0, 0, 0, context.dp(10))
        }
        card.addView(coordinates)
        val time = rowText()
        card.addView(time, rowParams(0))
        fun showWhereAndWhen() {
            place.text = CatchRecords.placeWords(c.at)
            coordinates.text = "${CoordinateFormatter.format(c.lat, c.lng)}   •   EDIT POSITION"
            time.text = "Caught ${stamp(c.takenMillis)}"
            time.contentDescription = "Caught ${stamp(c.takenMillis)}. Change the time"
        }
        showWhereAndWhen()
        coordinates.setOnClickListener {
            coordinateEditor.show(title = "Catch position", initialLat = c.lat, initialLng = c.lng, positiveLabel = "Save") { lat, lng ->
                if (lat == c.lat && lng == c.lng) return@show
                val fromLat = c.lat
                val fromLng = c.lng
                c.lat = lat
                c.lng = lng
                c.at = Catch.AT_TYPED
                c.updated = System.currentTimeMillis()
                showWhereAndWhen()
                actions.onMoved(c, fromLat, fromLng, c.takenMillis)
            }
        }
        time.setOnClickListener {
            pickTime(c.takenMillis) { picked ->
                if (picked == c.takenMillis) return@pickTime
                val fromMillis = c.takenMillis
                c.takenMillis = picked
                c.updated = System.currentTimeMillis()
                showWhereAndWhen()
                actions.onMoved(c, c.lat, c.lng, fromMillis)
            }
        }

        // Species, with the ones named lately to tap.
        val species = panels.input {
            setText(c.species)
            hint = "Species"
            setSingleLine(true)
        }
        card.addView(species, rowParams(14))
        val recent = actions.recentSpecies()
        if (recent.isNotEmpty()) {
            val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (name in recent) {
                strip.addView(Button(context).apply {
                    text = name
                    textSize = 13f
                    applySecondaryStyle(palette)
                    minHeight = context.dp(36)
                    minimumHeight = context.dp(36)
                    setPadding(context.dp(12), 0, context.dp(12), 0)
                    contentDescription = "Species $name"
                    setOnClickListener {
                        species.setText(name)
                        species.setSelection(name.length)
                    }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(36)).apply { marginEnd = context.dp(6) })
            }
            card.addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            }, rowParams(8))
        }

        var kind = c.kind
        card.addView(choiceRow(listOf("Pelagic", "Demersal", "Not set"), when (kind) {
            Catch.PELAGIC -> 0
            Catch.DEMERSAL -> 1
            else -> 2
        }) { picked -> kind = when (picked) { 0 -> Catch.PELAGIC; 1 -> Catch.DEMERSAL; else -> null } }, rowParams(12))
        var kept = c.kept
        card.addView(choiceRow(listOf("Kept", "Released", "Not set"), when (kept) {
            true -> 0
            false -> 1
            null -> 2
        }) { picked -> kept = when (picked) { 0 -> true; 1 -> false; else -> null } }, rowParams(8))

        val notes = panels.input {
            setText(c.notes.orEmpty())
            hint = "Notes"
            minLines = 2
            maxLines = 4
        }
        card.addView(notes, rowParams(12))

        /** Keeps what was typed and chosen. */
        fun applyEdits() {
            val name = species.text.toString().trim()
            val note = notes.text.toString().trim().takeIf { it.isNotEmpty() }
            val changed = name != c.species || kind != c.kind || kept != c.kept || note != c.notes
            if (!changed) return
            c.species = name
            c.kind = kind
            c.kept = kept
            c.notes = note
            c.updated = System.currentTimeMillis()
            actions.onChanged(c)
        }

        // The photo.
        val photoScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        card.addView(panels.sectionHeader("PHOTO"))
        c.photo?.let { name ->
            val thumb = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "Photo of the catch"
                setBackgroundColor(palette.surface)
                setOnClickListener { showPhoto(c, name, actions) { dialog.dismiss() } }
            }
            card.addView(thumb, LinearLayout.LayoutParams(context.dp(THUMB_DP), context.dp(THUMB_DP)))
            val px = context.dp(THUMB_DP)
            photoScope.launch { thumb.setImageBitmap(withContext(Dispatchers.IO) { decode(waypointPhotoFile(photosDir, name), px) }) }
        }
        card.addView(Button(context).apply {
            text = if (c.photo == null) "Take a photo" else "Take a new photo"
            applySecondaryStyle(palette)
            contentDescription = if (c.photo == null) "Take a photo of the catch" else "Take a new photo of the catch, in place of this one"
            setOnClickListener {
                applyEdits()
                dialog.dismiss()
                actions.onAddPhoto(c)
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(8) })

        // What the sea was doing.
        card.addView(panels.sectionHeader("WHEN CAUGHT"))
        val record = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        card.addView(record)
        fun showRecord() {
            record.removeAllViews()
            if (actions.isReading(c)) {
                record.addView(panels.caption("Reading the sea, tide and depth saved on the phone…", topPaddingDp = 0))
                return
            }
            val lines = c.conditions + CatchRecords.lines(c.record, NavFormat(actions.units()))
            record.addView(TextView(context).apply {
                text = if (lines.isEmpty()) "Nothing was saved here for that time." else lines.joinToString("\n")
                textSize = 14f
                setTextColor(palette.primaryText)
                setLineSpacing(context.dpF(3f), 1f)
            })
            val credits = CatchRecords.credits(c.record)
            if (credits.isNotEmpty()) record.addView(panels.caption(credits.joinToString("\n") + "\nA guide only, not for navigation.", topPaddingDp = 8))
        }
        showRecord()
        card.addView(Button(context).apply {
            text = "Sea and tide here"
            applySecondaryStyle(palette)
            contentDescription = "Sea and tide here: a graph of the wind, current, waves, sea temperature and tide where this catch was"
            setOnClickListener { actions.onSeaAndTide(c) }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(8) })

        // Delete, Jump and Save.
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(18), 0, 0)
        }
        buttonRow.addView(Button(context).apply {
            text = "Delete"
            isAllCaps = false
            setTextColor(palette.destructive)
            background = ColorDrawable(Color.TRANSPARENT)
            setOnClickListener {
                panels.confirm(
                    title = "Delete this catch?",
                    message = if (c.photo != null) "Its photo goes too." else null,
                    confirmLabel = "Delete"
                ) {
                    dialog.dismiss()
                    actions.onDelete(c)
                }
            }
        })
        buttonRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        buttonRow.addView(Button(context).apply {
            text = "Jump"
            applySecondaryStyle(palette)
            setOnClickListener {
                applyEdits()
                dialog.dismiss()
                actions.onJumpTo(c)
            }
        }, spacedParams())
        buttonRow.addView(Button(context).apply {
            text = "Save"
            applyPrimaryStyle(palette)
            setOnClickListener {
                applyEdits()
                dialog.dismiss()
            }
        }, spacedParams())
        frame.addView(buttonRow)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply {
                gravity = Gravity.CENTER
                dimAmount = DIM_AMOUNT
            }
            decorView.setBackgroundColor(Color.TRANSPARENT)
        }
        dialog.setOnShowListener {
            dialog.fitToScreen { window ->
                window.setLayout((context.resources.displayMetrics.widthPixels * WIDTH_FRACTION).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        }
        dialog.setOnDismissListener { photoScope.cancel() }
        dialog.show()
        return Handle(c.id, dialog) { showRecord() }
    }

    /** The photo full width, with a way to remove it. */
    private fun showPhoto(c: Catch, name: String, actions: Actions, closeEditor: () -> Unit) {
        val body = panels.body()
        val image = ImageView(context).apply {
            adjustViewBounds = true
            contentDescription = "Photo of the catch"
        }
        body.addView(image, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        lateinit var view: Dialog
        panels.addRow(body, panels.row("Remove this photo", destructive = true) {
            panels.confirm("Remove this photo?", confirmLabel = "Remove") {
                if (c.photo == name) {
                    c.photo = null
                    c.updated = System.currentTimeMillis()
                    actions.onChanged(c)
                    // The file goes once nothing points at it, off the screen's thread.
                    val file = waypointPhotoFile(photosDir, name)
                    if (file != null) Thread { file.delete() }.start()
                }
                view.dismiss()
                closeEditor()
            }
        })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        view = panels.showPanel(c.title, body, onDismiss = { scope.cancel() })
        val px = context.resources.displayMetrics.widthPixels
        scope.launch { image.setImageBitmap(withContext(Dispatchers.IO) { decode(waypointPhotoFile(photosDir, name), px) }) }
    }

    /** A date, then a time, in the zone times are shown in; never later than now. */
    private fun pickTime(current: Long, onPicked: (Long) -> Unit) {
        val zone = DisplayTime.timeZone
        val cal = Calendar.getInstance(zone).apply { timeInMillis = current }
        DatePickerDialog(
            context,
            android.R.style.Theme_DeviceDefault_Dialog_Alert,
            { _, y, m, d ->
                TimePickerDialog(
                    context,
                    android.R.style.Theme_DeviceDefault_Dialog_Alert,
                    { _, hour, minute ->
                        val picked = Calendar.getInstance(zone).apply {
                            set(y, m, d, hour, minute, 0)
                            set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        onPicked(picked.coerceAtMost(System.currentTimeMillis()))
                    },
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true
                ).show()
            },
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    /** Three buttons side by side, the chosen one filled, as the tide screen's day buttons. */
    private fun choiceRow(labels: List<String>, selected: Int, onPick: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val buttons = mutableListOf<Button>()
        fun paint(chosen: Int) = buttons.forEachIndexed { i, b ->
            if (i == chosen) b.applyPrimaryStyle(palette) else b.applySecondaryStyle(palette)
            b.isSelected = i == chosen
            b.minHeight = context.dp(40)
            b.minimumHeight = context.dp(40)
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(context.dp(4), 0, context.dp(4), 0)
        }
        labels.forEachIndexed { i, label ->
            val b = Button(context).apply {
                text = label
                textSize = 14f
                setOnClickListener {
                    paint(i)
                    onPick(i)
                }
            }
            buttons += b
            row.addView(b, LinearLayout.LayoutParams(0, context.dp(40), 1f).apply { if (i > 0) marginStart = context.dp(6) })
        }
        paint(selected)
        return row
    }

    /** A tappable line in the row style ("Caught Tue 12 Dec 2026, 05:41"). */
    private fun rowText() = TextView(context).apply {
        textSize = 13f
        setTextColor(palette.primaryText)
        background = context.roundedBackground(palette.raised, palette.border, UiRadius.ROW)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = context.dp(44)
        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
        isClickable = true
        isFocusable = true
    }

    private fun rowParams(topDp: Int) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        topMargin = context.dp(topDp)
    }

    private fun spacedParams() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        marginStart = context.dp(8)
    }

    /** A JPEG scaled down to about [px] across, or null if it can't be read. */
    private fun decode(file: File?, px: Int): android.graphics.Bitmap? = if (file == null) null else runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    private companion object {
        const val DIM_AMOUNT = 0.72f
        const val WIDTH_FRACTION = 0.96f
        const val THUMB_DP = 72
        const val ROOT_PADDING_DP = 12
        const val CARD_PADDING_DP = 20

        /** "Tue 12 Dec 2026, 05:41", with the zone when it isn't the phone's. */
        fun stamp(millis: Long): String =
            DisplayTime.format("EEE d MMM yyyy, HH:mm", millis) + (DisplayTime.tag(millis)?.let { " $it" }.orEmpty())
    }
}
