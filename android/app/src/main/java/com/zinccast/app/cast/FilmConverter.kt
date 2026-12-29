package com.zinccast.app.cast

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.MediaExtractorCompat
import com.zinccast.app.player.SoftSound
import com.zinccast.app.player.TrackOptions
import com.zinccast.app.player.ZincPlayers
import com.zinccast.core.ConvertedFilm
import com.zinccast.core.FilmFormat
import com.zinccast.core.FilmSample
import com.zinccast.core.PieceRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Turns the sound of a film on this phone into one that every TV plays, while the TV plays it. The
 * picture isn't touched. The engine asks for a few seconds at a time ([ConvertedFilm]); reading,
 * decoding (the app's own decoders) and encoding (Android's) happen here, on one thread.
 */
@OptIn(UnstableApi::class)
class FilmConverter private constructor(
    private val context: Context,
    private val extractor: MediaExtractorCompat,
    private val pictureTrack: Int,
    private val soundTrack: Int,
) {
    /** What a film's sound is like for a TV. */
    data class Look(
        /** The name of a sound that most TVs play as silence, or null. */
        val silent: String?,
        /** This phone can convert it on the way. */
        val convertible: Boolean,
    )

    private class Picture(val shownUs: Long, val reachedUs: Long, val key: Boolean, val data: ByteArray)
    private class Frame(val atUs: Long, val data: ByteArray)

    private val soundFormat = MediaFormatUtil.createFormatFromMediaFormat(extractor.getTrackFormat(soundTrack))
    private var decoder = 0L
    private var encoder: MediaCodec? = null
    private lateinit var clock: SoundClock
    private var decimate = 1
    private var channels = 2

    // What was read but not asked for yet.
    private val pictures = ArrayDeque<Picture>()
    private val frames = ArrayDeque<Frame>()
    private var encoded = 0L
    private var times: DecodeTimes? = null
    private var reachedUs = Long.MIN_VALUE
    private var keyUs = UNKNOWN
    private var ended = false
    private var nextPiece = -1L

    private var packet = ByteBuffer.allocateDirect(256 * 1024)
    private var pcm = ByteBuffer.allocateDirect(256 * 1024)

    private lateinit var format: FilmFormat
    private var durationMs = 0L

    /** Reads up to the first sound, which tells what it really is. */
    @Throws(IOException::class)
    private fun prepare(fallbackDurationMs: Long) {
        val picture = extractor.getTrackFormat(pictureTrack)
        durationMs = listOf(pictureTrack, soundTrack)
            .mapNotNull { extractor.getTrackFormat(it).takeIf { f -> f.containsKey(MediaFormat.KEY_DURATION) }?.getLong(MediaFormat.KEY_DURATION) }
            .maxOrNull()?.div(1_000)?.takeIf { it > 0 } ?: fallbackDurationMs
        val sets = ByteArrayOutputStream()
        for (i in 0..2) picture.getByteBuffer("csd-$i")?.duplicate()?.let { b -> sets.write(ByteArray(b.remaining()).also(b::get)) }

        val name = SoftSound.decoderName(soundFormat.sampleMimeType) ?: throw IOException("no decoder")
        decoder = SoftSound.nativeOpen(name, SoftSound.setup(soundFormat), maxOf(soundFormat.sampleRate, 0), maxOf(soundFormat.channelCount, 0))
        if (decoder == 0L) throw IOException("the decoder didn't start")
        extractor.selectTrack(soundTrack)
        var tries = 0
        while (decode() <= 0) if (!extractor.advance() || ++tries > PROBE_PACKETS) throw IOException("no sound found")
        val (rate, every) = FilmSound.rate(SoftSound.nativeSampleRate(decoder)) ?: throw IOException("unusual sampling rate")
        channels = SoftSound.nativeChannels(decoder)
        decimate = every
        clock = SoundClock(rate)
        extractor.selectTrack(pictureTrack)

        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
        format = FilmFormat(
            hevc = picture.getString(MediaFormat.KEY_MIME) == MimeTypes.VIDEO_H265,
            parameterSets = sets.toByteArray(),
            sampleRate = rate.toUInt(),
            channels = 2u,
        )
    }

    /** The engine's side of the film. The caller destroys it. */
    fun film(): ConvertedFilm = ConvertedFilm(format, durationMs.toULong())

    /** Answers what the TV needs until it needs no more, then lets go of everything. */
    suspend fun serve(film: ConvertedFilm) {
        val awake = context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zinccast:film")
        try {
            awake.acquire(LONGEST_MS)
            while (true) {
                val request = film.nextRequest() ?: break
                withContext(thread) { answer(film, request) }
            }
        } finally {
            if (awake.isHeld) awake.release()
            withContext(NonCancellable + thread) { release() }
        }
    }

    private fun answer(film: ConvertedFilm, request: PieceRequest) {
        try {
            val piece = request.piece.toLong()
            if (request.first || piece != nextPiece) {
                seek(request.fromUs)
                if (!request.first) skipTo(request.fromUs)
            }
            nextPiece = piece + 1
            fill(request.toUs)
            val shown = ArrayList<FilmSample>()
            val pictureData = ByteArrayOutputStream()
            takePictures(request.toUs) { p, decodedUs ->
                shown += FilmSample(p.shownUs, decodedUs, p.key, p.data.size.toUInt())
                pictureData.write(p.data)
            }
            val heard = ArrayList<FilmSample>()
            val frameData = ByteArrayOutputStream()
            while (frames.isNotEmpty() && (ended || frames.first().atUs < request.toUs)) {
                val f = frames.removeFirst()
                heard += FilmSample(f.atUs, f.atUs, true, f.data.size.toUInt())
                frameData.write(f.data)
            }
            film.deliver(request, shown, pictureData.toByteArray(), heard, frameData.toByteArray())
        } catch (e: IOException) {
            failed(film, request, e, lasting = false)
        } catch (e: RuntimeException) { // MediaCodec's own errors among them
            failed(film, request, e, lasting = true)
        }
    }

    private fun failed(film: ConvertedFilm, request: PieceRequest, e: Exception, lasting: Boolean) {
        Log.w(TAG, "converting stopped: ${e.javaClass.simpleName}")
        nextPiece = -1
        film.fail(request, "converting the sound failed", lasting)
    }

    // ---------------------------------------------------------------- reading

    /** Goes to the key frame at or before [atUs]. */
    private fun seek(atUs: Long) {
        // An index may point a little too late: then further back.
        for (backUs in longArrayOf(0, 10_000_000, 30_000_000)) {
            extractor.seekTo(maxOf(0, atUs - backUs), MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC)
            forget()
            while (keyUs == UNKNOWN && !ended) read()
            if (keyUs in 0..atUs || atUs - backUs <= 0) return
        }
    }

    private fun forget() {
        pictures.clear()
        frames.clear()
        encoded = 0
        times?.reset()
        clock.reset()
        reachedUs = Long.MIN_VALUE
        keyUs = UNKNOWN
        ended = false
        encoder?.flush()
        if (!SoftSound.nativeReset(decoder)) throw IOException("the decoder didn't restart")
    }

    /** Leaves out what comes before [fromUs]; another connection has sent it already. */
    private fun skipTo(fromUs: Long) {
        fill(fromUs)
        takePictures(fromUs) { _, _ -> }
        while (frames.isNotEmpty() && frames.first().atUs < fromUs) frames.removeFirst()
    }

    private fun fill(toUs: Long) {
        // In a file sound may lie a little behind its pictures. A track that ends early isn't waited for.
        while (!ended && (reachedUs < toUs || ((frames.lastOrNull()?.atUs ?: 0) < toUs && reachedUs < toUs + SOUND_BEHIND_US))) read()
    }

    private inline fun takePictures(toUs: Long, take: (Picture, Long) -> Unit) {
        if (pictures.isEmpty()) return
        val times = times ?: DecodeTimes(DecodeTimes.depthOf(pictures.map { it.shownUs }).coerceIn(2, DecodeTimes.DEEPEST)).also { times = it }
        while (pictures.isNotEmpty() && pictures.first().reachedUs < toUs) {
            val p = pictures.removeFirst()
            take(p, times.next(p.shownUs))
        }
    }

    private fun read() {
        val track = extractor.sampleTrackIndex
        if (track < 0) { finish(); return }
        val atUs = extractor.sampleTime
        if (track == pictureTrack) {
            val key = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            if (keyUs == UNKNOWN && key) keyUs = atUs
            // Before the first key frame, and those that need pictures before it, nothing can be shown.
            if (keyUs != UNKNOWN && atUs >= keyUs) {
                val data = ByteArray(extractor.sampleSize.toInt())
                extractor.readSampleData(ByteBuffer.wrap(data), 0)
                reachedUs = maxOf(reachedUs, atUs)
                pictures += Picture(atUs, reachedUs, key, data)
            }
        } else if (track == soundTrack) {
            val bytes = decode()
            if (bytes > 0) sound(atUs, bytes)
        }
        if (!extractor.advance()) finish()
    }

    // ---------------------------------------------------------------- sound

    /** Decodes the packet at hand; bytes of sound now ready. */
    private fun decode(): Int {
        val size = extractor.sampleSize.toInt()
        if (size <= 0) return 0
        if (packet.capacity() < size) packet = ByteBuffer.allocateDirect(size * 2)
        extractor.readSampleData(packet, 0)
        val bytes = SoftSound.nativeDecode(decoder, packet, size)
        if (bytes < DAMAGED) throw IOException("the decoder failed")
        return bytes.coerceAtLeast(0)
    }

    private fun sound(atUs: Long, bytes: Int) {
        if (pcm.capacity() < bytes) pcm = ByteBuffer.allocateDirect(bytes * 2)
        pcm.clear()
        SoftSound.nativeTake(decoder, pcm, bytes)
        pcm.position(0).limit(bytes)
        val stereo = FilmSound.toStereo(pcm, channels, decimate)
        val shift = clock.place(atUs, stereo.size / 2)
        if (shift > 0) encode(ShortArray(shift * 2), 0)
        encode(stereo, maxOf(0, -shift) * 2)
    }

    private fun encode(samples: ShortArray, from: Int) {
        val codec = encoder ?: return
        var at = from
        var waited = 0
        while (at < samples.size) {
            val i = codec.dequeueInputBuffer(WAIT_US)
            if (i >= 0) {
                val input = codec.getInputBuffer(i) ?: throw IOException("no buffer")
                input.clear()
                val n = minOf(samples.size - at, input.remaining() / 2 / 2 * 2)
                input.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(samples, at, n)
                codec.queueInputBuffer(i, 0, n * 2, clock.timeOf(0), 0)
                at += n
                waited = 0
            } else if (++waited > MOST_WAITS) throw IOException("the encoder doesn't go on")
            collect(codec)
        }
    }

    /** The film is over; the encoder hands out the last moments it still holds. */
    private fun finish() {
        ended = true
        val codec = encoder ?: return
        var told = false
        repeat(MOST_WAITS) {
            if (!told) {
                val i = codec.dequeueInputBuffer(WAIT_US)
                if (i >= 0) { codec.queueInputBuffer(i, 0, 0, if (clock.running) clock.timeOf(0) else 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); told = true }
            }
            if (collect(codec, if (told) WAIT_US else 0)) return
        }
    }

    /** Takes what is ready; true once the encoder said that this was all. */
    private fun collect(codec: MediaCodec, waitUs: Long = 0): Boolean {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val i = codec.dequeueOutputBuffer(info, waitUs)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (i < 0) continue // the format, which is known
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val data = ByteArray(info.size)
                codec.getOutputBuffer(i)?.run { position(info.offset); get(data) }
                // The first frames are the encoder's own run-up.
                frames += Frame(clock.timeOf(encoded++ * FRAME_SAMPLES - RUN_UP_SAMPLES), data)
            }
            codec.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    fun release() {
        runCatching { encoder?.release() }
        encoder = null
        if (decoder != 0L) SoftSound.nativeClose(decoder)
        decoder = 0
        runCatching { extractor.release() }
    }

    companion object {
        private const val TAG = "ZincCast"
        private const val UNKNOWN = Long.MIN_VALUE
        private const val SOUND_BEHIND_US = 3_000_000L
        private const val FRAME_SAMPLES = 1_024
        private const val RUN_UP_SAMPLES = 2_048
        private const val PROBE_PACKETS = 200
        private const val WAIT_US = 10_000L
        private const val MOST_WAITS = 300
        /** A damaged packet, as in [com.zinccast.app.player.SoftSoundDecoder]. */
        private const val DAMAGED = -1
        /** As long as the phone shares anything. */
        private const val LONGEST_MS = 12 * 3_600_000L

        /** One piece after the other: pieces of two films are never made at once either. */
        @kotlin.OptIn(ExperimentalCoroutinesApi::class)
        private val thread = Dispatchers.IO.limitedParallelism(1)

        private fun mimes(x: MediaExtractorCompat) = (0 until x.trackCount).map { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
        private fun isPicture(mime: String?) = mime == MimeTypes.VIDEO_H264 || mime == MimeTypes.VIDEO_H265

        private fun open(context: Context, uri: Uri) =
            MediaExtractorCompat(ZincPlayers.extractors(), DefaultDataSource.Factory(context)).apply {
                try {
                    setDataSource(uri, 0)
                } catch (e: Exception) {
                    release()
                    throw e
                }
            }

        /**
         * Reads the beginning of a film; null if that doesn't work. [chosen] is the format of the sound
         * that goes to the TV, or null for the file's first one.
         */
        suspend fun look(context: Context, url: String, chosen: String? = null): Look? = withContext(Dispatchers.IO) {
            try {
                val x = open(context, Uri.parse(url))
                try {
                    val all = mimes(x)
                    // A TV plays the first sound of a file.
                    val sound = chosen ?: all.firstOrNull { MimeTypes.isAudio(it) }
                    Look(FilmSound.silentOnTvs(sound), SoftSound.supports(sound) && all.any(::isPicture))
                } finally {
                    x.release()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // unreadable, or no permission: the cast itself says so
                Log.i(TAG, "sound not looked at: ${e.javaClass.simpleName}")
                null
            }
        }

        /**
         * Opens a film to convert its sound: the one with the number [nth] among those that this phone
         * converts, or else the first of [languages] it has. Null if this phone can't. The caller
         * passes it to [serve] or [release]s it.
         */
        suspend fun open(context: Context, url: String, languages: List<String>, durationMs: Long, nth: Int? = null): FilmConverter? {
            val uri = Uri.parse(url)
            ZincPlayers.indexLocalMatroska(context, uri)
            var made: FilmConverter? = null
            try {
                withContext(thread) { made = convert(context, uri, languages, durationMs, nth) }
            } catch (e: CancellationException) {
                made?.release()
                throw e
            }
            return made
        }

        private fun convert(context: Context, uri: Uri, languages: List<String>, durationMs: Long, nth: Int?): FilmConverter? {
            var x: MediaExtractorCompat? = null
            var converter: FilmConverter? = null
            return try {
                val file = open(context, uri).also { x = it }
                val all = mimes(file)
                val sounds = all.indices.filter { SoftSound.supports(all[it]) }
                val sound = nth?.let(sounds::getOrNull) ?: languages.firstNotNullOfOrNull { want ->
                    sounds.firstOrNull { TrackOptions.sameLanguage(file.getTrackFormat(it).getString(MediaFormat.KEY_LANGUAGE), want) }
                } ?: sounds.firstOrNull() ?: throw IOException("no sound to convert")
                val picture = all.indexOfFirst(::isPicture).takeIf { it >= 0 } ?: throw IOException("no picture to send")
                FilmConverter(context.applicationContext, file, picture, sound).also { converter = it }.apply { prepare(durationMs) }
            } catch (e: Exception) { // damaged, or a sound this phone can't convert after all
                Log.w(TAG, "can't convert: ${e.javaClass.simpleName}")
                converter?.release() ?: x?.release()
                null
            }
        }
    }
}
