package com.gipril.picturesong

import android.content.Context
import java.io.File

/** Saved projects, and the work in hand: rewritten after every change, so a crash costs nothing. */
object Store {

    private fun dir(ctx: Context): File = File(ctx.filesDir, "projects").apply { mkdirs() }

    fun save(ctx: Context, p: Project): File {
        val f = File(dir(ctx), p.name.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").take(80) + ".json")
        write(f, p.toJson())
        return f
    }

    fun list(ctx: Context): List<File> =
        dir(ctx).listFiles()?.filter { it.name.endsWith(".json") }?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun load(f: File): Project = Project.from(f.readText()).also { if (it.name.isBlank()) it.name = f.nameWithoutExtension }

    fun saveAuto(ctx: Context, json: String) = write(File(ctx.filesDir, "auto.json"), json)

    fun loadAuto(ctx: Context): Project? = try {
        val f = File(ctx.filesDir, "auto.json")
        if (f.exists() && f.length() > 0L) Project.from(f.readText()) else null
    } catch (t: Throwable) {
        null
    }

    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
    }
}
