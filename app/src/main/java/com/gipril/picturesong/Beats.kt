package com.gipril.picturesong

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Beat detection on the decoded song: the energy of the sound is followed hop by hop, the rises
 * mark the beats, and the beats become the moments the pictures change.
 */
object Beats {

    /** the beats themselves, in ms from the start of the song (used to snap a trim to the beat) */
    fun times(pcm: PcmFile, startMs: Long, endMs: Long): List<Long> {
        val got = energy(pcm, startMs, endMs) ?: return emptyList()
        val beats = Dsp.beatsFromEnergy(got.first, got.second)
        return beats.map { startMs + it.toLong() }
    }

    /** mean energy per hop, and how long a hop is in ms; null when the range is too short */
    private fun energy(pcm: PcmFile, startMs: Long, endMs: Long): Pair<FloatArray, Double>? {
        val rate = pcm.rate
        val startFrame = startMs * rate / 1000
        val endFrame = if (endMs > 0) minOf(endMs * rate / 1000, pcm.frames) else pcm.frames
        val totalFrames = (endFrame - startFrame).coerceAtLeast(0)
        if (totalFrames <= 0) return null
        val hop = 1024
        val hops = (totalFrames / hop).toInt()
        if (hops < 12) return null
        val energy = FloatArray(hops)
        val raf = RandomAccessFile(pcm.file, "r")
        val buf = ByteArray(hop * pcm.frameBytes)
        try {
            raf.seek(startFrame * pcm.frameBytes)
            for (i in 0 until hops) {
                raf.readFully(buf)
                val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
                var sum = 0.0
                var n = 0
                var j = 0
                while (j < hop) {
                    sum += Math.abs(bb.getShort(j * pcm.frameBytes).toInt()).toDouble()
                    n++
                    j += 4
                }
                energy[i] = (sum / maxOf(n, 1)).toFloat()
            }
        } finally {
            try { raf.close() } catch (e: Exception) {}
        }
        return Pair(energy, hop * 1000.0 / rate)
    }

    /** segment lengths in ms, cut on the song's beats, kept between [minSegMs] and [maxSegMs] */
    fun segments(
        pcm: PcmFile,
        startMs: Long,
        endMs: Long,
        minSegMs: Int = 900,
        maxSegMs: Int = 5000
    ): List<Int> {
        val rate = pcm.rate
        val startFrame = startMs * rate / 1000
        val endFrame = if (endMs > 0) minOf(endMs * rate / 1000, pcm.frames) else pcm.frames
        val totalFrames = (endFrame - startFrame).coerceAtLeast(0)
        val totalMs = (totalFrames * 1000 / rate).toInt()
        if (totalFrames <= 0) return listOf(3000)

        val hop = 1024
        val hops = (totalFrames / hop).toInt()
        if (hops < 12) return listOf(totalMs.coerceAtLeast(500))

        val energy = FloatArray(hops)
        val raf = RandomAccessFile(pcm.file, "r")
        val buf = ByteArray(hop * pcm.frameBytes)
        try {
            raf.seek(startFrame * pcm.frameBytes)
            for (i in 0 until hops) {
                raf.readFully(buf)
                val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
                var sum = 0.0
                var n = 0
                var j = 0
                while (j < hop) {
                    sum += Math.abs(bb.getShort(j * pcm.frameBytes).toInt()).toDouble()
                    n++
                    j += 4
                }
                energy[i] = (sum / maxOf(n, 1)).toFloat()
            }
        } finally {
            try { raf.close() } catch (e: Exception) {}
        }

        val hopMs = hop * 1000.0 / rate
        val beats = Dsp.beatsFromEnergy(energy, hopMs)
        return Dsp.segmentsFromBeats(beats, totalMs, minSegMs, maxSegMs)

    }
}
