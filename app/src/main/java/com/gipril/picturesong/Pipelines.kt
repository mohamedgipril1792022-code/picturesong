package com.gipril.picturesong

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer

/** A single untouched video with a new song: the picture is copied as it is, with no new encoding. */
object Pipelines {

    /** a failure that says which step broke: صوت / فيديو / مزج / ملف */
    private fun fail(step: String, t: Throwable): Nothing =
        throw RuntimeException("فشل " + step + ": " + t.javaClass.simpleName + " — " + (t.message ?: ""), t)

    /** keep the video track exactly as it is and put the song in place of its sound */
    fun replaceAudio(
        ctx: Context,
        video: Uri,
        song: Uri,
        mixOriginal: Boolean,
        originalGain: Float,
        trimStartMs: Long,
        trimEndMs: Long,
        fadeInMs: Long,
        fadeOutMs: Long,
        out: File,
        isCancelled: () -> Boolean,
        onProgress: (percent: Int, fps: Float, etaSeconds: Int) -> Unit
    ) {
        val pcmFile = File(ctx.cacheDir, "song-" + System.currentTimeMillis() + ".raw")
        var pcm = try {
            Media.decodeAudioToFile(ctx, song, pcmFile)
        } catch (t: Throwable) {
            fail("فك الأغنية", t)
        }
        var extraFile: File? = null
        var mixedFile: File? = null
        try {
            if (mixOriginal) {
                val origFile = File(ctx.cacheDir, "orig-" + System.currentTimeMillis() + ".raw")
                extraFile = origFile
                // a video with no audio track simply has nothing to mix: that is not an error
                val orig = try { Media.decodeAudioToFile(ctx, video, origFile) } catch (t: Throwable) { null }
                if (orig != null) {
                    val outFile = File(ctx.cacheDir, "mixed-" + System.currentTimeMillis() + ".raw")
                    mixedFile = outFile
                    pcm = try {
                        Media.mixToFile(pcm, orig, originalGain, outFile)
                    } catch (t: Throwable) {
                        fail("مزج الصوت", t)
                    }
                }
            }
            val ex = MediaExtractor()
            val pfd = ctx.contentResolver.openFileDescriptor(video, "r")
                ?: throw IllegalStateException("مش قادر أفتح الفيديو")
            ex.setDataSource(pfd.fileDescriptor)
            var vIdx = -1
            var vFmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("video/")) { vIdx = i; vFmt = f; break }
            }
            require(vIdx >= 0 && vFmt != null) { "الملف ده مش فيديو" }
            ex.selectTrack(vIdx)
            val fmt = vFmt!!
            val vDurUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L

            val mux = Media.Muxer(out.absolutePath)
            var aac: Media.AacTrack? = null
            try {
                if (fmt.containsKey(MediaFormat.KEY_ROTATION)) mux.turn(fmt.getInteger(MediaFormat.KEY_ROTATION))
                val vTrack = mux.addTrack(fmt)
                val startFrame = trimStartMs * pcm.rate / 1000
                val endFrame = if (trimEndMs > 0) trimEndMs * pcm.rate / 1000 else pcm.frames
                val limit = (endFrame - startFrame).coerceAtLeast(0L)
                val fadeFrames = (fadeOutMs * pcm.rate / 1000).coerceAtMost(limit)
                val fadeInFrames = (fadeInMs * pcm.rate / 1000).coerceAtMost(limit)
                val aacTrack = Media.AacTrack(pcm, mux, startFrame, limit, fadeFrames, fadeInFrames)
                aac = aacTrack
                val info = MediaCodec.BufferInfo()
                var lastUs = 0L
                var wrote = 0L
                val cap = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
                    maxOf(fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), 1 shl 20) else (1 shl 21)
                val buf = ByteBuffer.allocate(cap)
                val t0 = System.currentTimeMillis()
                while (true) {
                    if (isCancelled()) throw ExportCancelled()
                    buf.clear()
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    val us = ex.sampleTime
                    info.set(0, size, us, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    try {
                        mux.write(vTrack, buf, info)
                    } catch (t2: Throwable) {
                        fail("نسخ الفيديو", t2)
                    }
                    lastUs = us
                    try {
                        aacTrack.pump(us / 1000L, false)
                    } catch (t2: Throwable) {
                        fail("ترميز الصوت", t2)
                    }
                    ex.advance()
                    wrote++
                    if (vDurUs > 0 && wrote % 30L == 0L) {
                        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                        val pct = (us * 100 / vDurUs).toInt().coerceIn(0, 100)
                        val rate = wrote * 1000f / elapsed
                        val eta = (((vDurUs - us) / 1_000_000.0) / rate.coerceAtLeast(0.1f)).toInt().coerceAtLeast(0)
                        onProgress(pct, rate, eta)
                    }
                }
                if (wrote == 0L) throw IllegalStateException("الفيديو فاضي")
                try {
                    aacTrack.pump(lastUs / 1000L, true)
                    aacTrack.finish()
                } catch (t2: Throwable) {
                    fail("إنهاء الملف", t2)
                }
                onProgress(100, 0f, 0)
            } finally {
                try { aac?.release() } catch (e: Exception) {}
                try { ex.release() } catch (e: Exception) {}
                try { pfd.close() } catch (e: Exception) {}
                mux.release()
            }
        } finally {
            pcmFile.delete()
            extraFile?.delete()
            mixedFile?.delete()
        }
    }
}
