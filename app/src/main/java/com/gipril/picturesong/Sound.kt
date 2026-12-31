package com.gipril.picturesong

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The film's sound: the song going round, the videos' own sound, and the recorded voice over them. */
object Sound {

    const val VOICE_GAIN = 1.25f
    const val DUCK = 0.28f
    private const val RAMP = 300f

    class Layer(val pcm: PcmFile, val srcFrame: Long, val atFrame: Long, val frames: Long, val gain: Float)

    /** how loud the song is at [t]; the preview uses this too */
    fun songGain(plan: Plan, t: Long): Float {
        val p = plan.p
        var g = 1f
        if (p.fadeInMs > 0) g *= (t.toFloat() / p.fadeInMs).coerceIn(0f, 1f)
        // the song is stopped by the last picture: let it leave gently even if no fade was asked for
        val out = if (p.fadeOutMs > 0) p.fadeOutMs else if (plan.songLen > plan.total + 300) minOf(1200L, plan.total / 4) else 0L
        if (out > 0) g *= ((plan.total - t).toFloat() / out).coerceIn(0f, 1f)
        var duck = 0f
        if (p.voice.isNotBlank() && p.voiceMs > 0) duck = maxOf(duck, inside(t, p.voiceAtMs, p.voiceAtMs + p.voiceMs))
        if (p.videoSound == 2 && plan.slots.isNotEmpty()) {
            val i = Timeline.indexAt(plan.slots, t)
            for (k in maxOf(0, i - 1)..minOf(plan.slots.size - 1, i + 1)) {
                val s = plan.slots[k]
                if (p.clips[s.clip].kind == Clip.VIDEO) duck = maxOf(duck, inside(t, s.start, s.end))
            }
        }
        return g * (1f - (1f - DUCK) * duck)
    }

    private fun inside(t: Long, a: Long, b: Long): Float =
        minOf((t - a + RAMP) / RAMP, (b + RAMP - t) / RAMP).coerceIn(0f, 1f)

    fun videoGain(p: Project): Float = when (p.videoSound) { 1 -> if (p.song.isBlank()) 1f else 0.35f; 2 -> 1f; else -> 0f }

    /** writes [total] frames; the song part [a, b) repeats when the film is longer */
    fun build(song: PcmFile?, a: Long, b: Long, total: Long, gain: (Long) -> Float, layers: List<Layer>, out: File, stop: () -> Boolean): PcmFile {
        val n = 4096
        val acc = FloatArray(n * 2)
        val bytes = ByteArray(n * 4)
        val span = b - a
        val sr = if (song != null && span > 0) RandomAccessFile(song.file, "r") else null
        val lr = layers.map { RandomAccessFile(it.pcm.file, "r") }
        val w = java.io.BufferedOutputStream(java.io.FileOutputStream(out), 1 shl 16)
        try {
            var done = 0L
            while (done < total) {
                if (stop()) throw ExportCancelled()
                val c = minOf(n.toLong(), total - done).toInt()
                java.util.Arrays.fill(acc, 0f)
                if (sr != null) {
                    var k = 0
                    while (k < c) {
                        val at = (done + k) % span
                        val m = minOf((c - k).toLong(), span - at).toInt()
                        add(sr, a + at, m, acc, k, bytes, 1f)
                        k += m
                    }
                    val g0 = gain(done * 1000 / Dsp.PCM_RATE)
                    val g1 = gain((done + c) * 1000 / Dsp.PCM_RATE)
                    for (i in 0 until c) {
                        val g = g0 + (g1 - g0) * i / c
                        acc[i * 2] *= g; acc[i * 2 + 1] *= g
                    }
                }
                for ((i, l) in layers.withIndex()) {
                    val from = maxOf(done, l.atFrame)
                    val len = minOf(l.frames, l.pcm.frames - l.srcFrame)
                    val to = minOf(done + c, l.atFrame + len)
                    if (to > from) add(lr[i], l.srcFrame + from - l.atFrame, (to - from).toInt(), acc, (from - done).toInt(), bytes, l.gain)
                }
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until c * 2) bb.putShort(acc[i].coerceIn(-32768f, 32767f).toInt().toShort())
                w.write(bytes, 0, c * 4)
                done += c
            }
        } finally {
            try { w.close() } catch (e: Exception) {}
            try { sr?.close() } catch (e: Exception) {}
            for (r in lr) try { r.close() } catch (e: Exception) {}
        }
        return PcmFile(out, Dsp.PCM_RATE, Dsp.PCM_CH, total)
    }

    private fun add(r: RandomAccessFile, frame: Long, n: Int, acc: FloatArray, at: Int, bytes: ByteArray, g: Float) {
        r.seek(frame * 4)
        val got = r.read(bytes, 0, n * 4).coerceAtLeast(0) / 4
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until minOf(n, got)) {
            acc[(at + i) * 2] += bb.getShort(i * 4) * g
            acc[(at + i) * 2 + 1] += bb.getShort(i * 4 + 2) * g
        }
    }
}
