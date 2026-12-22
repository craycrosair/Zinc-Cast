package com.zinccast.app

import com.zinccast.app.core.CacheMeta
import com.zinccast.app.core.CacheValidators
import com.zinccast.app.core.ChannelHeaders
import com.zinccast.app.core.FilePlaylistCache
import com.zinccast.app.core.Fingerprint
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.StoredValidators
import com.zinccast.app.core.StreamRequestHeaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

/** "My playlists" rows (DL-02, DL-34) and a channel's headers after a restart (DL-33). */
class SavedPlaylistInfoTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cache by lazy { FilePlaylistCache(tmp.root) }
    private val src = PlaylistSource("list-1", "List", "https://one.example/list.m3u")

    private fun channel(n: Int, needs: Boolean = false, headers: StreamRequestHeaders? = null) =
        LiveChannel("Channel $n", "https://one.example/$n.m3u8", null, null, needsHeaders = needs, requestHeaders = headers)

    private fun save(vararg channels: LiveChannel, at: Long = 1_000L) =
        PlaylistSnapshot(channels.toList(), 0, at).also { cache.write(src, it, CacheMeta(1, "List", "list.m3u", 500L)) }

    /** Channels without saved headers are stored exactly as the format before headers did. */
    private fun makeOldFormat() = RandomAccessFile(File(tmp.root, "${src.id}.bin"), "rw").use { it.seek(4); it.writeInt(2) }

    @Test fun aNotModifiedAnswerMovesTheRowsTime() {
        val snap = save(channel(1), channel(2))
        assertEquals(1_000L, cache.info(src)!!.updatedAt)
        cache.writeValidators(src, StoredValidators(CacheValidators("\"a\"", null), 9_000L, cache.fingerprintOf(snap)))
        assertEquals(9_000L, cache.info(src)!!.updatedAt)
        assertEquals(2, cache.info(src)!!.count)
    }

    @Test fun aCheckOfAnotherCopyDoesNotCount() {
        save(channel(1), channel(2))
        cache.writeValidators(src, StoredValidators(CacheValidators("\"a\"", null), 9_000L, Fingerprint(3, "0".repeat(64))))
        assertEquals(1_000L, cache.info(src)!!.updatedAt)
        cache.writeValidators(src, StoredValidators(CacheValidators("\"a\"", null), 200L, Fingerprint(2, "0".repeat(64))))
        assertEquals("never older than the download", 1_000L, cache.info(src)!!.updatedAt)
    }

    @Test fun onlyAnOldFileWithChannelsThatNeedHeadersAsksForANewImport() {
        save(channel(1), channel(2, needs = true))
        assertFalse("saved by this version: the file itself had nothing usable", cache.info(src)!!.lacksHeaders)
        makeOldFormat()
        assertTrue(cache.info(src)!!.lacksHeaders)
        save(channel(1), channel(2))
        makeOldFormat()
        assertFalse("no channel needs any", cache.info(src)!!.lacksHeaders)
    }

    @Test fun lookingNeverDeletesASavedPlaylist() {
        save(channel(1, needs = true))
        makeOldFormat()
        val other = src.copy(url = "https://two.example/list.m3u")
        assertNull(cache.peek(other))
        assertFalse(cache.info(other)!!.lacksHeaders)
        assertEquals(1, cache.read(src)!!.channels.size)
    }

    @Test fun noInfoWithoutACopy() = assertNull(cache.info(src))

    @Test fun aChannelsHeadersAreFoundByItsAddress() {
        val headers = StreamRequestHeaders.of("Agent/1", "https://one.example/", null)
        save(channel(1), channel(2, needs = true, headers = headers))
        fun find(url: String) = ChannelHeaders.find(url, sequenceOf(null, cache.peek(src)))
        assertEquals(headers, find("https://one.example/2.m3u8"))
        assertNull("the channel is there but has none", find("https://one.example/1.m3u8"))
        assertNull("the playlist was removed", find("https://one.example/3.m3u8"))
    }

    @Test fun playlistsAreReadOnlyUntilTheChannelTurnsUp() {
        val headers = StreamRequestHeaders.of("Agent/1", null, null)
        var read = 0
        val saved = generateSequence(0) { it + 1 }.take(3).map { read++; PlaylistSnapshot(listOf(channel(it, needs = true, headers = headers)), 0, 1L) }
        assertEquals(headers, ChannelHeaders.find("https://one.example/1.m3u8", saved))
        assertEquals(2, read)
    }
}
