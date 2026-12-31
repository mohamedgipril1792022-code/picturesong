package com.gipril.picturesong

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Draws the film at any moment. Each clip is drawn into its own texture (picture or video, colours,
 * words), the two sides of a transition are joined by one shader, and the frame and signature go on
 * top. The preview and the export run exactly this. GL thread only.
 */
class Scene(private val ctx: Context, private val w: Int, private val h: Int, private val strict: Boolean) {

    private class Tex(val id: Int, val x: Float, val y: Float, val w: Float, val h: Float)
    private class Art1(val bm: Bitmap?, val x: Float, val y: Float)

    private class Draw(oes: Boolean) {
        val prog = Gl.program(QUAD_VS, if (oes) QUAD_FS.replace("//EXT", "#extension GL_OES_EGL_image_external : require").replace("sampler2D", "samplerExternalOES") else QUAD_FS)
        val aPos = GLES20.glGetAttribLocation(prog, "aPos")
        val aUv = GLES20.glGetAttribLocation(prog, "aUv")
        val uTm = GLES20.glGetUniformLocation(prog, "uTm")
        val uTex = GLES20.glGetUniformLocation(prog, "uTex")
        val uColor = GLES20.glGetUniformLocation(prog, "uColor")
        val uAlpha = GLES20.glGetUniformLocation(prog, "uAlpha")
    }

    private val flat = Draw(false)
    private val ext = Draw(true)
    private val join = Gl.program(JOIN_VS, JOIN_FS)
    private val buf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val fbo = IntArray(2)
    private val fboTex = IntArray(2)
    private val same = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private val pool: ExecutorService = Executors.newFixedThreadPool(2)
    private val waiting = HashMap<String, Future<Art1>>()
    private val texs = object : LinkedHashMap<String, Tex>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Tex>): Boolean {
            if (size <= 8) return false
            drop(e.value)
            return true
        }
    }

    private var plan: Plan? = null
    private var video: VideoFrames? = null
    private var videoUri = ""
    private var badVideo = ""
    private var resting = false

    init {
        GLES20.glGenFramebuffers(2, fbo, 0)
        for (i in 0..1) {
            fboTex[i] = Gl.texture(GLES20.GL_TEXTURE_2D)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTex[i], 0)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    fun setPlan(p: Plan) { plan = p }

    private fun drop(t: Tex) { if (t.id != 0) GLES20.glDeleteTextures(1, intArrayOf(t.id), 0) }

    // ------------------------------------------------------------------ one frame

    /** [still]: the film is paused, so the words are shown in place and not on their way in */
    fun draw(t: Long, outW: Int, outH: Int, still: Boolean = false) {
        resting = still
        val pl = plan ?: return
        if (pl.slots.isEmpty()) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }
        val m = Timeline.at(pl.slots, t)
        clip(0, pl, m.cur, t)
        var kind = 0
        if (m.next >= 0) {
            clip(1, pl, m.next, t)
            kind = Effects.resolveTransition(pl.p.clips[pl.slots[m.next].clip].trans, pl.p.transition, m.next)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, outW, outH)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(join)
        val pos = GLES20.glGetAttribLocation(join, "aPos")
        put(-1f, -1f, 0f, 0f, 1f, -1f, 0f, 0f, -1f, 1f, 0f, 0f, 1f, 1f, 0f, 0f)
        GLES20.glEnableVertexAttribArray(pos)
        buf.position(0); GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[1])
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex[0])
        GLES20.glUniform1i(GLES20.glGetUniformLocation(join, "uA"), 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(join, "uB"), 1)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(join, "p"), if (m.next >= 0) m.p else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(join, "aspect"), w.toFloat() / h)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(join, "kind"), if (m.next >= 0) kind.toFloat() else 0f)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        if (Art.hasOverlay(pl.p)) {
            val p = pl.p
            val key = "o|" + p.frame + "|" + p.sign + "|" + p.logo + "|" + p.signPos
            val o = tex(key) { Art1(Art.overlay(ctx, p, w, h), 0f, 0f) }
            if (o.id != 0) quad(flat, GLES20.GL_TEXTURE_2D, o.id, same, 0f, 0f, w.toFloat(), h.toFloat(), 0, 0f, 0f, 1f, 1f, Effects.IDENTITY, 1f)
        }
        prefetch(pl, m.cur + 1)
    }

    private fun clip(side: Int, pl: Plan, slot: Int, t: Long) {
        val s = pl.slots[slot]
        val c = pl.p.clips[s.clip]
        val local = (t - s.start).coerceIn(0L, s.dur)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[side])
        GLES20.glViewport(0, 0, w, h)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val color = Effects.colorMatrix(if (c.kind == Clip.CARD) 0 else c.filter)
        val still = tex(stillKey(c, pl.p)) { Art1(Art.still(ctx, c, pl.p, w, h, strict), 0f, 0f) }
        var u0 = 0f; var v0 = 0f; var u1 = 1f; var v1 = 1f
        if (c.motion && c.kind == Clip.IMAGE) {
            val p = local.toFloat() / s.dur
            val z = 1f + (Frames.KEN_BURNS_ZOOM - 1f) * p
            val px = (if (slot % 2 == 0) 1f else -1f) * 0.015f * p
            val py = -0.010f * p
            u0 = 0.5f - 0.5f / z + px; u1 = 0.5f + 0.5f / z + px
            v0 = 0.5f - 0.5f / z + py; v1 = 0.5f + 0.5f / z + py
        }
        quad(flat, GLES20.GL_TEXTURE_2D, still.id, same, 0f, 0f, w.toFloat(), h.toFloat(), 0, u0, v0, u1, v1, color, 1f)
        // the clip that is coming in shows its first picture, so only one video is ever being read
        if (c.kind == Clip.VIDEO && side == 0) film(c, local, pl.p, color)
        text(c, s, local)
    }

    private fun film(c: Clip, local: Long, p: Project, color: FloatArray) {
        try {
            if (badVideo == c.uri) return
            if (videoUri != c.uri) {
                video?.release(); video = null
                videoUri = c.uri
                video = VideoFrames(ctx, c.uri)
            }
            val v = video ?: return
            v.advance((c.inMs + local) * 1000)
            if (!v.ready) return
            // the shape comes from the still, which already carries the video's own turn
            val src = Art.source(ctx, c, w, h) ?: return
            val turned = c.rot % 180 != 0
            val iw = if (turned) src.height else src.width
            val ih = if (turned) src.width else src.height
            val r = Frames.rect(Frames.place(iw, ih, w, h, p.whole, false, c.zoom, c.offX, c.offY), iw, ih)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
            quad(ext, Gl.OES, v.tex, v.tm, r[0], r[1], r[2], r[3], c.rot, 0f, 0f, 1f, 1f, color, 1f)
        } catch (t: Throwable) {
            Log.w("picturesong", "video read failed", t)
            if (strict) throw t
            badVideo = c.uri
            try { video?.release() } catch (x: Throwable) { }
            video = null; videoUri = ""
        }
    }

    private fun text(c: Clip, s: Timeline.Slot, local: Long) {
        if (c.text.isBlank()) return
        val tx = tex(textKey(c)) { Art.words(ctx, c, w, h).let { if (it == null) Art1(null, 0f, 0f) else Art1(it.bitmap, it.x, it.y) } }
        if (tx.id == 0) return
        val inn = if (c.textAnim == 0 || resting) 1f else ease(((local - 150f) / minOf(700f, s.dur * 0.35f)).coerceIn(0f, 1f))
        if (inn <= 0f) return
        var x = tx.x; var y = tx.y; var tw = tx.w; var th = tx.h
        var a = 1f
        var u0 = 0f
        when (c.textAnim) {
            1 -> a = inn
            2 -> { a = inn; y += (1f - inn) * h * 0.06f }
            3 -> { a = inn; val k = 0.6f + 0.4f * inn; x += tw * (1f - k) / 2f; y += th * (1f - k) / 2f; tw *= k; th *= k }
            4 -> { u0 = 1f - inn; x += tw * u0; tw *= inn }       // opened from the right, the way Arabic is read
        }
        quad(flat, GLES20.GL_TEXTURE_2D, tx.id, same, x, y, x + tw, y + th, 0, u0, 0f, 1f, 1f, Effects.IDENTITY, a)
    }

    private fun ease(p: Float): Float = 1f - (1f - p) * (1f - p) * (1f - p)

    // ------------------------------------------------------------------ textures

    private fun stillKey(c: Clip, p: Project): String =
        if (c.kind == Clip.CARD) "c|" + c.palette
        else "s|" + c.uri + "|" + c.inMs + "|" + c.rot + "|" + c.zoom + "|" + c.offX + "|" + c.offY + "|" + (c.motion && c.kind == Clip.IMAGE) + "|" + p.whole + "|" + p.back

    private fun textKey(c: Clip): String =
        "t|" + c.text + "|" + c.font + "|" + c.ink + "|" + c.textSize + "|" + c.textPos + "|" + c.textStyle + "|" + c.kind

    /** made on a worker ahead of time when possible, otherwise right here */
    private fun tex(key: String, make: () -> Art1): Tex {
        texs[key]?.let { return it }
        val got = waiting.remove(key)
        val a = if (got != null) {
            try { got.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
        } else make()
        val bm = a.bm
        val t = if (bm == null) Tex(0, 0f, 0f, 0f, 0f) else {
            val id = Gl.texture(GLES20.GL_TEXTURE_2D)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bm, 0)
            Tex(id, a.x, a.y, bm.width.toFloat(), bm.height.toFloat()).also { bm.recycle() }
        }
        texs[key] = t
        return t
    }

    private fun prefetch(pl: Plan, slot: Int) {
        if (slot >= pl.slots.size) return
        val c = pl.p.clips[pl.slots[slot].clip]
        val k = stillKey(c, pl.p)
        if (!texs.containsKey(k) && !waiting.containsKey(k))
            waiting[k] = pool.submit(Callable { Art1(Art.still(ctx, c, pl.p, w, h, strict), 0f, 0f) })
        if (c.text.isNotBlank()) {
            val tk = textKey(c)
            if (!texs.containsKey(tk) && !waiting.containsKey(tk))
                waiting[tk] = pool.submit(Callable { Art.words(ctx, c, w, h).let { if (it == null) Art1(null, 0f, 0f) else Art1(it.bitmap, it.x, it.y) } })
        }
        if (waiting.size > 6) waiting.keys.filter { it != k }.take(waiting.size - 4).forEach { waiting.remove(it) }
    }

    // ------------------------------------------------------------------ drawing

    private fun put(vararg f: Float) { buf.position(0); buf.put(f); buf.position(0) }

    /** a rectangle in frame pixels from the top left; [rot] turns the picture inside it */
    private fun quad(
        d: Draw, target: Int, tex: Int, tm: FloatArray, x0: Float, y0: Float, x1: Float, y1: Float, rot: Int,
        u0: Float, v0: Float, u1: Float, v1: Float, color: FloatArray, alpha: Float
    ) {
        val l = x0 / w * 2f - 1f
        val r = x1 / w * 2f - 1f
        val t = 1f - y0 / h * 2f
        val b = 1f - y1 / h * 2f
        val ext = target == Gl.OES
        fun uv(x: Float, y: Float): Pair<Float, Float> {
            val (a, c) = Frames.unturn(x, y, rot)
            val u = u0 + (u1 - u0) * a
            val v = v0 + (v1 - v0) * c
            return u to (if (ext) 1f - v else v)           // a video texture counts from the bottom
        }
        val bl = uv(0f, 1f); val br = uv(1f, 1f); val tl = uv(0f, 0f); val tr = uv(1f, 0f)
        put(l, b, bl.first, bl.second, r, b, br.first, br.second, l, t, tl.first, tl.second, r, t, tr.first, tr.second)
        GLES20.glUseProgram(d.prog)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)      // bitmaps carry their alpha multiplied in
        GLES20.glEnableVertexAttribArray(d.aPos)
        GLES20.glEnableVertexAttribArray(d.aUv)
        buf.position(0); GLES20.glVertexAttribPointer(d.aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2); GLES20.glVertexAttribPointer(d.aUv, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, tex)
        GLES20.glUniform1i(d.uTex, 0)
        GLES20.glUniformMatrix4fv(d.uTm, 1, false, tm, 0)
        GLES20.glUniformMatrix4fv(d.uColor, 1, false, color, 0)
        GLES20.glUniform1f(d.uAlpha, alpha)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        pool.shutdownNow()
        try { video?.release() } catch (t: Throwable) { }
        for (t in texs.values) drop(t)
        texs.clear()
        GLES20.glDeleteTextures(2, fboTex, 0)
        GLES20.glDeleteFramebuffers(2, fbo, 0)
        GLES20.glDeleteProgram(flat.prog); GLES20.glDeleteProgram(ext.prog); GLES20.glDeleteProgram(join)
    }

    private companion object {
        const val QUAD_VS = """
            attribute vec2 aPos; attribute vec2 aUv; uniform mat4 uTm; varying vec2 vUv;
            void main(){ vUv = (uTm * vec4(aUv, 0.0, 1.0)).xy; gl_Position = vec4(aPos, 0.0, 1.0); }
        """
        const val QUAD_FS = """//EXT
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vUv; uniform sampler2D uTex; uniform mat4 uColor; uniform float uAlpha;
            void main(){
                vec4 c = texture2D(uTex, vUv);
                vec3 rgb = clamp((uColor * vec4(c.rgb, 1.0)).rgb, 0.0, 1.0);
                gl_FragColor = vec4(rgb * uAlpha, c.a * uAlpha);
            }
        """
        const val JOIN_VS = """
            attribute vec2 aPos; varying vec2 vUv;
            void main(){ vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
        """
        const val JOIN_FS = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            varying vec2 vUv; uniform sampler2D uA; uniform sampler2D uB;
            uniform float p; uniform float aspect; uniform float kind;
            vec4 A(vec2 c){ return texture2D(uA, c); }
            vec4 B(vec2 c){ return texture2D(uB, c); }
            vec2 turn(vec2 c, float a, float z){
                vec2 q = (c - 0.5) * vec2(aspect, 1.0);
                q = vec2(q.x * cos(a) - q.y * sin(a), q.x * sin(a) + q.y * cos(a)) / z;
                return q / vec2(aspect, 1.0) + 0.5;
            }
            void main(){
                vec2 c = vUv;
                float e = p * p * (3.0 - 2.0 * p);
                float hump = sin(3.14159 * p);
                vec4 o;
                if (p <= 0.0) o = A(c);
                else if (kind < 0.5) o = mix(A(c), B(c), e);
                else if (kind < 1.5) o = c.x < e ? B(vec2(c.x - e + 1.0, c.y)) : A(vec2(c.x - e, c.y));
                else if (kind < 2.5) o = mix(A((c - 0.5) / (1.0 + 0.3 * e) + 0.5), B((c - 0.5) / (1.3 - 0.3 * e) + 0.5), e);
                else if (kind < 3.5) o = c.y < e ? B(vec2(c.x, c.y - e + 1.0)) : A(vec2(c.x, c.y - e));
                else if (kind < 4.5) { float g = 1.05 - 1.1 * e; o = mix(A(c), B(c), smoothstep(g - 0.05, g + 0.05, c.x)); }
                else if (kind < 5.5) {
                    float far = length(vec2(aspect, 1.0)) * 0.5 + 0.06;
                    float d = length((c - 0.5) * vec2(aspect, 1.0));
                    o = mix(B(c), A(c), smoothstep(e * far - 0.05, e * far + 0.001, d));
                }
                else if (kind < 6.5) o = mix(mix(A(c), B(c), step(0.5, p)), vec4(1.0), hump * hump * hump);
                else if (kind < 7.5) o = mix(A(c), B(c), step(0.5, p)) * vec4(vec3(abs(2.0 * p - 1.0)), 1.0);
                else if (kind < 8.5) {
                    o = vec4(0.0);
                    for (int i = 0; i < 10; i++) {
                        vec2 q = (c - 0.5) * (1.0 - hump * 0.030 * float(i)) + 0.5;
                        o += mix(A(q), B(q), e);
                    }
                    o /= 10.0;
                }
                else if (kind < 9.5) o = mix(A(c), B(c), step(1.0 - e, fract(c.x * 7.0)));
                else if (kind < 10.5) o = p < 0.5 ? mix(A(turn(c, e * 1.2, 1.0 + 1.6 * e)), vec4(0.0, 0.0, 0.0, 1.0), e * 0.3)
                    : mix(B(turn(c, (e - 1.0) * 1.2, 1.0 + 1.6 * (1.0 - e))), vec4(0.0, 0.0, 0.0, 1.0), (1.0 - e) * 0.3);
                else if (kind < 11.5) {
                    float g = e * 0.5;
                    if (abs(c.x - 0.5) < g) o = B((c - 0.5) / (1.25 - 0.25 * e) + 0.5);
                    else o = A(vec2(c.x < 0.5 ? c.x + g : c.x - g, c.y));
                }
                else {
                    float z = hump * 0.07 + 0.0006;
                    vec2 k = vec2(z / aspect, z);
                    vec2 q = (floor(c / k) + 0.5) * k;
                    o = mix(A(q), B(q), step(0.5, p));
                }
                gl_FragColor = vec4(o.rgb, 1.0);
            }
        """
    }
}
