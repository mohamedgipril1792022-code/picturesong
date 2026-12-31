package com.gipril.picturesong

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.view.Surface

/**
 * A video read frame by frame into a GL texture: [advance] leaves in the texture the frame that
 * belongs to the asked moment. The preview and the export use the same reader. GL thread only.
 */
class VideoFrames(ctx: Context, uri: String) {

    val tex = Gl.texture(Gl.OES)
    val tm = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    /** a frame has been drawn into the texture */
    var ready = false
        private set

    private val pfd: ParcelFileDescriptor
    private val ex = MediaExtractor()
    private val st = SurfaceTexture(tex)
    private val surface = Surface(st)
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private val thread = HandlerThread("frames").apply { start() }
    private val lock = Object()
    private var arrived = 0

    private var inputEnd = false
    private var outputEnd = false
    private var pend = -1
    private var pendUs = 0L
    private var lastUs = -1L
    private var fed = false               // the decoder has been given something, so a seek must empty it
    private var fresh = true              // nothing taken since the last seek

    init {
        pfd = ctx.contentResolver.openFileDescriptor(Uri.parse(uri), "r") ?: throw IllegalStateException("مش قادر أفتح الفيديو")
        ex.setDataSource(pfd.fileDescriptor)
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { ex.selectTrack(i); fmt = f; break }
        }
        val f = fmt ?: throw IllegalStateException("الملف ده مش فيديو")
        st.setOnFrameAvailableListener({ synchronized(lock) { arrived++; lock.notifyAll() } }, Handler(thread.looper))
        codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(f, surface, null, 0)
        codec.start()
    }

    fun advance(us: Long) {
        if (outputEnd && pend < 0 && ready && us >= lastUs) return      // past the end: the last frame stays
        if (us < lastUs - 60_000 || us > lastUs + 1_500_000 && !fresh || fresh && lastUs < 0 && us > 0) seek(us)
        var best = -1
        var bestUs = 0L
        val until = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < until) {
            if (pend < 0 && !outputEnd) take()
            if (pend < 0) { if (outputEnd) break; continue }
            if (pendUs > us && !(fresh && best < 0)) break
            if (best >= 0) codec.releaseOutputBuffer(best, false)
            best = pend; bestUs = pendUs; pend = -1
            if (fresh && bestUs > us) break
        }
        if (best >= 0) {
            val before = synchronized(lock) { arrived }
            codec.releaseOutputBuffer(best, true)
            synchronized(lock) {
                val stop = System.currentTimeMillis() + 2000
                while (arrived == before && System.currentTimeMillis() < stop) lock.wait(100)
            }
            st.updateTexImage()
            st.getTransformMatrix(tm)
            lastUs = bestUs
            fresh = false
            ready = true
        }
    }

    private fun seek(us: Long) {
        if (pend >= 0) { codec.releaseOutputBuffer(pend, false); pend = -1 }
        // emptying a decoder that has read nothing yet would throw away its own setup data
        if (fed) codec.flush()
        fed = false
        ex.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        inputEnd = false; outputEnd = false; fresh = true; lastUs = us
    }

    /** move the decoder one step; the result, if any, is left in [pend] */
    private fun take() {
        if (!inputEnd) {
            val i = codec.dequeueInputBuffer(2_000)
            if (i >= 0) {
                val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputEnd = true }
                else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                fed = true
            }
        }
        val o = codec.dequeueOutputBuffer(info, 2_000)
        if (o < 0) return
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputEnd = true
        if (info.size <= 0) { codec.releaseOutputBuffer(o, false); return }
        pend = o
        pendUs = info.presentationTimeUs
    }

    fun release() {
        try { codec.stop() } catch (t: Throwable) { }
        try { codec.release() } catch (t: Throwable) { }
        try { ex.release() } catch (t: Throwable) { }
        try { pfd.close() } catch (t: Throwable) { }
        try { surface.release(); st.release() } catch (t: Throwable) { }
        try { GLES20.glDeleteTextures(1, intArrayOf(tex), 0) } catch (t: Throwable) { }
        thread.quitSafely()
    }
}
