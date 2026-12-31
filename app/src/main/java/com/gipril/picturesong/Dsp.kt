package com.gipril.picturesong

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The audio maths, kept free of Android so it can be tested on the JVM: resampling the decoded
 * song to 44.1k stereo, the fade out, mixing the video's own sound under the song, and the beat
 * segments. Every index here is clamped: a decoder chunk boundary must never produce a negative
 * offset into a ShortArray.
 */
object Dsp {

    const val PCM_RATE = 44100
    const val PCM_CH = 2

    /** linear resampler that carries its fractional position from one decoder chunk to the next */
    class Resampler(
        val srcCh: Int,
        val srcRate: Int,
        val dstCh: Int = PCM_CH,
        val dstRate: Int = PCM_RATE
    ) {
        private var nextSrc = 0.0
        private var baseIdx = 0L
        val ratio: Double = srcRate.toDouble() / dstRate.toDouble()

        /** frames this chunk can produce at most, for sizing the output buffer */
        fun maxOutFrames(nFrames: Int): Int =
            if (nFrames <= 0 || ratio <= 0.0) 0 else Math.ceil(nFrames / ratio).toInt() + 2

        /** resample one chunk into [out]; returns the number of destination frames written */
        fun process(chunk: ShortArray, nFrames: Int, out: ShortArray): Int {
            if (nFrames <= 0 || chunk.size < nFrames * srcCh) return 0
            // a chunk boundary can leave the cursor up to one frame behind: never look backwards
            if (nextSrc < baseIdx.toDouble()) nextSrc = baseIdx.toDouble()
            var written = 0
            while (nFrames >= 2 && nextSrc <= baseIdx + nFrames - 2) {
                val i0 = nextSrc.toInt()
                val frac = nextSrc - i0
                val rel = (i0 - baseIdx).toInt().coerceIn(0, nFrames - 2)
                for (c in 0 until dstCh) {
                    val sc = if (srcCh == 1) 0 else minOf(c, srcCh - 1)
                    val a = chunk[rel * srcCh + sc].toInt()
                    val b = chunk[(rel + 1) * srcCh + sc].toInt()
                    val dst = written * dstCh + c
                    if (dst < out.size) out[dst] = (a + (b - a) * frac).toInt().toShort()
                }
                written++
                nextSrc += ratio
            }
            baseIdx += nFrames
            return written
        }
    }

    /**
     * How many frames fit in one encoder input buffer. The buffer the codec hands us can be
     * smaller than the chunk we would like to send (that is exactly what threw
     * BufferOverflowException), so every feed asks this first.
     */
    fun framesThatFit(capacityBytes: Int, frameBytes: Int, wantFrames: Int, preferred: Int = 1024): Int {
        if (frameBytes <= 0 || capacityBytes <= 0 || wantFrames <= 0) return 0
        val fit = capacityBytes / frameBytes
        return minOf(wantFrames, preferred, fit).coerceAtLeast(0)
    }

    /**
     * The size of each piece when [total] bytes have to go into buffers of [capacity] bytes.
     * The pieces always add up to [total] and none is bigger than the buffer, so a frame larger
     * than the buffer it is copied into can never throw BufferOverflowException.
     */
    fun chunksFor(total: Int, capacity: Int): IntArray {
        if (total <= 0) return IntArray(0)
        require(capacity > 0) { "capacity must be > 0" }
        val n = (total + capacity - 1) / capacity
        val out = IntArray(n)
        var left = total
        for (i in 0 until n) {
            val c = if (left > capacity) capacity else left
            out[i] = c
            left -= c
        }
        return out
    }

    /** ramp the last [fadeFrames] frames down to silence (16-bit little-endian interleaved) */
    fun fadeOutInPlace(bytes: ByteArray, frames: Int, atFrame: Long, usable: Long, fadeFrames: Long, ch: Int) {
        if (frames <= 0 || ch <= 0 || fadeFrames <= 0 || usable <= 0) return
        val fadeStart = (usable - fadeFrames).coerceAtLeast(0L)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val pos = atFrame + i
            if (pos < fadeStart) continue
            val g = ((usable - pos).toFloat() / fadeFrames.toFloat()).coerceIn(0f, 1f)
            if (g >= 1f) continue
            for (c in 0 until ch) {
                val off = i * ch * 2 + c * 2
                if (off < 0 || off + 1 >= bytes.size) continue
                val v = bb.getShort(off).toInt()
                bb.putShort(off, (v * g).toInt().toShort())
            }
        }
    }

    /** ramp the first [fadeFrames] frames up from silence (16-bit little-endian interleaved) */
    fun fadeInInPlace(bytes: ByteArray, frames: Int, atFrame: Long, fadeFrames: Long, ch: Int) {
        if (frames <= 0 || ch <= 0 || fadeFrames <= 0) return
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val pos = atFrame + i
            if (pos >= fadeFrames) return
            val g = (pos.toFloat() / fadeFrames.toFloat()).coerceIn(0f, 1f)
            if (g >= 1f) return
            for (c in 0 until ch) {
                val off = i * ch * 2 + c * 2
                if (off < 0 || off + 1 >= bytes.size) continue
                val v = bb.getShort(off).toInt()
                bb.putShort(off, (v * g).toInt().toShort())
            }
        }
    }

    /** dst = dst + src * gain, clamped to 16 bits; the shorter of the two decides how far we mix */
    fun mix(dst: ByteArray, dstFrames: Int, dstCh: Int, src: ByteArray, srcFrames: Int, srcCh: Int, gain: Float) {
        if (dstFrames <= 0 || dstCh <= 0) return
        val ab = ByteBuffer.wrap(dst).order(ByteOrder.LITTLE_ENDIAN)
        val bb = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
        val n = minOf(dstFrames, srcFrames)
        for (i in 0 until dstFrames) {
            for (c in 0 until dstCh) {
                val off = i * dstCh * 2 + c * 2
                if (off < 0 || off + 1 >= dst.size) continue
                var v = ab.getShort(off).toInt()
                if (i < n && srcCh > 0) {
                    val sc = if (c < srcCh) c else srcCh - 1
                    val soff = i * srcCh * 2 + sc * 2
                    if (soff >= 0 && soff + 1 < src.size) v += (bb.getShort(soff).toInt() * gain).toInt()
                }
                if (v > 32767) v = 32767
                if (v < -32768) v = -32768
                ab.putShort(off, v.toShort())
            }
        }
    }

    /** onset picker: energy per hop -> beat times in ms */
    fun beatsFromEnergy(energy: FloatArray, hopMs: Double, minGapMs: Double = 220.0): List<Int> {
        if (energy.size < 2 || hopMs <= 0.0) return emptyList()
        val flux = FloatArray(energy.size)
        for (i in 1 until energy.size) flux[i] = maxOf(0f, energy[i] - energy[i - 1])
        var mean = 0.0
        for (v in flux) mean += v
        mean /= flux.size
        var varSum = 0.0
        for (v in flux) varSum += (v - mean) * (v - mean)
        val sd = Math.sqrt(varSum / flux.size)
        val thr = (mean + 0.8 * sd).toFloat()
        // a flat or silent song has no onsets at all: without this, every frame counts as a beat
        if (thr <= 0f) return emptyList()
        val minGap = (minGapMs / hopMs).toInt().coerceAtLeast(2)
        val beats = ArrayList<Int>()
        var last = -minGap
        for (i in 1 until energy.size) {
            if (flux[i] > 0f && flux[i] >= thr && flux[i] >= flux[i - 1] && (i - last) >= minGap) {
                beats.add((i * hopMs).toInt())
                last = i
            }
        }
        return beats
    }

    /** beat times -> picture lengths, each between [minSegMs] and [maxSegMs] */
    fun segmentsFromBeats(beatsMs: List<Int>, totalMs: Int, minSegMs: Int = 900, maxSegMs: Int = 5000): List<Int> {
        if (totalMs <= 0) return listOf(3000)
        val cuts = ArrayList<Int>()
        cuts.add(0)
        var prev = 0
        for (b in beatsMs) {
            if (b <= 0) continue
            if (b - prev >= minSegMs && totalMs - b >= 700) {
                cuts.add(b)
                prev = b
            }
        }
        cuts.add(totalMs)
        val segs = ArrayList<Int>()
        for (i in 0 until cuts.size - 1) {
            var left = cuts[i + 1] - cuts[i]
            while (left > maxSegMs) {
                segs.add(maxSegMs)
                left -= maxSegMs
            }
            if (left > 0) segs.add(left.coerceAtLeast(300))
        }
        if (segs.isEmpty()) segs.add(totalMs.coerceAtLeast(500))
        return segs
    }
}
