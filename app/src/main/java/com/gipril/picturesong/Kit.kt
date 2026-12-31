package com.gipril.picturesong

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val FULL = ViewGroup.LayoutParams.MATCH_PARENT

fun arabic(t: String): String {
    val sb = StringBuilder()
    for (ch in t) sb.append(if (ch in '0'..'9') '٠' + (ch - '0') else if (ch == '.') '٫' else ch)
    return sb.toString()
}

/** the few widgets the whole app is made of */
class Kit(private val act: Activity) {
    fun dp(v: Number): Int = (v.toFloat() * act.resources.displayMetrics.density + 0.5f).toInt()

    fun shape(color: Int, radius: Number, stroke: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    fun label(t: String, size: Float = 14f, color: Int = Ui.TEXT, bold: Boolean = false): TextView = TextView(act).apply {
        text = t; textSize = size; setTextColor(color)
        typeface = if (bold) Art.face(act, 0) else Art.face(act, 1)
        includeFontPadding = true
    }

    fun column(pad: Number = 0): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
    }

    fun row(): LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; gravity = Gravity.CENTER_VERTICAL
    }

    fun icon(res: Int, color: Int = Ui.TEXT): ImageView = ImageView(act).apply { setImageResource(res); setColorFilter(color) }

    /** 44dp of touch around a 24dp picture, with a name for screen readers */
    fun iconButton(res: Int, name: String, color: Int = Ui.TEXT, onClick: () -> Unit): ImageView = icon(res, color).apply {
        setPadding(dp(10), dp(10), dp(10), dp(10)); contentDescription = name
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { onClick() }
    }

    fun button(t: String, filled: Boolean, onClick: () -> Unit): TextView = label(t, 15f, if (filled) 0xFF06201B.toInt() else Ui.ACCENT, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(46); setPadding(dp(16), dp(8), dp(16), dp(8))
        background = if (filled) shape(Ui.ACCENT, 14) else shape(Color.TRANSPARENT, 14, Ui.DIV)
        isClickable = true
        setOnClickListener { onClick() }
    }

    fun tool(res: Int, name: String, on: Boolean, onClick: () -> Unit): View = column().apply {
        gravity = Gravity.CENTER
        val c = if (on) Ui.ACCENT else Ui.TEXT
        addView(icon(res, c), LinearLayout.LayoutParams(dp(24), dp(24)))
        addView(label(name, 11f, if (on) Ui.ACCENT else Ui.MUTED).apply { gravity = Gravity.CENTER; maxLines = 1 }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(3) })
        minimumWidth = dp(66)
        setPadding(dp(6), dp(8), dp(6), dp(6))
        if (on) background = shape(0x2222C1A4, 12)
        isClickable = true; contentDescription = name
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(WRAP, dp(64))
    }

    /** a line of choices that scrolls sideways and opens at the chosen one */
    fun chips(names: List<String>, chosen: Int, style: ((TextView, Int) -> Unit)? = null, onPick: (Int) -> Unit): View {
        val line = row()
        var at: View? = null
        for ((i, n) in names.withIndex()) {
            val on = i == chosen
            val v = label(n, 14f, if (on) 0xFF06201B.toInt() else Ui.TEXT, on).apply {
                gravity = Gravity.CENTER; minHeight = dp(40); minWidth = dp(48); setPadding(dp(14), dp(4), dp(14), dp(4))
                background = if (on) shape(Ui.ACCENT, 20) else shape(Ui.CARD, 20, Ui.DIV)
                isClickable = true
                setOnClickListener { onPick(i) }
            }
            style?.invoke(v, i)
            if (on) at = v
            line.addView(v, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(4); marginEnd = dp(4) })
        }
        return scroller(line, at)
    }

    fun scroller(line: LinearLayout, at: View? = null): HorizontalScrollView = HorizontalScrollView(act).apply {
        isHorizontalScrollBarEnabled = false; layoutDirection = View.LAYOUT_DIRECTION_RTL; isFillViewport = false
        addView(line, FrameLayout.LayoutParams(WRAP, WRAP))
        post { if (at != null) scrollTo(at.left + at.width / 2 - width / 2, 0) else fullScroll(View.FOCUS_RIGHT) }
    }

    fun colors(list: IntArray, chosen: Int, onPick: (Int) -> Unit): View {
        val line = row()
        for (c in list) line.addView(View(act).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(if (c == chosen) 3 else 1), if (c == chosen) Ui.ACCENT else 0xFF5A616C.toInt()) }
            isClickable = true
            setOnClickListener { onPick(c) }
        }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(5); marginEnd = dp(5) })
        return scroller(line)
    }

    /** [say] writes the value beside the name; [done] runs when the finger lifts */
    fun slider(name: String, value: Float, from: Float, to: Float, say: (Float) -> String, move: (Float) -> Unit, done: () -> Unit): View {
        val line = row()
        line.addView(label(name, 13f, Ui.MUTED))
        val v = label(say(value), 13f, Ui.ACCENT, true).apply { gravity = Gravity.CENTER; minWidth = dp(58) }
        val bar = SeekBar(act).apply {
            max = 1000; progress = ((value - from) / (to - from) * 1000).toInt().coerceIn(0, 1000)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            contentDescription = name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) {
                    if (!user) return
                    val x = from + (to - from) * p / 1000f
                    v.text = say(x); move(x)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) = done()
            })
        }
        line.addView(bar, LinearLayout.LayoutParams(0, dp(44), 1f))
        line.addView(v)
        return line
    }

    fun gap(v: View, top: Number = 8): View = v.apply {
        val lp = (layoutParams as? LinearLayout.LayoutParams) ?: LinearLayout.LayoutParams(FULL, WRAP)
        lp.topMargin = dp(top); layoutParams = lp
    }
}

/** holds one child at the film's own shape, as big as the room allows */
class Stage(ctx: Context) : FrameLayout(ctx) {
    var ratio = 9f / 16f
        set(v) { if (Math.abs(field - v) > 0.001f) { field = v; requestLayout() } }

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        val h = MeasureSpec.getSize(hs)
        setMeasuredDimension(w, h)
        var cw = w
        var ch = (w / ratio).toInt()
        if (ch > h) { ch = h; cw = (h * ratio).toInt() }
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c is android.view.SurfaceView) c.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY))
            else measureChildWithMargins(c, ws, 0, hs, 0)
        }
    }

    /** the picture's height on the screen: a finger's move is measured against it */
    fun pictureWidth(): Int = minOf(width, (height * ratio).toInt()).coerceAtLeast(1)
    fun pictureHeight(): Int = minOf(height, (width / ratio).toInt()).coerceAtLeast(1)
}
