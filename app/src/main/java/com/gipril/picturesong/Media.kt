package com.gipril.picturesong

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The song, decoded once to a raw 16-bit 44.1k stereo file on disk. A long song would not fit in
 * the app's heap (a 4 minute song is 42 MB), so the audio is streamed from the file while the
 * video is encoded and never held in memory.
 */
class PcmFile(val file: File, val rate: Int, val ch: Int, val frames: Long) {
    val frameBytes: Int get() = ch * 2
}

object Media {
    const val MIME_AAC = MediaFormat.MIMETYPE_AUDIO_AAC
    const val MIME_AVC = MediaFormat.MIMETYPE_VIDEO_AVC
    const val PCM_RATE = 44100
    const val PCM_CH = 2

    /**
     * Decode any audio the phone can play (mp3, m4a, wav, opus…) to 16-bit 44.1k stereo on disk.
     * [onChunk] sees every decoded block as it comes out, so the wave is built while decoding
     * instead of reading the whole file again afterwards.
     */
    fun decodeAudioToFile(ctx: Context, uri: Uri, out: File, onChunk: ((ShortArray, Int) -> Unit)? = null): PcmFile {
        val ex = MediaExtractor()
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("مش قادر أفتح الملف")
        try {
            ex.setDataSource(pfd.fileDescriptor)
        } catch (t: Throwable) {
            try { pfd.close() } catch (e: Exception) {}
            throw t
        }
        var track = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { track = i; fmt = f; break }
        }
        require(track >= 0 && fmt != null) { "الملف ده مش صوت" }
        ex.selectTrack(track)
        val src = fmt!!
        val srcRate = src.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val srcCh = if (src.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) src.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        require(srcRate > 0 && srcCh > 0) { "الأغنية مش مقروءة" }

        val dec = MediaCodec.createDecoderByType(src.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(src, null, null, 0)
        dec.start()

        val raf = RandomAccessFile(out, "rw")
        raf.setLength(0)
        val info = MediaCodec.BufferInfo()
        val res = Dsp.Resampler(srcCh, srcRate, Dsp.PCM_CH, Dsp.PCM_RATE)
        var framesOut = 0L
        var sawInputEnd = false
        var sawOutputEnd = false
        val outBuf = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)

        try {
            while (!sawOutputEnd) {
                if (!sawInputEnd) {
                    val inIdx = dec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = dec.getInputBuffer(inIdx)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEnd = true
                        } else {
                            dec.queueInputBuffer(inIdx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oIdx = dec.dequeueOutputBuffer(info, 10_000)
                if (oIdx >= 0) {
                    if (info.size > 0) {
                        val buf = dec.getOutputBuffer(oIdx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val sb = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val nFrames = sb.remaining() / srcCh
                        if (nFrames > 0) {
                            val chunk = ShortArray(nFrames * srcCh)
                            sb.get(chunk)
                            val outShorts = ShortArray(res.maxOutFrames(nFrames) * Dsp.PCM_CH)
                            val got = res.process(chunk, nFrames, outShorts)
                            if (got > 0 && onChunk != null) {
                                try { onChunk(outShorts, got) } catch (e: Throwable) { }
                            }
                            var k = 0
                            while (k < got * Dsp.PCM_CH) {
                                if (outBuf.remaining() < 2) {
                                    raf.write(outBuf.array(), 0, outBuf.position())
                                    outBuf.clear()
                                }
                                outBuf.putShort(outShorts[k])
                                k++
                            }
                            framesOut += got
                        }
                    }
                    val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    dec.releaseOutputBuffer(oIdx, false)
                    if (eos) sawOutputEnd = true
                } else if (oIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // the decoder tells us the real PCM format here; 16-bit is what we read anyway
                }
            }
            if (outBuf.position() > 0) raf.write(outBuf.array(), 0, outBuf.position())
        } finally {
            try { raf.close() } catch (e: Exception) {}
            try { dec.stop() } catch (e: Exception) {}
            try { dec.release() } catch (e: Exception) {}
            try { ex.release() } catch (e: Exception) {}
            try { pfd.close() } catch (e: Exception) {}
        }
        require(framesOut > 0) { "الأغنية فاضية" }
        return PcmFile(out, PCM_RATE, PCM_CH, framesOut)
    }

    /**
     * The video's own sound at [gain] mixed under the song: both files are read in small chunks,
     * so nothing is held in memory.
     */
    fun mixToFile(song: PcmFile, other: PcmFile, gain: Float, out: File): PcmFile {
        val frames = song.frames
        val ra = RandomAccessFile(song.file, "r")
        val rb = RandomAccessFile(other.file, "r")
        val w = RandomAccessFile(out, "rw")
        w.setLength(0)
        val chunkFrames = 4096
        val a = ByteArray(chunkFrames * song.frameBytes)
        val b = ByteArray(chunkFrames * other.frameBytes)
        var done = 0L
        try {
            while (done < frames) {
                val n = minOf(chunkFrames.toLong(), frames - done).toInt()
                ra.seek(done * song.frameBytes)
                ra.readFully(a, 0, n * song.frameBytes)
                var bFrames = 0
                if (done < other.frames) {
                    bFrames = minOf(n.toLong(), other.frames - done).toInt()
                    rb.seek(done * other.frameBytes)
                    rb.readFully(b, 0, bFrames * other.frameBytes)
                }
                Dsp.mix(a, n, song.ch, b, bFrames, other.ch, gain)
                w.write(a, 0, n * song.frameBytes)
                done += n
            }
        } finally {
            try { ra.close() } catch (e: Exception) {}
            try { rb.close() } catch (e: Exception) {}
            try { w.close() } catch (e: Exception) {}
        }
        return PcmFile(out, song.rate, song.ch, frames)
    }

    /** Encoder for the AAC track: reads the PCM file in small chunks, so memory stays flat. */
    class AacTrack(
        private val src: PcmFile,
        private val mux: Muxer,
        private val startFrame: Long = 0,
        limitFrames: Long = Long.MAX_VALUE,
        private val fadeFrames: Long = 0,
        private val fadeInFrames: Long = 0
    ) {
        val rate = src.rate
        val ch = src.ch
        private val usable = minOf(limitFrames, maxOf(0L, src.frames - startFrame))
        private val enc: MediaCodec
        private val raf: RandomAccessFile = RandomAccessFile(src.file, "r")
        private var trackIdx = -1
        private var fedFrames = 0L
        private val bytes = ByteArray(1024 * src.frameBytes)   // reused: pump runs once per frame
        val info = MediaCodec.BufferInfo()

        val durationMs: Long get() = usable * 1000L / rate

        init {
            val f = MediaFormat.createAudioFormat(MIME_AAC, rate, ch)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            enc = MediaCodec.createEncoderByType(MIME_AAC)
            enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
        }

        /** feed everything up to [uptoMs] of audio and drain what is ready */
        fun pump(uptoMs: Long, endOfStream: Boolean) {
            val wantFrames = minOf(uptoMs * rate / 1000, usable)
            var tries = 0
            while (fedFrames < wantFrames) {
                val idx = enc.dequeueInputBuffer(10_000)
                if (idx < 0) {
                    if (!endOfStream || ++tries > 500) break   // not ready: leave it for the next call
                    drain(false)                               // the last call: make room and go on
                    continue
                }
                val buf = enc.getInputBuffer(idx)!!
                buf.clear()
                // the codec's buffer can be smaller than a full chunk: send what fits, then loop
                val chunk = Dsp.framesThatFit(buf.remaining(), src.frameBytes, (wantFrames - fedFrames).toInt())
                if (chunk <= 0) {
                    enc.queueInputBuffer(idx, 0, 0, fedFrames * 1_000_000L / rate, 0)
                    break
                }
                raf.seek((startFrame + fedFrames) * src.frameBytes)
                raf.readFully(bytes, 0, chunk * src.frameBytes)
                if (fadeInFrames > 0) Dsp.fadeInInPlace(bytes, chunk, fedFrames, fadeInFrames, src.ch)
                if (fadeFrames > 0) fadeOut(bytes, chunk, fedFrames)
                buf.put(bytes, 0, chunk * src.frameBytes)
                enc.queueInputBuffer(idx, 0, chunk * src.frameBytes, fedFrames * 1_000_000L / rate, 0)
                fedFrames += chunk
            }
            if (endOfStream && fedFrames >= wantFrames) {
                var idx = enc.dequeueInputBuffer(10_000)
                while (idx < 0 && ++tries < 500) { drain(false); idx = enc.dequeueInputBuffer(10_000) }
                if (idx >= 0) {
                    enc.queueInputBuffer(idx, 0, 0, fedFrames * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
            }
            drain(false)
        }

        /** ramp the last [fadeFrames] frames down to silence */
        private fun fadeOut(bytes: ByteArray, frames: Int, atFrame: Long) {
            Dsp.fadeOutInPlace(bytes, frames, atFrame, usable, fadeFrames, src.ch)
        }

        fun finish() {
            var guard = 0
            var done = false
            while (!done && guard++ < 800) {
                val o = enc.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    trackIdx = mux.addTrack(enc.outputFormat)
                    continue
                }
                if (o < 0) continue
                val buf = enc.getOutputBuffer(o)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && trackIdx >= 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    mux.write(trackIdx, buf, info)
                }
                done = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                enc.releaseOutputBuffer(o, false)
            }
        }

        private fun drain(untilEnd: Boolean) {
            while (true) {
                val o = enc.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    trackIdx = mux.addTrack(enc.outputFormat)
                    continue
                }
                if (o < 0) { if (!untilEnd) return; if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return; continue }
                val buf = enc.getOutputBuffer(o)!!
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                if (info.size > 0 && trackIdx >= 0) {
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    mux.write(trackIdx, buf, info)
                }
                val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                enc.releaseOutputBuffer(o, false)
                if (eos) return
            }
        }

        fun release() {
            try { raf.close() } catch (e: Exception) {}
            try { enc.stop() } catch (e: Exception) {}
            try { enc.release() } catch (e: Exception) {}
        }
    }

    /** MediaMuxer wrapper: it can only be started once both tracks exist, so early samples wait in line. */
    class Muxer(path: String) {
        private val m = MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var started = false
        private var tracks = 0
        private val waiting = ArrayList<Sample>()

        private class Sample(val track: Int, val bytes: ByteArray, val pts: Long, val flags: Int)

        private companion object {
            const val COPY_CHUNK = 64 * 1024
            const val MAX_WAITING = 4096
        }

        /** a video filmed standing up is stored lying down with a note: the copy needs the note too */
        fun turn(degrees: Int) { if (degrees % 360 != 0) m.setOrientationHint(((degrees % 360) + 360) % 360) }

        fun addTrack(f: MediaFormat): Int {
            val i = m.addTrack(f)
            tracks++
            return i
        }

        private fun startIfReady() {
            if (started || tracks < 2) return
            m.start(); started = true
            for (s in waiting) {
                val info = MediaCodec.BufferInfo()
                info.set(0, s.bytes.size, s.pts, s.flags)
                m.writeSampleData(s.track, ByteBuffer.wrap(s.bytes), info)
            }
            waiting.clear()
        }

        fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
            if (!started) {
                if (info.size > buf.remaining()) {
                    throw IllegalStateException("sample " + info.size + " أكبر من البافر المتاح " + buf.remaining())
                }
                val copy = ByteArray(info.size)
                buf.position(info.offset)
                // copied in pieces, so no single call can ask for more than the buffer holds
                var off = 0
                for (n in Dsp.chunksFor(info.size, COPY_CHUNK)) {
                    buf.get(copy, off, n)
                    off += n
                }
                if (waiting.size < MAX_WAITING) waiting.add(Sample(track, copy, info.presentationTimeUs, info.flags))
                startIfReady()
                return
            }
            m.writeSampleData(track, buf, info)
        }

        fun release() {
            try { if (started) m.stop() } catch (e: Exception) {}
            try { m.release() } catch (e: Exception) {}
        }
    }

    /** decode straight to a small bitmap: a camera photo is 12 MP and must never be read at full size */
    /**
     * The phone writes most photos sideways and keeps the real direction in EXIF. The decoder
     * ignores it, so a portrait picture came out lying on its side in the video. Every picture
     * the app shows or exports goes through here, so the preview and the export agree.
     */
    fun exifOrientation(ctx: Context, u: Uri): Int = try {
        ctx.contentResolver.openInputStream(u)?.use { ins ->
            val ex = android.media.ExifInterface(ins)
            ex.getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL
            )
        } ?: android.media.ExifInterface.ORIENTATION_NORMAL
    } catch (t: Throwable) {
        android.media.ExifInterface.ORIENTATION_NORMAL
    }

    /** turns the decoded pixels the way the camera meant them to be seen */
    fun orient(bm: Bitmap, o: Int): Bitmap {
        if (o == android.media.ExifInterface.ORIENTATION_NORMAL || o == 0) return bm
        val m = Matrix()
        when (o) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f); m.postScale(-1f, 1f)
            }
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f); m.postScale(-1f, 1f)
            }
            else -> return bm
        }
        return try {
            val out = Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, m, true)
            if (out !== bm) bm.recycle()
            out
        } catch (t: Throwable) {
            bm
        }
    }

    /** the picture's shape as it will be drawn: after EXIF, so a portrait photo is not taken for a landscape one */
    fun orientedBounds(ctx: Context, u: Uri): Pair<Int, Int> {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            ctx.contentResolver.openInputStream(u).use { BitmapFactory.decodeStream(it, null, b) }
        } catch (t: Throwable) { }
        if (b.outWidth <= 0 || b.outHeight <= 0) return 0 to 0
        val o = exifOrientation(ctx, u)
        val turned = o == android.media.ExifInterface.ORIENTATION_ROTATE_90 ||
            o == android.media.ExifInterface.ORIENTATION_ROTATE_270 ||
            o == android.media.ExifInterface.ORIENTATION_TRANSPOSE ||
            o == android.media.ExifInterface.ORIENTATION_TRANSVERSE
        return if (turned) b.outHeight to b.outWidth else b.outWidth to b.outHeight
    }

    /** a video's shape with its rotation applied, for the «فيديو + أغنية» mode */
    fun videoBounds(ctx: Context, u: Uri): Pair<Int, Int> {
        return try {
            val mmr = android.media.MediaMetadataRetriever()
            mmr.setDataSource(ctx, u)
            val w = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            mmr.release()
            if (w <= 0 || h <= 0) 0 to 0
            else if (rot == 90 || rot == 270) h to w else w to h
        } catch (t: Throwable) {
            0 to 0
        }
    }

    fun smallBitmap(ctx: Context, u: Uri, maxW: Int, maxH: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            ctx.contentResolver.openInputStream(u).use { BitmapFactory.decodeStream(it, null, bounds) }
        } catch (t: Throwable) { return null }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxW || bounds.outHeight / (sample * 2) >= maxH) sample *= 2
        // a 12 megapixel photo decoded whole is 48 MB; the frame never needs that much
        while (bounds.outWidth / sample > 4096 || bounds.outHeight / sample > 4096) sample *= 2
        val o = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            ctx.contentResolver.openInputStream(u).use { BitmapFactory.decodeStream(it, null, o) }
        } catch (t: Throwable) { null } ?: return null
        return orient(decoded, exifOrientation(ctx, u))
    }

    fun loadBitmap(ctx: Context, u: Uri, w: Int, h: Int): Bitmap {
        val bm = smallBitmap(ctx, u, w, h)
        requireNotNull(bm) { "مش قادر أقرا صورة" }
        return bm
    }

    /** copy the finished file into the phone's Movies folder and return where it landed */
    fun saveToMovies(ctx: Context, tmp: File): Uri {
        val fileName = "picturesong-" + System.currentTimeMillis() + ".mp4"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("مش قادر أحفظ في الأفلام")
            ctx.contentResolver.openOutputStream(uri)!!.use { out -> tmp.inputStream().use { it.copyTo(out) } }
            values.clear(); values.put(MediaStore.Video.Media.IS_PENDING, 0)
            ctx.contentResolver.update(uri, values, null, null)
            return uri
        }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "")
        dir.mkdirs()
        val f = File(dir, fileName)
        tmp.inputStream().use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        android.media.MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), arrayOf("video/mp4"), null)
        return Uri.fromFile(f)
    }
}
