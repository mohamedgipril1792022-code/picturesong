package com.gipril.picturesong

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FilmTest {

    private fun pic(ms: Long) = Timeline.Item(ms, false)
    private fun card(ms: Long) = Timeline.Item(ms, true)

    private fun solid(s: List<Timeline.Slot>) {
        var t = 0L
        for (x in s) { assertEquals(t, x.start); assertTrue(x.dur >= 300); t = x.end }
    }

    @Test
    fun aLongerSongRepeatsOnlyTheMiddleAndEndsWithIt() {
        for (song in listOf(12_000L, 20_100L, 60_777L, 9_600L)) {
            val s = Timeline.build(listOf(card(2000), pic(3000), pic(2500), card(1500)), song, null, true)
            solid(s)
            if (song > 9500) assertEquals(song, Timeline.total(s))
            assertEquals(1, s.count { it.clip == 0 }); assertEquals(1, s.count { it.clip == 3 })
            assertEquals(3, s.last().clip)
        }
    }

    @Test
    fun withoutLoopEveryClipIsShownOnce() {
        val s = Timeline.build(listOf(pic(3000), pic(2500)), 60_000, null, false)
        assertEquals(listOf(0, 1), s.map { it.clip }); assertEquals(5500L, Timeline.total(s))
    }

    @Test
    fun beatsNeverDropAClip() {
        val items = listOf(card(2000), pic(3000), pic(3000), pic(3000), card(2000))
        for (n in 1..12) for (loop in listOf(true, false)) {
            val s = Timeline.build(items, 10_000, List(n) { 1000 }, loop)
            solid(s)
            assertEquals((0..4).toSet(), s.map { it.clip }.toSet())
            assertEquals(4, s.last().clip); assertEquals(0, s.first().clip)
        }
    }

    @Test
    fun transitionsRunFromZeroToOneBeforeTheCut() {
        val s = Timeline.build(listOf(pic(3000), pic(500), pic(3000)), 0, null, true)
        var last = -1f
        for (t in 0 until Timeline.total(s) step 7) {
            val m = Timeline.at(s, t)
            assertTrue(t >= s[m.cur].start && t < s[m.cur].end)
            if (m.next >= 0) { assertEquals(m.cur + 1, m.next); assertTrue(m.p in 0f..1f); if (last >= 0 && m.p < last) assertTrue(m.p < 0.2f) }
            last = if (m.next >= 0) m.p else -1f
        }
        assertEquals(-1, Timeline.at(s, Timeline.total(s) - 1).next)
    }

    @Test
    fun projectsSurviveSavingAndOldOnesOpen() {
        val p = Project(name = "عيد", song = "content://a", voice = "/x.m4a", voiceMs = 900, frame = 3, loop = false, size = "story")
        p.clips.add(Clip(kind = Clip.VIDEO, uri = "content://v", inMs = 500, srcMs = 9000, durMs = 4000, zoom = 1.5f, offX = -0.2f, rot = 270))
        p.clips.add(Clip(kind = Clip.CARD, text = "أهلاً\n\"بيكم\"", ink = 0xFFF3CF6B.toInt(), auto = true))
        assertEquals(p.toJson(), Project.from(p.toJson()).toJson())
        val old = Project.from("""{"name":"x","mode":1,"song":"s","video":"","size":"1080p","uris":["a","b"],"durs":[2000,3500],"filters":[0,2],"motion":[true,false],"transition":2,"mixOriginal":false,"beatSync":true}""")
        assertEquals(listOf("a", "b"), old.clips.map { it.uri }); assertEquals(3500, old.clips[1].durMs)
        assertEquals(2, old.clips[1].filter); assertTrue(old.clips[0].motion); assertTrue(old.beatSync); assertEquals("1080p", old.size)
        val film = Project.from("""{"mode":2,"video":"v","song":"s","uris":["a"],"mixOriginal":true}""")
        assertEquals(Clip.VIDEO, film.clips.single().kind); assertEquals(1, film.videoSound)
    }

    @Test
    fun templatesReplaceTheirOwnCardsOnly() {
        val p = Project()
        p.clips.add(Clip(kind = Clip.CARD, text = "بتاعي")); p.clips.add(Clip(uri = "a")); p.clips.add(Clip(uri = "b"))
        for (t in Templates.ALL) Templates.apply(p, t)
        Templates.apply(p, Templates.ALL[0])
        assertEquals(5, p.clips.size)
        assertEquals(2, p.clips.count { it.auto })
        assertEquals("بتاعي", p.clips[1].text)
    }

    @Test
    fun soundRepeatsTheSongAndAddsTheVoiceOnTime() {
        fun pcm(n: Int, v: (Int) -> Int): PcmFile {
            val f = File.createTempFile("pcm", ".raw")
            val b = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) { b.putShort(v(i).toShort()); b.putShort(v(i).toShort()) }
            f.writeBytes(b.array())
            return PcmFile(f, 44100, 2, n.toLong())
        }
        val song = pcm(10_000) { it % 1000 }
        val voice = pcm(3000) { 5000 }
        val out = Sound.build(song, 1000, 7000, 20_000, { 1f }, listOf(Sound.Layer(voice, 0, 9000, 3000, 1f)), File.createTempFile("mix", ".raw"), { false })
        val b = ByteBuffer.wrap(out.file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(20_000 * 4, b.capacity())
        for (i in 0 until 20_000) {
            val want = (1000 + i % 6000) % 1000 + (if (i in 9000 until 12_000) 5000 else 0)
            assertEquals("frame $i", want, b.getShort(i * 4).toInt())
        }
    }
}
