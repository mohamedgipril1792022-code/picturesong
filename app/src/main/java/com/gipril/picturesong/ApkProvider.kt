package com.gipril.picturesong

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands the downloaded update APK to the system installer. A tiny provider of our own instead of
 * FileProvider, so the app needs no extra libraries.
 */
class ApkProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.gipril.picturesong.apk"
        fun uriFor(name: String): Uri = Uri.parse("content://" + AUTHORITY + "/" + name)
    }

    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment ?: throw FileNotFoundException("مفيش ملف")
        if (name.contains("/") || name.contains("..")) throw FileNotFoundException("اسم غير مسموح")
        val ctx = context ?: throw FileNotFoundException("مفيش سياق")
        val f = File(ctx.cacheDir, name)
        if (!f.exists()) throw FileNotFoundException(name)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
