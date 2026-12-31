package com.gipril.picturesong

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Plain JVM tests for the audio maths. No Android here: this is exactly the code the export runs,
 * so a green run here means the resampler, the fade, the mix and the beat segments cannot throw
 * an index error on a real device.
 */
class DspTest {

    // ------------------------------------------------------------ resampling

    @Test
    fun resamplerSurvivesEveryChunkSizeAndChannelCount() {
        val rates = intArrayOf(44100, 48000, 22050, 8000)
        val chunkSizes = intArrayOf(1, 2, 3, 7, 511, 1023, 1024, 1025, 1502, 3004)
        for (srcCh in 1..2) {
            for (srcRate in rates) {
                for (chunk in chunkSizes) {
                    val res = Dsp.Resampler(srcCh, srcRate)
                    val out = ShortArray(res.maxOutFrames(chunk) * Dsp.PCM_CH)
                    val chunkData = ShortArray(chunk * srcCh) { (it % 1000).toShort() }
                    // a few chunks in a row: the boundary between them is where it used to break
                    for (round in 0 until 5) {
                        val got = res.process(chunkData, chunk, out)
                        assertTrue("got=$got chunk=$chunk ch=$srcCh rate=$srcRate", got >= 0)
                        assertTrue("wrote past the buffer", got <= out.size / Dsp.PCM_CH)
                    }
                }
            }
        }
    }

    @Test
    fun resamplerProducesAboutTheRightNumberOfFrames() {
        val srcCh = 2
        val srcRate = 48000
        val nFrames = 48000 // one second
        val res = Dsp.Resampler(srcCh, srcRate)
        var total = 0
        val block = 1502
        var left = nFrames
        while (left > 0) {
            val n = minOf(block, left)
            val chunk = ShortArray(n * srcCh)
            val out = ShortArray(res.maxOutFrames(n) * Dsp.PCM_CH)
            total += res.process(chunk, n, out)
            left -= n
        }
        val expected = 44100
        assertTrue("total=$total", Math.abs(total - expected) < expected / 50) // within 2%
    }

    /**
     * The crash the consultant hit, reproduced with the old arithmetic: a chunk of 1502 stereo
     * frames (3004 shorts) leaves the cursor one frame behind the next chunk, which gives
     * rel = -1 and therefore index -2 in a ShortArray of length 3004.
     */
    @Test
    fun oldResamplerMathGaveIndexMinusTwo() {
        val nFrames = 1502
        val srcCh = 2
        val ratio = 44100.0 / 44100.0
        var nextSrc = 0.0
        var baseIdx = 0L

        // first chunk: the old loop stopped at nextSrc = nFrames - 1 + ratio
        while (nFrames >= 2 && nextSrc <= baseIdx + nFrames - 2) nextSrc += ratio
        baseIdx += nFrames

        // second chunk: the very first read is already behind the new base index
        val i0 = nextSrc.toInt()
        val rel = (i0 - baseIdx).toInt()
        assertEquals(-1, rel)
        assertEquals(-2, rel * srcCh)

        val chunk = ShortArray(nFrames * srcCh)
        var threw = false
        try {
            chunk[rel * srcCh] // exactly what the old code did
        } catch (e: IndexOutOfBoundsException) {
            threw = true
        }
        assertTrue("the old code must be shown to break", threw)

        // and the new resampler, fed the same two chunks, never does
        val res = Dsp.Resampler(srcCh, 44100)
        val out = ShortArray(res.maxOutFrames(nFrames) * Dsp.PCM_CH)
        res.process(chunk, nFrames, out)
        res.process(chunk, nFrames, out)
    }

    @Test
    fun framesThatFitNeverOverflowsAnyEncoderBuffer() {
        val frameBytes = 4 // 44.1k stereo, 16-bit
        for (cap in intArrayOf(4096, 2048, 1000, 8192, 4, 8, 3, 0)) {
            var left = 5000
            var guard = 0
            while (left > 0 && guard++ < 100000) {
                val chunk = Dsp.framesThatFit(cap, frameBytes, left)
                if (chunk <= 0) break
                assertTrue("cap=$cap chunk=$chunk", chunk * frameBytes <= cap)
                left -= chunk
            }
            if (cap >= frameBytes) {
                assertEquals("cap=$cap", 0, left)
            } else {
                assertEquals("cap=$cap", 5000, left)
            }
        }
    }

    @Test
    fun framesThatFitRespectsThePreferredChunk() {
        assertEquals(1024, Dsp.framesThatFit(1 shl 16, 4, 5000))
        assertEquals(500, Dsp.framesThatFit(1 shl 16, 4, 500))
        assertEquals(0, Dsp.framesThatFit(1 shl 16, 4, 0))
        assertEquals(0, Dsp.framesThatFit(1 shl 16, 0, 5000))
    }

    // ------------------------------------------------------------ fade out

    private fun pcm(frames: Int, ch: Int, value: Short): ByteArray {
        val b = ByteBuffer.allocate(frames * ch * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames * ch) b.putShort(value)
        return b.array()
    }

    private fun sampleAt(bytes: ByteArray, frame: Int, ch: Int, c: Int): Int =
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(frame * ch * 2 + c * 2).toInt()

    @Test
    fun fadeTouchesOnlyTheTail() {
        val ch = 2
        val frames = 1000
        val bytes = pcm(frames, ch, 10000)
        Dsp.fadeOutInPlace(bytes, frames, 0L, frames.toLong(), 100L, ch)
        assertEquals(10000, sampleAt(bytes, 0, ch, 0))
        assertEquals(10000, sampleAt(bytes, 899, ch, 0))
        assertTrue(sampleAt(bytes, 950, ch, 0) in 1..6000)
        assertTrue(sampleAt(bytes, 999, ch, 1) in 0..300)
    }

    @Test
    fun fadeLongerThanTheClipStartsAtZeroAndDoesNotThrow() {
        val ch = 2
        val frames = 500
        val bytes = pcm(frames, ch, 8000)
        Dsp.fadeOutInPlace(bytes, frames, 0L, frames.toLong(), 5000L, ch)
        assertTrue(sampleAt(bytes, 0, ch, 0) in 1..900)          // usable/fade = 0.1
        assertTrue(sampleAt(bytes, frames - 1, ch, 0) in 0..5)   // the very last frame is silence
    }

    @Test
    fun fadeWithNothingToFadeIsANoOp() {
        val ch = 2
        val frames = 100
        val bytes = pcm(frames, ch, 7000)
        Dsp.fadeOutInPlace(bytes, frames, 0L, frames.toLong(), 0L, ch)
        assertEquals(7000, sampleAt(bytes, frames - 1, ch, 0))
        Dsp.fadeOutInPlace(bytes, 0, 0L, 0L, 10L, ch)
        Dsp.fadeOutInPlace(ByteArray(0), 10, 0L, 10L, 5L, ch)
    }

    @Test
    fun fadeAppliesAtTheEndOfALaterChunk() {
        val ch = 2
        val frames = 100
        val usable = 200L
        val bytes = pcm(frames, ch, 9000)
        // this chunk covers frames 150..249, the fade covers 150..199
        Dsp.fadeOutInPlace(bytes, frames, 150L, usable, 50L, ch)
        assertEquals(9000, sampleAt(bytes, 0, ch, 0))   // first frame of the fade is still full
        assertTrue(sampleAt(bytes, 1, ch, 0) in 1..8999)
        assertEquals(0, sampleAt(bytes, 50, ch, 0))     // past the usable end: silence
        assertEquals(0, sampleAt(bytes, 99, ch, 0))
    }

    // ------------------------------------------------------------ mix

    @Test
    fun mixAddsTheShorterSourceOnly() {
        val ch = 2
        val song = pcm(100, ch, 1000)
        val orig = pcm(40, ch, 1000)
        Dsp.mix(song, 100, ch, orig, 40, ch, 0.5f)
        assertEquals(1500, sampleAt(song, 0, ch, 0))
        assertEquals(1500, sampleAt(song, 39, ch, 1))
        assertEquals(1000, sampleAt(song, 40, ch, 0))
        assertEquals(1000, sampleAt(song, 99, ch, 1))
    }

    @Test
    fun mixClampsAndHandlesGainZero() {
        val ch = 2
        val song = pcm(10, ch, 30000)
        val orig = pcm(10, ch, 30000)
        Dsp.mix(song, 10, ch, orig, 10, ch, 1f)
        assertEquals(32767, sampleAt(song, 5, ch, 0))

        val song2 = pcm(10, ch, 500)
        Dsp.mix(song2, 10, ch, orig, 10, ch, 0f)
        assertEquals(500, sampleAt(song2, 5, ch, 0))
    }

    @Test
    fun mixWithAMonoSourceAndNoSourceAtAll() {
        val song = pcm(20, 2, 1000)
        val mono = pcm(20, 1, 1000)
        Dsp.mix(song, 20, 2, mono, 20, 1, 0.5f)
        assertEquals(1500, sampleAt(song, 3, 2, 0))
        assertEquals(1500, sampleAt(song, 3, 2, 1))

        val song2 = pcm(20, 2, 1000)
        Dsp.mix(song2, 20, 2, ByteArray(0), 0, 2, 0.5f)
        assertEquals(1000, sampleAt(song2, 3, 2, 0))
    }

    // ------------------------------------------------------------ beats

    @Test
    fun energyWithClearPeaksBecomesBeats() {
        val energy = FloatArray(200) { 1f }
        for (i in intArrayOf(20, 60, 100, 140, 180)) energy[i] = 40f
        val beats = Dsp.beatsFromEnergy(energy, 23.2)
        assertTrue("beats=$beats", beats.size >= 4)
        assertTrue(beats.all { it >= 0 })
    }

    @Test
    fun flatEnergyHasNoBeats() {
        assertTrue(Dsp.beatsFromEnergy(FloatArray(100) { 5f }, 23.2).isEmpty())
        assertTrue(Dsp.beatsFromEnergy(FloatArray(0), 23.2).isEmpty())
        assertTrue(Dsp.beatsFromEnergy(FloatArray(1) { 1f }, 23.2).isEmpty())
        assertTrue(Dsp.beatsFromEnergy(FloatArray(10) { 1f }, 0.0).isEmpty())
    }

    @Test
    fun segmentsStayInsideTheLimits() {
        val segs = Dsp.segmentsFromBeats(listOf(1000, 2000, 3000), 4000)
        assertEquals(4, segs.size)
        assertTrue(segs.all { it in 300..5000 })
        assertEquals(4000, segs.sum())

        val noBeats = Dsp.segmentsFromBeats(emptyList(), 12000)
        assertEquals(12000, noBeats.sum())
        assertTrue(noBeats.all { it <= 5000 })

        val beatsAtZero = Dsp.segmentsFromBeats(listOf(0, 0, 5), 2000)
        assertEquals(2000, beatsAtZero.sum())

        val beyond = Dsp.segmentsFromBeats(listOf(5000, 9000), 3000)
        assertEquals(3000, beyond.sum())
        assertTrue(beyond.all { it > 0 })

        val empty = Dsp.segmentsFromBeats(emptyList(), 0)
        assertEquals(1, empty.size)
        assertTrue(empty[0] > 0)
    }

    // ---------------------------------------------------- splitting a frame across buffers

    @Test
    fun chunksAlwaysAddUpToTheFrame() {
        val totals = intArrayOf(1, 2, 63, 64, 65, 1000, 65535, 65536, 65537, 3_110_400)
        val caps = intArrayOf(1, 2, 7, 1024, 65536, 131072, 1 shl 20)
        for (t in totals) {
            for (c in caps) {
                val parts = Dsp.chunksFor(t, c)
                assertEquals("total=$t cap=$c", t, parts.sum())
                assertTrue("total=$t cap=$c empty", parts.isNotEmpty())
                assertTrue("total=$t cap=$c too big", parts.all { it in 1..c })
                assertEquals("total=$t cap=$c count", (t + c - 1) / c, parts.size)
            }
        }
    }

    @Test
    fun aFrameSmallerThanTheBufferIsOnePiece() {
        assertEquals(1, Dsp.chunksFor(1000, 65536).size)
        assertEquals(1000, Dsp.chunksFor(1000, 65536)[0])
        assertEquals(1, Dsp.chunksFor(1, 1)[0])
    }

    @Test
    fun nothingToCopyIsNoPieces() {
        assertEquals(0, Dsp.chunksFor(0, 1024).size)
        assertEquals(0, Dsp.chunksFor(-5, 1024).size)
    }

    @Test
    fun aFullHdYuvFrameFitsAnyBufferSize() {
        val frame = 1920 * 1080 * 3 / 2          // one YUV420 frame, the ByteBuffer-mode size
        for (cap in intArrayOf(4096, 65536, 262144, 1 shl 20)) {
            val parts = Dsp.chunksFor(frame, cap)
            assertEquals(frame, parts.sum())
            assertTrue(parts.all { it <= cap })
            // 1080p is ~3 MB: a 64 KB buffer needs 48 pieces, a 1 MB buffer needs 3
            assertEquals((frame + cap - 1) / cap, parts.size)
        }
        assertEquals(48, Dsp.chunksFor(frame, 65536).size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun aZeroCapacityBufferIsRejected() {
        Dsp.chunksFor(100, 0)
    }

    // ---------------------------------------------------------------- fade in

    @Test
    fun fadeInStartsSilentAndReachesFull() {
        val frames = 1000
        val ch = 2
        val bytes = ByteArray(frames * ch * 2) { 0x40 }
        Dsp.fadeInInPlace(bytes, frames, 0L, 500L, ch)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, bb.getShort(0).toInt())
        val first = bb.getShort(100 * ch * 2).toInt()
        val mid = bb.getShort(250 * ch * 2).toInt()
        val after = bb.getShort(700 * ch * 2).toInt()
        assertTrue("first=$first mid=$mid after=$after", first in 1 until mid)
        assertTrue("mid=$mid after=$after", mid in 1 until after)
        assertEquals(0x4040, after)
    }

    @Test
    fun fadeInLeavesEverythingElseAlone() {
        val ch = 1
        val bytes = ByteArray(400 * 2) { 0x40 }
        Dsp.fadeInInPlace(bytes, 400, 600L, 500L, ch)   // starts after the fade: nothing changes
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x4040, bb.getShort(0).toInt() and 0xFFFF)
        Dsp.fadeInInPlace(bytes, 0, 0L, 500L, ch)
        Dsp.fadeInInPlace(bytes, 10, 0L, 0L, ch)
        Dsp.fadeInInPlace(ByteArray(0), 10, 0L, 100L, ch)
    }

    @Test
    fun fadeInAndFadeOutCoverAShortSelection() {
        val frames = 200
        val ch = 2
        val bytes = ByteArray(frames * ch * 2) { 0x40 }
        Dsp.fadeInInPlace(bytes, frames, 0L, 150L, ch)
        Dsp.fadeOutInPlace(bytes, frames, 0L, frames.toLong(), 150L, ch)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, bb.getShort(0).toInt())
        assertTrue(bb.getShort((frames - 1) * ch * 2).toInt() < 0x4040)
    }
}
