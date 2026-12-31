package com.gipril.picturesong

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/** Plays the film on the screen with its sound, drawn by the same [Scene] the export uses. */
class Preview(private val ctx: Context, private val onPlan: (Plan) -> Unit, private val onTime: (Long, Boolean) -> Unit) : SurfaceHolder.Callback {

    private val ui = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("preview").apply { start() }
    private val gl = Handler(thread.looper)
    private val worker = Executors.newSingleThreadExecutor()

    // the GL thread's own
    private var egl: Egl? = null
    private var scene: Scene? = null
    private var sceneW = 0
    private var sceneH = 0
    private var hasWindow = false
    private var outW = 0
    private var outH = 0

    // shared, written on the main thread
    @Volatile private var plan: Plan? = null
    @Volatile private var playing = false
    @Volatile private var pos = 0L
    @Volatile private var base = 0L
    @Volatile private var gen = 0

    private val song = Lane()
    private val voice = Lane()
    private val film = Lane()

    val isPlaying: Boolean get() = playing
    val time: Long get() = pos
    val current: Plan? get() = plan

    /** [quick]: only the look of a clip changed, so the timeline is kept while a finger is moving */
    fun setProject(p: Project, quick: Boolean = false, then: (() -> Unit)? = null) {
        val g = ++gen
        val old = plan
        if (quick && old != null && old.p.clips.size == p.clips.size) {
            plan = Plan(p.copy(), old.slots, old.total, old.w, old.h, old.songLen)
            redraw()
            return
        }
        worker.execute {
            val np = try { Planner.build(ctx, p) } catch (t: Throwable) { Log.w("picturesong", "plan failed", t); null } ?: return@execute
            ui.post {
                if (g != gen) return@post
                plan = np
                pos = pos.coerceIn(0L, maxOf(0L, np.total - 1))
                base = System.nanoTime() / 1_000_000 - pos
                if (np.slots.isEmpty()) pause()
                onPlan(np)
                onTime(pos, playing)
                redraw()
                then?.invoke()
            }
        }
    }

    fun play() {
        val pl = plan ?: return
        if (pl.slots.isEmpty() || playing) return
        if (pos >= pl.total - 50) pos = 0
        base = System.nanoTime() / 1_000_000 - pos
        playing = true
        ui.removeCallbacks(tick); ui.post(tick)
        redraw()
    }

    fun pause() {
        playing = false
        ui.removeCallbacks(tick)
        song.stop(); voice.stop(); film.stop()
        onTime(pos, false)
    }

    fun seek(t: Long) {
        val pl = plan ?: return
        pos = t.coerceIn(0L, maxOf(0L, pl.total - 1))
        base = System.nanoTime() / 1_000_000 - pos
        song.stop(); voice.stop(); film.stop()
        onTime(pos, playing)
        redraw()
    }

    fun release() {
        pause()
        song.release(); voice.release(); film.release()
        gen++
        worker.shutdownNow()
        gl.removeCallbacksAndMessages(null)
        gl.post { closeScene(); egl?.release(); egl = null }
        thread.quitSafely()
    }

    // ------------------------------------------------------------------ sound: follows the clock on the main thread

    var silent = false

    private val tick = object : Runnable {
        override fun run() {
            val pl = plan
            if (!playing || pl == null) return
            pos = System.nanoTime() / 1_000_000 - base
            if (pos >= pl.total) {
                pos = maxOf(0L, pl.total - 1)
                pause()
                redraw()
                return
            }
            val p = pl.p
            if (!silent) {
                val g = Sound.songGain(pl, pos)
                if (p.song.isNotBlank() && pl.songLen > 0) song.follow(Uri.parse(p.song), p.trimStartMs + pos % pl.songLen, g) else song.stop()
                val inVoice = p.voice.isNotBlank() && pos >= p.voiceAtMs && pos < p.voiceAtMs + p.voiceMs
                if (inVoice) voice.follow(Uri.fromFile(File(p.voice)), pos - p.voiceAtMs, 1f) else voice.stop()
                val s = pl.slots[Timeline.indexAt(pl.slots, pos)]
                val c = p.clips[s.clip]
                val at = c.inMs + pos - s.start
                val vg = Sound.videoGain(p)
                if (c.kind == Clip.VIDEO && vg > 0f && at < c.srcMs - 100) film.follow(Uri.parse(c.uri), at, vg) else film.stop()
            }
            onTime(pos, true)
            ui.postDelayed(this, 40)
        }
    }

    /** one player that is kept near the film's clock */
    private inner class Lane {
        private var mp: MediaPlayer? = null
        private var uri: Uri? = null
        private var ready = false
        private var fixedAt = 0L
        private var bad: Uri? = null

        fun follow(u: Uri, at: Long, gain: Float) {
            if (u == bad) return
            if (u != uri) {
                release()
                uri = u; ready = false
                val m = MediaPlayer()
                mp = m
                try {
                    m.setDataSource(ctx, u)
                    m.setOnPreparedListener { if (mp === m) ready = true }
                    m.setOnErrorListener { _, _, _ -> bad = u; true }
                    m.prepareAsync()
                } catch (t: Throwable) { bad = u; release() }
                return
            }
            val m = mp ?: return
            if (!ready) return
            try {
                val v = gain.coerceIn(0f, 1f)
                m.setVolume(v, v)
                val now = System.currentTimeMillis()
                if (!m.isPlaying) {
                    if (now - fixedAt < 400) return
                    m.seekTo(at.toInt()); m.start(); fixedAt = now
                } else if (abs(m.currentPosition - at) > 220 && now - fixedAt > 1500) {
                    m.seekTo(at.toInt() + 60); fixedAt = now
                }
            } catch (t: Throwable) { bad = u }
        }

        fun stop() { try { if (ready && mp?.isPlaying == true) mp?.pause() } catch (t: Throwable) { }; fixedAt = 0 }

        fun release() {
            try { mp?.release() } catch (t: Throwable) { }
            mp = null; uri = null; ready = false
        }
    }

    // ------------------------------------------------------------------ picture

    private val drawOne = Runnable { frame() }

    fun redraw() { gl.removeCallbacks(drawOne); gl.post(drawOne) }

    private fun frame() {
        val e = egl ?: return
        val pl = plan ?: return
        if (!hasWindow) return
        try {
            val k = minOf(1f, 960f / maxOf(pl.w, pl.h))
            val w = maxOf(2, (pl.w * k).toInt())
            val h = maxOf(2, (pl.h * k).toInt())
            if (scene == null || w != sceneW || h != sceneH) {
                closeScene()
                scene = Scene(ctx, w, h, false)
                sceneW = w; sceneH = h
            }
            val s = scene!!
            s.setPlan(pl)
            val t = if (playing) (System.nanoTime() / 1_000_000 - base).coerceIn(0L, maxOf(0L, pl.total - 1)) else pos
            s.draw(t, outW, outH, !playing)
            e.swap()
        } catch (t: Throwable) {
            Log.e("picturesong", "preview frame failed", t)
            closeScene()
        }
        if (playing) gl.postDelayed(drawOne, 6)
    }

    private fun closeScene() { try { scene?.release() } catch (t: Throwable) { }; scene = null }

    override fun surfaceCreated(h: SurfaceHolder) {}

    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {
        val s = h.surface
        gl.post {
            try {
                val e = egl ?: Egl(false).also { egl = it }
                if (s.isValid) { e.attach(s); hasWindow = true; outW = w; outH = hh; frame() }
            } catch (t: Throwable) { Log.e("picturesong", "preview surface failed", t) }
        }
    }

    /** the window must not be touched once this returns, so it waits for the GL thread to let go */
    override fun surfaceDestroyed(h: SurfaceHolder) {
        val done = java.util.concurrent.CountDownLatch(1)
        gl.post { hasWindow = false; egl?.detach(); done.countDown() }
        try { done.await(2, java.util.concurrent.TimeUnit.SECONDS) } catch (t: Throwable) { }
    }
}
