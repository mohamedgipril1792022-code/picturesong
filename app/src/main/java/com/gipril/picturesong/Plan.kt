package com.gipril.picturesong

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File

/** A film ready to be shown: a frozen copy of the project and its timeline. */
class Plan(val p: Project, val slots: List<Timeline.Slot>, val total: Long, val w: Int, val h: Int, val songLen: Long)

object Planner {

    private val lengths = HashMap<String, Long>()
    private var beatKey = ""
    private var beatSegs: List<Int> = emptyList()

    /** how long a song or a video is, in ms; 0 when it cannot be read */
    @Synchronized
    fun lengthOf(ctx: Context, uri: String): Long {
        lengths[uri]?.let { return it }
        val d = try {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, Uri.parse(uri))
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { r.release() }
        } catch (t: Throwable) { 0L }
        if (d > 0) lengths[uri] = d
        return d
    }

    /** the shape of the first picture or video, after its own turn and the user's */
    fun shape(ctx: Context, p: Project): Pair<Int, Int> {
        val c = p.clips.firstOrNull { it.kind != Clip.CARD } ?: return 1080 to 1920
        val (a, b) = if (c.kind == Clip.VIDEO) Media.videoBounds(ctx, Uri.parse(c.uri)) else Media.orientedBounds(ctx, Uri.parse(c.uri))
        if (a <= 0 || b <= 0) return 1920 to 1080
        return if (c.rot % 180 != 0) b to a else a to b
    }

    fun songLen(ctx: Context, p: Project): Long {
        if (p.song.isBlank()) return 0L
        val full = lengthOf(ctx, p.song)
        val end = if (p.trimEndMs > 0) (if (full > 0) minOf(p.trimEndMs, full) else p.trimEndMs) else full
        return (end - p.trimStartMs).coerceAtLeast(0L)
    }

    /** slow only for «على الضربات», which has to hear the song once */
    fun build(ctx: Context, src: Project): Plan {
        val p = src.copy()
        for (c in p.clips) if (c.kind == Clip.VIDEO && c.srcMs <= 0) {
            c.srcMs = lengthOf(ctx, c.uri)
            if (c.srcMs > 0) c.durMs = c.srcMs.toInt()
        }
        val len = songLen(ctx, p)
        val slots = Timeline.build(
            p.clips.map { Timeline.Item(it.durMs.toLong(), it.kind == Clip.CARD) }, len,
            if (p.beatSync && len > 0) beats(ctx, p) else null,
            // pictures can go round for a longer song; a film made only of videos ends with the last one
            p.loop && p.clips.any { it.kind == Clip.IMAGE }
        )
        val (iw, ih) = shape(ctx, p)
        val (w, h) = Frames.target(p.size, iw, ih)
        return Plan(p, slots, Timeline.total(slots), w, h, len)
    }

    @Synchronized
    private fun beats(ctx: Context, p: Project): List<Int> {
        val key = p.song + "|" + p.trimStartMs + "|" + p.trimEndMs
        if (key == beatKey) return beatSegs
        val f = File(ctx.cacheDir, "beat-song.raw")
        beatSegs = try {
            val pcm = Media.decodeAudioToFile(ctx, Uri.parse(p.song), f)
            Beats.segments(pcm, p.trimStartMs, p.trimEndMs)
        } catch (t: Throwable) { emptyList() } finally { f.delete() }
        beatKey = key
        return beatSegs
    }

    /** one untouched video and a song: the picture can be copied as it is, fast and with no loss */
    fun canCopy(plan: Plan): Boolean {
        val p = plan.p
        val c = p.clips.singleOrNull() ?: return false
        return c.kind == Clip.VIDEO && p.song.isNotBlank() && p.size == "original" && p.voice.isBlank() && p.videoSound < 2 &&
            !Art.hasOverlay(p) && c.text.isBlank() && c.filter == 0 && c.zoom == 1f && c.offX == 0f && c.offY == 0f &&
            c.rot == 0 && c.inMs == 0L && c.srcMs > 0 && Math.abs(c.srcMs - c.durMs) < 120 && plan.slots.size == 1
    }
}
