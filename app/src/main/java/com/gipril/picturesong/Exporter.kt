package com.gipril.picturesong

import android.content.Context
import android.net.Uri
import java.io.File

/** The film to one MP4: the scene drawn into the phone's encoder, with the mixed sound beside it. */
object Exporter {

    const val FPS = 30

    private fun fail(step: String, t: Throwable): Nothing {
        if (t is ExportCancelled) throw t
        throw RuntimeException("فشل " + step + ": " + (t.message ?: t.javaClass.simpleName), t)
    }

    fun run(ctx: Context, project: Project, out: File, note: (String) -> Unit, stop: () -> Boolean, progress: (Int, Float, Int) -> Unit) {
        note("بيجهّز…")
        val plan = Planner.build(ctx, project)
        require(plan.slots.isNotEmpty() && plan.total >= 500) { "اختار صورة أو فيديو الأول" }
        val p = plan.p
        if (Planner.canCopy(plan)) {
            note("بيركّب الأغنية على الفيديو من غير ما يغيّر جودته")
            Pipelines.replaceAudio(
                ctx, Uri.parse(p.clips[0].uri), Uri.parse(p.song), p.videoSound == 1, 0.35f,
                p.trimStartMs, p.trimEndMs, p.fadeInMs, p.fadeOutMs, out, stop, progress
            )
            return
        }
        val temps = ArrayList<File>()
        fun temp(name: String) = File(ctx.cacheDir, "song-" + name + "-" + System.currentTimeMillis() + ".raw").also { temps.add(it) }
        try {
            note("بيجهّز الصوت…")
            val sound = try { sound(ctx, plan, ::temp, stop) } catch (t: Throwable) { fail("تجهيز الصوت", t) }
            var w = plan.w
            var h = plan.h
            var say = ""
            if (!Encoder.supports(w, h)) {
                val ok = Frames.smallerSizes(w, h).firstOrNull { Encoder.supports(it.first, it.second) }
                if (ok != null) {
                    w = ok.first; h = ok.second
                    say = "الموبايل مش بيدعم المقاس ده — بنصدّر " + w + "×" + h + " بنفس الشكل"
                }
            }
            note(say)
            picture(ctx, plan, sound, w, h, out, stop, progress)
            progress(100, 0f, 0)
        } finally {
            for (f in temps) f.delete()
            Art.forget()
        }
    }

    private fun sound(ctx: Context, plan: Plan, temp: (String) -> File, stop: () -> Boolean): PcmFile {
        val p = plan.p
        val rate = Dsp.PCM_RATE.toLong()
        fun fr(ms: Long) = ms * rate / 1000
        val song = if (p.song.isBlank()) null else Media.decodeAudioToFile(ctx, Uri.parse(p.song), temp("main"))
        val layers = ArrayList<Sound.Layer>()
        if (p.voice.isNotBlank()) {
            if (stop()) throw ExportCancelled()
            val v = Media.decodeAudioToFile(ctx, Uri.fromFile(File(p.voice)), temp("voice"))
            layers.add(Sound.Layer(v, 0, fr(p.voiceAtMs), v.frames, Sound.VOICE_GAIN))
        }
        val g = Sound.videoGain(p)
        if (g > 0f) {
            val seen = HashMap<String, PcmFile?>()
            for (s in plan.slots) {
                val c = p.clips[s.clip]
                if (c.kind != Clip.VIDEO) continue
                if (stop()) throw ExportCancelled()
                // a video with no sound of its own is not an error
                val pcm = seen.getOrPut(c.uri) { try { Media.decodeAudioToFile(ctx, Uri.parse(c.uri), temp("v" + seen.size)) } catch (t: Throwable) { null } } ?: continue
                layers.add(Sound.Layer(pcm, fr(c.inMs), fr(s.start), fr(s.dur), g))
            }
        }
        val a = if (song == null) 0L else fr(p.trimStartMs).coerceAtMost(song.frames)
        val b = if (song == null) 0L else (if (p.trimEndMs > 0) minOf(fr(p.trimEndMs), song.frames) else song.frames)
        return Sound.build(song, a, b, fr(plan.total), { Sound.songGain(plan, it) }, layers, temp("mix"), stop)
    }

    private fun picture(ctx: Context, plan: Plan, sound: PcmFile, w: Int, h: Int, out: File, stop: () -> Boolean, progress: (Int, Float, Int) -> Unit) {
        val mux = Media.Muxer(out.absolutePath)
        var enc: Encoder? = null
        var egl: Egl? = null
        var scene: Scene? = null
        var aac: Media.AacTrack? = null
        try {
            try {
                enc = Encoder(w, h, FPS, Frames.bitrate(w, h, plan.p.size), mux)
                egl = Egl(true)
                egl.attach(enc.input)
                scene = Scene(ctx, w, h, true)
                scene.setPlan(plan)
                aac = Media.AacTrack(sound, mux)
            } catch (t: Throwable) { fail("فتح مشفّر الفيديو", t) }
            val frames = (plan.total * FPS / 1000).toInt().coerceAtLeast(1)
            val t0 = System.currentTimeMillis()
            for (f in 0 until frames) {
                if (stop()) throw ExportCancelled()
                val t = f * 1000L / FPS
                try {
                    scene!!.draw(t, w, h)
                    egl!!.time(f * 1_000_000_000L / FPS)
                    if (!egl.swap()) throw IllegalStateException("swap فشل")
                    enc!!.drain(false)
                } catch (x: Throwable) { fail("رسم الفيديو", x) }
                try { aac!!.pump(t, false) } catch (x: Throwable) { fail("ترميز الصوت", x) }
                if (f % 10 == 0) {
                    val rate = (f + 1) * 1000f / (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    progress(((f + 1) * 100L / frames).toInt().coerceIn(0, 99), rate, ((frames - f) / rate.coerceAtLeast(0.1f)).toInt())
                }
            }
            try {
                enc!!.drain(true)
                aac!!.pump(plan.total, true)
                aac.finish()
            } catch (x: Throwable) { fail("إنهاء الملف", x) }
        } finally {
            try { scene?.release() } catch (t: Throwable) { }
            egl?.release()
            enc?.release()
            try { aac?.release() } catch (t: Throwable) { }
            mux.release()
        }
    }
}
