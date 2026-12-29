package com.zinccast.app.cast

import android.os.SystemClock
import android.util.Log
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.RestrictedSites
import com.zinccast.app.core.WatchProgress
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.media.LocalCastService
import com.zinccast.app.media.MediaNotificationManager
import com.zinccast.app.model.CastRecord
import com.zinccast.app.player.Beginning
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SleepTimer
import com.zinccast.app.player.SubtitleLibrary
import com.zinccast.core.CastExtras
import com.zinccast.core.EngineEvent
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.Renderer
import com.zinccast.core.ZincException
import com.zinccast.core.errorCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Looks after a DLNA TV that this phone still feeds after the main screen is gone (swiped away, or
 * taken back by Android): the buttons in the notification and on the lock screen, the queue's next
 * item, the sleep timer. While there is a main screen, that does all this and this class nothing.
 * Lives in [LocalCastService]. Main thread.
 */
class TvAlone(private val app: ZincApplication, private val scope: CoroutineScope) {
    private var controls: MediaNotificationManager? = null
    private var casting: Job? = null
    private val engine get() = app.engine
    private val films by lazy { PhoneFilms(app, PlaybackMemory.shared(app), SubtitleLibrary(File(app.filesDir, "subtitles"))) }
    private val sender by lazy { PhoneSender(app, films) { Log.i(TAG, it) } }

    /** Another item is about to play: the end of the last one is no reason to stop sharing. */
    val isBusy: Boolean get() = casting?.isActive == true

    fun onEvent(e: EngineEvent) {
        if (e !is EngineEvent.PlaybackStateChanged && e !is EngineEvent.PositionUpdated) return
        if (app.tvPlaces.screen != null) { letGo(); return }
        val st = engine.playbackStatus()
        val tv = engine.selectedRenderer()
        when (st.state) {
            PlaybackState.PLAYING, PlaybackState.PAUSED -> {
                app.tvQueue.played(st.positionMs.toLong(), st.durationMs?.toLong())
                if (app.tvSleep.expired(SystemClock.elapsedRealtime())) { app.tvSleep.cancel(); stop() }
            }
            PlaybackState.STOPPED, PlaybackState.IDLE -> if (e is EngineEvent.PlaybackStateChanged && !isBusy) ended(tv)
            else -> Unit
        }
        show(st, tv)
    }

    /** The main screen is back, or the service ends. */
    fun letGo() { controls?.release(); controls = null }

    private fun show(st: PlaybackStatus, tv: Renderer?) {
        val c = controls ?: MediaNotificationManager(app,
            onPlayAction = { app.tvPress.asked(true); command { engine.play() } },
            onPauseAction = { app.tvPress.asked(false); command { engine.pause() } },
            onStopAction = ::stop,
            onSeekAction = { to -> command { engine.seek(to.coerceAtLeast(0).toULong()) } },
            onSkipAction = { by -> skip(by) },
            onVolumeAction = { percent -> command { engine.setVolume(percent.toUByte()) } },
            acceptsEpoch = { it == EPOCH },
        ).also { controls = it }
        // Between two items the buttons stay.
        if (!isBusy) c.updatePlayback(tv?.name, st, EPOCH)
    }

    private fun skip(by: Long) {
        val st = engine.playbackStatus()
        val end = st.durationMs?.toLong() ?: Long.MAX_VALUE
        command { engine.seek((st.positionMs.toLong() + by).coerceIn(0, end).toULong()) }
    }

    private fun stop() {
        app.tvQueue.clear()
        command { engine.stop() }
    }

    private fun command(what: suspend () -> Unit) {
        scope.launch {
            try { what() } catch (e: ZincException) { Log.w(TAG, "no screen: ${errorCode(e)}") }
        }
    }

    // ------------------------------------------------------------------ the next item

    private fun ended(tv: Renderer?) {
        val sleep = app.tvSleep.choice == SleepTimer.Choice.EndOfItem
        if (sleep) app.tvSleep.cancel()
        val queue = app.tvQueue
        val kind = queue.kind ?: return
        if (tv == null || sleep || !queue.endedByItself()) return
        // From here on this phone is the one that casts, so nobody ends the share it makes.
        val token = app.phoneShares.beginCast()
        casting = scope.launch {
            var next: QueueItem? = null
            app.queues.store(kind).updateAwait(queue.advance { next = it })
            next?.let { cast(it, tv, kind == QueueKind.MUSIC) }
        }.also { job ->
            job.invokeOnCompletion { if (app.phoneShares.endCast(token)) LocalCastService.stop(app) }
        }
    }

    private suspend fun cast(item: QueueItem, tv: Renderer, song: Boolean) {
        val url = item.uri
        if (RestrictedSites.isRestricted(url)) return
        val shares = app.phoneShares
        app.tvQueue.began(item)
        try {
            val fromPhone = url.startsWith("content://", ignoreCase = true)
            if (fromPhone && !song) films.of(url)
            val at = if (song) 0 else place(item)
            val subtitles = if (song) null else sender.subtitles(url).file
            val film = if (fromPhone && !song && needsOtherSound(url, tv)) sender.openFilm(url) else null
            var served: String? = null
            if (film != null) {
                shares.stopAll()
                sender.castFilm(film, url, item.title, at, subtitles)
            } else {
                served = if (fromPhone) sender.share(url, item.title, song, patches = if (song) emptyList() else films.patches(url, sent = subtitles != null)).first
                    else null.also { shares.stopAll() }
                val sound = if (fromPhone || song) null else PlaybackMemory.shared(app).preferredAudioLanguages().firstOrNull()
                engine.castWith(served ?: if (at > 0) "$url#t=${at / 1_000}" else url, item.title, CastExtras(
                    headers = null, subtitles = subtitles?.data, subtitleOffsetMs = subtitles?.offsetMs ?: 0, sound = sound, maxBandwidth = null))
            }
            LocalCastService.start(app, served)
            app.stores.recordCast(CastRecord(url, item.title, at, null, System.currentTimeMillis(), tv.name))
            // The engine waits until the TV can skip.
            if (at > 0 && engine.playbackStatus().positionMs.toLong() < at / 2) engine.seek(at.toULong())
        } catch (e: ZincException) {
            Log.w(TAG, "the queue stopped: ${errorCode(e)}")
        } catch (e: IOException) {
            Log.w(TAG, "the queue stopped: ${e.javaClass.simpleName}")
        } catch (e: SecurityException) {
            Log.w(TAG, "the queue stopped: no access to the file any more")
        }
    }

    /** Where a video that was left in the middle goes on; nobody is there to be asked. */
    private suspend fun place(item: QueueItem): Long {
        val memory = PlaybackMemory.shared(app)
        withContext(Dispatchers.IO) { memory.load() }
        val left = WatchProgress(memory::get, app.stores.casts).of(item.uri, item.durationMs) ?: return 0
        return (Beginning.of(left.positionMs, left.durationMs, byHand = false) as? Beginning.GoOn)?.positionMs ?: 0
    }

    private suspend fun needsOtherSound(url: String, tv: Renderer): Boolean {
        val look = FilmConverter.look(app, url, films.sound(url)?.let { it.mime.orEmpty() }) ?: return false
        return look.silent != null && look.convertible && app.prefs.convertsSoundFor(tv.id) != false
    }

    private companion object {
        const val TAG = "TvAlone"
        /** Never the number of a TV of the main screen's own notification. */
        const val EPOCH = 1_000_003
    }
}
