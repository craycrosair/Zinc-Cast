package com.zinccast.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URI

/**
 * The player's web access. `https` goes through Android's own client as before, so certificates are
 * checked by the platform. `http` goes through [PlainHttp]. A link can move from one to the other by
 * a redirect, which neither client follows by itself, so that is decided here.
 */
@OptIn(UnstableApi::class)
class StreamHttpDataSource(
    private val secure: HttpDataSource,
    private val plain: HttpDataSource,
) : HttpDataSource {
    private var active: HttpDataSource? = null

    override fun open(dataSpec: DataSpec): Long {
        var spec = dataSpec
        var hops = 0
        while (true) {
            val source = if (isPlain(spec.uri.toString())) plain else secure
            active = source
            try {
                return source.open(spec)
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                val next = redirectTarget(source.uri?.toString() ?: spec.uri.toString(), e.responseCode, e.headerFields)
                if (next == null || ++hops > MAX_REDIRECTS) throw e
                source.close()
                spec = spec.withUri(Uri.parse(next))
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = checkNotNull(active).read(buffer, offset, length)
    override fun close() { active?.close() }
    override fun getUri(): Uri? = active?.uri
    override fun getResponseCode(): Int = active?.responseCode ?: -1
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders ?: emptyMap()
    override fun addTransferListener(listener: TransferListener) {
        secure.addTransferListener(listener)
        plain.addTransferListener(listener)
    }
    override fun setRequestProperty(name: String, value: String) {
        secure.setRequestProperty(name, value)
        plain.setRequestProperty(name, value)
    }
    override fun clearRequestProperty(name: String) {
        secure.clearRequestProperty(name)
        plain.clearRequestProperty(name)
    }
    override fun clearAllRequestProperties() {
        secure.clearAllRequestProperties()
        plain.clearAllRequestProperties()
    }

    companion object {
        const val MAX_REDIRECTS = 10

        fun isPlain(url: String) = url.trimStart().startsWith("http://", ignoreCase = true)

        /** The web link a redirect answer leads to, or null when it isn't one. */
        fun redirectTarget(from: String, status: Int, headers: Map<String, List<String>>): String? {
            if (status !in setOf(301, 302, 303, 307, 308)) return null
            // HttpURLConnection lists the status line under a null name.
            @Suppress("USELESS_CAST")
            val location = headers.entries.firstOrNull { (it.key as String?).equals("location", ignoreCase = true) }
                ?.value?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val to = resolve(from, location) ?: return null
            return to.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        }

        private fun resolve(from: String, location: String): String? {
            if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(location)) return location
            // java.net.URI refuses spaces and brackets, which real servers send.
            val safe = location.replace(" ", "%20").replace("|", "%7C").replace("[", "%5B").replace("]", "%5D")
            return runCatching { URI(from.replace(" ", "%20")).resolve(safe).toString() }.getOrNull()
        }
    }
}

/** What the person picked to play: only its own server may be a device in their network. */
class PickedStream {
    @Volatile private var host: String? = null
    @Volatile private var local: Boolean? = null

    fun set(url: String) {
        host = hostOf(url)
        local = null
    }

    /**
     * A link the person picked may be on their network (a TV server at home). A public stream that
     * sends the player on to a device in the home network may not: that would let a stranger's playlist
     * press buttons on the router.
     */
    fun allows(host: String, address: InetAddress): Boolean {
        if (!PlainHttp.isLocal(address)) return true
        val picked = this.host ?: return false
        if (host.equals(picked, ignoreCase = true)) return true
        return local ?: runCatching { InetAddress.getAllByName(picked).any(PlainHttp::isLocal) }.getOrDefault(false).also { local = it }
    }

    companion object {
        fun hostOf(url: String): String? = runCatching { PlainHttp.Target.parse("http://" + url.substringAfter("://")).host }.getOrNull()
    }
}

/** Media3's view of [PlainHttp]: ranges, response codes and transfer events. */
@OptIn(UnstableApi::class)
class PlainHttpDataSource(
    private val userAgent: String,
    private val picked: PickedStream,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {
    private val properties = LinkedHashMap<String, String>()
    private var spec: DataSpec? = null
    private var response: PlainHttp.Response? = null
    private var body: InputStream? = null
    @Volatile private var socket: Socket? = null
    private var opened = false
    /** Bytes still to hand out, or [C.LENGTH_UNSET]. */
    private var left = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        response = null
        transferInitializing(dataSpec)
        val r = try {
            val url = dataSpec.uri.toString()
            val host = PlainHttp.Target.parse(url).host
            PlainHttp.get(url, headersFor(dataSpec), connectTimeoutMs, readTimeoutMs, allow = { picked.allows(host, it) }, opened = { socket = it })
        } catch (e: IOException) {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
        response = r
        if (r.status !in 200..299) {
            // Asking for what lies right behind the end is how the end of a file is found.
            if (r.status == 416 && dataSpec.position == HttpUtil.getDocumentSize(r.header("Content-Range"))) {
                opened = true
                transferStarted(dataSpec)
                left = 0
                return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0
            }
            val cause = if (r.status == 416) DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) else null
            closeQuietly()
            throw HttpDataSource.InvalidResponseCodeException(r.status, r.message, cause, r.headers, dataSpec, ByteArray(0))
        }
        body = r.body
        // A server without ranges answers 200 from the start: skip to where we want to be.
        val skip = if (r.status == 200 && dataSpec.position != 0L) dataSpec.position else 0L
        left = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            r.length >= 0 -> r.length - skip
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        if (skip > 0) skipFully(skip, dataSpec)
        return left
    }

    private fun headersFor(dataSpec: DataSpec): Map<String, String> = LinkedHashMap<String, String>().apply {
        put("User-Agent", userAgent)
        put("Accept", "*/*")
        putAll(properties)
        putAll(dataSpec.httpRequestHeaders)
        HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)?.let { put("Range", it) }
    }

    private fun skipFully(bytes: Long, dataSpec: DataSpec) {
        val buffer = ByteArray(16 * 1024)
        var toSkip = bytes
        try {
            while (toSkip > 0) {
                val n = checkNotNull(body).read(buffer, 0, minOf(buffer.size.toLong(), toSkip).toInt())
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                if (n < 0) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                toSkip -= n
                bytesTransferred(n)
            }
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val want = if (left == C.LENGTH_UNSET.toLong()) length else minOf(left, length.toLong()).toInt()
        val n = try {
            checkNotNull(body).read(buffer, offset, want)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, checkNotNull(spec), HttpDataSource.HttpDataSourceException.TYPE_READ)
        }
        if (n < 0) return C.RESULT_END_OF_INPUT
        if (left != C.LENGTH_UNSET.toLong()) left -= n
        bytesTransferred(n)
        return n
    }

    override fun close() {
        closeQuietly()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun closeQuietly() {
        runCatching { socket?.close() }
        socket = null
        body = null
    }

    override fun getUri(): Uri? = spec?.uri
    override fun getResponseCode(): Int = response?.status ?: -1
    override fun getResponseHeaders(): Map<String, List<String>> = response?.headers ?: emptyMap()
    override fun setRequestProperty(name: String, value: String) { properties[name] = value }
    override fun clearRequestProperty(name: String) { properties.remove(name) }
    override fun clearAllRequestProperties() { properties.clear() }
}
