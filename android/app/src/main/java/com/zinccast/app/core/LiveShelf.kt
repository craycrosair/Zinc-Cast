package com.zinccast.app.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.lang.ref.SoftReference

/**
 * The channels of all saved playlists together: the favourites and recent ones for Home and Live
 * TV, and the search. Copies that were read stay as long as memory allows, so that a search
 * doesn't read them from the disk at every letter.
 */
class LiveShelf(
    private val storage: () -> LiveStorage,
    private val recent: () -> List<RecentChannel>,
    private val sourceOf: (PlaylistRecord) -> PlaylistSource,
    /** The one thread that playlists are written on. */
    private val writer: CoroutineDispatcher,
) {
    private class Copy(val updatedAt: Long, val count: Int, val channels: SoftReference<List<LiveChannel>>)
    private val copies = HashMap<String, Copy>()

    /** What Live TV opens on; [mine] keeps it for whoever asks next. */
    @Volatile var shown = MyChannels.Found(emptyList(), emptyList())
        private set

    suspend fun mine(): MyChannels.Found = withContext(writer) {
        val job = currentCoroutineContext()
        val store = storage().store
        MyChannels.find(store.playlists().map { rec -> MyChannels.Source(rec.id, store.favorites(rec.id)) { channelsOf(rec) } }, recent(), { job.isActive })
            .also { shown = it }
    }

    suspend fun search(words: String, max: Int = AppSearch.MAX): List<LiveChannel> = withContext(writer) {
        val job = currentCoroutineContext()
        AppSearch(words).channels(lists(), max) { job.isActive }
    }

    /** One playlist after the other, each read only when it is reached. Not on the main thread. */
    fun lists(): Sequence<List<LiveChannel>> = storage().store.playlists().asSequence().mapNotNull(::channelsOf)

    /** Which playlist [c] is in, for the list of recent channels; null if it isn't in any. */
    suspend fun playlistOf(c: LiveChannel): String? = withContext(writer) {
        val key = FavoriteHash.of(c.streamUrl)
        (shown.favourites + shown.recent).firstOrNull { it.key == key }?.playlistId
            ?: storage().store.playlists().firstOrNull { rec -> channelsOf(rec)?.any { it.streamUrl == c.streamUrl } == true }?.id
    }

    @Synchronized
    private fun channelsOf(rec: PlaylistRecord): List<LiveChannel>? {
        val source = sourceOf(rec)
        val info = try { storage().cache.info(source) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        copies[rec.id]?.takeIf { it.updatedAt == info.updatedAt && it.count == info.count }?.channels?.get()?.let { return it }
        val read = try { storage().cache.peek(source)?.channels } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        copies[rec.id] = Copy(info.updatedAt, info.count, SoftReference(read))
        return read
    }
}
