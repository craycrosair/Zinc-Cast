package com.zinccast.app

import com.zinccast.app.core.PhotoLibrary
import com.zinccast.app.core.PhotoMedia
import com.zinccast.app.core.PhotoMeta
import com.zinccast.app.core.SlideInterval
import com.zinccast.app.core.Transform
import com.zinccast.app.core.queue.QueueKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoLibraryTest {

    @Test
    fun transform_mapsAllEightExifOrientationsAndFallsBackToIdentity() {
        assertEquals(Transform(0, flipH = false, flipV = false), PhotoLibrary.transform(1))
        assertEquals(Transform(0, flipH = true, flipV = false), PhotoLibrary.transform(2))
        assertEquals(Transform(180, flipH = false, flipV = false), PhotoLibrary.transform(3))
        assertEquals(Transform(0, flipH = false, flipV = true), PhotoLibrary.transform(4))
        assertEquals(Transform(90, flipH = true, flipV = false), PhotoLibrary.transform(5))
        assertEquals(Transform(90, flipH = false, flipV = false), PhotoLibrary.transform(6))
        assertEquals(Transform(270, flipH = true, flipV = false), PhotoLibrary.transform(7))
        assertEquals(Transform(270, flipH = false, flipV = false), PhotoLibrary.transform(8))

        assertEquals(Transform(0, flipH = false, flipV = false), PhotoLibrary.transform(0))
        assertEquals(Transform(0, flipH = false, flipV = false), PhotoLibrary.transform(-1))
        assertEquals(Transform(0, flipH = false, flipV = false), PhotoLibrary.transform(9))
    }

    @Test
    fun orientedSize_swapsOnlyForOrientationsFiveThroughEight() {
        for (o in listOf(0, 1, 2, 3, 4, 9)) {
            assertEquals("orientation=$o", 4032 to 3024, PhotoLibrary.orientedSize(4032, 3024, o))
        }
        for (o in listOf(5, 6, 7, 8)) {
            assertEquals("orientation=$o", 3024 to 4032, PhotoLibrary.orientedSize(4032, 3024, o))
        }
        assertEquals(0 to 100, PhotoLibrary.orientedSize(-5, 100, 1))
        assertEquals(100 to 0, PhotoLibrary.orientedSize(-5, 100, 6))
    }

    @Test
    fun sampleSizeFor_handlesFitStyleSamplingExtremeRatiosTinyAndZeroEdgeCases() {
        // Exact match, within 2x box, and 4x box
        assertEquals(1, PhotoLibrary.sampleSizeFor(1000, 800, 1000, 800))
        assertEquals(1, PhotoLibrary.sampleSizeFor(2000, 1600, 1000, 800))
        assertEquals(2, PhotoLibrary.sampleSizeFor(4000, 3200, 1000, 800))

        // Tiny images never go below 1
        assertEquals(1, PhotoLibrary.sampleSizeFor(400, 300, 1000, 800))
        assertEquals(1, PhotoLibrary.sampleSizeFor(200, 100, 1080, 1920))

        // Extreme aspect ratio panorama 30000x900 in 1080x1920 box:
        // long side <= 2 * 1920 (3840) and short side <= 2 * 1080 (2160) -> sampleSize = 8 (3750x112)
        assertEquals(8, PhotoLibrary.sampleSizeFor(30000, 900, 1080, 1920))
        assertEquals(8, PhotoLibrary.sampleSizeFor(900, 30000, 1080, 1920))

        // Wide panorama 16000x4000 in 1080x1920 box -> sampleSize = 8 (2000x500)
        assertEquals(8, PhotoLibrary.sampleSizeFor(16000, 4000, 1080, 1920))

        // 50 MP 8192x6144 in 1080x1920 box -> sampleSize = 4 (2048x1536)
        assertEquals(4, PhotoLibrary.sampleSizeFor(8192, 6144, 1080, 1920))

        // Small thumbnail box
        assertEquals(32, PhotoLibrary.sampleSizeFor(12000, 9000, 300, 300))

        // Zero and negative sizes fall back to 1
        assertEquals(1, PhotoLibrary.sampleSizeFor(0, 1000, 200, 200))
        assertEquals(1, PhotoLibrary.sampleSizeFor(1000, 0, 200, 200))
        assertEquals(1, PhotoLibrary.sampleSizeFor(1000, 1000, 0, 200))
        assertEquals(1, PhotoLibrary.sampleSizeFor(1000, 1000, 200, 0))
        assertEquals(1, PhotoLibrary.sampleSizeFor(-10, 1000, 200, 200))
    }

    @Test
    fun sampleSizeFor_enforcesViewerAndThumbnailPixelBudgets() {
        // 50 MP (8192x6144 = 50.3 MP) in a huge 10000x10000 box: box allows 1, 16 MP cap forces 2
        val viewerSample = PhotoLibrary.sampleSizeFor(
            8192,
            6144,
            10000,
            10000,
            PhotoLibrary.MAX_DECODE_PIXELS,
        )
        assertEquals(2, viewerSample)
        assertTrue((8192 / viewerSample) * (6144 / viewerSample) <= PhotoLibrary.MAX_DECODE_PIXELS)

        // 16000x4000 (64 MP) in a 4000x4000 box: viewer budget (16 MP) needs 2, thumb budget (1 MP) needs 8
        assertEquals(2, PhotoLibrary.sampleSizeFor(16000, 4000, 4000, 4000, PhotoLibrary.MAX_DECODE_PIXELS))
        val thumbSample = PhotoLibrary.sampleSizeFor(
            16000,
            4000,
            4000,
            4000,
            PhotoLibrary.MAX_THUMB_PIXELS,
        )
        assertEquals(8, thumbSample)
        assertTrue((16000 / thumbSample) * (4000 / thumbSample) <= PhotoLibrary.MAX_THUMB_PIXELS)
    }

    @Test
    fun fitSize_preservesAspectNeverUpscalesAndHandlesExtremeAndZeroSizes() {
        // Panorama 30000x900 in 1080x1920 box
        assertEquals(1080 to 32, PhotoLibrary.fitSize(30000, 900, 1080, 1920))
        assertEquals(58 to 1920, PhotoLibrary.fitSize(900, 30000, 1080, 1920))

        // 16000x4000 and 50 MP 8192x6144
        assertEquals(1080 to 270, PhotoLibrary.fitSize(16000, 4000, 1080, 1920))
        assertEquals(1080 to 810, PhotoLibrary.fitSize(8192, 6144, 1080, 1920))
        assertEquals(1440 to 1080, PhotoLibrary.fitSize(8192, 6144, 1920, 1080))

        // Tiny images never upscale
        assertEquals(200 to 100, PhotoLibrary.fitSize(200, 100, 1080, 1920))
        assertEquals(1080 to 1920, PhotoLibrary.fitSize(1080, 1920, 1080, 1920))

        // Ultra-thin image clamps secondary axis to >= 1
        assertEquals(1080 to 1, PhotoLibrary.fitSize(100000, 1, 1080, 1920))

        // Zero and negative sizes
        assertEquals(0 to 0, PhotoLibrary.fitSize(0, 1000, 1080, 1920))
        assertEquals(0 to 0, PhotoLibrary.fitSize(1000, 0, 1080, 1920))
        assertEquals(0 to 0, PhotoLibrary.fitSize(1000, 1000, 0, 1920))
        assertEquals(0 to 0, PhotoLibrary.fitSize(1000, 1000, 1080, -5))
    }

    @Test
    fun castTargetSize_preservesAspectForLandscapePortraitAndSmallerImages() {
        // Landscape
        assertEquals(1920 to 1440, PhotoLibrary.castTargetSize(4032, 3024))
        // Portrait
        assertEquals(1440 to 1920, PhotoLibrary.castTargetSize(3024, 4032))
        // Smaller than max edge (never upscale)
        assertEquals(1280 to 720, PhotoLibrary.castTargetSize(1280, 720))
        assertEquals(800 to 1200, PhotoLibrary.castTargetSize(800, 1200))
        // Square larger than max edge
        assertEquals(1920 to 1920, PhotoLibrary.castTargetSize(3000, 3000))
        // Custom maxEdge and degenerate sizes
        assertEquals(1000 to 500, PhotoLibrary.castTargetSize(2000, 1000, maxEdge = 1000))
        assertEquals(0 to 0, PhotoLibrary.castTargetSize(0, 1000))
        assertEquals(0 to 0, PhotoLibrary.castTargetSize(1000, -5))
    }

    @Test
    fun dedupe_preservesPickedOrderAndDropsExistingOrDuplicateUris() {
        val existing = setOf("content://photos/1", "content://photos/3")
        val picked = listOf(
            "content://photos/1",
            "content://photos/2",
            "content://photos/2",
            "content://photos/4",
            "content://photos/3",
            "content://photos/5",
            "content://photos/4",
        )
        assertEquals(
            listOf("content://photos/2", "content://photos/4", "content://photos/5"),
            PhotoLibrary.dedupe(existing, picked),
        )
        assertEquals(emptyList<String>(), PhotoLibrary.dedupe(existing, emptyList()))
    }

    @Test
    fun remaining_clampsBetweenZeroAndMaxPhotos() {
        assertEquals(PhotoLibrary.MAX_PHOTOS, PhotoLibrary.remaining(0))
        assertEquals(PhotoLibrary.MAX_PHOTOS, PhotoLibrary.remaining(-3))
        assertEquals(PhotoLibrary.MAX_PHOTOS - 120, PhotoLibrary.remaining(120))
        assertEquals(0, PhotoLibrary.remaining(PhotoLibrary.MAX_PHOTOS))
        assertEquals(0, PhotoLibrary.remaining(PhotoLibrary.MAX_PHOTOS + 50))
    }

    @Test
    fun maxPhotosForAndRemainingBySdk_enforceLegacyAndModernBudgets() {
        assertEquals(120, PhotoLibrary.maxPhotosFor(26))
        assertEquals(120, PhotoLibrary.maxPhotosFor(28))
        assertEquals(120, PhotoLibrary.maxPhotosFor(29))
        assertEquals(500, PhotoLibrary.maxPhotosFor(30))
        assertEquals(500, PhotoLibrary.maxPhotosFor(33))
        assertEquals(500, PhotoLibrary.maxPhotosFor(36))

        assertEquals(120, PhotoLibrary.remaining(-5, 29))
        assertEquals(120, PhotoLibrary.remaining(0, 29))
        assertEquals(20, PhotoLibrary.remaining(100, 29))
        assertEquals(0, PhotoLibrary.remaining(120, 29))
        assertEquals(0, PhotoLibrary.remaining(200, 29))

        assertEquals(500, PhotoLibrary.remaining(0, 30))
        assertEquals(380, PhotoLibrary.remaining(120, 30))
        assertEquals(0, PhotoLibrary.remaining(500, 30))
        assertEquals(0, PhotoLibrary.remaining(550, 30))
    }

    @Test
    fun formatSizeFormatDimensionsAndCaption_formatExpectedStrings() {
        assertEquals("0 B", PhotoLibrary.formatSize(0L))
        assertEquals("0 B", PhotoLibrary.formatSize(-10L))
        assertEquals("512 B", PhotoLibrary.formatSize(512L))
        assertEquals("500 KB", PhotoLibrary.formatSize(512_000L))
        assertEquals("2.4 MB", PhotoLibrary.formatSize(2_516_582L))
        assertEquals("1.5 GB", PhotoLibrary.formatSize((1.5 * 1024 * 1024 * 1024).toLong()))

        assertEquals("4032 × 3024", PhotoLibrary.formatDimensions(4032, 3024))
        assertEquals("", PhotoLibrary.formatDimensions(0, 3024))
        assertEquals("", PhotoLibrary.formatDimensions(4032, -1))

        val portraitRotated = PhotoMeta(
            name = "IMG_001.jpg",
            mime = "image/jpeg",
            sizeBytes = 2_516_582L,
            width = 4032,
            height = 3024,
            orientation = 6,
            dateTakenMs = 1_700_000_000_000L,
        )
        assertEquals("3024 × 4032 · 2.4 MB", PhotoLibrary.captionFor(portraitRotated))

        val onlySize = portraitRotated.copy(width = 0, height = 0)
        assertEquals("2.4 MB", PhotoLibrary.captionFor(onlySize))

        val emptyMeta = portraitRotated.copy(width = 0, height = 0, sizeBytes = 0L)
        assertEquals("", PhotoLibrary.captionFor(emptyMeta))
    }

    @Test
    fun slideIntervalFromName_resolvesAllValuesAndFallsBackToFiveSeconds() {
        assertEquals(SlideInterval.SEC_3, SlideInterval.fromName("SEC_3"))
        assertEquals(SlideInterval.SEC_5, SlideInterval.fromName("SEC_5"))
        assertEquals(SlideInterval.SEC_10, SlideInterval.fromName("SEC_10"))
        assertEquals(SlideInterval.SEC_20, SlideInterval.fromName("SEC_20"))
        assertEquals(SlideInterval.SEC_5, SlideInterval.fromName(null))
        assertEquals(SlideInterval.SEC_5, SlideInterval.fromName("UNKNOWN"))

        assertEquals(3, SlideInterval.SEC_3.seconds)
        assertEquals("3 s", SlideInterval.SEC_3.label)
        assertEquals(20_000L, SlideInterval.SEC_20.ms)
    }

    @Test
    fun nextIndexAndPrevIndex_handleBoundsWithAndWithoutLoop() {
        // Without loop
        assertEquals(1, PhotoLibrary.nextIndex(0, 3, loop = false))
        assertEquals(2, PhotoLibrary.nextIndex(1, 3, loop = false))
        assertNull(PhotoLibrary.nextIndex(2, 3, loop = false))

        assertNull(PhotoLibrary.prevIndex(0, 3, loop = false))
        assertEquals(0, PhotoLibrary.prevIndex(1, 3, loop = false))
        assertEquals(1, PhotoLibrary.prevIndex(2, 3, loop = false))

        // With loop
        assertEquals(1, PhotoLibrary.nextIndex(0, 3, loop = true))
        assertEquals(0, PhotoLibrary.nextIndex(2, 3, loop = true))
        assertEquals(2, PhotoLibrary.prevIndex(0, 3, loop = true))
        assertEquals(1, PhotoLibrary.prevIndex(2, 3, loop = true))

        // Single-item list
        assertNull(PhotoLibrary.nextIndex(0, 1, loop = false))
        assertNull(PhotoLibrary.prevIndex(0, 1, loop = false))
        assertEquals(0, PhotoLibrary.nextIndex(0, 1, loop = true))
        assertEquals(0, PhotoLibrary.prevIndex(0, 1, loop = true))

        // Empty and out-of-bounds
        assertNull(PhotoLibrary.nextIndex(0, 0, loop = false))
        assertNull(PhotoLibrary.nextIndex(0, 0, loop = true))
        assertNull(PhotoLibrary.prevIndex(0, 0, loop = true))
        assertNull(PhotoLibrary.nextIndex(-1, 3, loop = true))
        assertNull(PhotoLibrary.prevIndex(3, 3, loop = true))
    }

    @Test
    fun toQueueItem_populatesPhotosQueueFieldsWithPhotoFallbackTitle() {
        val meta = PhotoMeta(
            name = "  Sunset.jpg  ",
            mime = "image/jpeg",
            sizeBytes = 1_500_000L,
            width = 1920,
            height = 1080,
            orientation = 1,
            dateTakenMs = 1_700_000_000_000L,
        )
        val item = PhotoLibrary.toQueueItem("content://media/picker/0/10", meta)
        assertEquals(0L, item.entryId)
        assertEquals(QueueKind.PHOTOS, item.kind)
        assertEquals("content://media/picker/0/10", item.uri)
        assertEquals("Sunset.jpg", item.title)
        assertEquals("image/jpeg", item.mime)
        assertEquals(0L, item.durationMs)
        assertEquals(0L, item.mediaId)

        val unnamed = PhotoLibrary.toQueueItem(
            "content://media/picker/0/11",
            meta.copy(name = "   ", mime = "  "),
        )
        assertEquals("Photo", unnamed.title)
        assertNull(unnamed.mime)
    }

    @Test
    fun stalePhotoGrant_neverCoversSubtitleFoldersKeptByThePlayer() {
        val kept = "content://media/picker/0/com.android.providers.media.photopicker/media/1"
        val gone = "content://media/picker/0/com.android.providers.media.photopicker/media/2"
        val document = "content://com.android.providers.media.documents/document/image%3A7"
        val folder = "content://com.android.externalstorage.documents/tree/primary%3AMovies"
        assertFalse(PhotoMedia.isStalePhotoGrant(kept, setOf(kept)))
        assertTrue(PhotoMedia.isStalePhotoGrant(gone, setOf(kept)))
        assertTrue(PhotoMedia.isStalePhotoGrant(document, emptySet()))
        assertFalse(PhotoMedia.isStalePhotoGrant(folder, setOf(kept)))
        assertFalse(PhotoMedia.isStalePhotoGrant(folder, emptySet()))
    }
}
