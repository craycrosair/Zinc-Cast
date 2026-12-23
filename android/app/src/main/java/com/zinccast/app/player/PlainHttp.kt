package com.zinccast.app.player

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket
import java.net.URI
import java.util.TreeMap

/**
 * A small HTTP/1.1 client for unencrypted (`http://`) streams, used by the phone player only
 * ([StreamHttp]). The owner allowed these streams in the player on 2026-12-23.
 *
 * Why not Android's own client: the app's network security config refuses all unencrypted traffic,
 * and allowing it there would open the Browser and everything else too. That config stays as it is;
 * this class is the only way around it, and nothing outside `player/` uses it.
 *
 * It does one GET per connection: no cookies, no stored state, no credentials, no redirects (the
 * caller decides about those). The answer is untrusted: its head is bounded, and sizes are checked.
 */
object PlainHttp {

    private const val MAX_HEAD_BYTES = 64 * 1024
    private const val MAX_CHUNK_LINE = 1_024

    /** The stream points at a device in the person's own network that they didn't pick. */
    class LocalAddressException : IOException("the stream points at a device on the local network")

    class Response(
        val status: Int,
        val message: String,
        /** Looked up without regard to upper and lower case. */
        val headers: Map<String, List<String>>,
        /** Bytes of [body], or -1 when the server didn't say. */
        val length: Long,
        val body: InputStream,
        private val socket: Socket,
    ) : Closeable {
        fun header(name: String): String? = headers[name]?.firstOrNull()
        override fun close() { runCatching { socket.close() } }
    }

    /**
     * Sends a GET for [url] and reads the answer's head. [allow] decides about the server's address
     * before anything is sent. [opened] gets the socket at once, so that another thread can close it.
     */
    fun get(
        url: String,
        headers: Map<String, String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        allow: (InetAddress) -> Boolean = { true },
        opened: (Socket) -> Unit = {},
    ): Response {
        val target = Target.parse(url)
        val addresses = InetAddress.getAllByName(target.host).filter(allow)
        if (addresses.isEmpty()) throw LocalAddressException()
        val socket = connect(addresses, target.port, connectTimeoutMs, opened)
        try {
            socket.soTimeout = readTimeoutMs
            socket.tcpNoDelay = true
            socket.getOutputStream().apply { write(requestHead(target, headers)); flush() }
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            while (true) {
                val head = readHead(input)
                if (head.status in 100..199) continue // "wait, there is more"
                val chunked = head.headers["transfer-encoding"].orEmpty().any { it.contains("chunked", ignoreCase = true) }
                val length = when {
                    head.status == 204 || head.status == 304 -> 0L
                    chunked -> -1L
                    else -> head.headers["content-length"]?.firstOrNull()?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: -1L
                }
                val body = when {
                    chunked -> ChunkedStream(input)
                    length >= 0 -> FixedStream(input, length)
                    else -> input // until the server hangs up
                }
                return Response(head.status, head.message, head.headers, length, body, socket)
            }
        } catch (e: Throwable) {
            runCatching { socket.close() }
            throw e
        }
    }

    private fun connect(addresses: List<InetAddress>, port: Int, timeoutMs: Int, opened: (Socket) -> Unit): Socket {
        var last: IOException? = null
        for (a in addresses.take(3)) {
            val s = Socket()
            opened(s)
            try {
                s.connect(InetSocketAddress(a, port), timeoutMs)
                return s
            } catch (e: IOException) {
                last = e
                runCatching { s.close() }
            }
        }
        throw last ?: IOException("no address to connect to")
    }

    /** Where to connect and what to ask for. */
    internal data class Target(val host: String, val port: Int, val path: String) {
        /** `Host:` value; the default port is left out. */
        val authority: String get() = (if (':' in host) "[$host]" else host) + (if (port == 80) "" else ":$port")

        companion object {
            fun parse(url: String): Target {
                val clean = encode(url.trim().substringBefore('#'))
                if (!clean.startsWith("http://", ignoreCase = true)) throw ProtocolException("not an http link")
                val rest = clean.substring(7)
                val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
                val uri = runCatching { URI("http://" + rest.substring(0, end)) }.getOrNull()
                val host = uri?.host?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() }
                    // Names java.net.URI won't take (an underscore) still resolve.
                    ?: rest.substring(0, end).substringAfterLast('@').substringBefore(':')
                        .takeIf { h -> h.isNotEmpty() && h.all { it.isLetterOrDigit() || it in "-._" } }
                    ?: throw ProtocolException("no server name in the link")
                val port = (uri?.port?.takeIf { it != -1 }
                    ?: rest.substring(0, end).substringAfterLast(']').substringAfterLast('@').substringAfter(':', "").toIntOrNull()
                    ?: 80).takeIf { it in 1..65_535 } ?: throw ProtocolException("bad port in the link")
                val path = rest.substring(end).let { if (it.startsWith("/")) it else "/$it" }
                return Target(host, port, path)
            }

            /** Percent-encodes what may not stand in a request line; everything else stays as listed. */
            private fun encode(s: String): String {
                if (s.all { it in '!'..'~' }) return s
                val out = StringBuilder()
                for (b in s.toByteArray(Charsets.UTF_8)) {
                    val c = b.toInt() and 0xFF
                    if (c in 0x21..0x7E) out.append(c.toChar()) else out.append('%').append("%02X".format(c))
                }
                return out.toString()
            }
        }
    }

    private fun requestHead(target: Target, headers: Map<String, String>): ByteArray {
        val out = StringBuilder("GET ${target.path} HTTP/1.1\r\nHost: ${target.authority}\r\n")
        for ((name, value) in headers) {
            // A line break would start another header (or another request).
            if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '-' } || value.any { it < ' ' || it == '\u007F' }) continue
            out.append(name).append(": ").append(value).append("\r\n")
        }
        return out.append("Accept-Encoding: identity\r\nConnection: close\r\n\r\n").toString().toByteArray(Charsets.ISO_8859_1)
    }

    private class Head(val status: Int, val message: String, val headers: Map<String, List<String>>)

    private fun readHead(input: InputStream): Head {
        var left = MAX_HEAD_BYTES
        fun line(): String {
            val s = readLine(input, left)
            left -= s.length + 1
            return s
        }
        // "HTTP/1.1 200 OK", or "ICY 200 OK" from older radio and TV servers.
        val first = line().split(' ', limit = 3)
        val status = first.getOrNull(1)?.toIntOrNull()?.takeIf { it in 100..599 }
        if (status == null || !(first[0].startsWith("HTTP/") || first[0] == "ICY")) throw ProtocolException("the server doesn't speak http")
        val headers = TreeMap<String, MutableList<String>>(String.CASE_INSENSITIVE_ORDER)
        while (true) {
            val l = line()
            if (l.isEmpty()) break
            val colon = l.indexOf(':')
            if (colon > 0) headers.getOrPut(l.substring(0, colon).trim()) { ArrayList(1) } += l.substring(colon + 1).trim()
        }
        return Head(status, first.getOrNull(2).orEmpty(), headers)
    }

    private fun readLine(input: InputStream, max: Int): String {
        val out = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw EOFException("the server hung up")
            if (c == '\n'.code) break
            if (out.length >= max) throw ProtocolException("the server's answer is too long")
            out.append(c.toChar())
        }
        if (out.endsWith('\r')) out.setLength(out.length - 1)
        return out.toString()
    }

    /** Exactly [left] bytes; an earlier end is an error, or a cut-off file would look complete. */
    private class FixedStream(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left == 0L) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException("the connection was cut off")
            left -= n
            return n
        }
    }

    private class ChunkedStream(private val input: InputStream) : InputStream() {
        private var left = 0L
        private var first = true
        private var done = false

        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left == 0L && !done) nextChunk()
            if (done) return -1
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException("the connection was cut off")
            left -= n
            return n
        }

        private fun nextChunk() {
            if (!first && readLine(input, MAX_CHUNK_LINE).isNotEmpty()) throw ProtocolException("bad chunk")
            first = false
            left = readLine(input, MAX_CHUNK_LINE).substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 }
                ?: throw ProtocolException("bad chunk size")
            done = left == 0L // trailing headers don't matter: the connection ends here
        }
    }

    /** An address in the person's own network or on the phone itself. */
    fun isLocal(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress) return true
        val b = a.address
        return when (a) {
            is Inet4Address -> (b[0].toInt() and 0xFF) == 100 && (b[1].toInt() and 0xC0) == 64 // carrier NAT, 100.64/10
            is Inet6Address -> (b[0].toInt() and 0xFE) == 0xFC // fc00::/7
            else -> false
        }
    }
}
