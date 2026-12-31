package com.gipril.picturesong

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.content.Context
import android.view.View

/** the app's one palette: dark surface, one turquoise accent, red only for errors */
object Ui {
    const val BG = 0xFF0F1115.toInt()
    const val CARD = 0xFF1A1D23.toInt()
    const val DIV = 0xFF262A31.toInt()
    const val ACCENT = 0xFF22C1A4.toInt()
    const val ACCENT_DARK = 0xFF17A88E.toInt()
    const val TEXT = 0xFFF5F7FA.toInt()
    const val MUTED = 0xFF9AA3AF.toInt()
    const val ERROR = 0xFFEF4444.toInt()
}

/** small vector-ish icons drawn by hand, so the app carries no emoji and no image files */
class IconView(ctx: Context, private val kind: Int, private val color: Int = Ui.ACCENT) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = this@IconView.color
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(6f)
        val left = pad
        val top = pad
        val right = w - pad
        val bottom = h - pad
        when (kind) {
            0 -> { // filter: three sliders
                val ys = floatArrayOf(top + (bottom - top) * 0.2f, top + (bottom - top) * 0.5f, top + (bottom - top) * 0.8f)
                val knobs = floatArrayOf(left + (right - left) * 0.65f, left + (right - left) * 0.35f, left + (right - left) * 0.55f)
                for (i in 0..2) {
                    canvas.drawLine(left, ys[i], right, ys[i], paint)
                    canvas.drawCircle(knobs[i], ys[i], dp(2.6f), paint)
                }
            }
            1 -> { // motion (Ken Burns): a frame with a diagonal arrow inside
                val r = RectF(left, top, right, bottom)
                canvas.drawRoundRect(r, dp(3f), dp(3f), paint)
                val ax = r.left + r.width() * 0.30f
                val ay = r.bottom - r.height() * 0.30f
                val bx = r.left + r.width() * 0.70f
                val by = r.top + r.height() * 0.30f
                canvas.drawLine(ax, ay, bx, by, paint)
                canvas.drawLine(bx, by, bx - dp(3.4f), by, paint)
                canvas.drawLine(bx, by, bx, by + dp(3.4f), paint)
            }
            2 -> { // delete
                canvas.drawLine(left + dp(2f), top + dp(2f), right - dp(2f), bottom - dp(2f), paint)
                canvas.drawLine(right - dp(2f), top + dp(2f), left + dp(2f), bottom - dp(2f), paint)
            }
            6 -> { // chevron (rotated 180 when the section is closed)
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f
                canvas.drawLine(left + dp(3f), cy - dp(2f), cx, cy + dp(3f), paint)
                canvas.drawLine(cx, cy + dp(3f), right - dp(3f), cy - dp(2f), paint)
            }
            3 -> { // picture
                val r = RectF(left, top + dp(2f), right, bottom - dp(2f))
                canvas.drawRoundRect(r, dp(3f), dp(3f), paint)
                val p = Path()
                p.moveTo(r.left + dp(2f), r.bottom - dp(2f))
                p.lineTo(r.left + (r.width() * 0.35f), r.top + (r.height() * 0.45f))
                p.lineTo(r.left + (r.width() * 0.62f), r.bottom - dp(2f))
                canvas.drawPath(p, paint)
                canvas.drawCircle(r.left + r.width() * 0.75f, r.top + r.height() * 0.3f, dp(2f), paint)
            }
            4 -> { // music note
                canvas.drawLine(right - dp(3f), top, right - dp(3f), bottom - dp(4f), paint)
                canvas.drawCircle(right - dp(6f), bottom - dp(3f), dp(3f), paint)
                canvas.drawLine(right - dp(3f), top, left + dp(2f), top + dp(4f), paint)
            }
            else -> { // export: arrow up out of a tray
                val cx = (left + right) / 2f
                canvas.drawLine(cx, bottom - dp(4f), cx, top + dp(2f), paint)
                canvas.drawLine(cx, top + dp(2f), cx - dp(4f), top + dp(6f), paint)
                canvas.drawLine(cx, top + dp(2f), cx + dp(4f), top + dp(6f), paint)
                canvas.drawLine(left, bottom - dp(1f), right, bottom - dp(1f), paint)
            }
        }
    }
}

/** ٠:٢١ or ٠:٢١٫٦ — minutes:seconds with Arabic digits, the one time format in the app */
fun timeText(ms: Long, tenths: Boolean = false): String {
    val v = ms.coerceAtLeast(0L)
    val m = v / 60000
    val s = (v % 60000) / 1000
    val t = (v % 1000) / 100
    val raw = if (tenths) String.format("%d:%02d.%d", m, s, t) else String.format("%d:%02d", m, s)
    val sb = StringBuilder()
    for (ch in raw) sb.append(
        when (ch) {
            '0' -> '٠'; '1' -> '١'; '2' -> '٢'; '3' -> '٣'; '4' -> '٤'
            '5' -> '٥'; '6' -> '٦'; '7' -> '٧'; '8' -> '٨'; '9' -> '٩'
            else -> ch
        }
    )
    return sb.toString()
}
