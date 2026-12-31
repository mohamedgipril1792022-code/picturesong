package com.gipril.picturesong

/** Where a picture sits in the frame, and the soft ground behind it. No Android here: it is tested. */
object Frames {

    const val KEN_BURNS_ZOOM = 1.10f

    /** the motion effect cuts the edges, so a whole picture starts this much smaller and ends whole */
    const val MOTION_ROOM = 0.875f

    /** centre x, centre y, scale for a picture of iw x ih (after its rotation) */
    fun place(iw: Int, ih: Int, w: Int, h: Int, whole: Boolean, moving: Boolean, zoom: Float, ox: Float, oy: Float): FloatArray {
        val fit = if (whole) minOf(w.toFloat() / iw, h.toFloat() / ih) else maxOf(w.toFloat() / iw, h.toFloat() / ih)
        val s = fit * (if (moving && whole) MOTION_ROOM else 1f) * zoom.coerceIn(0.2f, 8f)
        return floatArrayOf(w / 2f + ox * w, h / 2f + oy * h, s)
    }

    /** left, top, right, bottom */
    fun rect(p: FloatArray, iw: Int, ih: Int): FloatArray =
        floatArrayOf(p[0] - iw * p[2] / 2f, p[1] - ih * p[2] / 2f, p[0] + iw * p[2] / 2f, p[1] + ih * p[2] / 2f)

    /** which corner of the source is seen at (x, y) of the turned picture, all 0..1 from the top left */
    fun unturn(x: Float, y: Float, rot: Int): Pair<Float, Float> = when (((rot % 360) + 360) % 360) {
        90 -> y to 1f - x
        180 -> 1f - x to 1f - y
        270 -> 1f - y to x
        else -> x to y
    }

    /** the film's size for a choice in the size list; [iw] x [ih] is the first picture's own shape */
    fun target(size: String, iw: Int, ih: Int): Pair<Int, Int> = when (size) {
        "story" -> 1080 to 1920
        "square" -> 1080 to 1080
        "1080p" -> 1920 to 1080
        "720p" -> 1280 to 720
        else -> {
            val side = if (size == "light") 1280 else 1920
            val a = maxOf(1, iw)
            val b = maxOf(1, ih)
            val s = minOf(side, maxOf(a, b)).coerceAtLeast(640).toFloat() / maxOf(a, b)
            maxOf(16, (a * s).toInt() / 2 * 2) to maxOf(16, (b * s).toInt() / 2 * 2)
        }
    }

    fun bitrate(w: Int, h: Int, size: String): Int =
        ((w.toLong() * h * 38 / 10) * (if (size == "light") 6 else 10) / 10).toInt().coerceIn(1_200_000, 12_000_000)

    /** the same shape, smaller each time, for an encoder that refuses w x h */
    fun smallerSizes(w: Int, h: Int): List<Pair<Int, Int>> {
        val long = maxOf(w, h)
        val out = ArrayList<Pair<Int, Int>>()
        for (side in intArrayOf(1920, 1600, 1440, 1280, 960)) {
            if (side > long) continue
            val s = side.toFloat() / long
            val p = maxOf(16, (w * s / 16f + 0.5f).toInt() * 16) to maxOf(16, (h * s / 16f + 0.5f).toInt() * 16)
            if (p !in out) out.add(p)
        }
        return out
    }

    /** a box blur, run a few times to look smooth; edges repeat. Opaque pixels only. */
    fun blur(px: IntArray, w: Int, h: Int, radius: Int, passes: Int) {
        val tmp = IntArray(px.size)
        for (i in 0 until passes) {
            line(px, tmp, w, h, 1, w, radius)
            line(tmp, px, h, w, w, 1, radius)
        }
    }

    private fun line(src: IntArray, dst: IntArray, len: Int, lines: Int, step: Int, stride: Int, r: Int) {
        val n = 2 * r + 1
        for (y in 0 until lines) {
            val o = y * stride
            var cr = 0; var cg = 0; var cb = 0
            for (k in -r..r) {
                val c = src[o + k.coerceIn(0, len - 1) * step]
                cr += c shr 16 and 255; cg += c shr 8 and 255; cb += c and 255
            }
            for (x in 0 until len) {
                dst[o + x * step] = (255 shl 24) or (cr / n shl 16) or (cg / n shl 8) or (cb / n)
                val a = src[o + (x - r).coerceIn(0, len - 1) * step]
                val b = src[o + (x + r + 1).coerceIn(0, len - 1) * step]
                cr += (b shr 16 and 255) - (a shr 16 and 255)
                cg += (b shr 8 and 255) - (a shr 8 and 255)
                cb += (b and 255) - (a and 255)
            }
        }
    }
}
