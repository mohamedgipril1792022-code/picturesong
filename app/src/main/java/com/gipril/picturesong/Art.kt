package com.gipril.picturesong

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import kotlin.math.cos
import kotlin.math.sin

/** Everything that is drawn once with a Canvas and then shown by the GPU: stills, cards, words, frames. */
object Art {

    class Palette(val name: String, val a: Int, val b: Int)

    val PALETTES = listOf(
        Palette("ليلي", 0xFF101B3B.toInt(), 0xFF2C1650.toInt()),
        Palette("وردي", 0xFFE8638C.toInt(), 0xFFF7A98B.toInt()),
        Palette("دهبي", 0xFF3A2A0E.toInt(), 0xFFB98A2F.toInt()),
        Palette("بحري", 0xFF0B5C7A.toInt(), 0xFF3CB6B0.toInt()),
        Palette("أخضر", 0xFF0E3B2E.toInt(), 0xFF2F8A5B.toInt()),
        Palette("غروب", 0xFF7A2048.toInt(), 0xFFF08A4B.toInt()),
        Palette("سماوي", 0xFF5B8DEF.toInt(), 0xFFA7D8F5.toInt()),
        Palette("أسود", 0xFF0A0A0C.toInt(), 0xFF24262C.toInt())
    )
    val BACKS = listOf("مموّهة", "أسود", "أبيض") + PALETTES.dropLast(1).map { it.name }
    val FRAMES = listOf("بدون", "أبيض", "دهبي", "بولارويد", "سينما", "حواف مدورة", "احتفال", "قلوب", "رمضان")

    val FONT_NAMES = listOf("القاهرة", "تجوال", "شنجة", "كوفي", "نسخ", "رقعة", "لاليزار", "ركّاز")
    private val FONT_FILES = listOf("cairo", "tajawal", "changa", "reem", "amiri", "ruqaa", "lalezar", "rakkas")
    val STYLES = listOf("ضل", "إطار", "خلفية", "سادة")
    val ANIMS = listOf("ثابت", "ظهور", "طلوع", "تكبير", "كشف")
    val INKS = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFF111318.toInt(), 0xFFF3CF6B.toInt(), 0xFFFF6B8B.toInt(), 0xFF22C1A4.toInt(),
        0xFF5AB0FF.toInt(), 0xFFFF9A4A.toInt(), 0xFFC9A2FF.toInt(), 0xFFE5383B.toInt()
    )

    private val faces = HashMap<Int, Typeface>()

    @Synchronized
    fun face(ctx: Context, i: Int): Typeface {
        val k = i.coerceIn(0, FONT_FILES.size - 1)
        return faces.getOrPut(k) {
            try { Typeface.createFromAsset(ctx.assets, "fonts/" + FONT_FILES[k] + ".ttf") } catch (t: Throwable) { Typeface.DEFAULT_BOLD }
        }
    }

    /** the app's own lettering */
    @Synchronized
    fun uiFace(ctx: Context): Typeface = faces.getOrPut(-1) {
        try { Typeface.createFromAsset(ctx.assets, "fonts/ui.ttf") } catch (t: Throwable) { Typeface.DEFAULT }
    }

    // ------------------------------------------------------------------ sources

    /** decoded pictures, so placing one with two fingers does not read the file for every move */
    private val sources = object : LruCache<String, Bitmap>(96 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun forget() = sources.evictAll()

    fun source(ctx: Context, c: Clip, maxW: Int, maxH: Int): Bitmap? {
        val key = c.uri + "@" + maxW + "x" + maxH + "#" + c.inMs
        sources.get(key)?.let { return it }
        val bm = if (c.kind == Clip.VIDEO) videoFrame(ctx, c.uri, c.inMs) else Media.smallBitmap(ctx, Uri.parse(c.uri), maxW, maxH)
        if (bm != null) sources.put(key, bm)
        return bm
    }

    fun videoFrame(ctx: Context, uri: String, atMs: Long): Bitmap? = try {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, Uri.parse(uri))
            r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally { r.release() }
    } catch (t: Throwable) { null }

    // ------------------------------------------------------------------ the still picture of a clip

    fun still(ctx: Context, c: Clip, p: Project, w: Int, h: Int, strict: Boolean): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        if (c.kind == Clip.CARD) {
            ground(cv, PALETTES[c.palette.coerceIn(0, PALETTES.size - 1)], w, h)
            return out
        }
        val src = source(ctx, c, w, h)
        if (src == null) {
            if (strict) throw IllegalStateException("مش قادر أقرا صورة أو فيديو — ممكن يكون اتمسح من الموبايل")
            cv.drawColor(0xFF1A1D23.toInt())
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.MUTED; textAlign = Paint.Align.CENTER; textSize = minOf(w, h) / 16f }
            cv.drawText("الملف مش موجود على الموبايل", w / 2f, h / 2f, tp)
            return out
        }
        val turned = c.rot % 180 != 0
        val iw = if (turned) src.height else src.width
        val ih = if (turned) src.width else src.height
        val at = Frames.place(iw, ih, w, h, p.whole, c.motion && c.kind == Clip.IMAGE, c.zoom, c.offX, c.offY)
        val r = Frames.rect(at, iw, ih)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val covers = r[0] <= 0.5f && r[1] <= 0.5f && r[2] >= w - 0.5f && r[3] >= h - 0.5f
        if (!covers) when (p.back) {
            0 -> blurred(cv, src, c.rot, iw, ih, w, h, paint)
            1 -> cv.drawColor(Color.BLACK)
            2 -> cv.drawColor(Color.WHITE)
            else -> ground(cv, PALETTES[(p.back - 3).coerceIn(0, PALETTES.size - 1)], w, h)
        }
        cv.drawBitmap(src, matrix(src, c.rot, at[0], at[1], at[2]), paint)
        return out
    }

    private fun matrix(src: Bitmap, rot: Int, cx: Float, cy: Float, s: Float): Matrix = Matrix().apply {
        postTranslate(-src.width / 2f, -src.height / 2f)
        postRotate(rot.toFloat())
        postScale(s, s)
        postTranslate(cx, cy)
    }

    /** blurred at a tiny size and stretched: a few milliseconds per picture */
    private fun blurred(cv: Canvas, src: Bitmap, rot: Int, iw: Int, ih: Int, w: Int, h: Int, paint: Paint) {
        val k = 160f / maxOf(w, h)
        val sw = maxOf(8, (w * k).toInt())
        val sh = maxOf(8, (h * k).toInt())
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val at = Frames.place(iw, ih, sw, sh, false, false, 1.02f, 0f, 0f)
        Canvas(small).drawBitmap(src, matrix(src, rot, at[0], at[1], at[2]), paint)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        Frames.blur(px, sw, sh, 6, 3)
        small.setPixels(px, 0, sw, 0, 0, sw, sh)
        cv.drawBitmap(small, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
        cv.drawColor(0x47000000)
        small.recycle()
    }

    private fun ground(cv: Canvas, g: Palette, w: Int, h: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), g.a, g.b, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        val r = maxOf(w, h) * 0.55f
        p.shader = RadialGradient(w * 0.82f, h * 0.12f, r, 0x33FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(w * 0.1f, h * 0.95f, r, 0x33000000, 0x00000000, Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }

    // ------------------------------------------------------------------ words

    /** the words of a clip as a tight picture, and where it goes in the frame */
    class Words(val bitmap: Bitmap, val x: Float, val y: Float)

    fun words(ctx: Context, c: Clip, w: Int, h: Int): Words? {
        val text = c.text.trim()
        if (text.isEmpty()) return null
        val short = minOf(w, h).toFloat()
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        tp.typeface = face(ctx, c.font)
        tp.textSize = short * (if (c.kind == Clip.CARD) 0.115f else 0.078f) * c.textSize.coerceIn(0.4f, 3f)
        tp.color = c.ink
        val room = (w * 0.88f).toInt()
        fun lay(maxW: Int) = StaticLayout.Builder.obtain(text, 0, text.length, tp, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.05f).setIncludePad(true).build()
        var l = lay(room)
        var guard = 0
        while (l.height > h * 0.8f && guard++ < 20) { tp.textSize *= 0.88f; l = lay(room) }   // a long text still fits
        var widest = 0f
        for (i in 0 until l.lineCount) widest = maxOf(widest, l.getLineWidth(i))
        l = lay(minOf(room, widest.toInt() + 2))
        val pad = tp.textSize * 0.45f
        val bw = (l.width + pad * 2).toInt().coerceAtLeast(2)
        val bh = (l.height + pad * 2).toInt().coerceAtLeast(2)
        val bm = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bm)
        val dark = (Color.red(c.ink) * 3 + Color.green(c.ink) * 6 + Color.blue(c.ink)) / 10 < 110
        if (c.textStyle == 2) {
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xCCFFFFFF.toInt() else 0x99000000.toInt() }
            val r = tp.textSize * 0.35f
            cv.drawRoundRect(RectF(pad * 0.25f, pad * 0.45f, bw - pad * 0.25f, bh - pad * 0.45f), r, r, bp)
        }
        cv.translate(pad, pad)
        if (c.textStyle == 1) {
            tp.style = Paint.Style.STROKE
            tp.strokeJoin = Paint.Join.ROUND
            tp.strokeWidth = tp.textSize * 0.14f
            tp.color = if (dark) Color.WHITE else 0xFF14161B.toInt()
            l.draw(cv)
            tp.style = Paint.Style.FILL
            tp.color = c.ink
        }
        if (c.textStyle == 0) tp.setShadowLayer(tp.textSize * 0.14f, 0f, tp.textSize * 0.05f, if (dark) 0x99FFFFFF.toInt() else 0xB3000000.toInt())
        l.draw(cv)
        val y = when (c.textPos) {
            0 -> h * 0.06f
            1 -> (h - bh) / 2f
            else -> h * 0.94f - bh
        }
        return Words(bm, (w - bw) / 2f, y)
    }

    // ------------------------------------------------------------------ what lies over the whole film

    fun hasOverlay(p: Project): Boolean = p.frame > 0 || p.sign.isNotBlank() || p.logo.isNotBlank()

    fun overlay(ctx: Context, p: Project, w: Int, h: Int): Bitmap? {
        if (!hasOverlay(p)) return null
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bm)
        val inset = frame(cv, p.frame, w.toFloat(), h.toFloat())
        sign(ctx, cv, p, w.toFloat(), h.toFloat(), inset)
        return bm
    }

    /** returns top and bottom room the frame takes, so the signature stays clear of it */
    private fun frame(cv: Canvas, kind: Int, w: Float, h: Float): FloatArray {
        val s = minOf(w, h)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        when (kind) {
            1 -> {
                p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = s * 0.05f
                cv.drawRect(0f, 0f, w, h, p)
                return floatArrayOf(s * 0.025f, s * 0.025f)
            }
            2 -> {
                p.style = Paint.Style.STROKE
                p.shader = LinearGradient(0f, 0f, w, h, intArrayOf(0xFFF7E29B.toInt(), 0xFFB98A2F.toInt(), 0xFFF7E29B.toInt()), null, Shader.TileMode.CLAMP)
                p.strokeWidth = s * 0.012f
                cv.drawRect(s * 0.022f, s * 0.022f, w - s * 0.022f, h - s * 0.022f, p)
                p.strokeWidth = s * 0.004f
                cv.drawRect(s * 0.042f, s * 0.042f, w - s * 0.042f, h - s * 0.042f, p)
                return floatArrayOf(s * 0.045f, s * 0.045f)
            }
            3 -> {
                p.color = 0xFFFAF8F2.toInt()
                val e = s * 0.045f
                val b = s * 0.15f
                cv.drawRect(0f, 0f, w, e, p); cv.drawRect(0f, h - b, w, h, p)
                cv.drawRect(0f, 0f, e, h, p); cv.drawRect(w - e, 0f, w, h, p)
                return floatArrayOf(e, b)
            }
            4 -> {
                p.color = Color.BLACK
                val b = h * 0.09f
                cv.drawRect(0f, 0f, w, b, p); cv.drawRect(0f, h - b, w, h, p)
                return floatArrayOf(b, b)
            }
            5 -> {
                p.color = Color.BLACK
                val path = Path().apply {
                    fillType = Path.FillType.EVEN_ODD
                    addRect(0f, 0f, w, h, Path.Direction.CW)
                    addRoundRect(RectF(s * 0.015f, s * 0.015f, w - s * 0.015f, h - s * 0.015f), s * 0.08f, s * 0.08f, Path.Direction.CW)
                }
                cv.drawPath(path, p)
                return floatArrayOf(s * 0.02f, s * 0.02f)
            }
            6 -> { // confetti along the top and in the lower corners; the same pieces on every run
                val rnd = java.util.Random(7)
                val cols = intArrayOf(0xFFF3CF6B.toInt(), 0xFFFF6B8B.toInt(), 0xFF22C1A4.toInt(), 0xFF5AB0FF.toInt(), 0xFFFF9A4A.toInt(), 0xFFC9A2FF.toInt())
                for (i in 0 until 90) {
                    val u = rnd.nextFloat()
                    val top = i < 62
                    val x = if (top) u * w else (if (u < 0.5f) u * 0.4f else 1f - (1f - u) * 0.4f) * w
                    val depth = rnd.nextFloat() * rnd.nextFloat() * 0.17f * h
                    val y = if (top) depth else h - depth * 0.7f
                    p.color = cols[i % cols.size]
                    val z = s * (0.008f + rnd.nextFloat() * 0.012f)
                    cv.save(); cv.translate(x, y); cv.rotate(rnd.nextFloat() * 180f)
                    if (i % 3 == 0) cv.drawCircle(0f, 0f, z * 0.7f, p) else cv.drawRect(-z, -z * 0.45f, z, z * 0.45f, p)
                    cv.restore()
                }
            }
            7 -> {
                val rnd = java.util.Random(11)
                val cols = intArrayOf(0xFFFF6B8B.toInt(), 0xFFFFB3C4.toInt(), 0xFFE5385F.toInt(), 0xFFFFFFFF.toInt())
                for (i in 0 until 34) {
                    val left = i % 2 == 0
                    val high = i % 4 < 2
                    val a = rnd.nextFloat() * rnd.nextFloat() * 0.3f
                    val b = rnd.nextFloat() * rnd.nextFloat() * 0.22f
                    p.color = cols[i % cols.size]; p.alpha = 215
                    heart(cv, p, if (left) a * w else w - a * w, if (high) b * h else h - b * h, s * (0.014f + rnd.nextFloat() * 0.026f), rnd.nextFloat() * 50f - 25f)
                }
            }
            8 -> { // a crescent and hanging stars, in gold
                p.color = 0xFFF3CF6B.toInt()
                val r = s * 0.085f
                val cx = w - s * 0.16f
                val cy = s * 0.17f
                val moon = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
                val bite = Path().apply { addCircle(cx - r * 0.42f, cy - r * 0.12f, r * 0.82f, Path.Direction.CW) }
                moon.op(bite, Path.Op.DIFFERENCE)
                cv.drawPath(moon, p)
                val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF3CF6B.toInt(); strokeWidth = s * 0.003f }
                val xs = floatArrayOf(0.05f, 0.13f, 0.21f, 0.30f, 0.40f)
                val ys = floatArrayOf(0.20f, 0.11f, 0.17f, 0.08f, 0.12f)
                for (i in xs.indices) {
                    cv.drawLine(xs[i] * w, 0f, xs[i] * w, ys[i] * s, line)
                    star(cv, p, xs[i] * w, ys[i] * s + s * 0.022f, s * (if (i % 2 == 0) 0.028f else 0.02f))
                }
                p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.006f
                cv.drawRect(s * 0.018f, -s, w - s * 0.018f, h - s * 0.018f, p)
            }
        }
        return floatArrayOf(s * 0.02f, s * 0.02f)
    }

    private fun heart(cv: Canvas, p: Paint, x: Float, y: Float, r: Float, turn: Float) {
        cv.save(); cv.translate(x, y); cv.rotate(turn)
        val q = Path()
        q.moveTo(0f, r)
        q.cubicTo(-r * 1.6f, -r * 0.1f, -r * 0.8f, -r * 1.2f, 0f, -r * 0.4f)
        q.cubicTo(r * 0.8f, -r * 1.2f, r * 1.6f, -r * 0.1f, 0f, r)
        cv.drawPath(q, p)
        cv.restore()
    }

    private fun star(cv: Canvas, p: Paint, x: Float, y: Float, r: Float) {
        val q = Path()
        for (i in 0 until 10) {
            val a = Math.PI * i / 5 - Math.PI / 2
            val k = if (i % 2 == 0) r else r * 0.45f
            val px = x + (cos(a) * k).toFloat()
            val py = y + (sin(a) * k).toFloat()
            if (i == 0) q.moveTo(px, py) else q.lineTo(px, py)
        }
        q.close()
        cv.drawPath(q, p)
    }

    private fun sign(ctx: Context, cv: Canvas, p: Project, w: Float, h: Float, inset: FloatArray) {
        val s = minOf(w, h)
        val gap = s * 0.045f
        val right = p.signPos == 0 || p.signPos == 2
        val high = p.signPos < 2
        var y = if (high) inset[0] + gap else h - inset[1] - gap
        val logo = if (p.logo.isBlank()) null else Media.smallBitmap(ctx, Uri.parse(p.logo), 400, 400)
        if (logo != null) {
            val k = s * 0.16f / maxOf(logo.width, logo.height)
            val lw = logo.width * k
            val lh = logo.height * k
            val x = if (right) w - gap - lw else gap
            val top = if (high) y else y - lh
            cv.drawBitmap(logo, null, RectF(x, top, x + lw, top + lh), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            y = if (high) top + lh + gap * 0.3f else top - gap * 0.3f
        }
        if (p.sign.isNotBlank()) {
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = face(ctx, 0); textSize = s * 0.042f; color = 0xE6FFFFFF.toInt()
                textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                setShadowLayer(textSize * 0.18f, 0f, textSize * 0.05f, 0xCC000000.toInt())
            }
            val base = if (high) y - tp.ascent() * 0.8f else y - tp.descent() * 0.5f
            cv.drawText(p.sign.trim(), if (right) w - gap else gap, base, tp)
        }
    }
}
