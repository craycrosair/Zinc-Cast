package com.zinccast.app

import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.MyChannels
import com.zinccast.app.core.RecentChannel
import com.zinccast.app.core.RecentChannels
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class MyChannelsTest {
    private fun channel(name: String) =
        LiveChannel(name, "https://live.example/$name.m3u8?token=secret", null, null, needsHeaders = false)

    private fun key(name: String) = FavoriteHash.of(channel(name).streamUrl)
    private fun recent(name: String, playlist: String, at: Long = 1) = RecentChannel(playlist, key(name), at)

    private fun source(id: String, names: List<String>, favourites: List<String> = emptyList()) =
        MyChannels.Source(id, favourites.map(::key)) { names.map(::channel) }

    @Test fun favouritesOfAllPlaylistsComeTogetherOnce() {
        val found = MyChannels.find(
            listOf(source("a", listOf("x", "news", "sport"), listOf("sport", "news")), source("b", listOf("news", "kids"), listOf("kids", "news"))),
            emptyList(),
        )
        assertEquals(listOf("news", "sport", "kids"), found.favourites.map { it.channel.name })
        assertEquals(listOf("a", "a", "b"), found.favourites.map { it.playlistId })
    }

    @Test fun recentChannelsComeNewestFirstWhateverTheirPlaylist() {
        val found = MyChannels.find(
            listOf(source("a", listOf("news", "sport"), listOf("news")), source("b", listOf("kids"))),
            listOf(recent("kids", "b"), recent("news", "a"), recent("gone", "a"), recent("sport", "a"), recent("x", "removed")),
        )
        assertEquals(listOf("kids", "news", "sport"), found.recent.map { it.channel.name })
        assertEquals(listOf("news"), found.favourites.map { it.channel.name })
    }

    @Test fun onlyPlaylistsWithSomethingToShowAreOpened() {
        val opened = ArrayList<String>()
        fun s(id: String, vararg stars: String) = MyChannels.Source(id, stars.map(::key)) { opened += id; listOf(channel("news")) }
        val steps = ArrayList<Int>()
        MyChannels.find(listOf(s("a"), s("b", "news"), s("c"), s("d", "news")), listOf(recent("news", "c"))) { steps += it.favourites.size }
        assertEquals("d's only favourite was found in b", listOf("b", "c"), opened)
        assertEquals(listOf(1, 1), steps)
    }

    @Test fun aPlaylistThatCannotBeReadIsPassedBy() {
        val found = MyChannels.find(listOf(MyChannels.Source("a", listOf(key("news"))) { null }, source("b", listOf("news"), listOf("news"))), emptyList())
        assertEquals(listOf("b"), found.favourites.map { it.playlistId })
    }

    @Test fun aSearchThatIsNoLongerWantedStops() {
        assertThrows(CancellationException::class.java) {
            MyChannels.find(listOf(source("a", listOf("news"), listOf("news"))), emptyList(), isActive = { false })
        }
    }

    @Test fun recentChannelsKeepTheirOrderAndTheirLimit() {
        var list = emptyList<RecentChannel>()
        for (i in 1..30) list = RecentChannels.add(list, recent("c$i", "a", i.toLong()))
        assertEquals(RecentChannels.MAX, list.size)
        list = RecentChannels.add(list, recent("c25", "b", 31))
        assertEquals(RecentChannels.MAX, list.size)
        assertEquals(listOf(31L, 30L, 29L), list.take(3).map { it.at })
        assertEquals(1, list.count { it.key == key("c25") })
        assertEquals(listOf(31L), RecentChannels.without(list, "a").map { it.at })
    }

    @Test fun recentChannelsAreSavedWithoutTheirLinks() {
        val list = listOf(recent("news", "id one", 5), recent("kids", "b", 4))
        val saved = RecentChannels.encode(list)
        assertFalse("https" in saved || "secret" in saved || "news" in saved)
        assertEquals(list, RecentChannels.decode(saved))
        assertEquals(list.take(1), RecentChannels.decode(saved.lines().first() + "\nnonsense\n1 zz b\n\nx " + "0".repeat(32) + " b"))
        assertEquals(emptyList<RecentChannel>(), RecentChannels.decode(null))
    }
}
