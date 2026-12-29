package com.zinccast.app

import com.zinccast.app.core.CacheMeta
import com.zinccast.app.core.CreateResult
import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LiveShelf
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistRecord
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.PlaylistStore
import com.zinccast.app.core.RecentChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Favourites, recent channels and the search over playlists as they are saved. */
class LiveShelfTest {
    @get:Rule val tmp = TemporaryFolder()
    private val storage by lazy { PlaylistStore.forApp(tmp.root, { true }).also { it.store.load() } }
    private var recent = emptyList<RecentChannel>()
    private val shelf by lazy { LiveShelf({ storage }, { recent }, ::source, Dispatchers.Default) }

    private fun source(r: PlaylistRecord) = PlaylistSource(r.id, r.title, r.url ?: "file-import:${r.id}")
    private fun channel(name: String) = LiveChannel(name, "https://tv.example/${name.replace(' ', '-')}.m3u8", null, null, needsHeaders = false)

    private fun playlist(title: String, vararg names: String, at: Long = 1_000): String {
        val id = (storage.store.create(PlaylistKind.URL, "https://tv.example/$title.m3u", null, title, 1) as CreateResult.Committed).id
        fill(id, *names, at = at)
        return id
    }

    private fun fill(id: String, vararg names: String, at: Long) =
        storage.cache.write(source(storage.store.playlists().first { it.id == id }), PlaylistSnapshot(names.map(::channel), 0, at), CacheMeta(1, "x", "x.m3u", 1))

    @Test fun favouritesAndRecentChannelsOfAllPlaylists() = runBlocking {
        val news = playlist("news", "News One", "News Two")
        val sport = playlist("sport", "Sport One", "Sport Two")
        storage.store.setFavorite(sport, FavoriteHash.of(channel("Sport Two").streamUrl), true)
        recent = listOf(RecentChannel(news, FavoriteHash.of(channel("News One").streamUrl), 5))
        val mine = shelf.mine()
        assertEquals(listOf("Sport Two"), mine.favourites.map { it.channel.name })
        assertEquals(listOf("News One"), mine.recent.map { it.channel.name })
        assertSame(mine, shelf.shown)
        assertEquals(sport, shelf.playlistOf(channel("Sport One")))
        assertEquals(null, shelf.playlistOf(channel("Elsewhere")))
    }

    @Test fun theSearchSeesANewCopyOfAPlaylist() = runBlocking {
        val id = playlist("news", "News One")
        assertEquals(listOf("News One"), shelf.search("news").map { it.name })
        fill(id, "News One", "News Three", at = 2_000)
        assertEquals(listOf("News One", "News Three"), shelf.search("news").map { it.name })
        assertEquals(emptyList<LiveChannel>(), shelf.search("weather"))
    }
}
