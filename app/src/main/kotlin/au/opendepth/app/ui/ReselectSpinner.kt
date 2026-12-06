package au.opendepth.app.ui

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatSpinner

/**
 * A spinner that reports picks from its list through [onUserPick], including
 * picking the item already shown (a plain spinner stays quiet then, so
 * "Custom" could not open the custom map panel while a custom map was in use).
 *
 * Only the one-argument setSelection is a pick from the list (both the
 * dropdown and the dialog popup call it). Code that puts the spinner back in
 * step uses setSelection(position, animate), which does not reach
 * [onUserPick]. It still fires a posted onItemSelected, as do layout and
 * accessibility, so a listener there must not act on picks.
 */
class ReselectSpinner @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.spinnerStyle
) : AppCompatSpinner(context, attrs, defStyleAttr) {

    /** Called with the position the person picked from the list. */
    var onUserPick: ((Int) -> Unit)? = null

    override fun setSelection(position: Int) {
        super.setSelection(position)
        onUserPick?.invoke(position)
    }
}
