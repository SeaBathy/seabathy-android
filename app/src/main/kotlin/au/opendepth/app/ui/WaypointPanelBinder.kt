package au.opendepth.app.ui

import android.content.Context
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import au.opendepth.app.model.Waypoint
import au.opendepth.app.util.CoordinateFormatter

/**
 * Renders the searchable waypoint list in the side panel.
 *
 * An imported GPX file can hold thousands of marks, and the list is drawn again whenever
 * one changes, so it shows [PAGE_SIZE] at a time with a row that shows more, and a search
 * is drawn once the typing pauses rather than on every letter.
 */
class WaypointPanelBinder(
    private val context: Context,
    private val container: LinearLayout,
    private val waypoints: List<Waypoint>,
    private val onGoTo: (Waypoint) -> Unit,
    private val onEdit: (Waypoint) -> Unit
) {
    private val palette = AppTheme.palette

    fun rebuild() {
        // A search typed before a waypoint changed stays, and the list is drawn for it again.
        val keptQuery = (container.getChildAt(0) as? EditText)?.text?.toString().orEmpty()
        // As many rows as were listed for that search stay listed, so a change far down doesn't jump back to the top.
        val keptShown = (container.tag as? ShownRows)?.takeIf { it.query == keptQuery }?.count ?: 0
        container.removeAllViews()

        val search = searchField()
        if (keptQuery.isNotEmpty()) {
            search.setText(keptQuery)
            search.setSelection(keptQuery.length)
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        var matches = emptyList<Waypoint>()
        var shown = 0
        var drawnQuery = ""
        val more = TextView(context).apply {
            textSize = 12f
            setTextColor(palette.accent)
            gravity = Gravity.CENTER
            minHeight = context.dp(44)
            setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
            isClickable = true
            isFocusable = true
        }

        /** Adds the next page of matches under those shown, and the "show more" row if any are left. */
        fun showMore(page: Int = PAGE_SIZE) {
            list.removeView(more)
            val next = nextShownCount(matches.size, shown, page)
            for (index in shown until next) list.addView(row(matches[index], search))
            shown = next
            container.tag = ShownRows(drawnQuery, shown)
            val left = matches.size - shown
            if (left > 0) {
                more.text = "Show ${minOf(PAGE_SIZE, left)} more ($left not listed yet)"
                list.addView(more)
            }
        }
        more.setOnClickListener { showMore() }

        fun draw(query: String, keep: Int = 0) {
            list.removeAllViews()
            matches = waypointMatches(waypoints, query)
            shown = 0
            drawnQuery = query
            container.tag = ShownRows(query, 0)

            if (matches.isEmpty()) {
                list.addView(
                    TextView(context).apply {
                        text = if (waypoints.isEmpty()) {
                            "No waypoints yet"
                        } else {
                            "No matching waypoints"
                        }
                        textSize = 12f
                        setTextColor(palette.secondaryText)
                        setPadding(
                            context.dp(16),
                            context.dp(12),
                            context.dp(16),
                            context.dp(12)
                        )
                    }
                )
                return
            }

            showMore(maxOf(PAGE_SIZE, keep))
        }

        // Drawn once the typing pauses: each letter only restarts the wait.
        val settled = Runnable {
            if (list.isAttachedToWindow) draw(search.text?.toString().orEmpty())
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(
                value: CharSequence?,
                start: Int,
                count: Int,
                after: Int
            ) = Unit

            override fun onTextChanged(
                value: CharSequence?,
                start: Int,
                before: Int,
                count: Int
            ) {
                list.removeCallbacks(settled)
                list.postDelayed(settled, SEARCH_SETTLE_MS)
            }

            override fun afterTextChanged(value: Editable?) = Unit
        })

        container.addView(
            search,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = context.dp(16)
                marginEnd = context.dp(16)
                topMargin = context.dp(4)
                bottomMargin = context.dp(6)
            }
        )
        container.addView(list)
        draw(keptQuery, keptShown)
    }

    private fun searchField(): EditText = EditText(context).apply {
        hint = "Search waypoints"
        setSingleLine(true)
        applyInputStyle(palette, UiRadius.CONTROL)
        textSize = 13f
        setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        setOnEditorActionListener { view, actionId, _ ->
            val done = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE
            if (done) hideKeyboard(view)
            done
        }
        setOnFocusChangeListener { view, hasFocus ->
            if (!hasFocus) hideKeyboard(view)
        }
    }

    private fun row(waypoint: Waypoint, search: EditText): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16), context.dp(8), context.dp(8), context.dp(8))

            addView(
                View(context).apply {
                    background = context.circleBackground(
                        parseColorOrDefault(
                            waypoint.color,
                            parseColorOrDefault(Waypoint.DEFAULT_COLOR, palette.destructive)
                        )
                    )
                },
                LinearLayout.LayoutParams(context.dp(12), context.dp(12))
            )

            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(context.dp(10), 0, context.dp(8), 0)
                    addView(
                        TextView(context).apply {
                            text = waypoint.name
                            textSize = 13f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(palette.primaryText)
                        }
                    )
                    addView(
                        TextView(context).apply {
                            val description = waypoint.desc.orEmpty().trim()
                            text = description.ifBlank {
                                CoordinateFormatter.format(waypoint.lat, waypoint.lng)
                            }
                            textSize = 10f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(palette.secondaryText)
                        }
                    )
                },
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )

            addView(
                actionChip("GO", "Go to ${waypoint.name}", palette.accent) {
                    hideKeyboard(search)
                    search.clearFocus()
                    onGoTo(waypoint)
                },
                LinearLayout.LayoutParams(context.dp(42), context.dp(30))
                    .apply { marginEnd = context.dp(5) }
            )

            addView(
                actionChip("EDIT", "Edit ${waypoint.name}", palette.primaryText) {
                    onEdit(waypoint)
                },
                LinearLayout.LayoutParams(context.dp(52), context.dp(30))
            )
        }

    private fun actionChip(
        label: String,
        description: String,
        textColor: Int,
        onClick: () -> Unit
    ): TextView = TextView(context).apply {
        text = label
        textSize = 10f
        gravity = Gravity.CENTER
        contentDescription = description
        setTextColor(textColor)
        background = context.roundedBackground(palette.raised, palette.border, 8)
        setOnClickListener { onClick() }
    }

    private fun hideKeyboard(view: View) {
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager
        manager?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    companion object {
        /** How many waypoints are listed at first, and added by each "show more". */
        const val PAGE_SIZE = 50

        /** How long the typing in the search box pauses before the list is drawn for it. */
        private const val SEARCH_SETTLE_MS = 250L
    }
}

/** The waypoints whose name or notes contain [query], in any case, in list order. Pure, unit-tested. */
internal fun waypointMatches(waypoints: List<Waypoint>, query: String): List<Waypoint> =
    waypoints.filter { waypoint ->
        waypoint.name.contains(query, ignoreCase = true) ||
            waypoint.desc.orEmpty().contains(query, ignoreCase = true)
    }

/** How many rows were listed, and for which search, kept on the list's container between rebuilds. */
private data class ShownRows(val query: String, val count: Int)

/** How many of [total] matches are listed after the next "show more", with [shown] listed now. Pure, unit-tested. */
internal fun nextShownCount(total: Int, shown: Int, page: Int = WaypointPanelBinder.PAGE_SIZE): Int =
    minOf(total, shown + page).coerceAtLeast(0)
