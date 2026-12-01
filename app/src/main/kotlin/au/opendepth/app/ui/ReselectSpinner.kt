package au.opendepth.app.ui

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatSpinner

/**
 * A spinner that also reports picking the item already shown. A plain spinner
 * stays quiet then, so "Custom" could not open the custom map panel while a
 * custom map was in use.
 *
 * Only the one-argument setSelection is a pick from the list; code that puts the
 * spinner back in step uses setSelection(position, animate), which stays quiet.
 */
class ReselectSpinner @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.appcompat.R.attr.spinnerStyle
) : AppCompatSpinner(context, attrs, defStyleAttr) {

    override fun setSelection(position: Int) {
        val same = position == selectedItemPosition
        super.setSelection(position)
        if (same) onItemSelectedListener?.onItemSelected(this, selectedView, position, getItemIdAtPosition(position))
    }
}
