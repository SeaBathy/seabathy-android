package au.opendepth.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import au.opendepth.app.map.NavMarkIcons

/**
 * The map key on the app's information card: a heading for each layer that is on, and under it
 * each colour, line or mark with what it means ([MapKey]). Opened from "Map key" at the top of
 * the Layers drawer and by tapping the sea conditions' colour key.
 */
object MapKeyCard {

    fun show(context: Context, sections: List<KeySection>) {
        val palette = AppTheme.palette
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (sections.isEmpty()) {
            list.addView(TextView(context).apply {
                text = MapKey.EMPTY
                textSize = 14f
                setTextColor(palette.secondaryText)
                setPadding(0, context.dp(12), 0, 0)
            })
        }
        for (section in sections) {
            list.addView(TextView(context).apply {
                text = section.title.uppercase()
                textSize = 11f
                letterSpacing = 0.06f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.accent)
                setPadding(0, context.dp(14), 0, context.dp(4))
            })
            for (entry in section.entries) list.addView(entryRow(context, entry))
        }
        InfoCard(context).apply {
            title = "Map key"
            subtitle = "What the colours and marks on the chart mean, for the layers that are on"
            extra = list
            fine = "Not for navigation."
            actions += InfoCard.Action("OK", primary = true)
        }.show()
    }

    private fun entryRow(context: Context, entry: KeyEntry): View = LinearLayout(context).apply {
        val palette = AppTheme.palette
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dp(4), 0, context.dp(4))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = listOf(entry.label, entry.note).filter { it.isNotBlank() }.joinToString(": ")

        val sample: View = when {
            entry.icon != null -> ImageView(context).apply {
                // Small (68 x 80 px): let go with the card, as the chart's own copies are.
                runCatching { NavMarkIcons.draw(entry.icon) }.getOrNull()?.let { setImageBitmap(it) }
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            entry.gradient != null -> View(context).apply {
                background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, entry.gradient.toIntArray()).apply {
                    cornerRadius = context.dpF(3f)
                }
            }
            entry.line && entry.swatch != null -> LineSample(context, entry.swatch, entry.dashed)
            entry.swatch != null -> View(context).apply { background = context.roundedBackground(entry.swatch, palette.border, 3) }
            else -> View(context)
        }
        val wide = entry.gradient != null
        addView(sample, LinearLayout.LayoutParams(context.dp(if (wide) 64 else 28), context.dp(if (entry.icon != null) 28 else if (entry.line) 12 else 14)).apply {
            marginEnd = context.dp(10)
        })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(TextView(context).apply {
                text = entry.label
                textSize = 14f
                setTextColor(palette.primaryText)
            })
            if (entry.note.isNotBlank()) addView(TextView(context).apply {
                text = entry.note
                textSize = 12f
                setTextColor(palette.secondaryText)
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** A short stretch of line in the layer's colour, dashed as on the chart when it is. */
    private class LineSample(context: Context, colour: Int, dashed: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colour
            style = Paint.Style.STROKE
            strokeWidth = context.dpF(3f)
            strokeCap = Paint.Cap.BUTT
            if (dashed) pathEffect = DashPathEffect(floatArrayOf(context.dpF(6f), context.dpF(4f)), 0f)
        }
        private val casing = Paint(paint).apply {
            color = 0x660B1622
            strokeWidth = context.dpF(5f)
            pathEffect = null
        }

        override fun onDraw(canvas: Canvas) {
            val y = height / 2f
            canvas.drawLine(0f, y, width.toFloat(), y, casing)
            canvas.drawLine(0f, y, width.toFloat(), y, paint)
        }
    }
}
