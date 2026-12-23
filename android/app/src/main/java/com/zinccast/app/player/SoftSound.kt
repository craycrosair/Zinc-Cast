package com.zinccast.app.player

import android.os.Handler
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import com.zinccast.app.core.Edition
import java.nio.ByteBuffer

/**
 * The app's own sound decoders: FFmpeg's, built without its GPL and non-free parts (approved by the
 * owner on 2026-12-23), sound only. Many phones have no decoder for Dolby or DTS sound, so films
 * played without a sound. `src/main/cpp/zinc_audio.c` is the native side; `scripts/build-native.sh`
 * builds both.
 */
@OptIn(UnstableApi::class)
object SoftSound {
    /** Format → FFmpeg decoder. Kept in step with the list in scripts/build-native.sh. */
    private val ALL = mapOf(
        MimeTypes.AUDIO_MPEG to "mp3float",
        MimeTypes.AUDIO_MPEG_L1 to "mp1float",
        MimeTypes.AUDIO_MPEG_L2 to "mp2float",
        MimeTypes.AUDIO_AAC to "aac",
        MimeTypes.AUDIO_ALAC to "alac",
        MimeTypes.AUDIO_AC3 to "ac3",
        MimeTypes.AUDIO_E_AC3 to "eac3",
        MimeTypes.AUDIO_E_AC3_JOC to "eac3",
        MimeTypes.AUDIO_TRUEHD to "truehd",
        MimeTypes.AUDIO_DTS to "dca",
        MimeTypes.AUDIO_DTS_HD to "dca",
        MimeTypes.AUDIO_DTS_EXPRESS to "dca",
    )

    /** The store version goes without the two whose patents nobody has cleared; its library lacks them too. */
    fun decoders(store: Boolean): Map<String, String> = if (store) ALL.filterValues { it != "truehd" && it != "dca" } else ALL
    private val DECODERS = decoders(Edition.store)

    /** False when the library isn't in this build (or on this processor): the phone's decoders remain. */
    val available: Boolean by lazy {
        try {
            System.loadLibrary("zinc_audio")
            true
        } catch (e: UnsatisfiedLinkError) {
            Log.w(PlaybackController.TAG, "own sound decoders missing")
            false
        }
    }

    fun decoderName(mime: String?): String? = DECODERS[mime]

    fun supports(mime: String?): Boolean = decoderName(mime) != null && available

    /** All formats that [mime]'s decoder takes: when it fails for one, the phone is no use for the others. */
    fun sameDecoder(mime: String): Set<String> = decoderName(mime)?.let { d -> DECODERS.filterValues { it == d }.keys } ?: setOf(mime)

    /** What the decoder needs to know before the first packet, or null. */
    fun setup(format: Format): ByteArray? {
        val data = format.initializationData.firstOrNull() ?: return null
        return when (format.sampleMimeType) {
            MimeTypes.AUDIO_AAC -> data
            // FFmpeg wants the whole "alac" box: size, name, version, then the settings.
            MimeTypes.AUDIO_ALAC -> ByteBuffer.allocate(12 + data.size)
                .putInt(12 + data.size).put("alac".toByteArray(Charsets.US_ASCII)).putInt(0).put(data).array()
            else -> null
        }
    }

    // zinc_audio.c
    @JvmStatic external fun nativeOpen(decoder: String, setup: ByteArray?, sampleRate: Int, channels: Int): Long
    /** Decodes [size] bytes of the direct buffer [input]. Bytes of PCM now ready, or a negative error. */
    @JvmStatic external fun nativeDecode(handle: Long, input: ByteBuffer, size: Int): Int
    /** Copies the PCM of the last decode into the direct buffer [output]. */
    @JvmStatic external fun nativeTake(handle: Long, output: ByteBuffer, size: Int)
    @JvmStatic external fun nativeSampleRate(handle: Long): Int
    @JvmStatic external fun nativeChannels(handle: Long): Int
    @JvmStatic external fun nativeReset(handle: Long): Boolean
    @JvmStatic external fun nativeClose(handle: Long)
}

@OptIn(UnstableApi::class)
class SoftSoundException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

@OptIn(UnstableApi::class)
class SoftSoundDecoder(format: Format) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, SoftSoundException>(
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(BUFFERS) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<SimpleDecoderOutputBuffer>(BUFFERS) as Array<SimpleDecoderOutputBuffer>),
) {
    private val codec = SoftSound.decoderName(format.sampleMimeType) ?: throw SoftSoundException("no decoder for this format")
    private var handle = SoftSound.nativeOpen(codec, SoftSound.setup(format), maxOf(format.sampleRate, 0), maxOf(format.channelCount, 0))

    /** Known once the first packet is decoded; the native side then keeps to it. */
    @Volatile var sampleRate = 0; private set
    @Volatile var channels = 0; private set

    init {
        if (handle == 0L) throw SoftSoundException("the $codec decoder couldn't start")
        setInitialInputBufferSize(if (format.maxInputSize > 0) format.maxInputSize else DEFAULT_INPUT_BYTES)
    }

    override fun getName(): String = "FFmpeg $codec"

    // The two below are called while the base class is being built: they must not touch this class's fields.
    override fun createInputBuffer(): DecoderInputBuffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer(): SimpleDecoderOutputBuffer = SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }
    override fun createUnexpectedDecodeException(error: Throwable) = SoftSoundException("the sound decoder failed", error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: SimpleDecoderOutputBuffer, reset: Boolean): SoftSoundException? {
        if (reset && !SoftSound.nativeReset(handle)) return SoftSoundException("the $codec decoder couldn't restart")
        val data = checkNotNull(inputBuffer.data)
        val size = SoftSound.nativeDecode(handle, data, data.limit())
        // A damaged packet, or one that only fills the decoder up: go on with the next.
        if (size == 0 || size == BAD_DATA) {
            outputBuffer.shouldBeSkipped = true
            return null
        }
        if (size < 0) return SoftSoundException("the $codec decoder failed ($size)")
        sampleRate = SoftSound.nativeSampleRate(handle)
        channels = SoftSound.nativeChannels(handle)
        val out = outputBuffer.init(inputBuffer.timeUs, size)
        SoftSound.nativeTake(handle, out, size)
        out.position(0)
        out.limit(size)
        return null
    }

    override fun release() {
        super.release() // ends the decoding thread first
        val h = handle
        handle = 0
        if (h != 0L) SoftSound.nativeClose(h)
    }

    private companion object {
        const val BUFFERS = 16
        const val DEFAULT_INPUT_BYTES = 960 * 6
        /** AVERROR_INVALIDDATA, as zinc_audio.c passes it on. */
        const val BAD_DATA = -1
    }
}

/** Plays what the phone's own decoders don't take. It stands behind them, so it gets nothing else. */
@OptIn(UnstableApi::class)
class SoftSoundRenderer(handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink) :
    DecoderAudioRenderer<SoftSoundDecoder>(handler, listener, sink) {

    override fun getName(): String = "SoftSoundRenderer"

    override fun supportsFormatInternal(format: Format): Int = when {
        !SoftSound.supports(format.sampleMimeType) -> C.FORMAT_UNSUPPORTED_TYPE
        format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
        else -> C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): SoftSoundDecoder = SoftSoundDecoder(format)

    override fun getOutputFormat(decoder: SoftSoundDecoder): Format =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, decoder.channels, decoder.sampleRate)
}
