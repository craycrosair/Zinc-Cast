package com.zinccast.app

import com.zinccast.app.core.GuideText
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.Programme
import com.zinccast.app.core.TvGuides
import com.zinccast.core.GuideChannel
import com.zinccast.core.GuideProgramme
import com.zinccast.core.parsePlaylist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class TvGuidesTest {
    @get:Rule val folder = TemporaryFolder()

    private val hour = 3_600_000L
    private var time = 500_000 * hour
    private var online = true
    private val asked = ArrayList<String>()
    private var answer: (String) -> List<GuideChannel> = { listOf(channel(listOf(0, 2), "News" to 0, "Film" to 1)) }
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    /** Programmes of an hour each, beginning so many hours from now. */
    private fun channel(places: List<Int>, vararg shows: Pair<String, Int>) = GuideChannel(places.map { it.toUInt() },
        shows.map { (t, h) -> GuideProgramme(time + h * hour, time + (h + 1) * hour, t, "About $t") })

    private val list = listOf(
        LiveChannel("One HD", "https://a/1.m3u8", null, null, false, tvgId = "One.in"),
        LiveChannel("Two", "https://a/2.m3u8", null, null, false),
        LiveChannel("One SD", "https://a/3.m3u8", null, null, false, tvgId = " one.IN "),
    )

    private fun guides() = TvGuides(folder.root, scope, Dispatchers.Unconfined,
        fetch = { url, wanted, from, to ->
            asked += url
            assertEquals(listOf("One.in", null, " one.IN "), wanted.map { it.tvgId })
            assertTrue(from < time && to > time + 24 * hour)
            answer(url)
        }, isOnline = { online }, now = { time }, log = {})

    private fun settle() = runBlocking { scope.coroutineContext.job.children.toList().joinAll() }

    @Test fun showsWhatIsOnNowAndNext() {
        val g = guides()
        g.setListed("p", listOf("https://g/1.xml"))
        g.open("p", list); settle()
        val guide = g.state.value.guide!!
        val (onNow, next) = guide.at(list[0], time + hour / 2)
        assertEquals("News" to "Film", onNow?.title to next?.title)
        assertEquals("the same guide id", "News", guide.at(list[2], time)?.first?.title)
        assertEquals(null to null, guide.at(list[1], time))
        assertEquals(null to null, guide.at(list[0], time + 5 * hour))
        assertEquals(null, guide.at(list[0], time - 1).first)
        assertEquals("News", guide.at(list[0], time - 1).second?.title)
    }

    @Test fun aPlaylistWithoutAGuideAsksForNothing() {
        val g = guides()
        g.open("p", list); settle()
        assertTrue(asked.isEmpty())
        assertNull(g.state.value.guide)
        assertNull("not looked at yet", g.links("p").listed)
        g.setListed("p", emptyList())
        assertEquals(emptyList<String>(), g.links("p").listed)
    }

    @Test fun theGuideIsSavedAndFetchedAgainWhenItIsOld() {
        guides().apply { setListed("p", listOf("https://g/1.xml")); open("p", list) }; settle()
        val next = guides()
        next.open("p", list); settle()
        assertEquals(1, asked.size)
        assertEquals("News", next.state.value.guide!!.at(list[0], time)?.first?.title)
        time += TvGuides.REFRESH_MS
        guides().open("p", list); settle()
        assertEquals(2, asked.size)
    }

    @Test fun yourOwnLinkWinsAndCanBeTakenBack() {
        val g = guides()
        g.setListed("p", listOf("https://g/1.xml"))
        g.open("p", list); settle()
        g.setOwn("p", "https://mine/guide.xml.gz"); settle()
        assertEquals(listOf("https://g/1.xml", "https://mine/guide.xml.gz"), asked)
        assertEquals("kept for the next start", "https://mine/guide.xml.gz", guides().links("p").own)
        g.setOwn("p", null); settle()
        assertEquals("https://g/1.xml", asked.last())
        g.remove("p"); settle()
        assertEquals(TvGuides.Links(), guides().links("p"))
    }

    @Test fun aFailureIsShownAndNotRepeatedAtOnce() {
        answer = { throw IOException("404") }
        val g = guides()
        g.setListed("p", listOf("https://g/1.xml"))
        g.open("p", list); settle()
        assertTrue(g.state.value.failed); assertFalse(g.state.value.working)
        g.open("p", list.toList()); settle()
        assertEquals(1, asked.size)
        time += TvGuides.RETRY_MS
        answer = { listOf(channel(listOf(1), "Late" to 0)) }
        g.open("p", list.toList()); settle()
        assertEquals("Late", g.state.value.guide!!.at(list[1], time)?.first?.title)
    }

    @Test fun secondLinkFillsWhatTheFirstLacks() {
        answer = { if ("1" in it) listOf(channel(listOf(0), "First" to 0)) else listOf(channel(listOf(0, 1), "Second" to 0)) }
        val g = guides()
        g.setListed("p", listOf("https://g/1.xml", "https://g/2.xml"))
        g.open("p", list); settle()
        assertEquals("First", g.state.value.guide!!.at(list[0], time)?.first?.title)
        assertEquals("Second", g.state.value.guide!!.at(list[1], time)?.first?.title)
    }

    @Test fun offlineNothingIsTried() {
        online = false
        val g = guides()
        g.setListed("p", listOf("https://g/1.xml"))
        g.open("p", list); settle()
        assertTrue(asked.isEmpty()); assertFalse(g.state.value.failed)
    }

    @Test fun wordsAndLinks() {
        val clock = { ms: Long -> "${ms / hour}:00" }
        val a = Programme(19 * hour, 20 * hour, "News"); val b = Programme(20 * hour, 21 * hour, "Film")
        assertEquals("News · 20:00 Film", GuideText.line(a, b, clock))
        assertEquals("20:00 Film", GuideText.line(null, b, clock))
        assertNull(GuideText.line(null, null, clock))
        assertEquals("now News, at 20:00 Film", GuideText.spoken(a, b, clock))
        assertTrue(TvGuides.isLink("https://g.example/guide.xml.gz"))
        for (bad in listOf("", "http://g.example/a.xml", "https://", "guide.xml", "file:///a.xml")) assertFalse(bad, TvGuides.isLink(bad))
    }

    /** The real parser finds the links of the real header. */
    @Test fun thePlaylistsHeaderNamesItsGuide() {
        val p = parsePlaylist("#EXTM3U x-tvg-url=\"https://g.example/a.xml.gz\"\n#EXTINF:-1 tvg-id=\"One.in\",One\nhttps://a.example/1.m3u8\n")
        assertEquals(listOf("https://g.example/a.xml.gz"), p.guideUrls)
        assertEquals("One.in", p.channels.single().tvgId)
    }
}
