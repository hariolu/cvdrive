package com.cvapp.drive.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cvapp.drive.R

/*
 * Bubble Card's parts built in code, at the CV Panel's measures: a card is 16dp
 * round with a hairline, an icon box 36dp with 12dp corners on the soft accent,
 * a sub-button a 16dp pill. Each view carries its role in its tag and
 * Bubble.paint() colours it, as CVapp's screens do.
 */
class Ui(val context: Context) {
    private val density = context.resources.displayMetrics.density
    val regular: Typeface = context.resources.getFont(R.font.inter_regular)
    val medium: Typeface = context.resources.getFont(R.font.inter_medium)
    val semibold: Typeface = context.resources.getFont(R.font.inter_semibold)
    val display: Typeface = context.resources.getFont(R.font.inter_display)
    val mono: Typeface = context.resources.getFont(R.font.jetbrains_mono)

    fun dp(v: Number) = (v.toFloat() * density + 0.5f).toInt()

    fun text(size: Float, tag: String = "text", face: Typeface = regular, line: String = ""): TextView =
        TextView(context).apply {
            textSize = size
            typeface = face
            this.tag = tag
            text = line
            includeFontPadding = false
        }

    fun oneLine(view: TextView) = view.apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** One line that steps its size down to [leastSp] before it is cut short; its width must be set by its parent. */
    fun shrink(view: TextView, leastSp: Float) = oneLine(view).apply {
        val most = textSize.toInt()
        val least = (leastSp * resources.displayMetrics.scaledDensity).toInt().coerceAtMost(most - 1)
        setAutoSizeTextTypeUniformWithConfiguration(least, most, 1, android.util.TypedValue.COMPLEX_UNIT_PX)
    }

    fun vertical(tag: String? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        this.tag = tag
    }

    fun horizontal(tag: String? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        this.tag = tag
    }

    /** A page: title in Inter Display, a line under it, then its cards, scrolling. */
    fun page(title: String, subtitle: TextView? = null): Pair<ScrollView, LinearLayout> {
        val column = vertical().apply { setPadding(dp(16), dp(20), dp(16), dp(28)) }
        column.addView(text(30f, "text", display, title))
        if (subtitle != null) column.addView(subtitle, lp().apply { topMargin = dp(6) })
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(column)
        }
        return scroll to column
    }

    fun lp(width: Int = ViewGroup.LayoutParams.MATCH_PARENT, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(width, height)

    fun gap(top: Int = 12) = lp().apply { topMargin = dp(top) }

    /** Bubble's separator, as the dashboards head their groups: icon, name, a bar to the edge. */
    fun section(name: String, iconRes: Int? = null): LinearLayout {
        val r = horizontal().apply { setPadding(dp(4), dp(22), dp(2), dp(4)) }
        if (iconRes != null) r.addView(ImageView(context).apply {
            setImageResource(iconRes)
            tag = "text"
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }
        })
        r.addView(text(16f, "text", semibold, name))
        r.addView(View(context).apply { tag = "sep" },
            LinearLayout.LayoutParams(0, dp(6), 1f).apply { marginStart = dp(14) })
        return r
    }

    fun card(pressable: Boolean = false) = vertical("card").apply {
        setPadding(dp(14), dp(12), dp(14), dp(12))
        isClickable = pressable
    }

    fun icon(res: Int, on: Boolean = false, size: Int = 36) = ImageView(context).apply {
        setImageResource(res)
        tag = if (on) "icon-on" else "icon"
        val pad = dp(size * 0.22f)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** Bubble's button card: icon box, name, state. Returns the card and its state line. */
    fun tile(iconRes: Int, name: String, onTap: (() -> Unit)? = null): Pair<LinearLayout, TextView> {
        val card = horizontal("card").apply {
            setPadding(dp(10), dp(10), dp(12), dp(10))
            minimumHeight = dp(60)
            if (onTap != null) {
                isClickable = true
                setOnClickListener { onTap() }
            }
        }
        card.addView(icon(iconRes))
        val words = vertical().apply { setPadding(dp(10), 0, 0, 0) }
        words.addView(oneLine(text(12f, "muted", medium, name)))
        val state = oneLine(text(18f, "text", semibold, "—"))
        words.addView(state, lp().apply { topMargin = dp(3) })
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return card to state
    }

    /** A row of a list card: icon, name and line under it, a chevron when it opens something. */
    fun row(iconRes: Int, name: String, sub: String = "", chevron: Boolean = false, onTap: (() -> Unit)? = null):
        Triple<LinearLayout, TextView, TextView> {
        val r = horizontal().apply {
            setPadding(0, dp(8), 0, dp(8))
            if (onTap != null) {
                isClickable = true
                setOnClickListener { onTap() }
                foreground = ripple()
            }
        }
        r.addView(icon(iconRes))
        val words = vertical().apply { setPadding(dp(12), 0, dp(8), 0) }
        val title = oneLine(text(15f, "text", semibold, name))
        val line = text(13f, "muted", regular, sub)
        words.addView(title)
        words.addView(line, lp().apply { topMargin = dp(3) })
        if (sub.isEmpty()) line.visibility = View.GONE
        r.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (chevron) r.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_mdi_chevron_right)
            tag = "faint"
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        })
        return Triple(r, title, line)
    }

    /** The press a tappable row shows, from the theme. */
    fun ripple(): android.graphics.drawable.Drawable? {
        val value = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        return context.getDrawable(value.resourceId)
    }

    /** A sub-button: quiet, or filled with the person's colour when [on]. */
    fun sub(label: String, iconRes: Int? = null, on: Boolean = false, onTap: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 14f
        typeface = semibold
        tag = if (on) "sub-on" else "sub"
        gravity = Gravity.CENTER
        minHeight = dp(42)
        setPadding(dp(14), 0, dp(14), 0)
        if (iconRes != null) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
            compoundDrawablePadding = dp(8)
        }
        // One line: a long label steps down in size before it is cut short.
        shrink(this, 11f)
        isClickable = true
        setOnClickListener { onTap() }
    }

    /** A square sub-button holding an icon only; [description] is what a screen reader says. */
    fun iconButton(res: Int, description: String, on: Boolean = false, onTap: () -> Unit) = ImageView(context).apply {
        setImageResource(res)
        tag = if (on) "sub-on" else "sub"
        contentDescription = description
        val pad = dp(10)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
        isClickable = true
        setOnClickListener { onTap() }
    }

    /** A text field on the card's soft plate. */
    fun field(hint: String, type: Int = android.text.InputType.TYPE_CLASS_TEXT) = android.widget.EditText(context).apply {
        tag = "field"
        this.hint = hint
        textSize = 15f
        typeface = regular
        inputType = type
        isSingleLine = true
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    /** A question before something that cannot be undone: Cancel, and the action in red when [danger]. */
    fun confirm(activity: Activity, title: String, message: String, action: String, danger: Boolean = true, then: () -> Unit) {
        lateinit var dialog: Dialog
        dialog = sheet(activity, title) { column ->
            column.addView(text(14.5f, "muted", regular, message), gap(8))
            column.addView(grid(listOf(
                sub("Cancel") { dialog.dismiss() },
                sub(action, on = !danger) { dialog.dismiss(); then() }.apply { if (danger) tag = "danger-on" },
            ), columns = 2, gap = 8), gap(18))
        }
    }

    fun separator() = View(context).apply {
        tag = "sep"
        layoutParams = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply { topMargin = dp(8); bottomMargin = dp(8) }
    }

    /** [views] in rows of [columns], each the same width, [gap] dp apart. */
    fun grid(views: List<View>, columns: Int = 2, gap: Int = 10): LinearLayout {
        val box = vertical()
        views.chunked(columns).forEachIndexed { i, chunk ->
            // Cells line up by their tops: a label that wraps must not push its neighbours down.
            val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for (j in 0 until columns) {
                val cell = chunk.getOrNull(j) ?: View(context)
                r.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (j > 0) marginStart = dp(gap)
                })
            }
            box.addView(r, lp().apply { if (i > 0) topMargin = dp(gap) })
        }
        return box
    }

    /** A pop-up from the bottom, on Bubble's frosted plate, as the panel's pop-ups. */
    fun sheet(activity: Activity, title: String, build: (LinearLayout) -> Unit): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val column = vertical("popup").apply { setPadding(dp(18), dp(10), dp(18), dp(24)) }
        column.addView(View(context).apply {
            tag = "sep"
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12) }
        })
        val head = horizontal()
        head.addView(text(20f, "text", semibold, title), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_mdi_close)
            tag = "sub"
            val pad = dp(8)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            setOnClickListener { dialog.dismiss() }
        })
        column.addView(head)
        build(column)
        val scroll = ScrollView(context).apply { addView(column); isVerticalScrollBarEnabled = false }
        Bubble.paint(column, Look.current)
        column.background = Bubble.shape(context, Look.current.cardSolid, 28f, Look.current.line)
        dialog.setContentView(FrameLayout(context).apply { addView(scroll) })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setDimAmount(0.6f)
        }
        dialog.show()
        return dialog
    }
}
