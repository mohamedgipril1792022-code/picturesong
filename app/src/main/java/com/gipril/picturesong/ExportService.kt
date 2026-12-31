package com.gipril.picturesong

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.io.File

/**
 * The export runs here, not in the screen: a foreground service of type dataSync keeps encoding
 * when the user leaves the app or locks the phone. The screen only watches [Export] and shows it.
 */
object Export {
    const val IDLE = 0
    const val RUNNING = 1
    const val DONE = 2
    const val FAILED = 3
    const val CANCELLED = 4

    @Volatile var state = IDLE
    @Volatile var percent = 0
    @Volatile var rate = 0f
    @Volatile var eta = 0
    @Volatile var note = ""
    @Volatile var savedUri: String? = null
    @Volatile var error: String? = null
    @Volatile var cancelRequested = false
    @Volatile var startedAt = 0L

    /** how long the export has been running, in ms */
    val elapsedMs: Long get() = if (startedAt <= 0L) 0L else (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)

    /** the screen sets this while it is on top; the service never depends on it */
    var listener: (() -> Unit)? = null

    fun publish() {
        val l = listener
        if (l != null) l()
    }

    fun reset() {
        state = IDLE
        startedAt = 0L
        percent = 0
        rate = 0f
        eta = 0
        note = ""
        savedUri = null
        error = null
        cancelRequested = false
    }
}

class ExportService : Service() {

    private val tag = "picturesong"
    private var worker: Thread? = null
    private var currentOut: File? = null
    private var lastPct = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.action == ACTION_CANCEL) {
            Export.cancelRequested = true
            return START_NOT_STICKY
        }
        startInForeground()
        if (Export.state == Export.RUNNING) return START_NOT_STICKY
        if (intent == null) { stopSelf(); return START_NOT_STICKY }

        val out = File(intent.getStringExtra("out") ?: "")
        if (out.path.isEmpty()) { stopSelf(); return START_NOT_STICKY }
        currentOut = out
        cleanOldTemps()
        Export.reset()
        Export.state = Export.RUNNING
        Export.startedAt = System.currentTimeMillis()
        Export.publish()
        lastPct = -1
        worker = Thread { run(intent, out) }.also { it.start() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (Export.state == Export.RUNNING) {
            // the system took the service away: the half written file must not stay behind
            Export.error = "الخدمة اتقفلت قبل ما التصدير يخلص"
            Export.state = Export.FAILED
            Export.publish()
            try { currentOut?.delete() } catch (t: Throwable) {}
            cleanOldTemps()
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ the work

    private fun run(intent: Intent, out: File) {
        var finished = false
        try {
            val job = File(intent.getStringExtra("job") ?: "")
            val project = Project.from(job.readText())
            Exporter.run(
                this, project, out,
                { note -> Export.note = note; notifyProgress(); Export.publish() },
                { Export.cancelRequested },
                { pct, rate, eta -> onProgress(pct, rate, eta) }
            )
            val saved = Media.saveToMovies(this, out)
            Export.savedUri = saved.toString()
            Export.percent = 100
            Export.state = Export.DONE
            finished = true
        } catch (c: ExportCancelled) {
            Log.i(tag, "picturesong: export cancelled")
            Export.state = Export.CANCELLED
            finished = true
        } catch (t: Throwable) {
            Log.e(tag, "picturesong: export failed", t)
            Export.error = t.message ?: t.javaClass.simpleName
            Export.state = Export.FAILED
            finished = true
        } finally {
            try { out.delete() } catch (t: Throwable) {}
            currentOut = null
            Export.publish()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            if (!finished) cleanOldTemps()
        }
    }

    private fun onProgress(pct: Int, rate: Float, eta: Int) {
        Export.percent = pct
        Export.rate = rate
        Export.eta = eta
        if (pct != lastPct) {
            lastPct = pct
            notifyProgress()
            Export.publish()
        }
    }

    private fun cleanOldTemps() {
        try {
            val cache = cacheDir
            cache.listFiles()?.forEach { f ->
                val n = f.name
                if (n.startsWith("out-") && n.endsWith(".mp4")) f.delete()
                if (n.startsWith("song-") && n.endsWith(".raw")) f.delete()
                if (n.startsWith("mixed-") && n.endsWith(".raw")) f.delete()
            }
        } catch (t: Throwable) {
        }
    }

    // ------------------------------------------------------------------ notification

    private fun channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                val c = NotificationChannel(CHANNEL, "تصدير الفيديو", NotificationManager.IMPORTANCE_LOW)
                c.setShowBadge(false)
                nm.createNotificationChannel(c)
            }
        }
    }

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

    private fun build(): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancel = PendingIntent.getService(
            this, 2, Intent(this, ExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pct = Export.percent.coerceIn(0, 100)
        val left = if (Export.eta > 0) " — باقي " + timeText(Export.eta * 1000L) else ""
        val text = if (Export.note.isNotEmpty() && pct == 0) Export.note else "بيصدّر… " + ar("" + pct) + "٪" + left
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
        b.setContentTitle("حكاية — تصدير الفيديو")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, false)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "إلغاء", cancel).build())
        return b.build()
    }

    private fun startInForeground() {
        val n = build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun notifyProgress() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, build())
        } catch (t: Throwable) {
        }
    }

    companion object {
        const val ACTION_CANCEL = "com.gipril.picturesong.CANCEL_EXPORT"
        const val CHANNEL = "export"
        const val NOTIF_ID = 42
    }
}
