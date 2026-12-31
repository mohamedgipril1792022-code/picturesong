package com.gipril.picturesong

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** thrown when the user cancels the export */
class ExportCancelled : RuntimeException("اتلغى التصدير")

/**
 * The video side of both jobs: pictures are drawn with OpenGL straight into the encoder's input
 * surface, so the phone's own H.264 encoder does the work (no ffmpeg, no software encoder).
 * Nothing is allocated inside the frame loop: the quad, the texture coordinates and the colour
 * matrices are reused for every frame.
 */
class GlVideo(
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrate: Int
) {

    private lateinit var codec: MediaCodec
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uAlpha = 0
    private var uColor = 0
    private var uVignette = 0
    private var uZoom = 0
    private var uPan = 0
    private var uShift = 0
    private var uScale = 0
    private var uTex = 0
    private var texA = 0
    private var texB = 0
    private val quad: FloatBuffer
    private val tcA: FloatBuffer
    private val tcB: FloatBuffer
    private var lastA: Bitmap? = null
    private var lastB: Bitmap? = null
    private var lastTc: FloatBuffer? = null
    private var uploadedA: Bitmap? = null
    private var uploadedB: Bitmap? = null
    private val bufInfo = MediaCodec.BufferInfo()
    var trackIndex = -1
        private set
    private var muxer: Media.Muxer? = null

    init {
        val verts = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )
        quad = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(verts).position(0)
        // 4 vertices x 4 floats each (stride 16 bytes): 16 floats, not 16 bytes
        tcA = ByteBuffer.allocateDirect(TEX_COORDS_FLOATS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        tcB = ByteBuffer.allocateDirect(TEX_COORDS_FLOATS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }

    fun open(muxer: Media.Muxer) {
        this.muxer = muxer
        val format = MediaFormat.createVideoFormat(Media.MIME_AVC, width, height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        codec = createEncoder(Media.MIME_AVC, width, height)
            ?: throw IllegalStateException("مفيش مشفّر فيديو على الجهاز")
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        setupEgl(surface)
        setupGl()
    }

    private fun setupEgl(surface: android.view.Surface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) throw IllegalStateException("EGL مش متاح")
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, attrs, 0, configs, 0, 1, num, 0) || num[0] < 1)
            throw IllegalStateException("EGL config مش متاح")
        val ctxAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttrs, 0)
        val surfAttrs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], surface, surfAttrs, 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) throw IllegalStateException("EGL surface مش متاح")
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext))
            throw IllegalStateException("EGL makeCurrent فشل")
    }

    private fun setupGl() {
        val vs = """
            attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;
            uniform vec2 uShift; uniform float uScale;
            void main(){ vTex = aTex; gl_Position = vec4(aPos.xy * uScale + uShift, aPos.z, 1.0); }
        """.trimIndent()
        val fs = """
            precision mediump float; varying vec2 vTex;
            uniform sampler2D uTex; uniform float uAlpha; uniform mat4 uColor;
            uniform float uVignette; uniform float uZoom; uniform vec2 uPan;
            void main(){
                vec2 tc = (vTex - 0.5) / uZoom + 0.5 + uPan;
                vec4 c = texture2D(uTex, tc);
                vec4 cc = uColor * vec4(c.rgb, 1.0);
                float d = distance(vTex, vec2(0.5));
                float vig = 1.0 - uVignette * smoothstep(0.30, 0.85, d);
                gl_FragColor = vec4(clamp(cc.rgb * vig, 0.0, 1.0), uAlpha);
            }
        """.trimIndent()
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, v); GLES20.glAttachShader(program, f); GLES20.glLinkProgram(program)
        aPos = GLES20.glGetAttribLocation(program, "aPos")
        aTex = GLES20.glGetAttribLocation(program, "aTex")
        uAlpha = GLES20.glGetUniformLocation(program, "uAlpha")
        uColor = GLES20.glGetUniformLocation(program, "uColor")
        uVignette = GLES20.glGetUniformLocation(program, "uVignette")
        uZoom = GLES20.glGetUniformLocation(program, "uZoom")
        uPan = GLES20.glGetUniformLocation(program, "uPan")
        uShift = GLES20.glGetUniformLocation(program, "uShift")
        uScale = GLES20.glGetUniformLocation(program, "uScale")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        texA = newTexture(); texB = newTexture()
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(program)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("shader: " + GLES20.glGetShaderInfoLog(s))
        return s
    }

    private fun newTexture(): Int {
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    /** the picture is scaled to cover the frame (no black bars); written into a reused buffer */
    private fun fillTexCoords(buf: FloatBuffer, bmp: Bitmap) {
        require(buf.capacity() >= TEX_COORDS_FLOATS) { "texture coord buffer is too small: " + buf.capacity() }
        val frameAspect = width.toFloat() / height
        val imgAspect = bmp.width.toFloat() / bmp.height
        var u0 = 0f; var v0 = 0f; var u1 = 1f; var v1 = 1f
        if (imgAspect > frameAspect) {
            val keep = frameAspect / imgAspect
            u0 = (1 - keep) / 2f; u1 = 1f - u0
        } else {
            val keep = imgAspect / frameAspect
            v0 = (1 - keep) / 2f; v1 = 1f - v0
        }
        android.util.Log.i(
            "picturesong",
            "picturesong: frame " + width + "x" + height + " · picture " + bmp.width + "x" + bmp.height +
                " · crop u " + u0 + ".." + u1 + " v " + v0 + ".." + v1
        )
        buf.clear()
        buf.put(-1f); buf.put(-1f); buf.put(u0); buf.put(v1)
        buf.put(1f); buf.put(-1f); buf.put(u1); buf.put(v1)
        buf.put(-1f); buf.put(1f); buf.put(u0); buf.put(v0)
        buf.put(1f); buf.put(1f); buf.put(u1); buf.put(v0)
        buf.position(0)
    }

    private fun draw(
        bmp: Bitmap,
        tex: Int,
        tc: FloatBuffer,
        color: FloatArray,
        zoom: Float,
        panX: Float,
        panY: Float,
        alpha: Float,
        shiftX: Float,
        shiftY: Float,
        scale: Float,
        vignette: Float,
        slot: Int
    ) {
        // upload a picture once, not on every frame: this was the biggest cost in the export
        val already = if (slot == 0) uploadedA === bmp else uploadedB === bmp
        if (!already) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            if (slot == 0) uploadedA = bmp else uploadedB = bmp
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        if (tc !== lastTc) {
            // each vertex is four floats (x, y, u, v). The texture attribute must start at u,
            // eight bytes in: reading from the start fed the position in as the texture coordinate,
            // which ignored the crop (the picture was stretched) and turned it upside down.
            tc.position(2)
            GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, tc)
            tc.position(0)
            lastTc = tc
        }
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uAlpha, alpha.coerceIn(0f, 1f))
        GLES20.glUniformMatrix4fv(uColor, 1, false, color, 0)
        GLES20.glUniform1f(uVignette, vignette.coerceIn(0f, 1f))
        GLES20.glUniform1f(uZoom, if (zoom <= 0f) 1f else zoom)
        GLES20.glUniform2f(uPan, panX, panY)
        GLES20.glUniform2f(uShift, shiftX, shiftY)
        GLES20.glUniform1f(uScale, if (scale <= 0f) 1f else scale)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** draw one frame: the base picture, then the next one over it (fade / slide / zoom) */
    fun frame(
        a: Bitmap,
        aColor: FloatArray,
        aZoom: Float,
        aPanX: Float,
        aPanY: Float,
        b: Bitmap?,
        bColor: FloatArray,
        bAlpha: Float,
        bShiftX: Float,
        bScale: Float,
        ptsUs: Long
    ) {
        if (a !== lastA) { fillTexCoords(tcA, a); lastA = a }
        GLES20.glUseProgram(program)
        draw(a, texA, tcA, aColor, aZoom, aPanX, aPanY, 1f, 0f, 0f, 1f, 0f, 0)
        if (b != null && bAlpha > 0.01f) {
            if (b !== lastB) { fillTexCoords(tcB, b); lastB = b }
            draw(b, texB, tcB, bColor, 1f, 0f, 0f, bAlpha, bShiftX, 0f, bScale, 0f, 1)
        }
        EGLExt.presentationTime(eglDisplay, eglSurface, ptsUs * 1000L)
        if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) throw IllegalStateException("swap فشل")
    }

    fun drain() {
        while (true) {
            val o = codec.dequeueOutputBuffer(bufInfo, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                trackIndex = muxer!!.addTrack(codec.outputFormat)
                continue
            }
            if (o < 0) return
            val buf = codec.getOutputBuffer(o)!!
            if (bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) bufInfo.size = 0
            if (bufInfo.size > 0 && trackIndex >= 0) {
                if (bufInfo.offset + bufInfo.size > buf.capacity())
                    throw IllegalStateException("output buffer " + buf.capacity() + " أصغر من العيّنة " + bufInfo.size)
                buf.position(bufInfo.offset); buf.limit(bufInfo.offset + bufInfo.size)
                muxer!!.write(trackIndex, buf, bufInfo)
            }
            codec.releaseOutputBuffer(o, false)
            if (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    fun finish() {
        codec.signalEndOfInputStream()
        var guard = 0
        var done = false
        while (!done && guard++ < 400) {
            val o = codec.dequeueOutputBuffer(bufInfo, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                trackIndex = muxer!!.addTrack(codec.outputFormat)
                continue
            }
            if (o < 0) continue
            val buf = codec.getOutputBuffer(o)!!
            if (bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) bufInfo.size = 0
            if (bufInfo.size > 0 && trackIndex >= 0) {
                if (bufInfo.offset + bufInfo.size > buf.capacity())
                    throw IllegalStateException("output buffer " + buf.capacity() + " أصغر من العيّنة " + bufInfo.size)
                buf.position(bufInfo.offset); buf.limit(bufInfo.offset + bufInfo.size)
                muxer!!.write(trackIndex, buf, bufInfo)
            }
            done = (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
            codec.releaseOutputBuffer(o, false)
        }
        releaseGl()
        try { codec.stop() } catch (e: Exception) {}
        try { codec.release() } catch (e: Exception) {}
    }

    /** stop right away when the user cancels: no draining, just close everything */
    fun abort() {
        try { codec.stop() } catch (e: Exception) {}
        try { codec.release() } catch (e: Exception) {}
        releaseGl()
    }

    private fun releaseGl() {
        try {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        } catch (t: Throwable) { }
    }

    companion object {
        const val EGL_RECORDABLE_ANDROID = 0x3142

        /** 4 vertices x (u, v, u, v) — the shader reads 4 floats per vertex */
        const val TEX_COORDS_FLOATS = 16

        /** a hardware H.264 encoder that can do this size, if the phone has one */
        fun hardwareSupports(w: Int, h: Int): Boolean {
            try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (!info.isEncoder || !info.isHardwareAccelerated) continue
                    for (type in info.supportedTypes) {
                        if (!type.equals(Media.MIME_AVC, true)) continue
                        val caps = info.getCapabilitiesForType(type)
                        val vc = caps.videoCapabilities ?: continue
                        if (vc.isSizeSupported(w, h)) return true
                    }
                }
            } catch (t: Throwable) { }
            return false
        }

        private fun createEncoder(mime: String, w: Int, h: Int): MediaCodec? {
            try {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (!info.isEncoder || !info.isHardwareAccelerated) continue
                    for (type in info.supportedTypes) {
                        if (!type.equals(mime, true)) continue
                        val caps = info.getCapabilitiesForType(type)
                        val vc = caps.videoCapabilities ?: continue
                        if (vc.isSizeSupported(w, h)) return MediaCodec.createByCodecName(info.name)
                    }
                }
            } catch (t: Throwable) { }
            // no hardware encoder at this size: the platform default is still better than failing
            return try { MediaCodec.createEncoderByType(mime) } catch (t: Throwable) { null }
        }
    }
}

/** the one EGL extension Java does not wrap */
object EGLExt {
    private var method: java.lang.reflect.Method? = null
    private var looked = false

    fun presentationTime(display: android.opengl.EGLDisplay, surface: android.opengl.EGLSurface, ns: Long) {
        if (!looked) {
            // looked up once: this runs on every frame, and a class lookup per frame is real work
            looked = true
            method = try {
                Class.forName("android.opengl.EGLExt").getMethod(
                    "eglPresentationTimeANDROID",
                    android.opengl.EGLDisplay::class.java,
                    android.opengl.EGLSurface::class.java,
                    java.lang.Long.TYPE
                )
            } catch (t: Throwable) {
                null
            }
        }
        val m = method ?: return   // older devices: the swap time becomes the frame timestamp
        try {
            m.invoke(null, display, surface, ns)
        } catch (t: Throwable) {
        }
    }
}
