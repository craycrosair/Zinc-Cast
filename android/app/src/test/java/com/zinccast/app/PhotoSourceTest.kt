package com.zinccast.app

import com.zinccast.app.core.PhotoSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Photos that still have to be downloaded are fetched before the one decode turn is taken (DL-25). */
class PhotoSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A server that never answers: reads wait until the stream is closed. */
    private class Stuck : InputStream() {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override fun read(): Int { reading.countDown(); closed.await(); throw IOException("closed") }
        override fun read(b: ByteArray, off: Int, len: Int) = read()
        override fun close() = closed.countDown()
    }

    @Test fun onlyPhotosOnThisPhoneAreReadInPlace() {
        for (here in listOf(
            "content://media/external/images/media/12",
            "content://media/picker/0/com.android.providers.media.photopicker/media/12",
            "content://media/picker_get_content/0/com.android.providers.media.photopicker/media/12",
            "file:///data/user/0/com.zinccast.app/cache/cast/cast-1.jpg",
        )) assertTrue(here, PhotoSource.isOnDevice(here))
        for (away in listOf(
            "content://media/picker/0/com.google.android.apps.photos.cloudpicker/media/12",
            "content://com.google.android.apps.photos.contentprovider/0/1/photo",
            "content://com.example.files/document/1",
        )) assertFalse(away, PhotoSource.isOnDevice(away))
    }

    @Test fun fetchCopiesEverything() = runBlocking {
        val bytes = ByteArray(200_000) { (it * 31).toByte() }
        val file = tmp.newFile()
        assertTrue(PhotoSource.fetch(file, onCancel = {}) { bytes.inputStream() })
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun whatCannotBeFetchedIsSaidSo() = runBlocking {
        assertFalse("no stream", PhotoSource.fetch(tmp.newFile(), onCancel = {}) { null })
        assertFalse("no access", PhotoSource.fetch(tmp.newFile(), onCancel = {}) { throw SecurityException() })
        assertFalse("too large", PhotoSource.fetch(tmp.newFile(), onCancel = {}, maxBytes = 1_000) { ByteArray(1_001).inputStream() })
        assertTrue("just fits", PhotoSource.fetch(tmp.newFile(), onCancel = {}, maxBytes = 1_000) { ByteArray(1_000).inputStream() })
    }

    @Test(timeout = 20_000) fun swipingAwayEndsAStuckDownload() = runBlocking {
        val stuck = Stuck()
        val cancels = AtomicInteger()
        val load = launch(Dispatchers.Default) { PhotoSource.fetch(tmp.newFile(), onCancel = { cancels.incrementAndGet() }) { stuck } }
        assertTrue(stuck.reading.await(10, TimeUnit.SECONDS))
        withTimeout(5_000) { load.cancelAndJoin() }
        assertEquals(1, cancels.get())
        assertEquals(0L, stuck.closed.count)
    }
}
