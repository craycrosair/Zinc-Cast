package com.zinccast.app

import com.zinccast.app.cast.ChannelSwitcher
import com.zinccast.app.cast.TvChannels
import com.zinccast.app.core.LiveChannel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TvChannelsTest {
    private fun channel(name: String, url: String = "https://live.example/$name.m3u8") =
        LiveChannel(name, url, group = null, logoUrl = null, needsHeaders = false)

    private val news = channel("news")
    private val sport = channel("sport")
    private val films = channel("films")
    private val kids = channel("kids")
    private val all = listOf(news, sport, films, kids)

    /** [c] picked and cast. */
    private fun TvChannels.watch(c: LiveChannel, from: List<LiveChannel> = all, favourites: List<LiveChannel> = emptyList()) {
        picked(c, from, favourites)
        casting(c.streamUrl)
    }

    @Test fun nextAndPreviousGoRoundTheListItWasPickedIn() {
        val tv = TvChannels().apply { watch(films) }
        assertEquals(kids, tv.next())
        assertEquals(news, tv.next())
        assertEquals(kids, tv.previous())
        assertEquals(all, tv.list)
    }

    @Test fun aFavouriteIsSwitchedAmongTheFavourites() {
        val tv = TvChannels().apply { watch(kids, favourites = listOf(kids, news)) }
        assertEquals(news, tv.next())
        assertEquals(kids, tv.next())
        tv.watch(films, favourites = listOf(kids, news))
        assertEquals("not a favourite: its own list", kids, tv.next())
    }

    @Test fun lastGoesToAndFroBetweenTheTwoThatWereWatched() {
        val tv = TvChannels().apply { watch(news) }
        assertNull(tv.lastChannel)
        assertNull(tv.last())
        // Passing sport and films by on the way to kids.
        repeat(3) { tv.next() }
        tv.casting(kids.streamUrl)
        assertEquals(news, tv.lastChannel)
        assertEquals(news, tv.last())
        tv.casting(news.streamUrl)
        assertEquals(kids, tv.last())
        tv.casting(kids.streamUrl)
        assertEquals("and on from there", news, tv.next())
    }

    @Test fun lastWhileGoingThroughTheChannelsIsTheOneStillOnTheTv() {
        val tv = TvChannels().apply { watch(news); watch(sport) }
        tv.next()
        assertEquals(sport, tv.last())
    }

    @Test fun lastKeepsTheListTheOtherChannelWasIn() {
        val tv = TvChannels().apply { watch(news, from = listOf(news, sport)); watch(films, from = listOf(films, kids)) }
        assertEquals(news, tv.last())
        assertEquals(sport, tv.next())
    }

    @Test fun anotherCastEndsTheChannels() {
        val tv = TvChannels().apply { watch(news) }
        tv.casting("https://site.example/film.mp4")
        assertNull(tv.current)
        assertNull(tv.next())
        assertNull(tv.last())
        assertFalse(tv.canStep)
    }

    @Test fun aRestrictedOrDoubleChannelIsPassedBy() {
        val refused = channel("refused", "https://www.youtube.com/watch?v=1")
        val tv = TvChannels().apply { watch(news, from = listOf(news, refused, news.copy(name = "news again"), sport)) }
        assertEquals(sport, tv.next())
        assertEquals(news, tv.next())
    }

    @Test fun aSingleChannelHasNowhereToGo() {
        val tv = TvChannels().apply { watch(news, from = emptyList()) }
        assertEquals(news, tv.current)
        assertFalse(tv.canStep)
        assertNull(tv.next())
        tv.watch(news, from = all)
        assertTrue(tv.canStep)
    }

    /** The TV goes on with news; the dead channel is neither "last" nor on the TV, and no wall for Next. */
    @Test fun aDeadChannelLeavesTheOneOnTheTv() {
        val tv = TvChannels().apply { watch(kids); watch(news) }
        tv.next()
        tv.casting(sport.streamUrl)
        assertEquals(news, tv.failed(sport.streamUrl))
        assertEquals(news, tv.onTvNow)
        assertEquals("on from the dead one", films, tv.next())
        assertEquals(news, tv.last())
        assertEquals("and the one before that is still known", kids, tv.last())
    }

    @Test fun deadChannelsInARowLeaveWhatPlays() {
        val tv = TvChannels().apply { watch(news) }
        for (dead in listOf(sport, films, sport)) {
            tv.watch(dead)
            assertEquals(news, tv.failed(dead.streamUrl))
        }
        // A failure that is no longer the newest cast changes nothing.
        tv.watch(kids)
        assertNull(tv.failed(sport.streamUrl))
        assertEquals(kids, tv.onTvNow)
        assertEquals(news, tv.lastChannel)
    }

    @Test fun aDeadChannelAsTheFirstLeavesNone() {
        val tv = TvChannels().apply { watch(sport) }
        assertNull(tv.failed(sport.streamUrl))
        assertNull(tv.onTvNow)
        assertEquals("tried again or gone on from", sport, tv.current)
        assertEquals(films, tv.next())
    }

    @Test fun ofTenQuickPressesOnlyTheLastIsCast() = runTest {
        val tv = TvChannels().apply { watch(news) }
        val cast = ArrayList<LiveChannel>()
        val switcher = ChannelSwitcher(backgroundScope) { cast += it; tv.casting(it.streamUrl) }
        repeat(10) {
            switcher.to(tv.next())
            advanceTimeBy(100); runCurrent()
        }
        assertEquals(emptyList<LiveChannel>(), cast)
        advanceTimeBy(ChannelSwitcher.SETTLE_MS); runCurrent()
        assertEquals(listOf(films), cast)
        assertEquals(news, tv.lastChannel)
    }

    @Test fun aChannelStillToBeCastIsDroppedForSomethingElse() = runTest {
        val cast = ArrayList<LiveChannel>()
        val switcher = ChannelSwitcher(backgroundScope) { cast += it }
        switcher.to(sport)
        switcher.to(null)
        switcher.cancel()
        advanceTimeBy(5_000); runCurrent()
        assertEquals(emptyList<LiveChannel>(), cast)
        switcher.to(kids)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(listOf(kids), cast)
    }
}
