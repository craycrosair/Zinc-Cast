package com.zinccast.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodecList
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlaybackController
import com.zinccast.app.player.PlaybackRequest
import com.zinccast.app.player.ZincPlayers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * On-device playback matrix. Not a unit test: it plays **real** streams and files through the
 * phone's real decoders onto a real Surface and records what happened. Nothing is simulated;
 * a case "passes" only when a video frame was actually rendered (or, for audio-only media,
 * when the playback position advanced).
 *
 * Arguments (`am instrument -e …`):
 * - `mode`  `baseline` (the player configuration shipped before this audit, replicated
 *           verbatim) or `production` (the app's current [ZincPlayers] configuration).
 * - `suite` `files` (every file in the app's `files/samples/`), or a playlist URL / catalogue
 *           id (`iptv-org-mal`, …) downloaded and parsed by the production Rust engine,
 *           or `switch` (channel-switching scenario over a playlist given by `playlist`).
 * - `limit` optional max number of channels; `every` and `offset` pick a sample (every nth, beginning at the offset-th).
 *
 * Output: one JSON object per case in logcat (tag `ZincMatrix`) and in
 * `Android/data/com.zinccast.app/files/matrix/<suite>-<mode>.jsonl`.
 * The test itself only fails on harness errors; results are evidence, not assertions,
 * because public channels go on and off air.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlaybackMatrixTest {

    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val main = Handler(Looper.getMainLooper())
    private val mode = args.getString("mode", "production")

    @Test
    fun matrix() {
        val suite = args.getString("suite", "files")
        val outDir = File(ctx.getExternalFilesDir(null), "matrix").apply { mkdirs() }
        val out = File(outDir, "${suite.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")}${args.getString("tag")?.let { "-$it" } ?: ""}-$mode.jsonl")
        out.writeText("")
        emit(out, JSONObject().put("device", deviceInfo()))
        when (suite) {
            "files" -> runFiles(out)
            "remote" -> remoteSamples.forEach { (name, url) -> emit(out, play(Case(name, url, live = false, headers = emptyMap()), seekChecks = true)) }
            "switch" -> runSwitching(out, args.getString("playlist", "iptv-org-mal"))
            "interrupt" -> runInterruption(out, args.getString("playlist", "iptv-org-mal"))
            else -> runPlaylist(out, suite)
        }
    }

    // ------------------------------------------------------------------------------ suites

    private fun runFiles(out: File) {
        val dir = File(ctx.filesDir, "samples")
        val files = dir.listFiles()?.sortedBy { it.name }.orEmpty()
        for (f in files) {
            val r = play(Case(f.name, "file://${f.absolutePath}", live = false, headers = emptyMap()), seekChecks = true)
            r.put("bytes", f.length())
            emit(out, r)
        }
    }

    private fun runPlaylist(out: File, suite: String) {
        val url = catalogue[suite] ?: suite
        val app = ctx.applicationContext as ZincApplication
        val engine = runBlocking { app.boot().await() }
        val t0 = SystemClock.elapsedRealtime()
        val playlist = runBlocking { engine.fetchPlaylist(url) }
        emit(out, JSONObject().put("playlist", suite).put("channels", playlist.channels.size)
            .put("skipped", playlist.skippedEntries.toLong()).put("downloadParseMs", SystemClock.elapsedRealtime() - t0))
        val limit = args.getString("limit")?.toIntOrNull() ?: Int.MAX_VALUE
        val only = args.getString("only")?.let { Regex(it) }
        val urlOnly = args.getString("urlonly")?.let { Regex(it) }
        val every = args.getString("every")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val offset = args.getString("offset")?.toIntOrNull() ?: 0
        val pauseMs = args.getString("pauseMs")?.toLongOrNull() ?: 0L
        for (c in playlist.channels.filter { (only == null || only.containsMatchIn(it.name)) && (urlOnly == null || urlOnly.containsMatchIn(it.streamUrl)) }
            .filterIndexed { i, _ -> i % every == offset }.take(limit)) {
            if (pauseMs > 0) Thread.sleep(pauseMs)
            val case = Case(c.name, c.streamUrl, live = true, headers = c.toLiveChannel().requestHeaders?.toMap().orEmpty(), needsHeaders = c.needsHeaders)
            emit(out, play(case, seekChecks = false))
        }
    }

    /**
     * Channel switching on ONE player: A → B → (failing C) → A, quickly, the way a viewer
     * zaps. Records whether each switch produced a frame from the right item and whether any
     * load events arrived for a previous item after the switch.
     */
    private fun runSwitching(out: File, playlistId: String) {
        val app = ctx.applicationContext as ZincApplication
        val engine = runBlocking { app.boot().await() }
        val chans = runBlocking { engine.fetchPlaylist(catalogue[playlistId] ?: playlistId) }.channels
        val pick = args.getString("names", "Asianet News|24 News|Harvest TV (1080p)|Mathrubhumi News")!!
            .split('|').mapNotNull { n -> chans.firstOrNull { it.name.startsWith(n) } }
        val order = pick + listOfNotNull(pick.firstOrNull())
        val texture = SurfaceTexture(false) // must stay referenced: a collected SurfaceTexture abandons the Surface
        val surface = Surface(texture)
        lateinit var player: ExoPlayer
        val log = StringBuilder()
        var currentTag = ""
        var stale = 0
        val firstFrame = HashMap<String, Long>()
        var errorFor: String? = null
        var switchAt = 0L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var subject: Subject
        onMain {
            subject = Subject(scope)
            player = subject.player
            player.setVideoSurface(surface)
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onLoadStarted(e: AnalyticsListener.EventTime, l: LoadEventInfo, m: MediaLoadData, retry: Int) {
                    // A load to a host that only an earlier channel used = the old stream still loading.
                    val h = hostOf(l.uri.toString()); val cur = hostOf(tagUrl[currentTag] ?: "")
                    if (h != cur && h in earlierHosts) stale++
                }
                override fun onRenderedFirstFrame(e: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                    firstFrame.putIfAbsent(currentTag, SystemClock.elapsedRealtime() - switchAt)
                }
                override fun onPlayerError(e: AnalyticsListener.EventTime, error: PlaybackException) { errorFor = currentTag }
            })
            player.playWhenReady = true
        }
        for ((i, c) in order.withIndex()) {
            val tag = "$i:${c.name}"
            tagUrl[currentTag]?.let { earlierHosts += hostOf(it) }
            tagUrl[tag] = c.streamUrl
            onMain {
                currentTag = tag; errorFor = null; switchAt = SystemClock.elapsedRealtime()
                subject.open(Case(tag, c.streamUrl, live = true, headers = emptyMap()))
            }
            // Zap quickly through the first channels (2 s), then give the last one time.
            val wait = if (i == order.lastIndex) 20_000L else 6_000L
            val end = SystemClock.elapsedRealtime() + wait
            while (SystemClock.elapsedRealtime() < end && firstFrame[tag] == null && errorFor != tag) Thread.sleep(100)
            log.append("$tag frame=${firstFrame[tag]} error=${errorFor == tag}; ")
        }
        val state = onMainGet { player.playbackState }
        val hist = subject.ctl?.let { ctl -> onMainGet { JSONArray(ctl.history.map { it }) } }
        onMain { subject.release() }
        scope.cancel()
        surface.release(); texture.release()
        emit(out, JSONObject().put("scenario", "switch").put("sessions", hist).put("steps", log.toString())
            .put("finalState", state).put("loadsForOtherHostsAfterSwitch", stale)
            .put("lastChannelPlayed", firstFrame[order.lastIndex.let { "$it:${order[it].name}" }] != null))
    }

    /**
     * Real network interruption: a live channel plays, then airplane mode is switched on for
     * `offMs` (default 20 s) and off again. Records the controller's phase timeline, whether
     * playback resumed by itself, and how many recovery attempts it took. Production mode only.
     */
    private fun runInterruption(out: File, playlistId: String) {
        val app = ctx.applicationContext as ZincApplication
        val engine = runBlocking { app.boot().await() }
        val name = args.getString("names", "Asianet News")!!
        val c = runBlocking { engine.fetchPlaylist(catalogue[playlistId] ?: playlistId) }.channels.first { it.name.startsWith(name) }
        val offMs = args.getString("offMs")?.toLongOrNull() ?: 20_000L
        val texture = SurfaceTexture(false) // must stay referenced: a collected SurfaceTexture abandons the Surface
        val surface = Surface(texture)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var subject: Subject
        onMain { subject = Subject(scope); subject.player.setVideoSurface(surface); subject.open(Case(c.name, c.streamUrl, true, emptyMap())) }
        val ctl = subject.ctl!!
        val t0 = SystemClock.elapsedRealtime()
        val timeline = JSONArray()
        var last = ""
        fun sample() {
            val st = onMainGet { ctl.state.value }
            val playing = onMainGet { subject.player.isPlaying }
            val key = "${st.phase}|${st.status}|$playing"
            if (key != last) { timeline.put("${SystemClock.elapsedRealtime() - t0}ms ${st.phase} playing=$playing ${st.status ?: ""} ${st.failure?.category ?: ""}"); last = key }
        }
        fun runFor(ms: Long) { val end = SystemClock.elapsedRealtime() + ms; while (SystemClock.elapsedRealtime() < end) { sample(); Thread.sleep(250) } }
        runFor(12_000)
        shell("cmd connectivity airplane-mode enable")
        val offAt = SystemClock.elapsedRealtime() - t0
        runFor(offMs)
        shell("cmd connectivity airplane-mode disable")
        val onAt = SystemClock.elapsedRealtime() - t0
        var resumedAt = -1L
        val end = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < end) {
            sample()
            if (resumedAt < 0 && onMainGet { subject.player.isPlaying && ctl.state.value.phase == PlaybackController.Phase.PLAYING }) {
                resumedAt = SystemClock.elapsedRealtime() - t0
                runFor(10_000) // keep observing: does it stay up?
                break
            }
            Thread.sleep(250)
        }
        val stats = onMainGet { ctl.stats?.toJson() }
        val finalPhase = onMainGet { ctl.state.value.phase.name }
        onMain { subject.release() }
        scope.cancel(); surface.release(); texture.release()
        emit(out, JSONObject().put("scenario", "interrupt").put("channel", c.name).put("airplaneOnAtMs", offAt).put("airplaneOffAtMs", onAt)
            .put("resumedAtMs", resumedAt).put("resumedAfterReconnectMs", if (resumedAt > 0) resumedAt - onAt else -1)
            .put("finalPhase", finalPhase).put("timeline", timeline).put("diagnostics", stats))
    }

    private fun shell(cmd: String) {
        instr.uiAutomation.executeShellCommand(cmd).close()
    }

    private val tagUrl = HashMap<String, String>()
    private val earlierHosts = HashSet<String>()

    private fun hostOf(u: String) = android.net.Uri.parse(u).host.orEmpty()

    // ------------------------------------------------------------------------------ one case

    data class Case(val name: String, val url: String, val live: Boolean, val headers: Map<String, String>, val needsHeaders: Boolean = false)

    /** Production: the app's [PlaybackController] (recovery, fallback, verdicts). Baseline: old player. */
    private inner class Subject(private val scope: CoroutineScope) {
        val ctl: PlaybackController? = if (mode == "baseline") null else PlaybackController(ctx, scope, stallLimitMs = 30_000,
            // No screen is open here, and Android 15 gives the sound only to an app on screen.
            options = ZincPlayers.Options(handleAudioFocus = false))
        val player: ExoPlayer = ctl?.player ?: baselinePlayer(ctx)
        fun open(c: Case) {
            if (ctl != null) ctl.open(PlaybackRequest(c.url, c.name, null, c.headers))
            else {
                player.setMediaItem(MediaItem.Builder().setUri(c.url).setMediaId(c.url)
                    .setMimeType(if (c.url.substringBefore('?').endsWith(".m3u8", true)) MimeTypes.APPLICATION_M3U8 else null).build())
                player.playWhenReady = true
                player.prepare()
            }
        }
        fun release() { if (ctl != null) ctl.release() else player.release() }
    }

    private fun play(c: Case, seekChecks: Boolean): JSONObject {
        val r = JSONObject().put("name", c.name).put("source", redact(c.url)).put("scheme", c.url.substringBefore(':'))
            .put("mode", mode)
        if (c.needsHeaders) r.put("playlistDeclaresHeaders", true)
        if (!com.zinccast.app.player.PlayerLinks.canPlay(c.url)) {
            return r.put("stage", "refused-before-player").put("result", "not a web link")
        }
        val texture = SurfaceTexture(false) // must stay referenced: a collected SurfaceTexture abandons the Surface
        val surface = Surface(texture)
        val done = CountDownLatch(1)
        lateinit var player: ExoPlayer
        val t0 = SystemClock.elapsedRealtime()
        var firstFrameMs = -1L
        var readyMs = -1L
        var err: PlaybackException? = null
        var manifestMs = -1L
        val segMs = ArrayList<Long>(); val segKbps = ArrayList<Long>()
        var loadErrors = 0
        var rebuffers = 0; var rebufferMs = 0L; var bufferingSince = 0L; var wasReady = false
        val decoders = JSONArray()
        var tracks: Tracks? = null
        val firstErrors = JSONArray()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var subject: Subject
        onMain {
            subject = Subject(scope)
            player = subject.player
            player.setVideoSurface(surface)
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onRenderedFirstFrame(e: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                    if (firstFrameMs < 0) firstFrameMs = SystemClock.elapsedRealtime() - t0
                }
                override fun onPlaybackStateChanged(e: AnalyticsListener.EventTime, state: Int) {
                    val now = SystemClock.elapsedRealtime()
                    if (state == Player.STATE_READY) {
                        if (readyMs < 0) readyMs = now - t0
                        if (bufferingSince > 0) { rebufferMs += now - bufferingSince; bufferingSince = 0 }
                        wasReady = true
                    } else if (state == Player.STATE_BUFFERING && wasReady) { rebuffers++; bufferingSince = now }
                }
                override fun onLoadCompleted(e: AnalyticsListener.EventTime, l: LoadEventInfo, m: MediaLoadData) {
                    if (m.dataType == C.DATA_TYPE_MANIFEST && manifestMs < 0) manifestMs = l.loadDurationMs
                    if (m.dataType == C.DATA_TYPE_MEDIA) {
                        segMs += l.loadDurationMs
                        if (l.loadDurationMs > 0 && l.bytesLoaded > 50_000) segKbps += l.bytesLoaded * 8 / l.loadDurationMs
                    }
                }
                override fun onLoadError(e: AnalyticsListener.EventTime, l: LoadEventInfo, m: MediaLoadData, error: java.io.IOException, wasCanceled: Boolean) { loadErrors++ }
                override fun onVideoDecoderInitialized(e: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) { decoders.put("video:$name") }
                override fun onAudioDecoderInitialized(e: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) { decoders.put("audio:$name") }
                override fun onTracksChanged(e: AnalyticsListener.EventTime, t: Tracks) { tracks = t }
                override fun onPlayerError(e: AnalyticsListener.EventTime, error: PlaybackException) {
                    if (subject.ctl == null) { err = error; done.countDown() } else { firstErrors.put(error.errorCodeName) }
                }
            })
            subject.open(c)
        }
        // Production: a failure is terminal only when the controller gives up (after its own recovery).
        fun failed(): Boolean {
            val ctl = subject.ctl ?: return err != null
            return onMainGet { ctl.state.value.phase == PlaybackController.Phase.FAILED }
        }
        // Stage 1: until a frame is rendered, an error, or the start timeout.
        val startTimeout = if (c.live) 30_000L else 20_000L
        val deadline = t0 + startTimeout
        while (SystemClock.elapsedRealtime() < deadline && firstFrameMs < 0 && !failed()) {
            if (onMainGet { audioOnlyAdvancing(player) }) break
            Thread.sleep(100)
        }
        // Stage 2: observe (live: buffering behaviour) or seek checks (files).
        if (!failed() && (firstFrameMs >= 0 || onMainGet { audioOnlyAdvancing(player) })) {
            if (c.live) {
                val obsEnd = SystemClock.elapsedRealtime() + (args.getString("observeMs")?.toLong() ?: 15_000L)
                while (SystemClock.elapsedRealtime() < obsEnd && !failed()) Thread.sleep(200)
                r.put("liveOffsetMs", onMainGet { player.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: -1 })
            } else if (seekChecks) {
                r.put("seek", seekProbe { player })
            }
        }
        if (bufferingSince > 0) rebufferMs += SystemClock.elapsedRealtime() - bufferingSince
        val state = onMainGet { player.playbackState }
        val seekable = onMainGet { player.isCurrentMediaItemSeekable }
        val dur = onMainGet { player.duration }
        val isLive = onMainGet { player.isCurrentMediaItemLive }
        val positionMs = onMainGet { player.currentPosition }
        val ctlState = subject.ctl?.let { ctl -> onMainGet { ctl.state.value } }
        val ctlStats = subject.ctl?.let { ctl -> onMainGet { ctl.stats?.toJson() } }
        onMain { subject.release() }
        scope.cancel()
        surface.release(); texture.release()
        if (ctlState != null) {
            r.put("phase", ctlState.phase.name).put("notice", ctlState.notice).put("recoveredFrom", firstErrors)
            ctlState.failure?.let { r.put("failureCategory", it.category.name).put("failureStage", it.category.stage).put("failureMessage", it.message).put("failureDetail", it.detail) }
            ctlStats?.let { r.put("diagnostics", it) }
        }

        r.put("firstFrameMs", firstFrameMs).put("readyMs", readyMs).put("manifestMs", manifestMs)
            .put("segments", segMs.size).put("segmentMsMedian", median(segMs)).put("segmentKbpsMedian", median(segKbps))
            .put("loadErrors", loadErrors).put("rebuffers", rebuffers).put("rebufferMs", rebufferMs)
            .put("decoders", decoders).put("seekable", seekable).put("durationMs", if (dur == C.TIME_UNSET) -1 else dur)
            .put("isLive", isLive).put("positionMs", positionMs).put("finalState", state)
        tracks?.let { r.put("tracks", describe(it)) }
        val e = err
        val failure = ctlState?.failure
        val result = when {
            failure != null && ctlState.phase == PlaybackController.Phase.FAILED -> "FAIL"
            e != null -> { r.put("errorCode", e.errorCodeName).put("errorCause", causeChain(e)); "FAIL" }
            firstFrameMs >= 0 -> "PLAYED"
            hasAudioOnly(tracks) && positionMs > 1000 -> "PLAYED(audio-only)"
            else -> "NO-FRAME (timeout ${startTimeout / 1000}s, state=$state)"
        }
        r.put("result", result)
        return r
    }

    private fun audioOnlyAdvancing(p: ExoPlayer): Boolean =
        p.playbackState == Player.STATE_READY && p.isPlaying && p.currentPosition > 1500 &&
            !p.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) && p.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)

    private fun hasAudioOnly(t: Tracks?) = t != null && !t.isTypeSelected(C.TRACK_TYPE_VIDEO) && t.isTypeSelected(C.TRACK_TYPE_AUDIO)

    /** Seek to 50 %, back 10 s, pause → seek → resume; checks the position after each. */
    private fun seekProbe(p: () -> ExoPlayer): JSONObject {
        val o = JSONObject()
        val seekable = onMainGet { p().isCurrentMediaItemSeekable }
        val dur = onMainGet { p().duration }
        o.put("seekable", seekable)
        if (!seekable || dur == C.TIME_UNSET || dur < 4000) return o.put("skipped", "not seekable or too short")
        fun waitReady(ms: Long): Boolean {
            val end = SystemClock.elapsedRealtime() + ms
            Thread.sleep(150)
            while (SystemClock.elapsedRealtime() < end) {
                if (onMainGet { p().playbackState == Player.STATE_READY }) return true
                Thread.sleep(50)
            }
            return false
        }
        val mid = dur / 2
        var t = SystemClock.elapsedRealtime()
        onMain { p().seekTo(mid) }
        val ok1 = waitReady(8000)
        o.put("toMiddle", JSONObject().put("target", mid).put("pos", onMainGet { p().currentPosition }).put("ready", ok1).put("ms", SystemClock.elapsedRealtime() - t))
        val before = onMainGet { p().currentPosition }
        onMain { p().seekBack() }
        val ok2 = waitReady(8000)
        o.put("back", JSONObject().put("from", before).put("pos", onMainGet { p().currentPosition }).put("incrementMs", onMainGet { p().seekBackIncrement }).put("ready", ok2))
        onMain { p().pause() }
        Thread.sleep(500)
        val target = (dur * 0.25).toLong()
        t = SystemClock.elapsedRealtime()
        onMain { p().seekTo(target) }
        val ok3 = waitReady(8000)
        onMain { p().play() }
        Thread.sleep(1500)
        val after = onMainGet { p().currentPosition }
        o.put("pausedSeekResume", JSONObject().put("target", target).put("posAfterResume1500ms", after).put("ready", ok3)
            .put("advancing", after > target + 300).put("ms", SystemClock.elapsedRealtime() - t))
        return o
    }

    // ------------------------------------------------------------------------------ helpers

    private fun describe(t: Tracks): JSONArray {
        val a = JSONArray()
        for (g in t.groups) for (i in 0 until g.length) {
            val f: Format = g.getTrackFormat(i)
            a.put(JSONObject().put("type", g.type).put("mime", f.sampleMimeType).put("codecs", f.codecs)
                .put("res", if (f.width > 0) "${f.width}x${f.height}" else null).put("supported", g.isTrackSupported(i))
                .put("selected", g.isTrackSelected(i)))
        }
        return a
    }

    private fun causeChain(e: Throwable): String {
        val parts = ArrayList<String>(); var c: Throwable? = e.cause; var n = 0
        while (c != null && n++ < 5) { parts += "${c.javaClass.simpleName}: ${redactText(c.message.orEmpty()).take(160)}"; c = c.cause }
        return parts.joinToString(" <- ")
    }

    private fun median(l: List<Long>) = if (l.isEmpty()) -1 else l.sorted()[l.size / 2]

    private fun deviceInfo(): JSONObject {
        val codecs = JSONArray()
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder }.forEach { ci ->
            codecs.put("${ci.name}=${ci.supportedTypes.joinToString(",")}${if (Build.VERSION.SDK_INT >= 29 && ci.isHardwareAccelerated) " [hw]" else ""}")
        }
        return JSONObject().put("model", Build.MODEL).put("device", Build.DEVICE).put("sdk", Build.VERSION.SDK_INT)
            .put("abi", Build.SUPPORTED_ABIS.joinToString(",")).put("decoders", codecs)
    }

    private fun emit(out: File, o: JSONObject) {
        val line = o.toString()
        Log.i("ZincMatrix", line)
        out.appendText(line + "\n")
    }

    private fun onMain(block: () -> Unit) {
        val l = CountDownLatch(1)
        main.post { try { block() } finally { l.countDown() } }
        l.await(10, TimeUnit.SECONDS)
    }

    private fun <T> onMainGet(block: () -> T): T {
        var v: Any? = null
        onMain { v = block() }
        @Suppress("UNCHECKED_CAST") return v as T
    }

    companion object {
        val catalogue = mapOf(
            "iptv-org-mal" to "https://iptv-org.github.io/iptv/languages/mal.m3u",
            "iptv-org-in" to "https://iptv-org.github.io/iptv/countries/in.m3u",
            "iptv-org-eng" to "https://iptv-org.github.io/iptv/languages/eng.m3u",
            "iptv-org-movies" to "https://iptv-org.github.io/iptv/categories/movies.m3u",
            "fast-pluto" to "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_all.m3u",
            "fast-samsung" to "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_all.m3u",
        )

        /** Public test streams by format (Apple HLS examples, DASH-IF/Akamai, test-videos, Matroska test suite). */
        val remoteSamples = listOf(
            "HLS multivariant TS (Apple bipbop)" to "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_ts/master.m3u8",
            "HLS multivariant fMP4 (Apple bipbop)" to "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8",
            "HLS HEVC fMP4 (Apple bipbop)" to "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_adv_example_hevc/master.m3u8",
            "DASH H.264 (Akamai bbb 30fps)" to "https://dash.akamaized.net/akamai/bbb_30fps/bbb_30fps.mpd",
            "DASH (DASH-IF TC1)" to "https://dash.akamaized.net/dash264/TestCases/1a/netflix/exMPD_BIP_TC1.mpd",
            "MP4 H.264 over https" to "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4",
            "WebM VP9 over https" to "https://test-videos.co.uk/vids/bigbuckbunny/webm/vp9/360/Big_Buck_Bunny_360_10s_1MB.webm",
            "MKV with Cues over https (test2)" to "https://raw.githubusercontent.com/ietf-wg-cellar/matroska-test-files/master/test_files/test2.mkv",
            "MKV cue-less over https (test6)" to "https://raw.githubusercontent.com/ietf-wg-cellar/matroska-test-files/master/test_files/test6.mkv",
        )

        fun redact(u: String): String = u.substringBefore('?').let { if (u.contains('?')) "$it?…" else it }
        fun redactText(s: String): String = s.replace(Regex("\\?[^\\s\"']*"), "?…")

        /** The player exactly as PlayerActivity.initPlayer built it before this audit. */
        fun baselinePlayer(ctx: Context): ExoPlayer {
            val http = DefaultHttpDataSource.Factory()
                .setUserAgent("ZincCast")
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(20_000)
                .setAllowCrossProtocolRedirects(true)
            return ExoPlayer.Builder(ctx)
                .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx, http)))
                .build()
        }
    }
}
