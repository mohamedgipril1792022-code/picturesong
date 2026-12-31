package com.gipril.picturesong

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * شاشة قص الأغنية: الموجة كاملة، مقبضان بيتسحبا باللمس، تشغيل للمقطع المحدد بس مع مؤشر،
 * fade in / fade out مسموعين في المعاينة، و«قص على أقرب ضربة».
 *
 * الذاكرة: الأغنية بتتفك مرة واحدة لملف PCM على الديسك، والطاقة بتتقري من الملف على دفعات
 * (٦٤ كيلو في المرة) عشان أغنية ١٠ دقايق ما تدخلش الرام.
 */
class TrimPanel(
    private val act: Activity,
    private val onDone: (start: Long, end: Long, fadeIn: Long, fadeOut: Long) -> Unit
) : LinearLayout(act) {
    private val tag = "picturesong"
    private val ui = Handler(Looper.getMainLooper())
    private var song: Uri? = null
    private val root = this
    private lateinit var wave: WaveView
    private lateinit var info: TextView
    private lateinit var playBtn: Button
    private lateinit var fadeInField: EditText
    private lateinit var fadeOutField: EditText
    private lateinit var snapBtn: Button

    private var pcm: PcmFile? = null
    private var peaks = FloatArray(0)
    /** how many milliseconds each peak covers; changes with the song and the screen width */
    private var peaksMs = 8.0
    private var totalMs = 0L
    private var startMs = 0L
    private var endMs = 0L
    private var fadeInMs = 0L
    private var fadeOutMs = 0L
    private var playheadMs = -1L
    private var playing = false
    private var track: AudioTrack? = null
    private var stopFlag = false
    private var pcmFile: File? = null
    private var busy = false
    /** bumped on every new song: an older decode that finishes late is thrown away */
    private var loadGen = 0

    init {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        buildUi()
    }

    /** the section hands the song in; null means «مفيش أغنية» and the panel says so */
    fun setSong(u: Uri?, start: Long, end: Long, fadeIn: Long, fadeOut: Long) {
        stopPlay()
        loadGen++
        val old = pcmFile
        pcmFile = null
        pcm = null
        peaks = FloatArray(0)
        totalMs = 0
        song = u
        startMs = start.coerceAtLeast(0L)
        endMs = end
        fadeInMs = fadeIn
        fadeOutMs = fadeOut
        fadeInField.setText(if (fadeIn > 0) ar(String.format("%.1f", fadeIn / 1000f)) else "٠")
        fadeOutField.setText(if (fadeOut > 0) ar(String.format("%.1f", fadeOut / 1000f)) else "٠")
        if (u == null) {
            try { old?.delete() } catch (t: Throwable) {}
            info.text = "اختار أغنية الأول عشان تقصها"
            wave.setWindow(0, 1000)
            wave.invalidate()
            return
        }
        load()
    }

    private fun dp(v: Int): Int = (v * act.resources.displayMetrics.density).toInt()

    private fun ar(t: String): String {
        val sb = StringBuilder()
        for (ch in t) sb.append(
            when (ch) {
                '0' -> '٠'; '1' -> '١'; '2' -> '٢'; '3' -> '٣'; '4' -> '٤'
                '5' -> '٥'; '6' -> '٦'; '7' -> '٧'; '8' -> '٨'; '9' -> '٩'
                else -> ch
            }
        )
        return sb.toString()
    }

    private fun latin(t: String): String {
        val sb = StringBuilder()
        for (ch in t) sb.append(
            when (ch) {
                '٠' -> '0'; '١' -> '1'; '٢' -> '2'; '٣' -> '3'; '٤' -> '4'
                '٥' -> '5'; '٦' -> '6'; '٧' -> '7'; '٨' -> '8'; '٩' -> '9'
                '٫' -> '.'; '،' -> '.'
                else -> ch
            }
        )
        return sb.toString()
    }

    private fun fmt(ms: Long): String = timeText(ms, tenths = true)

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(act).apply {
            text = t
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun pill(t: String, filled: Boolean, onClick: () -> Unit): Button = Button(act).apply {
        text = t
        textSize = 15f
        isAllCaps = false
        setTextColor(if (filled) 0xFF06201B.toInt() else Ui.ACCENT)
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            if (filled) setColor(Ui.ACCENT) else { setColor(0x00000000); setStroke(dp(1), Ui.DIV) }
        }
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(4), 0, dp(4), 0) }
    }

    private fun buildUi() {
        root.orientation = LinearLayout.VERTICAL
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        root.setBackgroundColor(Ui.BG)
        root.setPadding(dp(16), dp(16), dp(16), dp(16))

        info = label("اختار أغنية الأول عشان تقصها", 13f, Ui.MUTED)
        root.addView(info, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        wave = WaveView(act)
        root.addView(wave, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)).apply { topMargin = dp(10) })
        root.addView(
            label("اسحب المقبضين، وقرّب بصوابعك للتكبير، واسحب من النص للتنقل", 11f, Ui.MUTED),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        )

        val fadeRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
        }
        fadeRow.addView(label("دخول", 14f, Ui.MUTED), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
        fadeInField = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(if (fadeInMs > 0) ar(String.format("%.1f", fadeInMs / 1000f)) else "٠")
            textSize = 15f
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Ui.CARD); setStroke(dp(1), Ui.DIV) }
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(44)).apply { setMargins(dp(4), dp(6), dp(4), dp(6)) }
        }
        fadeRow.addView(fadeInField)
        fadeRow.addView(label("خروج", 14f, Ui.MUTED), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        fadeOutField = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(if (fadeOutMs > 0) ar(String.format("%.1f", fadeOutMs / 1000f)) else "٠")
            textSize = 15f
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Ui.CARD); setStroke(dp(1), Ui.DIV) }
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(44)).apply { setMargins(dp(4), dp(6), dp(4), dp(6)) }
        }
        fadeRow.addView(fadeOutField)
        fadeRow.addView(label("ثانية", 13f, Ui.MUTED))
        root.addView(fadeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val row1 = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        playBtn = pill("تشغيل المقطع", false) { togglePlay() }
        snapBtn = pill("على أقرب ضربة", false) { snapToBeat() }
        row1.addView(playBtn)
        row1.addView(snapBtn)
        root.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val row2 = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        row2.addView(pill("تأكيد المقطع", true) { confirm() })
        root.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    // ------------------------------------------------------------------ loading

    private fun width(): Int = try {
        act.resources.displayMetrics.widthPixels.coerceAtLeast(320)
    } catch (t: Throwable) {
        720
    }

    /** name + size + last modified: the same file gives the same wave, a changed file does not */
    private fun fingerprint(u: Uri): String {
        var name = ""
        var size = 0L
        var mod = 0L
        try {
            act.contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(android.provider.MediaStore.MediaColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(android.provider.MediaStore.MediaColumns.SIZE)
                    val mi = c.getColumnIndex(android.provider.MediaStore.MediaColumns.DATE_MODIFIED)
                    if (ni >= 0) name = c.getString(ni) ?: ""
                    if (si >= 0) size = c.getLong(si)
                    if (mi >= 0) mod = c.getLong(mi)
                }
            }
        } catch (t: Throwable) { }
        return Integer.toHexString((name + "|" + size + "|" + mod).hashCode())
    }

    private fun cacheFile(u: Uri): File = File(act.cacheDir, "peaks-" + fingerprint(u) + ".bin")

    private fun readCache(f: File): FloatArray? {
        if (!f.exists() || f.length() < 12) return null
        return try {
            val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val ms = bb.getInt()
            val n = bb.getInt()
            if (n <= 0 || n > 2000000 || ms <= 0) return null
            val a = FloatArray(n)
            for (i in 0 until n) a[i] = bb.getFloat()
            peaksMs = ms.toDouble()
            a
        } catch (t: Throwable) {
            null
        }
    }

    private fun writeCache(f: File, a: FloatArray) {
        try {
            val bb = ByteBuffer.allocate(8 + a.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(peaksMs.toInt())
            bb.putInt(a.size)
            for (v in a) bb.putFloat(v)
            val tmp = File(act.cacheDir, f.name + ".tmp")
            tmp.writeBytes(bb.array())
            if (!tmp.renameTo(f)) {
                f.writeBytes(bb.array())
                tmp.delete()
            }
        } catch (t: Throwable) { }
    }

    private fun durationMs(u: Uri): Long = try {
        val mmr = android.media.MediaMetadataRetriever()
        mmr.setDataSource(act, u)
        val d = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        mmr.release()
        d
    } catch (t: Throwable) {
        0L
    }

    private fun load() {
        val u = song ?: return
        val gen = loadGen
        val cache = cacheFile(u)
        val cached = readCache(cache)
        if (cached != null && cached.isNotEmpty()) {
            // seen this song before: the wave is on screen before the decoder starts
            peaks = cached
            totalMs = (cached.size * peaksMs).toLong()
            if (endMs <= 0 || endMs > totalMs) endMs = totalMs
            if (startMs >= endMs - 200) startMs = 0
            wave.setPeaks(cached, peaksMs)
            wave.setWindow(0, totalMs)
            info.text = "الموجة جاهزة — بجهّز الصوت للتشغيل…"
            updateInfo()
        } else {
            info.text = "بجهّز الموجة… ٠٪"
        }
        val f = File(act.cacheDir, "trim-song-" + gen + ".raw")
        Thread {
            try {
                val estMs = durationMs(u)
                val estFrames = if (estMs > 0) estMs * Media.PCM_RATE / 1000 else 0L
                val bucketMsLocal = 20.0
                val bucketFrames = (Media.PCM_RATE * bucketMsLocal / 1000.0).toInt().coerceAtLeast(1)
                val capacity = if (estFrames > 0) ((estFrames / bucketFrames) + 8).toInt() else 16384
                val acc = FloatArray(capacity.coerceAtLeast(1024))
                var n = 0
                var inBucket = 0
                var curPeak = 0f
                var seen = 0L
                var lastPct = 0

                val p = Media.decodeAudioToFile(act, u, f) { shorts, frames ->
                    var i = 0
                    while (i < frames) {
                        val v = Math.abs(shorts[i * Media.PCM_CH].toInt()) / 32768f
                        if (v > curPeak) curPeak = v
                        i++
                        inBucket++
                        if (inBucket >= bucketFrames) {
                            if (n < acc.size) acc[n++] = curPeak
                            inBucket = 0
                            curPeak = 0f
                        }
                    }
                    seen += frames
                    if (estFrames > 0 && cached == null && gen == loadGen) {
                        val pct = (seen * 100 / estFrames).toInt()
                        if (pct >= lastPct + 5) {
                            lastPct = pct
                            val snap = acc.copyOf(n)
                            val shown = pct.coerceIn(0, 99)
                            ui.post {
                                if (gen != loadGen) return@post
                                peaks = snap
                                peaksMs = bucketMsLocal
                                totalMs = (snap.size * bucketMsLocal).toLong()
                                wave.setPeaks(snap, bucketMsLocal)
                                wave.setWindow(0, totalMs)
                                info.text = "بجهّز الموجة… " + ar("" + shown) + "٪"
                            }
                        }
                    }
                }
                if (gen != loadGen) {
                    try { f.delete() } catch (t: Throwable) {}
                    return@Thread
                }

                // one peak per vertical line of the screen, nothing finer
                val target = width()
                val finalArr = FloatArray(minOf(target, maxOf(1, n)))
                for (k in finalArr.indices) {
                    val a = k * n / finalArr.size
                    val b = maxOf(a + 1, (k + 1) * n / finalArr.size)
                    var mx = 0f
                    var j = a
                    while (j < b && j < n) {
                        if (acc[j] > mx) mx = acc[j]
                        j++
                    }
                    finalArr[k] = mx
                }
                val totalMsFinal = p.frames * 1000 / p.rate
                peaksMs = if (finalArr.isEmpty()) 8.0 else totalMsFinal.toDouble() / finalArr.size
                writeCache(cache, finalArr)

                ui.post {
                    if (gen != loadGen) return@post
                    val before = pcmFile
                    pcmFile = f
                    if (before != null && before != f) try { before.delete() } catch (t: Throwable) {}
                    pcm = p
                    peaks = finalArr
                    totalMs = totalMsFinal
                    if (endMs <= 0 || endMs > totalMs) endMs = totalMs
                    if (startMs >= endMs - 200) startMs = 0
                    wave.setPeaks(finalArr, peaksMs)
                    wave.setWindow(0, totalMs)
                    info.text = "الأغنية جاهزة — اسحب المقبضين"
                    updateInfo()
                }
            } catch (t: Throwable) {
                Log.w(tag, "trim: decode failed", t)
                if (gen != loadGen) return@Thread
                val why = if (t is OutOfMemoryError) "الأغنية كبيرة على الرام"
                    else (t.message ?: t.javaClass.simpleName)
                ui.post { if (gen == loadGen) info.text = "مش قادر أقرا الأغنية: " + why }
            }
        }.start()
    }

    private fun updateInfo() {
        if (totalMs <= 0) return
        val len = (endMs - startMs).coerceAtLeast(0)
        info.text = "من " + fmt(startMs) + " إلى " + fmt(endMs) + " — الطول " + fmt(len)
        wave.invalidate()
    }

    // ------------------------------------------------------------------ playback

    private fun readFades() {
        fadeInMs = ((latin(fadeInField.text.toString()).toFloatOrNull() ?: 0f) * 1000).toLong().coerceAtLeast(0)
        fadeOutMs = ((latin(fadeOutField.text.toString()).toFloatOrNull() ?: 0f) * 1000).toLong().coerceAtLeast(0)
    }

    private fun togglePlay() {
        if (playing) { stopPlay(); return }
        readFades()
        startPlay()
    }

    private fun startPlay() {
        val p = pcm ?: return
        if (busy) return
        stopPlay()
        val from = startMs
        val endAt: Long = if (endMs > from + 200) endMs else totalMs
        if (endAt - from < 200) return
        val chMask = if (p.ch == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(p.rate)
            .setChannelMask(chMask)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(p.rate, chMask, AudioFormat.ENCODING_PCM_16BIT)
        val player: AudioTrack = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf * 2, 16384))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (t: Throwable) {
            Log.w(tag, "trim: AudioTrack failed", t)
            info.text = "مش قادر أشغّل الصوت"
            return
        }
        track = player
        playing = true
        stopFlag = false
        playheadMs = from
        playBtn.text = "إيقاف"
        player.play()
        ui.post(ticker)

        val fadeInFrames = fadeInMs * p.rate / 1000
        val fadeOutFrames = fadeOutMs * p.rate / 1000
        Thread {
            var raf: RandomAccessFile? = null
            try {
                raf = RandomAccessFile(p.file, "r")
                val startFrame: Long = from * p.rate / 1000
                val endFrame: Long = endAt * p.rate / 1000
                val limit: Long = endFrame - startFrame
                raf.seek(startFrame * p.frameBytes)
                val chunk = 2048
                val bytes = ByteArray(chunk * p.frameBytes)
                var fed: Long = startFrame
                while (!stopFlag && fed < endFrame) {
                    val leftFrames: Long = endFrame - fed
                    val want: Int = if (leftFrames > chunk) chunk else leftFrames.toInt()
                    val n = raf.read(bytes, 0, want * p.frameBytes)
                    if (n <= 0) break
                    val got = n / p.frameBytes
                    val rel = fed - startFrame
                    if (fadeInFrames > 0) Dsp.fadeInInPlace(bytes, got, rel, fadeInFrames, p.ch)
                    if (fadeOutFrames > 0) Dsp.fadeOutInPlace(bytes, got, rel, limit, fadeOutFrames, p.ch)
                    var off = 0
                    while (off < n && !stopFlag) {
                        val w = player.write(bytes, off, n - off)
                        if (w <= 0) break
                        off += w
                    }
                    fed += got
                }
                // let the buffered tail play before releasing
                var guard = 0
                while (!stopFlag && guard < 500) {
                    guard += 1
                    if (player.playbackHeadPosition >= (fed - startFrame).toInt()) break
                    Thread.sleep(20)
                }
            } catch (t: Throwable) {
                Log.w(tag, "trim: preview stopped", t)
            } finally {
                try { raf?.close() } catch (t: Throwable) {}
                ui.post { stopPlay() }
            }
        }.start()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!playing) return
            val at = track ?: return
            val frames = at.playbackHeadPosition.toLong()
            val rate = pcm?.rate ?: 44100
            playheadMs = startMs + frames * 1000L / rate
            wave.invalidate()
            ui.postDelayed(this, 40)
        }
    }

    fun stopPlay() {
        if (!playing && track == null) return
        stopFlag = true
        playing = false
        playBtn.text = "تشغيل المقطع"
        val at = track
        track = null
        try { at?.pause() } catch (t: Throwable) {}
        try { at?.flush() } catch (t: Throwable) {}
        try { at?.release() } catch (t: Throwable) {}
        playheadMs = -1
        wave.invalidate()
    }

    // ------------------------------------------------------------------ actions

    private fun snapToBeat() {
        val p = pcm ?: return
        if (busy) return
        busy = true
        snapBtn.text = "بدور على الضربات…"
        Thread {
            val beats = try { Beats.times(p, 0, 0) } catch (t: Throwable) { emptyList() }
            ui.post {
                busy = false
                snapBtn.text = "على أقرب ضربة"
                if (beats.isEmpty()) {
                    info.text = "مفيش ضربات واضحة في الأغنية"
                    return@post
                }
                val s = nearest(beats, startMs)
                val e = nearest(beats, endMs)
                if (e - s >= 300) {
                    startMs = s
                    endMs = e
                    updateInfo()
                    info.text = info.text.toString() + " — على الضربة"
                }
            }
        }.start()
    }

    private fun nearest(beats: List<Long>, ms: Long): Long {
        var best = beats.firstOrNull() ?: ms
        var bestD = abs(best - ms)
        for (b in beats) {
            val d = abs(b - ms)
            if (d < bestD) { best = b; bestD = d }
        }
        return best
    }

    /** 0 means "the rest of the song"; the display still wants a number */
    private fun endForDisplay(): Long {
        val full = totalMs > 0 && (endMs <= 0 || endMs >= totalMs - 5)
        return if (full && totalMs > 0) totalMs else endMs
    }

    /** «من ٠:١٢٫٤ إلى ٠:٣٤٫٠ (الطول ٠:٢١٫٦)» */
    fun line(): String {
        val end = endForDisplay()
        val len = (end - startMs).coerceAtLeast(0)
        return "من " + fmt(startMs) + " إلى " + fmt(end) + " (الطول " + fmt(len) + ")"
    }

    /** «٠:١٢٫٤ → ٠:٣٤٫٠» */
    fun shortLine(): String = fmt(startMs) + " → " + fmt(endForDisplay())

    /** just the length of the segment, for the export line */
    fun lengthText(): String = fmt((endForDisplay() - startMs).coerceAtLeast(0))

    private fun confirm() {
        readFades()
        stopPlay()
        val end = if (totalMs > 0 && endMs >= totalMs - 5) 0L else endMs
        info.text = "تم تأكيد المقطع — " + line()
        onDone(startMs, end, fadeInMs, fadeOutMs)
    }

    // ------------------------------------------------------------------ the waveform

    private inner class WaveView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var viewStart = 0L
        private var viewEnd = 1L
        private var mode = 0                     // 0 none, 1 start handle, 2 end handle, 3 pan
        private var lastX = 0f
        private val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (totalMs <= 0) return false
                val span = (viewEnd - viewStart).coerceAtLeast(200L)
                val focusFrac = (d.focusX / width.toFloat()).coerceIn(0f, 1f)
                val focusMs = viewStart + (span * focusFrac).toLong()
                val factor = 1f / d.scaleFactor.coerceAtLeast(0.1f)
                var newSpan = (span * factor).toLong().coerceIn(600L, maxOf(600L, totalMs))
                var ns = focusMs - (newSpan * focusFrac).toLong()
                if (ns < 0) ns = 0
                if (ns + newSpan > totalMs) ns = (totalMs - newSpan).coerceAtLeast(0)
                viewStart = ns
                viewEnd = ns + newSpan
                invalidate()
                return true
            }
        })

        fun setPeaks(a: FloatArray, msPerBucket: Double) {
            peaksMs = if (msPerBucket > 0) msPerBucket else 8.0
            peaks = a
            invalidate()
        }

        fun setWindow(a: Long, b: Long) {
            viewStart = a
            viewEnd = if (b > a + 100) b else a + 100
            invalidate()
        }

        private fun xToMs(x: Float): Long {
            val w = width.toFloat().coerceAtLeast(1f)
            return viewStart + ((viewEnd - viewStart) * (x / w)).toLong()
        }

        private fun msToX(ms: Long): Float {
            val span = (viewEnd - viewStart).coerceAtLeast(1L)
            return ((ms - viewStart).toFloat() / span.toFloat()) * width.toFloat()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (totalMs <= 0) return false
            scale.onTouchEvent(e)
            if (scale.isInProgress) { mode = 0; return true }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = e.x
                    val grab = dp(26).toFloat()
                    val xs = msToX(startMs)
                    val xe = msToX(endMs)
                    mode = when {
                        abs(e.x - xs) <= grab -> 1
                        abs(e.x - xe) <= grab -> 2
                        else -> 3
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (e.pointerCount > 1) return true
                    val ms = xToMs(e.x)
                    when (mode) {
                        1 -> { startMs = ms.coerceIn(0, (endMs - 200).coerceAtLeast(0)); updateInfo() }
                        2 -> { endMs = ms.coerceIn(startMs + 200, totalMs); updateInfo() }
                        3 -> {
                            val dx = ((lastX - e.x) / width.toFloat() * (viewEnd - viewStart)).toLong()
                            var a = viewStart + dx
                            val span = viewEnd - viewStart
                            if (a < 0) a = 0
                            if (a + span > totalMs) a = (totalMs - span).coerceAtLeast(0)
                            viewStart = a
                            viewEnd = a + span
                            lastX = e.x
                            invalidate()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> mode = 0
            }
            return true
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0 || h <= 0) return
            paint.style = Paint.Style.FILL
            paint.color = Ui.CARD
            c.drawRoundRect(0f, 0f, w, h, dp(14).toFloat(), dp(14).toFloat(), paint)

            val mid = h / 2f
            val span = (viewEnd - viewStart).coerceAtLeast(1L)
            if (peaks.isNotEmpty() && totalMs > 0) {
                paint.strokeWidth = 2f
                // one bar every couple of pixels of the screen only: the loop must move x forward
                val step = dp(2).coerceAtLeast(1).toFloat()
                var x = 0f
                while (x < w) {
                    val ms = viewStart + (x / w * span).toLong()
                    val i = (ms / peaksMs).toInt()
                    val v = if (i >= 0 && i < peaks.size) peaks[i] else 0f
                    val hh = (v * (h * 0.42f)).coerceAtLeast(0.6f)
                    paint.color = if (ms in startMs..endMs) Ui.ACCENT else Ui.DIV
                    c.drawLine(x, mid - hh, x, mid + hh, paint)
                    x += step
                }
            }

            paint.style = Paint.Style.FILL
            paint.color = Ui.TEXT
            val xs = msToX(startMs).coerceIn(0f, w)
            val xe = msToX(endMs).coerceIn(0f, w)
            paint.strokeWidth = dp(3).toFloat()
            paint.color = Ui.TEXT
            c.drawLine(xs, 0f, xs, h, paint)
            c.drawLine(xe, 0f, xe, h, paint)
            paint.style = Paint.Style.FILL
            c.drawCircle(xs, dp(12).toFloat(), dp(9).toFloat(), paint)
            c.drawCircle(xe, dp(12).toFloat(), dp(9).toFloat(), paint)

            if (playheadMs >= viewStart && playheadMs <= viewEnd) {
                paint.color = Ui.ERROR
                paint.strokeWidth = dp(2).toFloat()
                val px = msToX(playheadMs)
                c.drawLine(px, 0f, px, h, paint)
            }
        }
    }
}
