package com.zinccast.app.cast

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import com.zinccast.app.cast.FilmTracks.Film
import com.zinccast.app.cast.FilmTracks.Track
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.MatroskaIndex
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * The sound and subtitles of a video on the TV: what there is, what is chosen, and what the TV has to
 * be given for it. The choices are the ones the phone's player remembers, so both agree. Website
 * videos have no tracks here, only subtitle files.
 */
class PhoneFilms(private val context: Context, private val memory: PlaybackMemory, private val library: SubtitleLibrary) {
    /** Everything that was chosen for a video, to go back to. */
    class Choice internal constructor(internal val item: ItemMemory?, internal val picked: TvTracks.Picked?)

    /** What the remote says in a word or two; null [sound] where there is nothing to say. */
    data class Shown(val sound: String?, val subtitles: String)

    /** [data] of the film's own subtitles, or [note] on why there is none. */
    class Inside(val label: String, val language: String?, val data: ByteArray?, val note: String?)

    private class Read(val film: Film?)

    private val films = LruCache<String, Read>(24)
    private val words = LruCache<String, ByteArray>(4)
    private val picks = ConcurrentHashMap<String, TvTracks.Picked>()
    private val current = ConcurrentHashMap<String, Shown>()

    /** The tracks of a film on this phone; null for anything else, or a kind of file without choices. */
    suspend fun of(url: String): Film? = withContext(Dispatchers.IO) {
        memory.load()
        if (!url.startsWith("content://", ignoreCase = true)) return@withContext null
        films.get(url)?.let { return@withContext it.film }
        val film = reading(url) { FilmTracks.read(it) }
        films.put(url, Read(film))
        film
    }

    private fun known(url: String): Film? = films.get(url)?.film
    private fun item(url: String): ItemMemory? = memory.get(PlaybackKeys.of(url))

    /** Null: the TV picks one by itself. */
    fun sound(url: String): Track? = known(url)?.let { TvTracks.sound(it, picks[url], item(url), memory.preferredAudioLanguages()) }

    fun subtitle(url: String): Track? = known(url)?.let { TvTracks.subtitle(it, picks[url], item(url), memory.preferredTextLanguage) }

    /** The id of the subtitle file in use, if one is. */
    fun file(url: String): String? = (item(url)?.subtitle as? SubtitleChoice.Imported)?.id

    /** Nobody chose, and the film has some: then the TV does as it likes. */
    fun subtitlesByTv(url: String): Boolean = item(url)?.subtitle == null && subtitle(url) == null && !known(url)?.subtitles.isNullOrEmpty()

    fun offsetMs(url: String): Long = item(url)?.subtitleOffsetMs ?: 0

    /** What to change in the file for the TV. [sent]: the chosen subtitles go along as a file. */
    fun patches(url: String, sent: Boolean): List<FilmTracks.Patch> {
        val film = known(url) ?: return emptyList()
        val chosen = subtitle(url)
        val off = item(url)?.subtitle.let { it == SubtitleChoice.Off || it is SubtitleChoice.Imported }
        // The file's own ones stay as a second way, unless they'd be at the wrong time. A Chromecast never shows them.
        val keep = chosen?.takeIf { !sent || offsetMs(url) == 0L }
        return FilmTracks.patches(film, sound(url), subtitles = !chromecast && (off || chosen != null), keep = keep)
    }

    /** The words of the chosen subtitles inside the film. Null if none are chosen, or they are pictures. */
    suspend fun inside(url: String): Inside? = withContext(Dispatchers.IO) {
        val film = of(url) ?: return@withContext null
        val track = subtitle(url)?.takeIf { it.isText } ?: return@withContext null
        val name = "$url#${track.number}"
        val until = SystemClock.elapsedRealtime() + LONGEST_READ_MS
        val job = currentCoroutineContext()
        val data = words.get(name)
            ?: reading(url) { src -> FilmTracks.subtitleFile(src, film, track) { job.isActive && SystemClock.elapsedRealtime() < until } }?.also { words.put(name, it) }
        Inside(track.title, track.language, data, NOT_READ.takeIf { data == null })
    }

    private fun <T> reading(url: String, use: (MatroskaIndex.Source) -> T?): T? = try {
        context.contentResolver.openFileDescriptor(Uri.parse(url), "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { file ->
                val ch = file.channel
                use(object : MatroskaIndex.Source {
                    override val length: Long = ch.size()
                    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int = ch.read(ByteBuffer.wrap(dst, off, len), pos)
                })
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        null.also { Log.i(TAG, "tracks not read: ${e.javaClass.simpleName}") }
    } catch (e: RuntimeException) { // no permission any more, or a provider's own error; the cast itself says so
        null.also { Log.i(TAG, "tracks not read: ${e.javaClass.simpleName}") }
    }

    // ------------------------------------------------------------------ choosing

    fun choice(url: String) = Choice(item(url), picks[url])

    suspend fun restore(url: String, before: Choice) {
        before.picked?.let { picks[url] = it } ?: picks.remove(url)
        val key = PlaybackKeys.of(url)
        before.item?.let { memory.put(key, it) } ?: memory.forget(key)
        save(url)
    }

    /** Null [track]: the TV may pick again. */
    suspend fun chooseSound(url: String, track: Track?) {
        val now = System.currentTimeMillis()
        change(url, now) { it.copy(audioLanguage = track?.language) }
        picks[url] = (picks[url] ?: TvTracks.Picked(now)).copy(at = now, sound = track?.number, soundByTv = track == null)
        track?.language?.let { memory.notePreferredAudioLanguage(it) }
        save(url)
    }

    suspend fun chooseSubtitle(url: String, track: Track) {
        val now = System.currentTimeMillis()
        change(url, now) { it.copy(subtitle = SubtitleChoice.Embedded(track.language, track.title), subtitleOffsetMs = 0) }
        picks[url] = (picks[url] ?: TvTracks.Picked(now)).copy(at = now, subtitle = track.number)
        track.language?.let { memory.preferredTextLanguage = it }
        save(url)
    }

    suspend fun chooseFile(url: String, id: String) = simply(url) { it.copy(subtitle = SubtitleChoice.Imported(id), subtitleOffsetMs = 0) }

    suspend fun subtitlesOff(url: String) {
        memory.preferredTextLanguage = null
        simply(url) { it.copy(subtitle = SubtitleChoice.Off, subtitleOffsetMs = 0) }
    }

    /** Also turns subtitles that were only preferred into chosen ones, because the time belongs to them. */
    suspend fun setOffset(url: String, ms: Long) {
        val track = subtitle(url)
        simply(url) { i -> i.copy(subtitleOffsetMs = ms, subtitle = i.subtitle ?: track?.let { SubtitleChoice.Embedded(it.language, it.title) }) }
    }

    private suspend fun simply(url: String, to: (ItemMemory) -> ItemMemory) {
        val now = System.currentTimeMillis()
        change(url, now, to)
        picks.computeIfPresent(url) { _, p -> p.copy(at = now) }
        save(url)
    }

    private fun change(url: String, now: Long, to: (ItemMemory) -> ItemMemory) =
        memory.put(PlaybackKeys.of(url), to(item(url) ?: ItemMemory(0, 0, null, null, 0, now)).copy(updatedAt = now))

    private suspend fun save(url: String) = withContext(Dispatchers.IO) {
        val (json, generation) = memory.snapshotWithGeneration()
        memory.write(json, generation)
        refresh(url)
    }

    // ------------------------------------------------------------------ for the remote

    fun shown(url: String): Shown? = current[url]

    /** A Chromecast shows none of a film's own subtitles unless it is given them. */
    @Volatile var chromecast = false

    /** Looks up what [shown] answers from then on. */
    suspend fun refresh(url: String) {
        val film = of(url)
        val files = withContext(Dispatchers.IO) { library.list(PlaybackKeys.of(url)) }
        val sounds = film?.sounds.orEmpty()
        current.keys.retainAll { it == url }
        current[url] = Shown(
            sound = when {
                film == null -> null
                sounds.isEmpty() -> "None"
                sounds.size == 1 -> TvTracks.name(sounds.single())
                else -> sound(url)?.let(TvTracks::name) ?: BY_TV
            },
            subtitles = files.firstOrNull { it.id == file(url) }?.label
                ?: subtitle(url)?.title
                ?: if (subtitlesByTv(url) && !chromecast) BY_TV else "Off",
        )
    }

    fun files(url: String) = library.list(PlaybackKeys.of(url))

    companion object {
        const val BY_TV = "Chosen by the TV"
        const val NOT_READ = "The film's own subtitles couldn't be read, so the TV has to show them by itself."
        private const val TAG = "ZincCast"
        /** A long film without an index on slow storage takes a while; nobody waits longer than this. */
        private const val LONGEST_READ_MS = 20_000L
    }
}
