package com.gipril.picturesong

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.util.Log
import android.util.LruCache
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** حكاية: the film above, its clips under it, and one row of tools. */
class MainActivity : Activity() {

    private val tag = "picturesong"
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var k: Kit
    private lateinit var preview: Preview

    private var p = Project()
    private var sel = -1                       // the chosen clip, or -1 for the whole film
    private var tool = ""
    private val undo = ArrayList<String>()
    private val redo = ArrayList<String>()
    private var lastJson = ""

    private lateinit var stage: Stage
    private lateinit var hint: View
    private lateinit var playBtn: ImageView
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var strip: LinearLayout
    private lateinit var stripScroll: HorizontalScrollView
    private lateinit var panel: FrameLayout
    private lateinit var tools: LinearLayout
    private lateinit var toolsScroll: HorizontalScrollView
    private lateinit var undoBtn: ImageView
    private lateinit var redoBtn: ImageView

    private val thumbs = LruCache<String, Bitmap>(120)
    private val thumbPool = Executors.newFixedThreadPool(2)

    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordAt = 0L
    private var recordStarted = 0L

    // the export sheet, while it is open
    private var sheet: Dialog? = null
    private var exProgress: ProgressBar? = null
    private var exStatus: TextView? = null
    private var exGo: TextView? = null
    private var exCancel: View? = null
    private var exShare: View? = null
    private var lastExportState = Export.IDLE
    private var lastOut: Uri? = null

    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val FULL = ViewGroup.LayoutParams.MATCH_PARENT

    companion object {
        const val VERSION_DATE = "1-1-2027"
        const val PICK_MEDIA = 11
        const val PICK_SONG = 12
        const val PICK_LOGO = 14
        const val ASK_MIC = 22
        const val MAX_UNDO = 60
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        k = Kit(this)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        installCrashLog()
        preview = Preview(this, { onPlan(it) }, { t, on -> onTime(t, on) })
        build()
        val debug = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val test = if (debug) intent?.getStringExtra("selftest") else null
        if (test != null) {
            SelfTest.start(this, test) { project ->
                p = project; lastJson = p.toJson(); refresh()
                ui.postDelayed({
                    select(intent.getIntExtra("sel", -1)); tool = intent.getStringExtra("tool") ?: ""; showTools()
                    if (intent.getBooleanExtra("play", false)) { preview.seek(3000); preview.play() }
                    if (intent.getBooleanExtra("sheet", false)) exportSheet()
                    if (intent.getBooleanExtra("record", false)) {
                        startRecording()
                        ui.postDelayed({ stopRecording(); Log.i(tag, "SELFTEST voice ms=" + p.voiceMs + " bytes=" + File(p.voice).length()) }, 3000)
                    }
                }, 2500)
            }
        } else {
            Store.loadAuto(this)?.let { if (!it.empty) p = it }
            lastJson = p.toJson()
            refresh()
            showLastCrash()
        }
        ui.postDelayed({ if (!isFinishing && test == null) checkUpdate(false) }, 1500)
    }

    override fun onResume() {
        super.onResume()
        Export.listener = { ui.post { syncExport() } }
        syncExport()
    }

    override fun onPause() {
        super.onPause()
        Export.listener = null
        stopRecording()
        preview.pause()
    }

    override fun onDestroy() {
        preview.release()
        thumbPool.shutdownNow()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tool.isNotEmpty()) { tool = ""; showTools() }
        else if (sel >= 0) select(-1)
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ the screen

    private fun build() {
        val root = k.column().apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true }

        val top = k.row().apply { setPadding(k.dp(14), k.dp(4), k.dp(8), k.dp(4)) }
        val names = k.column()
        names.addView(k.label("حكاية", 20f, Ui.TEXT, true).apply { includeFontPadding = false })
        names.addView(k.label("نسخة " + arabic(version()) + " · " + arabic(VERSION_DATE), 11f, Ui.MUTED).apply { setOnClickListener { about() }; setPadding(0, k.dp(2), 0, k.dp(4)) })
        top.addView(names, LinearLayout.LayoutParams(0, WRAP, 1f))
        undoBtn = k.iconButton(R.drawable.i_undo, "تراجع") { step(undo, redo) }
        redoBtn = k.iconButton(R.drawable.i_redo, "إعادة") { step(redo, undo) }
        top.addView(undoBtn); top.addView(redoBtn)
        top.addView(k.iconButton(R.drawable.i_folder, "مشاريعي") { projects() })
        top.addView(k.button("تصدير", true) { exportSheet() }.apply { minHeight = k.dp(40); textSize = 14f }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = k.dp(6) })
        root.addView(top)

        stage = Stage(this).apply { setBackgroundColor(Color.BLACK) }
        val sv = SurfaceView(this)
        sv.holder.addCallback(preview)
        stage.addView(sv, FrameLayout.LayoutParams(FULL, FULL, Gravity.CENTER))
        hint = empty()
        stage.addView(hint, FrameLayout.LayoutParams(FULL, FULL))
        stage.setOnTouchListener(Touch())
        root.addView(stage, LinearLayout.LayoutParams(FULL, 0, 1f))

        val play = k.row().apply { setPadding(k.dp(6), 0, k.dp(12), 0) }
        playBtn = k.iconButton(R.drawable.i_play, "تشغيل", Ui.ACCENT) { togglePlay() }
        play.addView(playBtn)
        seekBar = SeekBar(this).apply {
            max = 1000; layoutDirection = View.LAYOUT_DIRECTION_RTL; contentDescription = "مكان التشغيل"
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) preview.seek((preview.current?.total ?: 0L) * v / 1000) }
                override fun onStartTrackingTouch(s: SeekBar) { preview.pause() }
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        play.addView(seekBar, LinearLayout.LayoutParams(0, k.dp(40), 1f))
        timeLabel = k.label("", 12f, Ui.MUTED)
        play.addView(timeLabel)
        root.addView(play)

        strip = k.row().apply { setPadding(k.dp(8), k.dp(4), k.dp(8), k.dp(6)) }
        stripScroll = k.scroller(strip)
        root.addView(stripScroll, LinearLayout.LayoutParams(FULL, k.dp(84)))

        panel = FrameLayout(this).apply { setBackgroundColor(0xFF14161B.toInt()) }
        root.addView(panel, LinearLayout.LayoutParams(FULL, WRAP))

        tools = k.row().apply { setPadding(k.dp(6), k.dp(4), k.dp(6), k.dp(6)) }
        toolsScroll = k.scroller(tools)
        toolsScroll.setBackgroundColor(Ui.CARD)
        root.addView(toolsScroll, LinearLayout.LayoutParams(FULL, WRAP))
        setContentView(root)
    }

    private fun empty(): View = k.column(24).apply {
        gravity = Gravity.CENTER
        setBackgroundColor(Ui.BG)
        addView(k.icon(R.drawable.i_film, Ui.ACCENT), LinearLayout.LayoutParams(k.dp(56), k.dp(56)))
        addView(k.gap(k.label("اعمل حكايتك", 22f, Ui.TEXT, true).apply { gravity = Gravity.CENTER }, 12))
        addView(k.gap(k.label("اختار صورك وفيديوهاتك، وبعدها أغنية وقالب", 14f, Ui.MUTED).apply { gravity = Gravity.CENTER }, 4))
        addView(k.gap(k.button("اختار صور وفيديوهات", true) { pickMedia() }, 20))
        addView(k.gap(k.button("مشاريعي", false) { projects() }, 10))
    }

    private fun onPlan(pl: Plan) {
        stage.ratio = pl.w.toFloat() / pl.h
        // a video's length is only known once its file has been opened
        for ((i, c) in pl.p.clips.withIndex()) {
            val mine = p.clips.getOrNull(i) ?: continue
            if (mine.kind == Clip.VIDEO && mine.srcMs <= 0 && mine.uri == c.uri && c.srcMs > 0) {
                mine.srcMs = c.srcMs; mine.durMs = c.durMs
                lastJson = p.toJson(); strip()
            }
        }
    }

    private fun onTime(t: Long, on: Boolean) {
        val total = preview.current?.total ?: 0L
        if (!seekBar.isPressed && total > 0) seekBar.progress = (t * 1000 / total).toInt()
        timeLabel.text = timeText(t) + " / " + timeText(total)
        playBtn.setImageResource(if (on) R.drawable.i_pause else R.drawable.i_play)
        playBtn.contentDescription = if (on) "إيقاف" else "تشغيل"
        stage.keepScreenOn = on
        if (!on && recorder != null) stopRecording()
    }

    private fun togglePlay() {
        if (p.clips.isEmpty()) { pickMedia(); return }
        if (recorder != null) { stopRecording(); return }
        if (preview.isPlaying) preview.pause() else preview.play()
    }

    // ------------------------------------------------------------------ changes, undo, saving

    /** every change ends here: it is saved, it can be undone, and the film shows it */
    private fun commit(keepPanel: Boolean = false) {
        val now = p.toJson()
        if (now != lastJson) {
            undo.add(lastJson)
            if (undo.size > MAX_UNDO) undo.removeAt(0)
            redo.clear()
            lastJson = now
        }
        refresh(keepPanel)
    }

    private fun step(from: ArrayList<String>, to: ArrayList<String>) {
        if (from.isEmpty()) return
        to.add(lastJson)
        lastJson = from.removeAt(from.size - 1)
        p = Project.from(lastJson)
        refresh()
    }

    private fun refresh(keepPanel: Boolean = false) {
        if (sel >= p.clips.size) { sel = -1; tool = "" }
        try { Store.saveAuto(this, p.toJson()) } catch (t: Throwable) { Log.w(tag, "autosave failed", t) }
        hint.visibility = if (p.clips.isEmpty()) View.VISIBLE else View.GONE
        undoBtn.alpha = if (undo.isEmpty()) 0.3f else 1f
        redoBtn.alpha = if (redo.isEmpty()) 0.3f else 1f
        strip()
        if (!keepPanel) showTools()
        preview.setProject(p)
    }

    /** the look of the chosen clip while a finger is still moving */
    private fun live() = preview.setProject(p, quick = true)

    // ------------------------------------------------------------------ the clips

    private fun strip() {
        val first = strip.childCount == 0
        strip.removeAllViews()
        for (i in p.clips.indices) strip.addView(tile(i))
        if (p.clips.isNotEmpty()) strip.addView(k.icon(R.drawable.i_plus, Ui.ACCENT).apply {
            background = k.shape(Ui.CARD, 12, Ui.DIV); setPadding(k.dp(20), k.dp(20), k.dp(20), k.dp(20)); contentDescription = "إضافة"
            setOnClickListener { pickMedia() }
        }, LinearLayout.LayoutParams(k.dp(68), k.dp(68)).apply { marginStart = k.dp(4) })
        // the first clip is on the right; the chosen one is kept in sight
        stripScroll.post {
            val v = if (sel >= 0) strip.getChildAt(sel) else null
            if (v != null) {
                val x = stripScroll.scrollX
                if (v.left < x || v.right > x + stripScroll.width) stripScroll.smoothScrollTo(v.left + v.width / 2 - stripScroll.width / 2, 0)
            } else if (first) stripScroll.post { stripScroll.scrollTo(strip.width, 0) }
        }
    }

    private fun tile(i: Int): View {
        val c = p.clips[i]
        val box = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(k.dp(68), k.dp(68)).apply { marginStart = k.dp(4) }
            background = k.shape(Ui.CARD, 12)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, k.dp(12).toFloat()) }
            contentDescription = "لقطة " + (i + 1)
        }
        if (c.kind == Clip.CARD) {
            val g = Art.PALETTES[c.palette.coerceIn(0, Art.PALETTES.size - 1)]
            box.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(g.a, g.b))
            box.addView(k.label(c.text, 11f, c.ink).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(k.dp(4), 0, k.dp(4), k.dp(10)) }, FrameLayout.LayoutParams(FULL, FULL))
        } else {
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; rotation = c.rot.toFloat() }
            box.addView(iv, FrameLayout.LayoutParams(FULL, FULL))
            thumb(c, iv)
        }
        if (c.kind != Clip.CARD && c.text.isNotBlank()) box.addView(badge(R.drawable.i_text), FrameLayout.LayoutParams(k.dp(20), k.dp(20), Gravity.TOP or Gravity.START))
        if (c.kind == Clip.VIDEO) box.addView(badge(R.drawable.i_video), FrameLayout.LayoutParams(k.dp(20), k.dp(20), Gravity.TOP or Gravity.END))
        box.addView(k.label(arabic(String.format(java.util.Locale.US, "%.1f", c.durMs / 1000f)) + " ث", 10f, Color.WHITE).apply {
            gravity = Gravity.CENTER; setBackgroundColor(0x99000000.toInt()); includeFontPadding = false
        }, FrameLayout.LayoutParams(FULL, WRAP, Gravity.BOTTOM))
        if (i == sel) box.foreground = k.shape(Color.TRANSPARENT, 12).apply { setStroke(k.dp(3), Ui.ACCENT) }
        box.setOnClickListener { select(if (sel == i) -1 else i) }
        box.setOnLongClickListener { v ->
            v.startDragAndDrop(ClipData.newPlainText("i", "" + i), View.DragShadowBuilder(v), i, 0)
            true
        }
        box.setOnDragListener { v, e ->
            when (e.action) {
                DragEvent.ACTION_DRAG_ENTERED -> v.alpha = 0.4f
                DragEvent.ACTION_DRAG_EXITED, DragEvent.ACTION_DRAG_ENDED -> v.alpha = 1f
                DragEvent.ACTION_DROP -> (e.localState as? Int)?.let { from -> ui.post { move(from, i) } }
            }
            true
        }
        return box
    }

    private fun badge(res: Int): View = k.icon(res, Color.WHITE).apply { setBackgroundColor(0x99000000.toInt()); setPadding(k.dp(3), k.dp(3), k.dp(3), k.dp(3)) }

    private fun thumb(c: Clip, iv: ImageView) {
        val key = c.uri + "#" + c.inMs
        thumbs.get(key)?.let { iv.setImageBitmap(it); return }
        iv.tag = key
        try {
            thumbPool.execute {
                val bm = try {
                    if (c.kind == Clip.VIDEO) Art.videoFrame(this, c.uri, c.inMs)?.let { b ->
                        val s = 220f / maxOf(b.width, b.height)
                        Bitmap.createScaledBitmap(b, maxOf(1, (b.width * s).toInt()), maxOf(1, (b.height * s).toInt()), true)
                    } else Media.smallBitmap(this, Uri.parse(c.uri), 160, 160)
                } catch (t: Throwable) { null }
                if (bm != null) { thumbs.put(key, bm); ui.post { if (iv.tag == key) iv.setImageBitmap(bm) } }
            }
        } catch (t: Throwable) { }
    }

    private fun move(from: Int, to: Int) {
        if (from == to || from !in p.clips.indices || to !in p.clips.indices) return
        val c = p.clips.removeAt(from)
        p.clips.add(to, c)
        if (sel >= 0) sel = to
        commit()
        if (sel >= 0) showClip()
    }

    private fun select(i: Int) {
        sel = i
        tool = ""
        strip()
        showTools()
        if (i >= 0) showClip()
    }

    /** stand on the chosen clip, late enough for its words to be there */
    private fun showClip() {
        val c = p.clips.getOrNull(sel) ?: return
        preview.pause()
        val at = preview.current?.slots?.firstOrNull { it.clip == sel } ?: return
        preview.seek(at.start + if (c.text.isBlank()) 30 else minOf(at.dur / 2, 1300))
    }

    /** one finger moves the picture, two make it bigger: only while «ظبط» is open */
    private inner class Touch : View.OnTouchListener {
        private var x = 0f
        private var y = 0f
        private var down = 0L
        private var moved = false
        private var many = false
        private val pinch = ScaleGestureDetector(this@MainActivity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val c = target() ?: return true
                c.zoom = (c.zoom * d.scaleFactor).coerceIn(0.4f, 6f)
                moved = true
                live()
                return true
            }
        })

        private fun target(): Clip? = if (tool == "adjust") p.clips.getOrNull(sel) else null

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            pinch.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x = e.x; y = e.y; down = e.eventTime; moved = false; many = false }
                MotionEvent.ACTION_POINTER_DOWN -> many = true
                MotionEvent.ACTION_MOVE -> {
                    val c = target()
                    if (c != null && !many) {
                        val dx = e.x - x
                        val dy = e.y - y
                        if (moved || Math.hypot(dx.toDouble(), dy.toDouble()) > k.dp(6)) {
                            c.offX = (c.offX + dx / stage.pictureWidth()).coerceIn(-1.5f, 1.5f)
                            c.offY = (c.offY + dy / stage.pictureHeight()).coerceIn(-1.5f, 1.5f)
                            x = e.x; y = e.y
                            moved = true
                            live()
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) commit(keepPanel = true)
                    else if (!many && e.eventTime - down < 400) { v.performClick(); togglePlay() }
                }
                MotionEvent.ACTION_CANCEL -> if (moved) commit(keepPanel = true)
            }
            return true
        }
    }

    // ------------------------------------------------------------------ the tools

    private fun showTools() {
        val x = toolsScroll.scrollX
        val before = tools.tag
        tools.removeAllViews()
        fun add(id: String, icon: Int, name: String, on: Boolean = tool == id, act: (() -> Unit)? = null) {
            tools.addView(k.tool(icon, name, on) { if (act != null) act() else { tool = if (tool == id) "" else id; showTools() } })
        }
        val c = p.clips.getOrNull(sel)
        if (c != null) {
            add("", R.drawable.i_close, "رجوع", false) { select(-1) }
            if (c.kind == Clip.VIDEO) add("cut", R.drawable.i_cut, "قص") else add("time", R.drawable.i_time, "المدة")
            add("text", R.drawable.i_text, "كلام")
            if (c.kind == Clip.CARD) add("palette", R.drawable.i_filter, "اللون")
            else {
                add("adjust", R.drawable.i_adjust, "ظبط")
                add("turn", R.drawable.i_rotate, "لف", false) { c.rot = (c.rot + 90) % 360; commit(); showClip() }
                add("filter", R.drawable.i_filter, "فلتر")
            }
            if (c.kind == Clip.IMAGE) add("motion", R.drawable.i_motion, "حركة", c.motion) { c.motion = !c.motion; commit() }
            add("trans", R.drawable.i_trans, "الدخول")
            add("copy", R.drawable.i_copy, "نسخ", false) { p.clips.add(sel + 1, c.copy()); commit() }
            add("earlier", R.drawable.i_left, "قدّم", false) { move(sel, sel - 1) }
            add("later", R.drawable.i_right, "أخّر", false) { move(sel, sel + 1) }
            add("delete", R.drawable.i_delete, "مسح", false) { p.clips.removeAt(sel); sel = -1; tool = ""; commit() }
        } else if (p.clips.isNotEmpty()) {
            add("song", R.drawable.i_music, "الأغنية")
            add("templates", R.drawable.i_magic, "قوالب")
            add("card", R.drawable.i_card, "شاشة كلام", false) { addCard() }
            add("trans", R.drawable.i_trans, "الانتقال")
            add("frame", R.drawable.i_frame, "إطار")
            add("back", R.drawable.i_back, "الخلفية")
            add("size", R.drawable.i_size, "المقاس")
            add("filter", R.drawable.i_filter, "فلتر للكل")
            add("time", R.drawable.i_time, "المدة للكل")
            add("motion", R.drawable.i_motion, "حركة للكل", p.clips.any { it.motion }) {
                val on = p.clips.none { it.motion }
                for (q in p.clips) if (q.kind == Clip.IMAGE) q.motion = on
                commit()
            }
            add("voice", R.drawable.i_mic, "صوتك")
            if (p.clips.any { it.kind == Clip.VIDEO }) add("sound", R.drawable.i_sound, "صوت الفيديو")
            add("sign", R.drawable.i_sign, "اسمك")
        }
        val mode = if (c != null) "clip" else "film"
        tools.tag = mode
        toolsScroll.visibility = if (tools.childCount == 0) View.GONE else View.VISIBLE
        toolsScroll.post { if (before == mode) toolsScroll.scrollTo(x, 0) else toolsScroll.fullScroll(View.FOCUS_RIGHT) }
        showPanel()
    }

    private fun showPanel() {
        panel.removeAllViews()
        val c = p.clips.getOrNull(sel)
        val v: View? = when (tool) {
            "" -> null
            "time" -> timePanel(c)
            "cut" -> c?.let { cutPanel(it) }
            "text" -> c?.let { textPanel(it) }
            "palette" -> c?.let { k.chips(Art.PALETTES.map { g -> g.name }, it.palette) { i -> it.palette = i; commit() } }
            "adjust" -> c?.let { adjustPanel(it) }
            "filter" -> filterPanel(c)
            "trans" -> transPanel(c)
            "templates" -> k.chips(Templates.ALL.map { it.name }, -1) { i -> useTemplate(Templates.ALL[i]) }
            "frame" -> k.chips(Art.FRAMES, p.frame) { p.frame = it; commit() }
            "back" -> backPanel()
            "size" -> sizePanel()
            "song" -> songPanel()
            "voice" -> voicePanel()
            "sound" -> k.chips(listOf("من غير صوت الفيديو", "واطي تحت الأغنية", "واضح والأغنية واطية"), p.videoSound) { p.videoSound = it; commit() }
            "sign" -> signPanel()
            else -> null
        }
        panel.visibility = if (v == null) View.GONE else View.VISIBLE
        if (v == null) return
        val box = k.column(10)
        box.addView(v)
        val scroll = object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(k.dp(208), View.MeasureSpec.AT_MOST))
        }
        scroll.addView(box)
        panel.addView(scroll, FrameLayout.LayoutParams(FULL, WRAP))
    }

    private fun seconds(v: Float): String = arabic(String.format(java.util.Locale.US, "%.1f", v)) + " ث"

    private fun timePanel(c: Clip?): View {
        val box = k.column()
        if (c != null) {
            box.addView(k.slider("المدة", c.durMs / 1000f, 0.5f, 15f, ::seconds, { c.durMs = (it * 10).toInt() * 100 }, { commit(true) }))
        } else {
            val pics = p.clips.filter { it.kind == Clip.IMAGE }
            var v = (pics.firstOrNull()?.durMs ?: 3000) / 1000f
            box.addView(k.slider("كل صورة", v, 0.5f, 15f, ::seconds, { v = it }, { for (q in pics) q.durMs = (v * 10).toInt() * 100; commit(true) }))
            box.addView(k.gap(k.chips(listOf("مدة ثابتة", "على ضربات الأغنية"), if (p.beatSync) 1 else 0) {
                if (it == 1 && p.song.isBlank()) toast("اختار أغنية الأول") else { p.beatSync = it == 1; commit() }
            }))
        }
        if (p.beatSync) box.addView(k.gap(k.label("دلوقتي الصور بتتغير مع ضربات الأغنية، فالمدة دي مش مستخدمة.", 12f, Ui.MUTED)))
        return box
    }

    private fun cutPanel(c: Clip): View {
        val box = k.column()
        val full = c.srcMs.coerceAtLeast(1000) / 1000f
        box.addView(k.slider("البداية", c.inMs / 1000f, 0f, maxOf(0.5f, full - 0.5f), ::seconds, {
            c.inMs = (it * 1000).toLong()
            c.durMs = minOf(c.durMs.toLong(), c.srcMs - c.inMs).coerceAtLeast(500).toInt()
        }, { commit(); showClip() }))
        box.addView(k.slider("الطول", c.durMs / 1000f, 0.5f, maxOf(1f, full - c.inMs / 1000f), ::seconds, { c.durMs = (it * 1000).toInt() }, { commit(true) }))
        return box
    }

    private fun adjustPanel(c: Clip): View {
        val box = k.column()
        box.addView(k.label("حرّك الصورة بصباعك، وكبّرها بصباعين", 13f, Ui.MUTED))
        box.addView(k.slider("التكبير", c.zoom, 0.4f, 4f, { arabic("" + (it * 100).toInt()) + "٪" }, { c.zoom = it; live() }, { commit(true) }))
        val r = k.row()
        r.addView(k.button("املا الشاشة", false) {
            val pl = preview.current
            Executors.newSingleThreadExecutor().let { ex ->
                ex.execute {
                    val (a, b) = if (c.kind == Clip.VIDEO) Media.videoBounds(this, Uri.parse(c.uri)) else Media.orientedBounds(this, Uri.parse(c.uri))
                    ui.post {
                        if (pl != null && a > 0 && b > 0) {
                            val iw = if (c.rot % 180 != 0) b else a
                            val ih = if (c.rot % 180 != 0) a else b
                            val fx = pl.w.toFloat() / iw
                            val fy = pl.h.toFloat() / ih
                            c.zoom = if (p.whole) maxOf(fx, fy) / minOf(fx, fy) else 1f
                            if (c.motion && p.whole) c.zoom /= Frames.MOTION_ROOM
                            c.offX = 0f; c.offY = 0f
                            commit()
                        }
                    }
                }
                ex.shutdown()
            }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(k.button("رجّعها كاملة", false) { c.zoom = 1f; c.offX = 0f; c.offY = 0f; c.rot = 0; commit() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = k.dp(8) })
        box.addView(r)
        return box
    }

    private fun filterPanel(c: Clip?): View = k.chips(Effects.FILTER_NAMES.toList(), c?.filter ?: p.clips.firstOrNull { it.kind != Clip.CARD }?.filter ?: 0) { i ->
        if (c != null) c.filter = i else for (q in p.clips) q.filter = i
        commit()
        if (c != null) showClip()
    }

    private fun transPanel(c: Clip?): View {
        val names = Effects.TRANSITION_NAMES.toList()
        if (c == null) return k.chips(listOf("منوّع") + names, if (p.transition == Effects.MIXED) 0 else p.transition + 1) { i ->
            p.transition = if (i == 0) Effects.MIXED else i - 1
            for (q in p.clips) q.trans = -1
            commit(); playFrom(1)
        }
        return k.chips(listOf("زي الفيلم") + names, if (c.trans in names.indices) c.trans + 1 else 0) { i ->
            c.trans = i - 1
            commit(); playFrom(sel)
        }
    }

    /** show the change that was just made: play from just before this clip comes in */
    private fun playFrom(clip: Int) {
        ui.postDelayed({
            val s = preview.current?.slots?.firstOrNull { it.clip == clip } ?: return@postDelayed
            preview.pause(); preview.seek((s.start - 900).coerceAtLeast(0)); preview.play()
        }, 350)
    }

    private fun backPanel(): View {
        val box = k.column()
        box.addView(k.chips(listOf("الصورة كاملة", "تملا الشاشة (بتتقص)"), if (p.whole) 0 else 1) { p.whole = it == 0; commit() })
        if (p.whole) {
            box.addView(k.gap(k.label("اللي حوالين الصورة", 12f, Ui.MUTED)))
            box.addView(k.gap(k.chips(Art.BACKS, p.back) { p.back = it; commit() }, 4))
        }
        return box
    }

    private val sizeIds = listOf("original", "story", "square", "1080p", "light", "720p")
    private val sizeNames = listOf("زي أول صورة", "ريلز وستوري ٩:١٦", "مربع ١:١", "عريض ١٦:٩", "خفيف للواتساب", "عريض صغير")

    private fun sizePanel(): View = k.chips(sizeNames, sizeIds.indexOf(p.size).coerceAtLeast(0)) { p.size = sizeIds[it]; commit() }

    private fun useTemplate(t: Templates.T) {
        Templates.apply(p, t)
        sel = -1
        commit()
        toast("قالب «" + t.name + "» — غيّر الكلام من أول وآخر لقطة")
        ui.postDelayed({ preview.pause(); preview.seek(0); preview.play() }, 400)
    }

    private fun addCard() {
        askText("اكتب الكلام", "") { t ->
            if (t.isBlank()) return@askText
            p.clips.add(0, Clip(kind = Clip.CARD, durMs = 3000, text = t, textPos = 1, textAnim = 2, palette = 0))
            sel = 0; tool = "text"
            commit(); ui.postDelayed({ showClip() }, 250)
        }
    }

    private fun askText(title: String, now: String, done: (String) -> Unit) {
        val f = EditText(this).apply {
            setText(now); setSelection(now.length); hint = "اكتب هنا"; minLines = 2; maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            typeface = Art.face(this@MainActivity, 1)
        }
        val box = k.column(16).apply { addView(f, LinearLayout.LayoutParams(FULL, WRAP)) }
        val d = AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("تمام") { _, _ -> done(f.text.toString().trim()) }.setNegativeButton("إلغاء", null).create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        f.requestFocus()
    }

    private fun textPanel(c: Clip): View {
        val box = k.column()
        fun again() { commit(); showClip() }
        val r = k.row()
        r.addView(k.button(if (c.text.isBlank()) "اكتب كلام" else "عدّل الكلام", true) {
            askText("الكلام على اللقطة", c.text) { c.text = it; commit(); ui.postDelayed({ showClip() }, 250) }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (c.text.isNotBlank() && c.kind != Clip.CARD) r.addView(k.button("امسحه", false) { c.text = ""; commit() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = k.dp(8) })
        box.addView(r)
        if (c.text.isBlank()) return box
        box.addView(k.slider("الحجم", c.textSize, 0.5f, 2.5f, { arabic("" + (it * 100).toInt()) + "٪" }, { c.textSize = it; live() }, { commit(true) }))
        box.addView(k.chips(Art.FONT_NAMES, c.font, { v, i -> v.typeface = Art.face(this, i) }) { c.font = it; again() })
        box.addView(k.gap(k.colors(Art.INKS, c.ink) { c.ink = it; again() }))
        box.addView(k.gap(k.chips(listOf("فوق", "في النص", "تحت"), c.textPos) { c.textPos = it; again() }))
        box.addView(k.gap(k.chips(Art.STYLES, c.textStyle) { c.textStyle = it; again() }))
        box.addView(k.gap(k.label("حركة الكلام", 12f, Ui.MUTED)))
        box.addView(k.gap(k.chips(Art.ANIMS, c.textAnim) {
            c.textAnim = it; commit()
            ui.postDelayed({ preview.current?.slots?.firstOrNull { s -> s.clip == sel }?.let { s -> preview.pause(); preview.seek(s.start); preview.play() } }, 350)
        }, 4))
        return box
    }

    private fun songPanel(): View {
        val box = k.column()
        box.addView(k.label(if (p.song.isBlank()) "مفيش أغنية لسه" else name(Uri.parse(p.song)), 13f, Ui.MUTED).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        val r = k.row()
        r.addView(k.button(if (p.song.isBlank()) "اختار أغنية" else "غيّرها", p.song.isBlank()) { pick(PICK_SONG, arrayOf("audio/*"), false) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (p.song.isNotBlank()) {
            r.addView(k.button("قص الأغنية", true) { trimSheet() }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = k.dp(8) })
            r.addView(k.button("شيلها", false) { p.song = ""; p.trimStartMs = 0; p.trimEndMs = 0; p.beatSync = false; commit() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = k.dp(8) })
        }
        box.addView(k.gap(r))
        if (p.song.isNotBlank() && p.clips.any { it.kind == Clip.IMAGE }) {
            box.addView(k.gap(k.label("لو الأغنية أطول من الصور", 12f, Ui.MUTED), 10))
            box.addView(k.gap(k.chips(listOf("الصور تتكرر لآخرها", "الأغنية تقف مع آخر صورة"), if (p.loop) 0 else 1) { p.loop = it == 0; commit() }, 4))
        }
        return box
    }

    private fun trimSheet() {
        preview.pause()
        val d = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val box = k.column().apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true }
        val head = k.row().apply { setPadding(k.dp(16), k.dp(8), k.dp(8), 0) }
        head.addView(k.label("قص الأغنية", 18f, Ui.TEXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(k.iconButton(R.drawable.i_close, "قفل") { d.dismiss() })
        box.addView(head)
        val t = TrimPanel(this) { a, b, i, o ->
            p.trimStartMs = a; p.trimEndMs = b; p.fadeInMs = i; p.fadeOutMs = o
            d.dismiss(); commit()
        }
        box.addView(ScrollView(this).apply { addView(t) }, LinearLayout.LayoutParams(FULL, 0, 1f))
        t.setSong(Uri.parse(p.song), p.trimStartMs, p.trimEndMs, p.fadeInMs, p.fadeOutMs)
        d.setContentView(box)
        d.setOnDismissListener { t.stopPlay() }
        d.show()
    }

    // ------------------------------------------------------------------ the user's own voice

    private fun voicePanel(): View {
        val box = k.column()
        val on = recorder != null
        box.addView(k.label(
            if (on) "بيسجّل… اتكلم والفيديو شغال" else if (p.voice.isBlank()) "سجّل كلامك فوق الفيديو. الأغنية هتوطى لوحدها وانت بتتكلم." else "فيه تسجيل طوله " + timeText(p.voiceMs) + " من عند " + timeText(p.voiceAtMs),
            13f, if (on) Ui.ERROR else Ui.MUTED
        ))
        val r = k.row()
        if (on) r.addView(k.button("وقّف التسجيل", true) { stopRecording() }, LinearLayout.LayoutParams(0, WRAP, 1f))
        else {
            r.addView(k.button(if (p.voice.isBlank()) "سجّل من المكان ده" else "سجّل من جديد", true) { startRecording() }, LinearLayout.LayoutParams(0, WRAP, 1f))
            if (p.voice.isNotBlank()) r.addView(k.button("امسحه", false) { p.voice = ""; p.voiceMs = 0; commit() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = k.dp(8) })
        }
        box.addView(k.gap(r))
        return box
    }

    private fun startRecording() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), ASK_MIC); return
        }
        preview.pause()
        val total = preview.current?.total ?: return
        if (preview.time > total - 1000) preview.seek(0)
        val f = File(File(filesDir, "voice").apply { mkdirs() }, "voice-" + System.currentTimeMillis() + ".m4a")
        @Suppress("DEPRECATION")
        val m = MediaRecorder()
        try {
            m.setAudioSource(MediaRecorder.AudioSource.MIC)
            m.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            m.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            m.setAudioSamplingRate(44100); m.setAudioEncodingBitRate(128_000)
            m.setOutputFile(f.absolutePath)
            m.prepare(); m.start()
        } catch (t: Throwable) {
            Log.w(tag, "record failed", t)
            try { m.release() } catch (x: Throwable) { }
            f.delete(); toast("الميكروفون مش شغال أو برنامج تاني بيستخدمه"); return
        }
        recorder = m; recordFile = f; recordAt = preview.time; recordStarted = System.currentTimeMillis()
        preview.silent = true                       // or the microphone would hear the song too
        preview.play()
        showPanel()
    }

    private fun stopRecording() {
        val m = recorder ?: return
        recorder = null
        val len = System.currentTimeMillis() - recordStarted
        var ok = true
        try { m.stop() } catch (t: Throwable) { ok = false }
        try { m.release() } catch (t: Throwable) { }
        preview.silent = false
        preview.pause()
        val f = recordFile
        if (ok && f != null && len > 500) {
            p.voice = f.absolutePath; p.voiceAtMs = recordAt; p.voiceMs = len
            commit(); toast("اتسجّل")
            preview.seek(recordAt)
        } else { f?.delete(); showPanel() }
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, got: IntArray) {
        if (code != ASK_MIC) return
        if (got.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRecording() else toast("لازم تسمح بالميكروفون عشان تسجّل")
    }

    private fun signPanel(): View {
        val box = k.column()
        val r = k.row()
        r.addView(k.button(if (p.sign.isBlank()) "اكتب اسمك" else p.sign, p.sign.isBlank() && p.logo.isBlank()) { askText("الاسم في ركن الفيديو", p.sign) { p.sign = it.replace("\n", " "); commit() } }, LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(k.button(if (p.logo.isBlank()) "صورة لوجو" else "غيّر اللوجو", false) { pick(PICK_LOGO, arrayOf("image/*"), false) }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = k.dp(8) })
        if (p.sign.isNotBlank() || p.logo.isNotBlank()) r.addView(k.button("شيلهم", false) { p.sign = ""; p.logo = ""; commit() }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = k.dp(8) })
        box.addView(r)
        box.addView(k.gap(k.chips(listOf("فوق يمين", "فوق شمال", "تحت يمين", "تحت شمال"), p.signPos) { p.signPos = it; commit() }))
        return box
    }

    // ------------------------------------------------------------------ projects

    private fun projects() {
        val d = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val box = k.column(16).apply { setBackgroundColor(Ui.BG); fitsSystemWindows = true }
        val head = k.row()
        head.addView(k.label("مشاريعي", 20f, Ui.TEXT, true), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(k.iconButton(R.drawable.i_close, "قفل") { d.dismiss() })
        box.addView(head)
        val r = k.row()
        r.addView(k.button("احفظ الحالي", true) {
            if (p.clips.isEmpty()) toast("مفيش حاجة تتحفظ") else askText("اسم المشروع", p.name) { n ->
                p.name = n.replace("\n", " ").ifBlank { "مشروع " + android.text.format.DateFormat.format("dd-MM HH-mm", System.currentTimeMillis()) }
                Store.save(this, p); commit(); toast("اتحفظ"); d.dismiss()
            }
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        r.addView(k.button("مشروع جديد", false) {
            fun fresh() { p = Project(); sel = -1; tool = ""; commit(); d.dismiss() }
            if (p.clips.isEmpty()) fresh() else AlertDialog.Builder(this).setMessage("تبدأ من جديد؟ لو الحالي مش محفوظ، تقدر ترجعه بزرار «تراجع».")
                .setPositiveButton("ابدأ جديد") { _, _ -> fresh() }.setNegativeButton("إلغاء", null).show()
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = k.dp(8) })
        box.addView(k.gap(r, 12))
        val list = k.column()
        fun fill() {
            list.removeAllViews()
            val files = Store.list(this)
            if (files.isEmpty()) list.addView(k.gap(k.label("المشاريع اللي هتحفظها هتظهر هنا", 14f, Ui.MUTED), 16))
            for (f in files) {
                val line = k.row().apply { background = k.shape(Ui.CARD, 14); setPadding(k.dp(14), k.dp(6), k.dp(6), k.dp(6)) }
                line.addView(k.label(f.nameWithoutExtension.replace('_', ' '), 16f), LinearLayout.LayoutParams(0, WRAP, 1f))
                line.addView(k.iconButton(R.drawable.i_delete, "مسح", Ui.MUTED) {
                    AlertDialog.Builder(this).setMessage("تمسح «" + f.nameWithoutExtension.replace('_', ' ') + "»؟ مش هينفع يرجع.")
                        .setPositiveButton("امسحه") { _, _ -> f.delete(); fill() }.setNegativeButton("إلغاء", null).show()
                })
                line.setOnClickListener {
                    try { p = Store.load(f); sel = -1; tool = ""; commit(); d.dismiss() } catch (t: Throwable) { toast("المشروع مش مقروء") }
                }
                list.addView(k.gap(line, 8))
            }
        }
        fill()
        box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(FULL, 0, 1f).apply { topMargin = k.dp(8) })
        d.setContentView(box)
        d.show()
    }

    // ------------------------------------------------------------------ picking

    private fun pickMedia() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val i = Intent(MediaStore.ACTION_PICK_IMAGES)
                try { i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, minOf(MediaStore.getPickImagesMaxLimit(), 100)) } catch (t: Throwable) { }
                if (i.resolveActivity(packageManager) != null) { @Suppress("DEPRECATION") startActivityForResult(i, PICK_MEDIA); return }
            } catch (t: Throwable) { Log.w(tag, "photo picker failed", t) }
        }
        pick(PICK_MEDIA, arrayOf("image/*", "video/*"), true)
    }

    private fun pick(code: Int, types: Array<String>, many: Boolean) {
        for (action in listOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT)) {
            try {
                val i = Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
                i.type = if (types.size == 1) types[0] else "*/*"
                if (types.size > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, types)
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many)
                @Suppress("DEPRECATION")
                startActivityForResult(i, code)
                return
            } catch (t: Throwable) { Log.w(tag, "picker failed " + action, t) }
        }
        toast("مفيش منتقي ملفات على الجهاز")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK || data == null) return
        try {
            val got = ArrayList<Uri>()
            data.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { got.add(it) } }
            if (got.isEmpty()) data.data?.let { got.add(it) }
            for (u in got) try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (t: Throwable) { }
            if (got.isEmpty()) return
            when (req) {
                PICK_MEDIA -> {
                    // new clips go before a closing card, and look like the ones already there
                    val like = p.clips.firstOrNull { it.kind == Clip.IMAGE }
                    var at = p.clips.size
                    while (at > 0 && p.clips[at - 1].kind == Clip.CARD && p.clips.any { it.kind != Clip.CARD }) at--
                    for (u in got) {
                        val video = isVideo(u)
                        val c = Clip(kind = if (video) Clip.VIDEO else Clip.IMAGE, uri = u.toString(), durMs = like?.durMs ?: 3000, filter = like?.filter ?: 0, motion = !video && like?.motion ?: false)
                        if (video) { c.srcMs = Planner.lengthOf(this, c.uri); if (c.srcMs > 0) c.durMs = c.srcMs.toInt() }
                        p.clips.add(at++, c)
                    }
                    if (p.clips.any { it.kind == Clip.VIDEO } && p.song.isBlank() && p.videoSound == 0) p.videoSound = 1
                    sel = -1
                    commit()
                }
                PICK_SONG -> {
                    p.song = got[0].toString(); p.trimStartMs = 0; p.trimEndMs = 0
                    commit()
                }
                PICK_LOGO -> { p.logo = got[0].toString(); commit() }
            }
        } catch (t: Throwable) {
            Log.e(tag, "handling the pick failed", t)
            toast("حصلت مشكلة في فتح الملف")
        }
    }

    private fun isVideo(u: Uri): Boolean {
        val m = try { contentResolver.getType(u) } catch (t: Throwable) { null }
        if (m != null) return m.startsWith("video/")
        return u.toString().substringAfterLast('.').lowercase() in setOf("mp4", "mov", "3gp", "mkv", "webm")
    }

    private fun name(u: Uri): String {
        var n = u.lastPathSegment ?: "ملف"
        try {
            contentResolver.query(u, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) n = c.getString(i) ?: n
            }
        } catch (t: Throwable) { }
        return n
    }

    // ------------------------------------------------------------------ export

    private fun exportSheet() {
        if (p.clips.isEmpty()) { toast("اختار صور أو فيديوهات الأول"); return }
        preview.pause()
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = k.column(18).apply { background = k.shape(Ui.CARD, 20) }
        box.addView(k.label("تصدير الفيديو", 18f, Ui.TEXT, true))
        val info = k.label("", 13f, Ui.MUTED)
        fun say() {
            val pl = preview.current
            info.text = if (pl == null) "" else "الطول " + timeText(pl.total) + " — " + arabic("" + pl.w + "×" + pl.h) +
                (if (p.song.isBlank()) " — من غير أغنية" else "")
        }
        box.addView(k.gap(info, 2))
        val sizes = FrameLayout(this)
        fun fill() {
            sizes.removeAllViews()
            sizes.addView(k.chips(sizeNames, sizeIds.indexOf(p.size).coerceAtLeast(0)) { p.size = sizeIds[it]; commit(); fill(); ui.postDelayed({ say() }, 400) })
        }
        fill(); say()
        box.addView(k.gap(sizes, 12))
        exProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        exStatus = k.label("", 13f, Ui.ACCENT)
        exGo = k.button("صدّر", true) { export() }
        exCancel = k.button("إلغاء التصدير", false) { Export.cancelRequested = true }
        exShare = k.button("مشاركة", true) { share() }
        box.addView(k.gap(exProgress!!, 14)); box.addView(k.gap(exStatus!!, 6))
        box.addView(k.gap(exShare!!, 8)); box.addView(k.gap(exGo!!, 8)); box.addView(k.gap(exCancel!!, 8))
        d.setContentView(box)
        d.window?.setBackgroundDrawableResource(android.R.color.transparent)
        d.window?.setLayout(FULL, WRAP)
        d.window?.setGravity(Gravity.BOTTOM)
        d.setOnDismissListener { sheet = null; exProgress = null; exStatus = null; exGo = null; exCancel = null; exShare = null }
        sheet = d
        syncExport()
        d.show()
    }

    private fun export() {
        if (Export.state == Export.RUNNING) return
        askNotifications()
        val job = File(cacheDir, "export-job.json")
        job.writeText(p.toJson())
        val i = Intent(this, ExportService::class.java)
        i.putExtra("job", job.absolutePath)
        i.putExtra("out", File(cacheDir, "out-" + System.currentTimeMillis() + ".mp4").absolutePath)
        lastOut = null
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    /** the truth lives in Export (the service); the screen only mirrors it */
    private fun syncExport() {
        val st = Export.state
        if (st != lastExportState) {
            if (st == Export.DONE) toast("الفيديو اتحفظ في الأفلام")
            if (st == Export.FAILED && sheet == null) toast("فشل التصدير: " + (Export.error ?: ""))
            lastExportState = st
        }
        Export.savedUri?.let { lastOut = Uri.parse(it) }
        if (sheet == null) return
        val run = st == Export.RUNNING
        exProgress?.visibility = if (run) View.VISIBLE else View.GONE
        exProgress?.progress = Export.percent
        exCancel?.visibility = if (run) View.VISIBLE else View.GONE
        exGo?.visibility = if (run) View.GONE else View.VISIBLE
        exGo?.text = if (st == Export.DONE) "صدّر تاني" else "صدّر"
        exShare?.visibility = if (st == Export.DONE && lastOut != null) View.VISIBLE else View.GONE
        exStatus?.setTextColor(if (st == Export.FAILED) Ui.ERROR else Ui.ACCENT)
        exStatus?.text = when (st) {
            Export.RUNNING -> {
                val left = if (Export.eta > 0) " — باقي " + timeText(Export.eta * 1000L) else ""
                arabic("" + Export.percent) + "٪" + left + (if (Export.note.isNotEmpty()) "\n" + Export.note else "")
            }
            Export.DONE -> "تم. هتلاقيه في المعرض، في فولدر Movies"
            Export.FAILED -> Export.error ?: "فشل التصدير"
            Export.CANCELLED -> "اتلغى التصدير"
            else -> ""
        }
    }

    private fun share() {
        val u = lastOut ?: return
        val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "مشاركة الفيديو"))
    }

    // ------------------------------------------------------------------ version and update

    private fun version(): String = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (t: Throwable) { "?" }

    private fun versionCode(): Int = try {
        val i = packageManager.getPackageInfo(packageName, 0)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 28) i.longVersionCode.toInt() else i.versionCode
    } catch (t: Throwable) { 0 }

    private fun about() {
        AlertDialog.Builder(this).setTitle("حكاية — نسخة " + arabic(version()))
            .setMessage("تاريخ إنشاء النسخة دي: " + arabic(VERSION_DATE))
            .setPositiveButton("فحص التحديث") { _, _ -> toast("بيفحص…"); checkUpdate(true) }
            .setNegativeButton("قفل", null).show()
    }

    private fun checkUpdate(manual: Boolean) {
        Thread {
            val got = try { Updater.fetch() } catch (t: Throwable) { Log.w(tag, "update check failed", t); null }
            ui.post {
                if (isFinishing || isDestroyed) return@post
                if (got != null && got.code > versionCode()) {
                    AlertDialog.Builder(this).setTitle("فيه نسخة جديدة " + arabic(got.name)).setMessage(got.notes)
                        .setPositiveButton("حدّث دلوقتي") { _, _ -> download(got) }.setNegativeButton("بعدين", null).show()
                } else if (manual) toast(if (got == null) "مش قادر أوصل، جرّب تاني" else "عندك آخر نسخة")
            }
        }.start()
    }

    private fun download(info: Updater.Info) {
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val d = AlertDialog.Builder(this).setTitle("بينزّل النسخة " + arabic(info.name)).setView(k.column(20).apply { addView(bar) }).setCancelable(false).show()
        Thread {
            try {
                val f = File(cacheDir, "update-" + info.code + ".apk")
                Updater.download(info, f) { v -> ui.post { bar.progress = v } }
                if (info.sha256.isNotEmpty() && !Updater.sha256(f).equals(info.sha256, true)) { f.delete(); throw IllegalStateException("الملف نزل ناقص") }
                ui.post { d.dismiss(); installApk(f) }
            } catch (t: Throwable) {
                Log.e(tag, "update download failed", t)
                ui.post { d.dismiss(); toast("فشل التنزيل، جرّب تاني") }
            }
        }.start()
    }

    private fun installApk(f: File) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                toast("اسمح للتطبيق إنه يثبّت تطبيقات، وبعدها دوس «فحص التحديث» تاني")
                val i = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                i.data = Uri.parse("package:" + packageName)
                startActivity(i)
                return
            }
            val uri = ApkProvider.uriFor(f.name)
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(uri, "application/vnd.android.package-archive")
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        } catch (t: Throwable) {
            Log.e(tag, "picturesong: install intent failed", t)
            toast("مش قادر أفتح شاشة التثبيت")
        }
    }

    /** the notification is how the export shows it is alive; ask once, and run anyway if refused */
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        val ok = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ok) return
        try { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 21) } catch (t: Throwable) {}
    }

    /** a stack trace on the phone: the app can only be tested on a real device */
    private fun installCrashLog() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                File(filesDir, "last-crash.txt").writeText(sw.toString())
                Log.e(tag, "picturesong: crash on " + thread.name, e)
            } catch (x: Throwable) { }
            before?.uncaughtException(thread, e)
        }
    }

    private fun showLastCrash() {
        try {
            val f = File(filesDir, "last-crash.txt")
            if (!f.exists()) return
            val text = f.readText()
            f.delete()
            AlertDialog.Builder(this).setTitle("البرنامج وقف المرة اللي فاتت")
                .setMessage("شغلك محفوظ. لو اتكررت، صوّر الرسالة دي:\n\n" + text.take(500)).setPositiveButton("تمام", null).show()
        } catch (t: Throwable) { }
    }
}
