package au.opendepth.app.ui

import android.app.Activity
import android.content.SharedPreferences

/**
 * The one agreement that covers the whole app: shown on first launch (and again whenever the
 * wording changes, by [VERSION]), and kept under Settings → Safety and terms. Individual
 * features don't repeat it; only route guidance, man overboard and the no-take zone warning add a line
 * of their own.
 * The same text is on seabathy.com/terms and in SeaBathy Desktop.
 */
object SafetyTerms {
    /** Raise when the wording changes in a way people should agree to again. */
    const val VERSION = 2
    const val URL = "https://seabathy.com/terms"
    private const val KEY = "terms_accepted_version"

    const val SUMMARY = "SeaBathy is not a nautical chart and must not be used for navigation."

    val POINTS = listOf(
        "Depths, tides, forecasts, marine park zones, buoys and names come from free public data. " +
            "They can be wrong, missing or out of date.",
        "Route guidance, alarms and man overboard are aids only. Keep a proper lookout and use official " +
            "charts, notices to mariners and your own judgement.",
        "Alarms, man overboard and zone warnings can fail: if the phone is off or flat, a battery saver " +
            "stops SeaBathy, or there is no GPS.",
        "Marine park zones are a guide: the official zoning map and rules are the law.",
        "Fishing rules, size and bag limits change. Check the fisheries authority for your area.",
        "Many wrecks are protected (Underwater Cultural Heritage Act 2018). Don't disturb them or take anything.",
        "Forecasts can be wrong, and tides are modelled, not measured.",
        "In an emergency, call for help first: VHF channel 16, 000, or your EPIRB.",
        "SeaBathy is free software, given as is, with no warranty, to the extent the law allows. " +
            "Nothing here takes away your rights under the Australian Consumer Law. You use it at your own risk."
    )

    /** "Full terms" as a row that opens the website's terms in the browser. */
    private fun fullTermsRow(context: android.content.Context) = android.widget.TextView(context).apply {
        val palette = AppTheme.palette
        text = "Full terms: seabathy.com/terms ›"
        textSize = 14f
        setTextColor(palette.accent)
        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        minHeight = context.dp(44)
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(8), 0, 0)
        isClickable = true
        isFocusable = true
        contentDescription = "Full terms, opens seabathy.com/terms"
        setOnClickListener {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(URL))
                )
            }.onFailure {
                android.widget.Toast.makeText(context, "Open $URL in a web browser", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    fun accepted(prefs: SharedPreferences) = prefs.getInt(KEY, 0) >= VERSION

    /**
     * Shows the agreement if it hasn't been accepted yet; it can't be dismissed without a choice.
     * [onAgreed] runs after "I agree" closes the card, with the version agreed before (0 on a
     * fresh install): the guided tour starts from there.
     */
    fun showIfNeeded(activity: Activity, prefs: SharedPreferences, onAgreed: ((termsBefore: Int) -> Unit)? = null) {
        if (accepted(prefs) || activity.isFinishing) return
        val card = InfoCard(activity).apply {
            badge = "Before you start"
            title = "Not for navigation"
            subtitle = SUMMARY
            paragraphs += POINTS
            extra = fullTermsRow(activity)
            actions += InfoCard.Action("Close app") { activity.finish() }
            actions += InfoCard.Action("I agree", primary = true) {
                val before = prefs.getInt(KEY, 0)
                prefs.edit().putInt(KEY, VERSION).apply()
                onAgreed?.invoke(before)
            }
        }
        card.show().apply {
            setCancelable(false)
            setCanceledOnTouchOutside(false)
        }
    }

    /** Settings → Safety and terms: the same text, to read again. */
    fun show(context: android.content.Context) {
        InfoCard(context).apply {
            badge = "Safety and terms"
            title = "Not for navigation"
            subtitle = SUMMARY
            paragraphs += POINTS
            extra = fullTermsRow(context)
            actions += InfoCard.Action("OK", primary = true)
        }.show()
    }
}
