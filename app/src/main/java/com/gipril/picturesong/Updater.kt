package com.gipril.picturesong

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Self update: version.json on GitHub Pages says what the newest build is, the app fetches it. */
object Updater {

    private const val TAG = "picturesong"
    const val VERSION_URL = "https://mohamedgipril1792022-code.github.io/picturesong/version.json"

    class Info(
        val code: Int,
        val name: String,
        val apk: String,
        val sha256: String,
        val notes: String
    )

    fun fetch(): Info? {
        val c = URL(VERSION_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.instanceFollowRedirects = true
        c.setRequestProperty("Cache-Control", "no-cache")
        c.setRequestProperty("User-Agent", "picturesong")
        try {
            val code = c.responseCode
            if (code != 200) {
                Log.w(TAG, "picturesong: version.json http " + code)
                return null
            }
            val text = c.inputStream.bufferedReader().use { it.readText() }
            val j = JSONObject(text)
            val vc = j.optInt("versionCode", 0)
            val apk = j.optString("apk", "")
            if (vc <= 0 || apk.isEmpty()) return null
            return Info(vc, j.optString("versionName", "" + vc), apk, j.optString("sha256", ""), j.optString("notes", ""))
        } finally {
            c.disconnect()
        }
    }

    /** downloads the APK to [dest] with progress 0..100; returns the file */
    fun download(info: Info, dest: File, onProgress: (Int) -> Unit): File {
        val c = URL(info.apk).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "picturesong")
        try {
            val code = c.responseCode
            if (code != 200) throw IllegalStateException("السيرفر رد " + code)
            val total = c.contentLengthLong
            c.inputStream.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        done += n
                        val p = if (total > 0) ((done * 100) / total).toInt() else -1
                        if (p != last) { last = p; onProgress(if (p < 0) 0 else p) }
                    }
                    out.flush()
                }
            }
        } finally {
            c.disconnect()
        }
        if (dest.length() <= 0L) throw IllegalStateException("الملف نزل فاضي")
        return dest
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        val sb = StringBuilder()
        for (b in md.digest()) sb.append(String.format("%02x", b))
        return sb.toString()
    }
}
