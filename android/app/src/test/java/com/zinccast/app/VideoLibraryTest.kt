package com.zinccast.app

import com.zinccast.app.core.VideoFolder
import com.zinccast.app.core.VideoLibrary
import com.zinccast.app.core.VideoSort
import com.zinccast.app.model.LocalVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoLibraryTest {

    private fun video(
        id: Long,
        title: String,
        folder: String = "Camera",
        dateModifiedSec: Long = 100L,
        sizeBytes: Long = 1_000L,
        durationMs: Long = 10_000L,
        width: Int = 1920,
        height: Int = 1080,
        bucketId: String = "",
    ) = LocalVideo(
        id = id,
        uri = "content://media/external/video/media/$id",
        title = title,
        durationMs = durationMs,
        sizeBytes = sizeBytes,
        mime = "video/mp4",
        folder = folder,
        dateModifiedSec = dateModifiedSec,
        width = width,
        height = height,
        bucketId = bucketId,
    )

    @Test
    fun normalize_foldsAccentsAndCollapsesWhitespace() {
        assertEquals("cafe deja", VideoLibrary.normalize("Café  Déjà"))
        assertEquals("hello world", VideoLibrary.normalize("  Hello \t  WORLD \n "))
        assertEquals("", VideoLibrary.normalize("   "))
    }

    @Test
    fun matches_titleOnlyTokenOrderIndependentAndBlankQuery() {
        val normTitle = VideoLibrary.normalize("Vacation_Café_2026")

        assertTrue(VideoLibrary.matches(normTitle, ""))
        assertTrue(VideoLibrary.matches(normTitle, "   "))
        assertTrue(VideoLibrary.matches(normTitle, "vacation cafe"))
        assertTrue(VideoLibrary.matches(normTitle, "2026 cafe vacation"))
        assertFalse(VideoLibrary.matches(normTitle, "vacation movies"))
    }

    @Test
    fun sort_ordersEachModeAndBreaksTiesByIdDesc() {
        val a = video(id = 1, title = "b_clip", dateModifiedSec = 200, sizeBytes = 500, durationMs = 3_000)
        val b = video(id = 2, title = "À_clip", dateModifiedSec = 200, sizeBytes = 500, durationMs = 3_000)
        val c = video(id = 3, title = "c_clip", dateModifiedSec = 300, sizeBytes = 900, durationMs = 5_000)
        val d = video(id = 4, title = "a_clip", dateModifiedSec = 100, sizeBytes = 100, durationMs = 1_000)

        assertEquals(
            listOf(3L, 2L, 1L, 4L),
            VideoLibrary.sort(listOf(a, b, c, d), VideoSort.RECENT).map { it.id },
        )
        // "À_clip" (id=2) and "a_clip" (id=4) both normalize to "a_clip"; tie broken by id desc -> 4 before 2
        assertEquals(
            listOf(4L, 2L, 1L, 3L),
            VideoLibrary.sort(listOf(a, b, c, d), VideoSort.NAME).map { it.id },
        )
        assertEquals(
            listOf(3L, 2L, 1L, 4L),
            VideoLibrary.sort(listOf(a, b, c, d), VideoSort.SIZE).map { it.id },
        )
        assertEquals(
            listOf(3L, 2L, 1L, 4L),
            VideoLibrary.sort(listOf(a, b, c, d), VideoSort.DURATION).map { it.id },
        )
    }

    @Test
    fun folders_groupsCountsAlphabeticalWithAccentsAndOtherLast() {
        val items = listOf(
            video(1, "v1", folder = ""),
            video(2, "v2", folder = "  "),
            video(3, "v3", folder = "Downloads"),
            video(4, "v4", folder = "Àlbum"),
            video(5, "v5", folder = "Downloads"),
            video(6, "v6", folder = "Movies"),
        )
        assertEquals(
            listOf(
                VideoFolder("Àlbum", "Àlbum", 1),
                VideoFolder("Downloads", "Downloads", 2),
                VideoFolder("Movies", "Movies", 1),
                VideoFolder(VideoLibrary.NO_FOLDER_KEY, VideoLibrary.OTHER_FOLDER, 2),
            ),
            VideoLibrary.folders(items),
        )
    }

    @Test
    fun folders_keepsSameNamedFoldersWithDifferentBucketIdsSeparate() {
        val items = listOf(
            video(1, "v1", folder = "Camera", bucketId = "1"),
            video(2, "v2", folder = "Camera", bucketId = "2"),
            video(3, "v3", folder = "Camera", bucketId = "1"),
        )
        assertEquals(
            listOf(
                VideoFolder("1", "Camera", 2),
                VideoFolder("2", "Camera", 1),
            ),
            VideoLibrary.folders(items),
        )
    }

    @Test
    fun folders_separatesRealOtherFolderFromNoFolderAndPlacesNoFolderLast() {
        val items = listOf(
            video(1, "v1", folder = "", bucketId = ""),
            video(2, "v2", folder = "Other", bucketId = "9"),
            video(3, "v3", folder = "Zebra", bucketId = "10"),
            video(4, "v4", folder = "Downloads", bucketId = "3"),
        )
        assertEquals(
            listOf(
                VideoFolder("3", "Downloads", 1),
                VideoFolder("9", "Other", 1),
                VideoFolder("10", "Zebra", 1),
                VideoFolder(VideoLibrary.NO_FOLDER_KEY, VideoLibrary.OTHER_FOLDER, 1),
            ),
            VideoLibrary.folders(items),
        )
    }

    @Test
    fun folders_blankBucketIdUsesTrimmedNameAsKey() {
        val v = video(1, "v1", folder = "  Trips  ", bucketId = "   ")
        assertEquals("Trips", VideoLibrary.folderKeyOf(v))
        assertEquals(listOf(VideoFolder("Trips", "Trips", 1)), VideoLibrary.folders(listOf(v)))
    }

    @Test
    fun apply_matchesSortForEveryVideoSort() {
        val items = listOf(
            video(1, "b_clip", dateModifiedSec = 200, sizeBytes = 500, durationMs = 3_000),
            video(2, "À_clip", dateModifiedSec = 200, sizeBytes = 500, durationMs = 3_000),
            video(3, "c_clip", dateModifiedSec = 300, sizeBytes = 900, durationMs = 5_000),
            video(4, "a_clip", dateModifiedSec = 100, sizeBytes = 100, durationMs = 1_000),
        )
        for (s in VideoSort.entries) {
            assertEquals(VideoLibrary.sort(items, s), VideoLibrary.apply(items, "", null, s))
        }
    }

    @Test
    fun apply_accentCaseMultiWordAndTitleOnlySearch() {
        val items = listOf(
            video(1, "Café trip", folder = "Camera", bucketId = "1"),
            video(2, "Sunset Beach", folder = "Camera", bucketId = "1"),
            video(3, "Café morning", folder = "Trips", bucketId = "2"),
        )

        // NAME order: "cafe morning" < "cafe trip".
        assertEquals(listOf(3L, 1L), VideoLibrary.apply(items, query = "CAFE", folder = null, sort = VideoSort.NAME).map { it.id })
        assertEquals(listOf(1L), VideoLibrary.apply(items, query = "trip cafe", folder = null, sort = VideoSort.RECENT).map { it.id })
        assertEquals(listOf(1L), VideoLibrary.apply(items, query = "cafe trip", folder = null, sort = VideoSort.RECENT).map { it.id })
        assertTrue(VideoLibrary.apply(items, query = "camera", folder = null, sort = VideoSort.RECENT).isEmpty())
    }

    @Test
    fun apply_combinesFolderKeyFilterQuerySortAndUnknownFolderReturnsEmpty() {
        val items = listOf(
            video(1, "Sunset Beach", folder = "Trips", bucketId = "trips-1", sizeBytes = 100),
            video(2, "Sunset Café", folder = "Trips", bucketId = "trips-1", sizeBytes = 500),
            video(3, "Sunset Home", folder = "Trips", bucketId = "trips-2", sizeBytes = 900),
            video(4, "Mountain", folder = "Trips", bucketId = "trips-1", sizeBytes = 700),
        )

        val res = VideoLibrary.apply(items, query = "sunset", folder = "trips-1", sort = VideoSort.SIZE)
        assertEquals(listOf(2L, 1L), res.map { it.id })

        val unknown = VideoLibrary.apply(items, query = "", folder = "NonExistent", sort = VideoSort.RECENT)
        assertTrue(unknown.isEmpty())
    }

    @Test
    fun countText_formatsAllCases() {
        assertEquals("", VideoLibrary.countText(0, 0))
        assertEquals("1 video", VideoLibrary.countText(1, 1))
        assertEquals("5 videos", VideoLibrary.countText(5, 5))
        assertEquals("2 of 5 videos", VideoLibrary.countText(2, 5))
        assertEquals("0 of 5 videos", VideoLibrary.countText(0, 5))
    }

    @Test
    fun resolutionBadge_mapsShortSideThresholds() {
        assertEquals("4K", VideoLibrary.resolutionBadge(3840, 2160))
        assertEquals("4K", VideoLibrary.resolutionBadge(2160, 3840))
        assertEquals("1080p", VideoLibrary.resolutionBadge(1920, 1080))
        assertEquals("720p", VideoLibrary.resolutionBadge(1280, 720))
        assertNull(VideoLibrary.resolutionBadge(640, 480))
        assertNull(VideoLibrary.resolutionBadge(0, 0))
    }

    @Test
    fun sortFromName_handlesValidNullAndUnknown() {
        assertEquals(VideoSort.RECENT, VideoLibrary.sortFromName("RECENT"))
        assertEquals(VideoSort.NAME, VideoLibrary.sortFromName("NAME"))
        assertEquals(VideoSort.SIZE, VideoLibrary.sortFromName("SIZE"))
        assertEquals(VideoSort.DURATION, VideoLibrary.sortFromName("DURATION"))
        assertEquals(VideoSort.RECENT, VideoLibrary.sortFromName(null))
        assertEquals(VideoSort.RECENT, VideoLibrary.sortFromName("BOGUS"))
    }

    /** DL-13: changes arriving < 500 ms apart can't postpone the rescan past 3 s from the first. */
    @Test fun rescanDebounceHasAMaximumWait() {
        val max = VideoLibrary.RESCAN_MAX_WAIT_MS
        assertEquals(500L, VideoLibrary.rescanDelay(now = 1_000, burstStart = 1_000, debounceMs = 500, maxWaitMs = max))
        assertEquals(500L, VideoLibrary.rescanDelay(now = 3_000, burstStart = 1_000, debounceMs = 500, maxWaitMs = max))
        assertEquals(200L, VideoLibrary.rescanDelay(now = 3_800, burstStart = 1_000, debounceMs = 500, maxWaitMs = max))
        assertEquals(0L, VideoLibrary.rescanDelay(now = 9_000, burstStart = 1_000, debounceMs = 500, maxWaitMs = max))
        // Changes every 400 ms from t = 400 (each would postpone a plain 500 ms debounce): the
        // first rescan runs 3 s after the first change, then a new burst starts.
        val fired = ArrayList<Long>()
        var due = -1L; var burstStart = 0L
        for (t in 400L..8_000L step 400L) {
            if (due in 0..t) { fired += due; due = -1L }   // the pending rescan ran
            if (due < 0) burstStart = t                     // no rescan pending: a new burst
            due = t + VideoLibrary.rescanDelay(t, burstStart, 500, max)
        }
        assertEquals(listOf(3_400L, 6_600L), fired)
    }
}
