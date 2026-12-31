package com.gipril.picturesong

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Debug builds only: makes its own pictures and song, exports a film with everything in it, and checks it. */
object SelfTest {

    private const val TAG = "picturesong"

    fun start(act: Activity, mode: String, show: (Project) -> Unit) {
        Thread {
            try {
                val p = sample(act)
                if (mode == "ui") act.runOnUiThread { show(p) } else check(act, p)
            } catch (t: Throwable) { Log.e(TAG, "SELFTEST failed: " + t, t) }
        }.start()
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "selftest").apply { mkdirs() }

    fun sample(ctx: Context): Project {
        val d = dir(ctx)
        val pics = listOf(1600 to 1200, 1000 to 1500, 1800 to 900, 1200 to 1200)
        val files = pics.mapIndexed { i, s -> File(d, "p$i.jpg").also { f -> if (!f.exists()) f.outputStream().use { picture(s.first, s.second, i).compress(Bitmap.CompressFormat.JPEG, 90, it) } } }
        val vid = File(d, "turned.mp4")
        ctx.assets.open("turned.mp4").use { a -> vid.outputStream().use { a.copyTo(it) } }
        val song = File(d, "song.wav").also { if (!it.exists()) wav(it, 12.0) }
        val p = Project(song = Uri.fromFile(song).toString())
        for (n in 0 until Effects.TRANSITION_NAMES.size) {
            val c = if (n == 4) Clip(kind = Clip.VIDEO, uri = Uri.fromFile(vid).toString(), durMs = 1600, inMs = 700, srcMs = 4000)
            else Clip(uri = Uri.fromFile(files[n % 4]).toString(), durMs = 1600)
            c.trans = n
            p.clips.add(c)
        }
        p.clips[0].apply { text = "أحلى يوم في السنة"; textStyle = 0; font = 6 }
        p.clips[1].apply { text = "مع العيلة\nوالأصحاب"; textStyle = 1; font = 4; textAnim = 4; ink = Art.INKS[2]; textPos = 1 }
        p.clips[2].apply { text = "صورة 2026"; textStyle = 2; font = 0; textAnim = 2; motion = true }
        p.clips[3].apply { rot = 90; zoom = 1.3f; filter = 3 }
        p.clips[5].filter = 8
        p.clips[6].filter = 7
        p.clips.add(0, Clip(kind = Clip.CARD, text = "كل سنة وأنت طيب", palette = 1, textPos = 1, textAnim = 3, durMs = 2000, font = 6))
        p.clips.add(Clip(kind = Clip.CARD, text = "عقبال ١٠٠ سنة", palette = 0, textPos = 1, textAnim = 1, durMs = 2000, font = 5, ink = Art.INKS[2]))
        p.frame = 2; p.sign = "محمد جبريل"; p.videoSound = 2
        return p
    }

    private fun check(ctx: Context, p: Project) {
        val d = dir(ctx)
        val t0 = System.currentTimeMillis()
        val out = File(d, "film.mp4")
        Exporter.run(ctx, p, out, { if (it.isNotEmpty()) Log.i(TAG, "SELFTEST note " + it) }, { false }, { _, _, _ -> })
        Log.i(TAG, "SELFTEST film ms=" + (System.currentTimeMillis() - t0) + " " + describe(out))
        val plan = Planner.build(ctx, p)
        val inside = ArrayList<Long>()
        for (i in 1 until plan.slots.size) inside.add(plan.slots[i].start - Timeline.transMs(plan.slots[i - 1], plan.slots[i]) * 45 / 100)
        sheet(out, inside, File(d, "transitions.png"))
        sheet(out, plan.slots.map { it.start + it.dur / 2 }, File(d, "clips.png"))

        val small = Project(size = "square", song = p.song)
        for (i in Art.FRAMES.indices) small.clips.add(p.clips[1 + i % 4].copy().also { it.text = "" })
        for (i in Art.FRAMES.indices) {
            small.frame = i; small.back = i % Art.BACKS.size; small.sign = if (i % 2 == 0) "حكاية" else ""; small.signPos = i % 4
            val one = Project.from(small.toJson()).also { q -> val c = q.clips[i]; q.clips.clear(); q.clips.add(c.also { it.durMs = 600 }); q.loop = false; q.song = "" }
            Exporter.run(ctx, one, File(d, "f$i.mp4"), { }, { false }, { _, _, _ -> })
        }
        val cv = Bitmap.createBitmap(3 * 360, 3 * 360, Bitmap.Config.ARGB_8888)
        val c = Canvas(cv)
        for (i in Art.FRAMES.indices) frame(File(d, "f$i.mp4"), 300)?.let { c.drawBitmap(it, null, android.graphics.Rect(i % 3 * 360, i / 3 * 360, i % 3 * 360 + 356, i / 3 * 360 + 356), Paint(Paint.FILTER_BITMAP_FLAG)) }
        File(d, "frames.png").outputStream().use { cv.compress(Bitmap.CompressFormat.PNG, 90, it) }

        // one untouched video and a song: copied, not encoded again
        val copy = Project(song = p.song)
        copy.clips.add(Clip(kind = Clip.VIDEO, uri = Uri.fromFile(File(d, "turned.mp4")).toString()))
        Log.i(TAG, "SELFTEST canCopy=" + Planner.canCopy(Planner.build(ctx, copy)))
        val f2 = File(d, "copy.mp4")
        Exporter.run(ctx, copy, f2, { }, { false }, { _, _, _ -> })
        Log.i(TAG, "SELFTEST copy " + describe(f2))
        Log.i(TAG, "SELFTEST done")
    }

    private fun frame(f: File, ms: Long): Bitmap? {
        val r = MediaMetadataRetriever()
        return try { r.setDataSource(f.absolutePath); r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST) } catch (t: Throwable) { null } finally { r.release() }
    }

    private fun sheet(f: File, at: List<Long>, out: File) {
        val first = frame(f, 0) ?: return
        val w = 320
        val h = w * first.height / first.width
        val cols = 4
        val b = Bitmap.createBitmap(cols * w, (at.size + cols - 1) / cols * h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        for ((i, t) in at.withIndex()) frame(f, t)?.let { c.drawBitmap(it, null, android.graphics.Rect(i % cols * w, i / cols * h, i % cols * w + w - 4, i / cols * h + h - 4), Paint(Paint.FILTER_BITMAP_FLAG)) }
        out.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun describe(f: File): String {
        val ex = MediaExtractor()
        ex.setDataSource(f.absolutePath)
        val sb = StringBuilder("bytes=" + f.length())
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i)
            sb.append(" [").append(m.getString(MediaFormat.KEY_MIME))
            if (m.containsKey(MediaFormat.KEY_WIDTH)) sb.append(" " + m.getInteger(MediaFormat.KEY_WIDTH) + "x" + m.getInteger(MediaFormat.KEY_HEIGHT))
            if (m.containsKey(MediaFormat.KEY_DURATION)) sb.append(" ms=" + m.getLong(MediaFormat.KEY_DURATION) / 1000)
            sb.append("]")
        }
        ex.release()
        return sb.toString()
    }

    /** a sky, a sun and a ruler of edge marks: a cut edge or a wrong turn shows at once */
    private fun picture(w: Int, h: Int, i: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val cols = intArrayOf(0xFF3C82C4.toInt(), 0xFFC45A3C.toInt(), 0xFF3C9C64.toInt(), 0xFF7A4EB0.toInt())
        c.drawColor(cols[i % 4])
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFFFFD86B.toInt(); c.drawCircle(w * 0.75f, h * 0.25f, minOf(w, h) * 0.12f, p)
        p.color = 0xFF2B2F36.toInt(); c.drawRect(0f, h * 0.75f, w.toFloat(), h.toFloat(), p)
        p.color = 0xFFFFFFFF.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 24f
        c.drawRect(12f, 12f, w - 12f, h - 12f, p)
        p.style = Paint.Style.FILL; p.textSize = h * 0.3f; p.textAlign = Paint.Align.CENTER
        c.drawText("" + (i + 1), w * 0.4f, h * 0.62f, p)
        return b
    }

    private fun wav(f: File, seconds: Double) {
        val rate = 44100
        val n = (rate * seconds).toInt()
        val bb = ByteBuffer.allocate(44 + n * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + n * 4).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
            .putInt(rate).putInt(rate * 4).putShort(4).putShort(16).put("data".toByteArray()).putInt(n * 4)
        for (i in 0 until n) {
            val beat = (i % (rate / 2)).toDouble() / (rate / 2)
            val v = (Math.sin(2 * Math.PI * 330 * i / rate) * 9000 * Math.exp(-4 * beat)).toInt().toShort()
            bb.putShort(v).putShort(v)
        }
        f.writeBytes(bb.array())
    }
}
