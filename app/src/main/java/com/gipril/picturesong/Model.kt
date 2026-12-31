package com.gipril.picturesong

import org.json.JSONArray
import org.json.JSONObject

/** One piece of the film: a picture, a video, or a card with words on a coloured ground. */
class Clip(
    var kind: Int = IMAGE,
    var uri: String = "",
    var durMs: Int = 3000,
    var filter: Int = 0,
    var motion: Boolean = false,
    /** the hand's own placing: zoom around the centre, then a shift in parts of the frame */
    var zoom: Float = 1f,
    var offX: Float = 0f,
    var offY: Float = 0f,
    var rot: Int = 0,                 // 0 / 90 / 180 / 270, clockwise
    /** how this clip comes in; -1 = like the whole film */
    var trans: Int = -1,
    /** a video: where it starts, and how long the file is */
    var inMs: Long = 0,
    var srcMs: Long = 0,
    var palette: Int = 0,             // the ground of a card
    /** made by a template: the next template takes it away */
    var auto: Boolean = false,
    var text: String = "",
    var font: Int = 0,
    var ink: Int = -1,                // white
    var textSize: Float = 1f,
    var textPos: Int = 2,             // 0 up, 1 middle, 2 down
    var textStyle: Int = 0,
    var textAnim: Int = 1
) {
    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind).put("uri", uri).put("dur", durMs).put("filter", filter).put("motion", motion)
        .put("zoom", zoom.toDouble()).put("offX", offX.toDouble()).put("offY", offY.toDouble()).put("rot", rot)
        .put("trans", trans).put("in", inMs).put("src", srcMs).put("palette", palette).put("auto", auto)
        .put("text", text).put("font", font).put("ink", ink).put("textSize", textSize.toDouble())
        .put("textPos", textPos).put("textStyle", textStyle).put("textAnim", textAnim)

    fun copy(): Clip = from(toJson())

    companion object {
        const val IMAGE = 0
        const val VIDEO = 1
        const val CARD = 2

        fun from(j: JSONObject): Clip = Clip(
            j.optInt("kind", IMAGE), j.optString("uri", ""), j.optInt("dur", 3000).coerceAtLeast(300),
            j.optInt("filter", 0), j.optBoolean("motion", false),
            j.optDouble("zoom", 1.0).toFloat(), j.optDouble("offX", 0.0).toFloat(), j.optDouble("offY", 0.0).toFloat(),
            j.optInt("rot", 0), j.optInt("trans", -1), j.optLong("in", 0), j.optLong("src", 0),
            j.optInt("palette", 0), j.optBoolean("auto", false), j.optString("text", ""), j.optInt("font", 0),
            j.optInt("ink", -1), j.optDouble("textSize", 1.0).toFloat(), j.optInt("textPos", 2),
            j.optInt("textStyle", 0), j.optInt("textAnim", 1)
        )
    }
}

/** The whole film as it is saved, undone, previewed and exported. */
class Project(
    var name: String = "",
    val clips: ArrayList<Clip> = ArrayList(),
    var transition: Int = 0,
    var song: String = "",
    var trimStartMs: Long = 0,
    var trimEndMs: Long = 0,          // 0 = to the end of the song
    var fadeInMs: Long = 0,
    var fadeOutMs: Long = 0,
    var videoSound: Int = 0,          // 0 off, 1 low under the song, 2 clear with the song low
    var beatSync: Boolean = false,
    /** the pictures go round until the song ends; otherwise the song stops with the last picture */
    var loop: Boolean = true,
    var size: String = "original",
    var whole: Boolean = true,
    var back: Int = 0,
    var frame: Int = 0,
    var sign: String = "",
    var logo: String = "",
    var signPos: Int = 1,             // 0 up right, 1 up left, 2 down right, 3 down left
    var voice: String = "",
    var voiceAtMs: Long = 0,
    var voiceMs: Long = 0
) {
    fun toJson(): String {
        val a = JSONArray()
        for (c in clips) a.put(c.toJson())
        return JSONObject()
            .put("v", 4).put("name", name).put("clips", a).put("transition", transition).put("song", song)
            .put("trimStartMs", trimStartMs).put("trimEndMs", trimEndMs).put("fadeInMs", fadeInMs).put("fadeOutMs", fadeOutMs)
            .put("videoSound", videoSound).put("beatSync", beatSync).put("loop", loop).put("size", size).put("whole", whole)
            .put("back", back).put("frame", frame).put("sign", sign).put("logo", logo).put("signPos", signPos)
            .put("voice", voice).put("voiceAtMs", voiceAtMs).put("voiceMs", voiceMs).toString()
    }

    fun copy(): Project = from(toJson())

    val empty: Boolean get() = clips.isEmpty() && song.isBlank()

    companion object {
        /** reads today's projects and the ones saved by 3.5 and before */
        fun from(text: String): Project {
            val j = JSONObject(text)
            val p = Project()
            p.name = j.optString("name", "")
            p.transition = j.optInt("transition", 0)
            p.song = j.optString("song", "")
            p.trimStartMs = j.optLong("trimStartMs", 0)
            p.trimEndMs = j.optLong("trimEndMs", 0)
            p.fadeInMs = j.optLong("fadeInMs", 0)
            p.fadeOutMs = j.optLong("fadeOutMs", 0)
            p.beatSync = j.optBoolean("beatSync", false)
            p.whole = j.optBoolean("whole", true)
            if (j.has("clips")) {
                val a = j.getJSONArray("clips")
                for (i in 0 until a.length()) p.clips.add(Clip.from(a.getJSONObject(i)))
                p.videoSound = j.optInt("videoSound", 0)
                p.loop = j.optBoolean("loop", true)
                p.size = j.optString("size", "original")
                p.back = j.optInt("back", 0)
                p.frame = j.optInt("frame", 0)
                p.sign = j.optString("sign", "")
                p.logo = j.optString("logo", "")
                p.signPos = j.optInt("signPos", 1)
                p.voice = j.optString("voice", "")
                p.voiceAtMs = j.optLong("voiceAtMs", 0)
                p.voiceMs = j.optLong("voiceMs", 0)
                return p
            }
            // the old shape: parallel lists, and «فيديو + أغنية» as a separate mode
            p.videoSound = if (j.optBoolean("mixOriginal", false)) 1 else 0
            val video = j.optString("video", "")
            if (j.optInt("mode", 1) == 2 && video.isNotBlank()) {
                p.size = "original"
                p.clips.add(Clip(kind = Clip.VIDEO, uri = video))   // its length is read when it opens
                return p
            }
            p.size = j.optString("size", "1080p")
            val u = j.optJSONArray("uris") ?: JSONArray()
            val d = j.optJSONArray("durs") ?: JSONArray()
            val f = j.optJSONArray("filters") ?: JSONArray()
            val m = j.optJSONArray("motion") ?: JSONArray()
            for (i in 0 until u.length()) p.clips.add(
                Clip(uri = u.getString(i), durMs = d.optInt(i, 3000), filter = f.optInt(i, 0), motion = m.optBoolean(i, false))
            )
            return p
        }
    }
}
