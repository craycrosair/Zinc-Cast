package com.zinccast.app.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.upstream.ParsingLoadable
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/** Side-loaded subtitle file attached to a [PlaybackRequest]. */
data class SideSubtitle(
    val id: String,
    val fileUri: String,
    val mime: String,
    val language: String?,
    val label: String,
) {
    // fileUri and label can contain file names or paths: never printed.
    override fun toString(): String = "SideSubtitle(id=$id, mime=$mime, language=$language)"
}

/** What to play. [headers] are request headers the source itself declared (e.g. a playlist's `User-Agent`). */
data class PlaybackRequest(
    val url: String,
    val title: String?,
    val mime: String?,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SideSubtitle> = emptyList(),
) {
    // URLs and header values can carry tokens: never printed (only the header names and subtitle count).
    override fun toString(): String =
        "PlaybackRequest(title=$title, mime=$mime, headers=${headers.keys}, subtitles=${subtitles.size})"
}

/**
 * [DefaultRenderersFactory] that wraps every text renderer in [SubtitleOffsetRenderer] so live
 * subtitle timing adjustments apply without re-preparing the player.
 */
@OptIn(UnstableApi::class)
class ZincRenderersFactory(
    context: Context,
    private val subtitleOffset: SubtitleOffset,
) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val start = out.size
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
        for (i in start until out.size) {
            out[i] = SubtitleOffsetRenderer(out[i], subtitleOffset)
        }
    }
}

/**
 * The one place the phone player is configured (used by [PlayerActivity] and by the on-device
 * playback matrix, so what is measured is what ships).
 *
 * Differences from the original player, each tied to a measured failure
 * (docs/ZINC_CAST_PLAYBACK_RELIABILITY.md):
 * - **Decoder fallback**: if the preferred decoder fails to initialise, the next one is tried.
 * - **Bounded retries** ([ZincLoadErrorPolicy]): TLS failures, refused cleartext and HTTP
 *   4xx fail at once with their real cause instead of being retried as "network" errors.
 * - **Cue-less Matroska seeking** ([MatroskaSeeking]).
 * - **Stream type detection** ([StreamType]) for links without a `.m3u8`/`.mpd` extension.
 * - **Source-declared request headers**, per item.
 * - 10 s skip increments.
 *
 * Unchanged: Java HTTP stack (so the app's network security config still applies: TLS
 * verified by the platform, cleartext refused), audio focus, no extra decoders or codecs.
 */
@OptIn(UnstableApi::class)
object ZincPlayers {

    const val USER_AGENT = "ZincCast"
    private const val UA_HEADER = "User-Agent"
    const val SKIP_MS = 10_000L
    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 12_000

    data class Options(val handleAudioFocus: Boolean = true)

    /** Headers for the item being played; read whenever Media3 opens a connection. */
    class HeaderHolder { @Volatile var headers: Map<String, String> = emptyMap() }

    /**
     * Source-declared headers → (User-Agent, other request properties). Media3 applies the
     * factory's User-Agent after the request properties, so a source-declared one must become
     * the factory's own or it is silently replaced by [USER_AGENT] (ADR-0002, DL-06).
     */
    fun splitUserAgent(headers: Map<String, String>): Pair<String?, Map<String, String>> {
        var ua: String? = null
        val rest = LinkedHashMap<String, String>()
        for ((k, v) in headers) if (k.equals(UA_HEADER, ignoreCase = true)) ua = v else rest[k] = v
        return ua to rest
    }

    /**
     * Decoders that failed on this player. Media3's own fallback only covers *initialisation*
     * failures; a decoder that initialises and then fails mid-stream (measured: the software
     * VP8, VP9 and MPEG-4 decoders on the test device) ended playback although another decoder
     * for the same format was installed. [PlaybackController] excludes the failed one and
     * prepares again.
     */
    class DecoderExclusions {
        private val excluded = java.util.concurrent.CopyOnWriteArraySet<String>()
        val names: Set<String> get() = excluded

        /**
         * Stage B manual decoder choice: sample MIME type → decoder name the user picked from the
         * decoders the phone reports ([DecoderChoice]). Read on the playback thread.
         */
        private val preferred = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun preferredFor(mime: String): String? = preferred[mime]

        /** Sets (or with null clears) the preferred decoder for [mime]; takes effect on the next prepare. */
        fun prefer(mime: String, name: String?) {
            if (name == null) preferred.remove(mime) else preferred[mime] = name
            // A decoder the user explicitly picks is given another chance.
            if (name != null) excluded.remove(name)
        }

        val selector = MediaCodecSelector { mime, secure, tunneling ->
            DecoderChoice.order(
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling),
                { it.name },
                preferred[mime],
                excluded,
            )
        }

        /**
         * Excludes the decoder that failed *while decoding* [e] if another one exists for its
         * format. Initialisation failures are not handled here: Media3's own decoder fallback
         * (enabled in [build]) already tries the next decoder, and an init failure can be caused
         * by the output surface rather than the decoder, so it is no reason to drop a decoder.
         */
        fun excludeFailed(e: androidx.media3.common.PlaybackException): String? {
            if (PlaybackFailure.find<MediaCodecRenderer.DecoderInitializationException>(e) != null) return null
            val run = PlaybackFailure.find<MediaCodecDecoderException>(e)
            val info = run?.codecInfo ?: return null
            if (info.name in excluded) return null
            val alternatives = runCatching {
                MediaCodecSelector.DEFAULT.getDecoderInfos(info.mimeType, false, false)
            }.getOrDefault(emptyList()).filter { it.name != info.name && it.name !in excluded }
            if (alternatives.isEmpty()) return null
            excluded += info.name
            return info.name
        }
    }

    /** Wall time of the last bytes received by any network load (stall detection). */
    class TransferClock : TransferListener {
        val lastBytesAtMs = java.util.concurrent.atomic.AtomicLong(0)
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) lastBytesAtMs.set(android.os.SystemClock.elapsedRealtime())
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    fun build(
        context: Context,
        options: Options = Options(),
        headers: HeaderHolder = HeaderHolder(),
        decoders: DecoderExclusions = DecoderExclusions(),
        clock: TransferClock? = null,
        subtitleOffset: SubtitleOffset = SubtitleOffset(),
        /** Last word on the builder, for a player with a special purpose ([SeekPreview]). */
        configure: ExoPlayer.Builder.() -> Unit = {},
    ): ExoPlayer {
        fun httpFactory(userAgent: String) = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setTransferListener(clock)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            // https → http hops are still refused by the network security config; allowing the
            // hop here lets Media3 report that as "cleartext not permitted" instead of a 3xx.
            .setAllowCrossProtocolRedirects(true)
        val http = httpFactory(USER_AGENT)
        val withHeaders = object : HttpDataSource.Factory {
            @Volatile private var defaults: Map<String, String> = emptyMap()
            /** Factory for the last source-declared User-Agent (one channel plays at a time). */
            @Volatile private var custom: Pair<String, DefaultHttpDataSource.Factory>? = null

            override fun createDataSource(): HttpDataSource {
                val (ua, properties) = splitUserAgent(headers.headers)
                val factory = if (ua == null) {
                    http
                } else {
                    custom?.takeIf { it.first == ua }?.second
                        ?: httpFactory(ua).setDefaultRequestProperties(defaults).also { custom = ua to it }
                }
                return factory.createDataSource().apply {
                    for ((k, v) in properties) setRequestProperty(k, v)
                }
            }
            override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
                defaults = defaultRequestProperties.toMap()
                http.setDefaultRequestProperties(defaultRequestProperties)
                custom = null
                return this
            }
        }
        val upstream: DataSource.Factory = DefaultDataSource.Factory(context, withHeaders)
        val extractors = MatroskaSeeking.extractorsFactory(DefaultExtractorsFactory())
        val sources = ZincMediaSourceFactory(upstream, DefaultMediaSourceFactory(upstream, extractors))
            .setLoadErrorHandlingPolicy(ZincLoadErrorPolicy())
        val renderers = ZincRenderersFactory(context, subtitleOffset)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(decoders.selector)
        return ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(sources)
            .setSeekBackIncrementMs(SKIP_MS)
            .setSeekForwardIncrementMs(SKIP_MS)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                options.handleAudioFocus,
            )
            .setHandleAudioBecomingNoisy(true)
            .apply(configure)
            .build()
    }

    /**
     * Builds the [MediaItem]. For local Matroska files without `Cues` this scans the file first
     * (bounded to 4 s; on timeout the file plays unseekable, as before). For remote links whose
     * type can't be told from the URL, the first bytes are fetched once to classify them.
     */
    suspend fun prepareItem(context: Context, req: PlaybackRequest): MediaItem {
        val uri = Uri.parse(req.url)
        var chapters: List<MatroskaIndex.Chapter> = emptyList()
        val type: String? = when (uri.scheme?.lowercase()) {
            "content", "file" -> {
                indexLocalMatroska(context, uri)?.let { chapters = it.chapters }
                StreamType.fromMime(req.mime)
            }
            else -> StreamType.fromUrl(req.url) ?: StreamType.fromMime(req.mime) ?: sniffRemote(req)
        }
        val extras = android.os.Bundle()
        if (chapters.isNotEmpty()) {
            extras.putLongArray(EXTRA_CHAPTER_TIMES, chapters.map { it.startUs / 1000 }.toLongArray())
            extras.putStringArray(EXTRA_CHAPTER_TITLES, chapters.map { it.title }.toTypedArray())
        }
        val builder = MediaItem.Builder()
            .setUri(uri)
            .setMimeType(type)
            .setMediaId(req.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(req.title).setExtras(extras).build())
        if (req.subtitles.isNotEmpty()) {
            builder.setSubtitleConfigurations(
                req.subtitles.map { sub ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.fileUri))
                        .setMimeType(sub.mime)
                        .setLanguage(sub.language)
                        .setLabel(sub.label)
                        .setId(TrackOptions.IMPORTED_ID_PREFIX + sub.id)
                        .setSelectionFlags(0)
                        .build()
                }
            )
        }
        return builder.build()
    }

    const val EXTRA_CHAPTER_TIMES = "zinc.chapterTimesMs"
    const val EXTRA_CHAPTER_TITLES = "zinc.chapterTitles"

    fun chaptersOf(item: MediaItem?): List<MatroskaIndex.Chapter> {
        val x = item?.mediaMetadata?.extras ?: return emptyList()
        val t = x.getLongArray(EXTRA_CHAPTER_TIMES) ?: return emptyList()
        val n = x.getStringArray(EXTRA_CHAPTER_TITLES) ?: return emptyList()
        return t.indices.map { MatroskaIndex.Chapter(t[it] * 1000, n.getOrElse(it) { "" }) }
    }

    private suspend fun indexLocalMatroska(context: Context, uri: Uri): MatroskaIndex.Layout? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(4_000) {
            runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val ch = fis.channel
                        val magic = ByteBuffer.allocate(4)
                        if (ch.read(magic, 0) != 4 || magic.getInt(0) != 0x1A45DFA3) return@use null
                        val src = object : MatroskaIndex.Source {
                            override val length: Long = runCatching { ch.size() }.getOrDefault(-1L)
                            override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int =
                                ch.read(ByteBuffer.wrap(dst, off, len), pos)
                        }
                        MatroskaIndex.scan(src)
                    }
                }
            }.getOrNull()
        }?.also { MatroskaSeeking.register(uri.toString(), it) }
    }

    /** One small GET (first 2 KiB) to tell HLS / DASH / progressive apart. Null = let Media3 decide. */
    private suspend fun sniffRemote(req: PlaybackRequest): String? = withContext(Dispatchers.IO) {
        if (!req.url.startsWith("https://", ignoreCase = true)) return@withContext null
        runCatching {
            val c = URL(req.url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 6_000; c.readTimeout = 6_000
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Range", "bytes=0-2047")
                for ((k, v) in req.headers) c.setRequestProperty(k, v)
                if (c.responseCode !in 200..299) return@runCatching null
                val head = ByteArray(2048)
                val n = c.inputStream.use { s -> var t = 0; while (t < head.size) { val r = s.read(head, t, head.size - t); if (r < 0) break; t += r }; t }
                StreamType.sniff(c.contentType, head.copyOf(n))
            } finally { c.disconnect() }
        }.getOrNull()
    }
}

/** Stream type from URL, MIME or the first bytes. Pure; unit-tested. */
object StreamType {
    fun fromUrl(url: String): String? {
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    fun fromMime(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return when (m) {
            "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> MimeTypes.APPLICATION_M3U8
            "application/dash+xml" -> MimeTypes.APPLICATION_MPD
            else -> if (m.startsWith("video/") || m.startsWith("audio/")) m else null
        }
    }

    /** Content-Type first, then the body (an `#EXTM3U` header or an `<MPD` root). */
    fun sniff(contentType: String?, head: ByteArray): String? {
        fromMime(contentType)?.takeIf { it == MimeTypes.APPLICATION_M3U8 || it == MimeTypes.APPLICATION_MPD }?.let { return it }
        val text = String(head, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        return when {
            text.startsWith("#EXTM3U") -> MimeTypes.APPLICATION_M3U8
            text.startsWith("<?xml") && text.contains("<MPD") || text.startsWith("<MPD") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }
}

/**
 * Retry rules for loads. Media3's default retries every IOException (including TLS failures
 * and HTTP 403/404 on a single-variant stream) before reporting a generic network error, so a
 * certificate problem looked like "check your internet" after several seconds of spinner.
 * Here: permanent failures are not retried; transient ones back off 0.5 → 1 → 2 → 4 s.
 * A 404/410 on a *media segment* is retried (bounded): on live HLS the newest segment is often
 * listed a moment before the CDN serves it (measured: Magnavision TV, 2026-11-19).
 */
@OptIn(UnstableApi::class)
class ZincLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val segment = info.mediaLoadData.dataType == C.DATA_TYPE_MEDIA
        if (!PlaybackFailure.isTransient(info.exception, mediaSegment = segment)) return C.TIME_UNSET
        val n = info.errorCount.coerceAtLeast(1)
        return minOf(500L shl (n - 1), 4_000L)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = when (dataType) {
        C.DATA_TYPE_MANIFEST -> 3
        else -> 4
    }
}

/**
 * HLS through Media3's own [HlsMediaSource] with one addition: multivariant playlists with a
 * malformed `CODECS` attribute are repaired before parsing ([HlsManifestFix]). Everything else
 * goes to [DefaultMediaSourceFactory] unchanged.
 *
 * [HlsMediaSource] ignores [MediaItem.LocalConfiguration.subtitleConfigurations], so HLS items
 * with side-loaded subtitles are routed to [fallback] ([DefaultMediaSourceFactory] handles HLS
 * and merges subtitles; only the `CODECS` repair is skipped in that case).
 */
@OptIn(UnstableApi::class)
class ZincMediaSourceFactory(
    upstream: DataSource.Factory,
    private val fallback: DefaultMediaSourceFactory,
) : MediaSource.Factory {
    private val hls = HlsMediaSource.Factory(upstream).setPlaylistParserFactory(HlsManifestFix.ParserFactory())

    override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider): MediaSource.Factory {
        hls.setDrmSessionManagerProvider(p); fallback.setDrmSessionManagerProvider(p); return this
    }

    override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy): ZincMediaSourceFactory {
        hls.setLoadErrorHandlingPolicy(p); fallback.setLoadErrorHandlingPolicy(p); return this
    }

    override fun getSupportedTypes(): IntArray = fallback.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val cfg = mediaItem.localConfiguration ?: return fallback.createMediaSource(mediaItem)
        val type = androidx.media3.common.util.Util.inferContentTypeForUriAndMimeType(cfg.uri, cfg.mimeType)
        return if (type == C.CONTENT_TYPE_HLS && cfg.subtitleConfigurations.isEmpty()) {
            hls.createMediaSource(mediaItem)
        } else {
            fallback.createMediaSource(mediaItem)
        }
    }
}

/**
 * Repairs for real-world HLS manifests that Media3 misreads.
 *
 * Measured case (DD Malayalam, 2026-11-19): `#EXT-X-STREAM-INF:…,CODECS=",mp4a.40.2"`. The
 * empty video entry makes Media3 treat the variant as audio-only, so the MPEG-2 video in the
 * segments is never even offered (black screen with sound, no explanation). A `CODECS` list
 * with an empty entry says nothing reliable, so it is dropped; Media3 then reads the tracks from
 * the segments themselves. Well-formed manifests are passed through byte-for-byte.
 */
object HlsManifestFix {
    private val codecsAttr = Regex(",?CODECS=\"([^\"]*)\"")

    /** Largest HLS playlist read (remote input: a huge one would exhaust memory). */
    const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024

    private val CODECS_MARKER = "CODECS=".toByteArray(Charsets.US_ASCII)

    /** Whether [needle] (ASCII) occurs in [bytes]. */
    fun containsAscii(bytes: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty()) return true
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    /** Reads at most [max] bytes; a larger playlist fails as malformed (not retried). */
    @OptIn(UnstableApi::class)
    fun readBounded(input: java.io.InputStream, max: Int = MAX_PLAYLIST_BYTES): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) {
                throw androidx.media3.common.ParserException.createForMalformedManifest("HLS playlist larger than $max bytes", null)
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Returns the repaired manifest, or null when nothing needed repair. */
    fun repair(text: String): String? {
        if (!text.contains("CODECS=")) return null
        var changed = false
        val out = text.lineSequence().joinToString("\n") { line ->
            if (!line.startsWith("#EXT-X-STREAM-INF:") && !line.startsWith("#EXT-X-I-FRAME-STREAM-INF:")) return@joinToString line
            val m = codecsAttr.find(line) ?: return@joinToString line
            val entries = m.groupValues[1].split(',')
            if (entries.none { it.isBlank() }) return@joinToString line
            changed = true
            line.removeRange(m.range).replace(":,", ":")
        }
        return if (changed) out else null
    }

    @OptIn(UnstableApi::class)
    class ParserFactory : HlsPlaylistParserFactory {
        override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> = wrap(HlsPlaylistParser())
        override fun createPlaylistParser(multivariant: HlsMultivariantPlaylist, previous: HlsMediaPlaylist?): ParsingLoadable.Parser<HlsPlaylist> =
            wrap(HlsPlaylistParser(multivariant, previous))

        private fun wrap(p: HlsPlaylistParser) = ParsingLoadable.Parser<HlsPlaylist> { uri, input ->
            val bytes = readBounded(input)
            // Decode (a String copy of up to 8 MiB) only when a repair is possible at all.
            val fixed = if (containsAscii(bytes, CODECS_MARKER)) repair(String(bytes, Charsets.UTF_8)) else null
            p.parse(uri, java.io.ByteArrayInputStream(fixed?.toByteArray(Charsets.UTF_8) ?: bytes))
        }
    }
}
