package com.gipril.picturesong

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface

/** thrown when the user cancels the export */
class ExportCancelled : RuntimeException("اتلغى التصدير")

/** One GL context that can draw on a window: the preview's surface, or the encoder's input. */
class Egl(recordable: Boolean) {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val config: EGLConfig
    private val context: EGLContext
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    /** keeps the context current while there is no window */
    private val idle: EGLSurface

    init {
        val v = IntArray(2)
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) throw IllegalStateException("EGL مش متاح")
        val attrs = ArrayList<Int>()
        attrs += listOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT
        )
        if (recordable) attrs += listOf(0x3142, 1)
        attrs += EGL14.EGL_NONE
        val got = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attrs.toIntArray(), 0, got, 0, 1, n, 0) || n[0] < 1) throw IllegalStateException("EGL config مش متاح")
        config = got[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, idle, idle, context)
    }

    fun attach(s: Surface) {
        detach()
        surface = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)
        if (surface == EGL14.EGL_NO_SURFACE) throw IllegalStateException("EGL surface مش متاح")
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw IllegalStateException("EGL makeCurrent فشل")
    }

    fun detach() {
        if (surface == EGL14.EGL_NO_SURFACE) return
        EGL14.eglMakeCurrent(display, idle, idle, context)
        EGL14.eglDestroySurface(display, surface)
        surface = EGL14.EGL_NO_SURFACE
    }

    fun time(ns: Long) { EGLExt.eglPresentationTimeANDROID(display, surface, ns) }

    fun swap(): Boolean = EGL14.eglSwapBuffers(display, surface)

    fun release() {
        try {
            detach()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, idle)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
        } catch (t: Throwable) { }
    }
}

/** the phone's own H.264 encoder, fed from GL */
class Encoder(w: Int, h: Int, fps: Int, bitrate: Int, private val mux: Media.Muxer) {
    private val codec: MediaCodec = create(w, h) ?: throw IllegalStateException("مفيش مشفّر فيديو على الجهاز")
    val input: Surface
    private val info = MediaCodec.BufferInfo()
    private var track = -1

    init {
        val f = MediaFormat.createVideoFormat(Media.MIME_AVC, w, h)
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        f.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        input = codec.createInputSurface()
        codec.start()
    }

    fun drain(end: Boolean) {
        if (end) codec.signalEndOfInputStream()
        var quiet = 0
        while (true) {
            val o = codec.dequeueOutputBuffer(info, if (end) 10_000L else 0L)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = mux.addTrack(codec.outputFormat); continue }
            if (o < 0) { if (!end || ++quiet > 500) return; continue }
            quiet = 0
            val buf = codec.getOutputBuffer(o)!!
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
            if (info.size > 0 && track >= 0) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                mux.write(track, buf, info)
            }
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            codec.releaseOutputBuffer(o, false)
            if (eos) return
        }
    }

    fun release() {
        try { codec.stop() } catch (t: Throwable) { }
        try { codec.release() } catch (t: Throwable) { }
        try { input.release() } catch (t: Throwable) { }
    }

    companion object {
        private fun hardware(w: Int, h: Int): String? {
            try {
                for (i in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                    if (!i.isEncoder || i.supportedTypes.none { it.equals(Media.MIME_AVC, true) }) continue
                    val soft = i.name.startsWith("OMX.google.", true) || i.name.startsWith("c2.android.", true)
                    if (soft) continue
                    val vc = i.getCapabilitiesForType(Media.MIME_AVC).videoCapabilities ?: continue
                    if (vc.isSizeSupported(w, h)) return i.name
                }
            } catch (t: Throwable) { }
            return null
        }

        fun supports(w: Int, h: Int): Boolean = hardware(w, h) != null

        private fun create(w: Int, h: Int): MediaCodec? {
            hardware(w, h)?.let { try { return MediaCodec.createByCodecName(it) } catch (t: Throwable) { } }
            return try { MediaCodec.createEncoderByType(Media.MIME_AVC) } catch (t: Throwable) { null }
        }
    }
}

object Gl {
    fun program(vs: String, fs: String): Int {
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("program: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    fun texture(target: Int): Int {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(target, t[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    const val OES = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
}
