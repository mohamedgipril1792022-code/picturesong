package com.gipril.picturesong

import android.graphics.ColorMatrix

/** Colour filters and motion presets. The filter is applied in the shader, so it costs no extra bitmap. */
object Effects {

    val FILTER_NAMES = arrayOf(
        "بدون", "أبيض وأسود", "سيبيا", "دافي", "بارد", "تشبع أعلى", "سطوع", "تباين", "قديم", "وردي", "هادي"
    )

    val TRANSITION_NAMES = arrayOf(
        "تلاشي", "انزلاق", "زوم", "لفوق", "مسح", "دايرة", "وميض",
        "سواد", "ضباب", "شرايح", "لفة", "باب", "موزاييك"
    )

    /** a different transition every time, the same ones on every run */
    const val MIXED = 100
    private val MIX = intArrayOf(0, 5, 1, 8, 11, 2, 4, 3, 9, 10)

    fun resolveTransition(clip: Int, film: Int, slot: Int): Int {
        val t = if (clip >= 0) clip else film
        return if (t == MIXED) MIX[slot % MIX.size] else t.coerceIn(0, TRANSITION_NAMES.size - 1)
    }

    /** column-major 4x4 matrix for the shader: out.rgb = M * vec4(rgb, 1) */
    fun colorMatrix(filter: Int): FloatArray {
        val cm = ColorMatrix()
        when (filter) {
            1 -> cm.setSaturation(0f)
            2 -> { // sepia
                cm.setSaturation(0f)
                cm.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            0.393f, 0.769f, 0.189f, 0f, 0f,
                            0.349f, 0.686f, 0.168f, 0f, 0f,
                            0.272f, 0.534f, 0.131f, 0f, 0f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            3 -> { // warm
                val warm = ColorMatrix(
                    floatArrayOf(
                        1.10f, 0f, 0f, 0f, 8f,
                        0f, 1.03f, 0f, 0f, 2f,
                        0f, 0f, 0.92f, 0f, -4f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(warm)
            }
            4 -> { // cool
                val cool = ColorMatrix(
                    floatArrayOf(
                        0.92f, 0f, 0f, 0f, -2f,
                        0f, 1.0f, 0f, 0f, 0f,
                        0f, 0f, 1.10f, 0f, 8f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(cool)
            }
            5 -> cm.setSaturation(1.45f)
            6 -> { // brighter
                val b = ColorMatrix()
                b.setScale(1.12f, 1.12f, 1.12f, 1f)
                cm.postConcat(b)
            }
            7 -> { // more contrast
                val c = 1.22f
                val t = (1f - c) * 128f
                val m = ColorMatrix(
                    floatArrayOf(
                        c, 0f, 0f, 0f, t,
                        0f, c, 0f, 0f, t,
                        0f, 0f, c, 0f, t,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                cm.postConcat(m)
            }
            8 -> { // old photo: less colour, warm, lifted blacks
                cm.setSaturation(0.55f)
                cm.postConcat(ColorMatrix(floatArrayOf(
                    1.00f, 0.06f, 0f, 0f, 14f,
                    0f, 0.94f, 0.03f, 0f, 10f,
                    0f, 0f, 0.78f, 0f, 12f,
                    0f, 0f, 0f, 1f, 0f)))
            }
            9 -> cm.postConcat(ColorMatrix(floatArrayOf( // rose
                1.05f, 0f, 0f, 0f, 12f,
                0f, 0.94f, 0f, 0f, 4f,
                0f, 0f, 1.00f, 0f, 10f,
                0f, 0f, 0f, 1f, 0f)))
            10 -> { // calm
                cm.setSaturation(0.75f)
                cm.postConcat(ColorMatrix(floatArrayOf(
                    0.90f, 0f, 0f, 0f, 20f,
                    0f, 0.90f, 0f, 0f, 20f,
                    0f, 0f, 0.92f, 0f, 22f,
                    0f, 0f, 0f, 1f, 0f)))
            }
        }
        val a = cm.array // 20 floats, row major, 5 per output channel
        return floatArrayOf(
            a[0], a[5], a[10], 0f,
            a[1], a[6], a[11], 0f,
            a[2], a[7], a[12], 0f,
            a[4] / 255f, a[9] / 255f, a[14] / 255f, 0f
        )
    }

    val IDENTITY: FloatArray = colorMatrix(0)
}
