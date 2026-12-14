package com.zinccast.app.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * Live: user-managed playlists only (M3U/M3U8 links and imported files). Zinc Cast ships no channel sources.
 */
data class PlaylistSource(
    /** Stable id: cache file name and saved state. Never change an existing id. */
    val id: String,
    val title: String,
    val url: String,
)

/** A page inside the Live destination. */
sealed class LivePage {
    data object Root : LivePage()
    data object Add : LivePage()
    data class Channels(val playlistId: String) : LivePage()
}

/**
 * Live's own back stack: Root → Add or Root → Channels. Back pops one page; at Root not handled.
 */
class LiveNav {
    private val stack = ArrayDeque<LivePage>().apply { addLast(LivePage.Root) }

    val current: LivePage get() = stack.last()
    val depth: Int get() = stack.size
    val canGoBack: Boolean get() = stack.size > 1

    /** From any page: back to Root, then push Add (no duplicates). */
    fun openAdd(): LivePage {
        toRoot()
        stack.addLast(LivePage.Add)
        return current
    }

    /** From any page: back to Root, then push Channels(id). */
    fun openChannels(id: String): LivePage {
        toRoot()
        stack.addLast(LivePage.Channels(id))
        return current
    }

    /** Returns false at Root (nothing to pop). */
    fun back(): Boolean {
        if (!canGoBack) return false
        stack.removeLast()
        return true
    }

    fun toRoot() {
        while (canGoBack) stack.removeLast()
    }
}

/** One channel as the UI shows it. Strings are untrusted playlist text: plain text only. */
data class LiveChannel(
    val name: String,
    val streamUrl: String,
    val group: String?,
    val logoUrl: String?,
    val needsHeaders: Boolean,
    val tvgId: String? = null,
    /** Valid request headers the entry asked for (ADR-0002); null when none or none valid. */
    val requestHeaders: StreamRequestHeaders? = null,
)

/**
 * Request headers a playlist entry declared (`#EXTVLCOPT:http-user-agent/-referrer/-origin`).
 * Only these three names exist; header names never come from playlist text. Rust validates
 * first (ADR-0002); [of] re-checks with the same rules before a value is stored or sent, and
 * drops invalid values. Values are visible ASCII without CR/LF, so no header injection.
 */
class StreamRequestHeaders private constructor(
    val userAgent: String?,
    val referer: String?,
    val origin: String?,
) {
    /** Header name → value, for an HTTP client. */
    fun toMap(): Map<String, String> = buildMap {
        userAgent?.let { put(USER_AGENT, it) }
        referer?.let { put(REFERER, it) }
        origin?.let { put(ORIGIN, it) }
    }

    override fun equals(other: Any?): Boolean = other is StreamRequestHeaders &&
        userAgent == other.userAgent && referer == other.referer && origin == other.origin

    override fun hashCode(): Int = java.util.Objects.hash(userAgent, referer, origin)

    // Values can carry tokens: never printed.
    override fun toString(): String = "StreamRequestHeaders(${toMap().keys.joinToString()})"

    companion object {
        const val USER_AGENT = "User-Agent"
        const val REFERER = "Referer"
        const val ORIGIN = "Origin"
        const val MAX_VALUE_BYTES = 512

        /** Valid values only; null when none is left. */
        fun of(userAgent: String?, referer: String?, origin: String?): StreamRequestHeaders? {
            val h = StreamRequestHeaders(
                userAgent?.let(::cleanValue),
                referer?.let(::cleanReferer),
                origin?.let(::cleanOrigin),
            )
            return h.takeIf { it.userAgent != null || it.referer != null || it.origin != null }
        }

        /** From a header map (e.g. an Intent): only the three known names are read. */
        fun fromMap(map: Map<String, String>): StreamRequestHeaders? =
            of(map[USER_AGENT], map[REFERER], map[ORIGIN])

        /** Visible ASCII (0x20–0x7E), 1..512 bytes, no leading/trailing space (strict, as in Rust). */
        private fun cleanValue(v: String): String? {
            if (v.isEmpty() || v.length > MAX_VALUE_BYTES) return null
            if (v.startsWith(' ') || v.endsWith(' ')) return null
            return v.takeIf { s -> s.all { it in ' '..'~' } }
        }

        private fun webUri(raw: String): java.net.URI? {
            val v = cleanValue(raw) ?: return null
            val u = runCatching { java.net.URI(v) }.getOrNull() ?: return null
            val scheme = u.scheme?.lowercase(java.util.Locale.ROOT)
            if (scheme != "http" && scheme != "https") return null
            if (u.host.isNullOrEmpty() || u.rawUserInfo != null) return null
            return u
        }

        private fun cleanReferer(raw: String): String? = webUri(raw)?.let { raw }

        /** `scheme://host[:port]` only; rebuilt from the parsed parts. */
        private fun cleanOrigin(raw: String): String? {
            val u = webUri(raw) ?: return null
            val path = u.rawPath
            if (!(path.isNullOrEmpty() || path == "/") || u.rawQuery != null || u.rawFragment != null) return null
            val scheme = u.scheme.lowercase(java.util.Locale.ROOT)
            val host = u.host.lowercase(java.util.Locale.ROOT)
            val defaultPort = if (scheme == "https") 443 else 80
            val port = if (u.port < 0 || u.port == defaultPort) "" else ":${u.port}"
            return "$scheme://$host$port"
        }
    }
}

/** First 16 bytes of SHA-256(streamUrl as UTF-8), as two longs (big-endian). */
data class FavKey(val hi: Long, val lo: Long) : Comparable<FavKey> {
    override fun compareTo(other: FavKey): Int {
        val c = java.lang.Long.compareUnsigned(hi, other.hi)
        return if (c != 0) c else java.lang.Long.compareUnsigned(lo, other.lo)
    }
}

object FavoriteHash {
    private val sha256 = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
    }

    fun of(streamUrl: String): FavKey {
        val md = sha256.get()!!
        md.reset()
        val digest = md.digest(streamUrl.toByteArray(Charsets.UTF_8))
        return fromBytes(digest, 0)
    }

    fun toBytes(k: FavKey): ByteArray {
        val b = ByteArray(16)
        var h = k.hi
        for (i in 7 downTo 0) {
            b[i] = (h and 0xFF).toByte()
            h = h ushr 8
        }
        var l = k.lo
        for (i in 15 downTo 8) {
            b[i] = (l and 0xFF).toByte()
            l = l ushr 8
        }
        return b
    }

    fun fromBytes(b: ByteArray, off: Int = 0): FavKey {
        var h = 0L
        for (i in 0..7) {
            h = (h shl 8) or (b[off + i].toLong() and 0xFF)
        }
        var l = 0L
        for (i in 8..15) {
            l = (l shl 8) or (b[off + i].toLong() and 0xFF)
        }
        return FavKey(h, l)
    }

    fun hex(k: FavKey): String {
        val b = toBytes(k)
        val chars = CharArray(32)
        val hexDigits = "0123456789abcdef"
        for (i in 0 until 16) {
            val v = b[i].toInt() and 0xFF
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(chars)
    }
}

class PlaylistIndex private constructor(
    val channels: List<LiveChannel>,
    val groups: List<String>,      // distinct group names, ordered by channel count desc, then name
    val groupCounts: IntArray,     // parallel to groups
    private val groupStart: IntArray,
    private val groupIds: IntArray, // CSR: channel i -> groupIds[groupStart[i] until groupStart[i+1]]
    private val favKeys: LongArray,    // 2 longs per channel: FavoriteHash.of(streamUrl)
    val ungroupedCount: Int,           // channels whose group is null/blank after splitting
) {
    fun groupsOf(i: Int): IntArray = groupIds.copyOfRange(groupStart[i], groupStart[i + 1])

    fun favKey(i: Int): FavKey = FavKey(favKeys[i * 2], favKeys[i * 2 + 1])

    fun indexOf(channel: LiveChannel): Int {
        val n = channels.size
        for (i in 0 until n) {
            if (channels[i] === channel) return i
        }
        return -1
    }

    internal fun hasGroup(i: Int, groupIndex: Int): Boolean {
        val start = groupStart[i]
        val end = groupStart[i + 1]
        for (k in start until end) {
            if (groupIds[k] == groupIndex) return true
        }
        return false
    }

    internal fun isUngrouped(i: Int): Boolean = groupStart[i] == groupStart[i + 1]

    companion object {
        fun build(channels: List<LiveChannel>, isActive: () -> Boolean = { true }): PlaylistIndex {
            val n = channels.size
            val tempGroups = arrayOfNulls<List<String>>(n)
            val groupCountsMap = HashMap<String, Int>()
            var ungrouped = 0
            var totalGroupRefs = 0

            for (i in 0 until n) {
                if ((i and 1023) == 0 && !isActive()) {
                    throw CancellationException("PlaylistIndex.build cancelled")
                }
                val grps = extractGroups(channels[i].group)
                tempGroups[i] = grps
                if (grps.isEmpty()) {
                    ungrouped++
                } else {
                    totalGroupRefs += grps.size
                    for (g in grps) {
                        groupCountsMap[g] = (groupCountsMap[g] ?: 0) + 1
                    }
                }
            }

            val sortedGroups = groupCountsMap.entries.sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }
            )
            val groups = ArrayList<String>(sortedGroups.size)
            val groupCounts = IntArray(sortedGroups.size)
            val groupToId = HashMap<String, Int>(sortedGroups.size * 2)
            for (idx in sortedGroups.indices) {
                val entry = sortedGroups[idx]
                groups.add(entry.key)
                groupCounts[idx] = entry.value
                groupToId[entry.key] = idx
            }

            val groupStart = IntArray(n + 1)
            val groupIds = IntArray(totalGroupRefs)
            val favKeys = LongArray(n * 2)
            var curOffset = 0

            for (i in 0 until n) {
                if ((i and 1023) == 0 && !isActive()) {
                    throw CancellationException("PlaylistIndex.build cancelled")
                }
                groupStart[i] = curOffset
                val grps = tempGroups[i]!!
                for (g in grps) {
                    val gid = groupToId[g]
                    if (gid != null) {
                        groupIds[curOffset++] = gid
                    }
                }
                val key = FavoriteHash.of(channels[i].streamUrl)
                favKeys[i * 2] = key.hi
                favKeys[i * 2 + 1] = key.lo
            }
            groupStart[n] = curOffset

            return PlaylistIndex(
                channels = channels,
                groups = groups,
                groupCounts = groupCounts,
                groupStart = groupStart,
                groupIds = groupIds,
                favKeys = favKeys,
                ungroupedCount = ungrouped,
            )
        }

        private fun extractGroups(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            var start = 0
            val len = raw.length
            var list: ArrayList<String>? = null
            for (i in 0 until len) {
                if (raw[i] == ';') {
                    val part = raw.substring(start, i).trim()
                    if (part.isNotEmpty()) {
                        if (list == null) list = ArrayList(2)
                        if (!list.contains(part)) list.add(part)
                    }
                    start = i + 1
                }
            }
            if (start < len) {
                val part = raw.substring(start, len).trim()
                if (part.isNotEmpty()) {
                    if (list == null) list = ArrayList(2)
                    if (!list.contains(part)) list.add(part)
                }
            }
            return list ?: emptyList()
        }
    }
}

sealed class LiveChip {
    data object All : LiveChip()
    data object Favourites : LiveChip()
    data class Group(val name: String) : LiveChip()
    data object Uncategorised : LiveChip()
}

object LiveChips {
    /** All, Favourites (if favouriteCount > 0), top 12 groups, Uncategorised (only if ungroupedCount in 1 until channels.size). Empty list (no chip row) when fewer than 2 categories exist excluding All. */
    fun of(index: PlaylistIndex, favouriteCount: Int): List<LiveChip> {
        val topGroups = index.groups.take(12)
        val hasFavs = favouriteCount > 0
        val hasUncategorised = index.ungroupedCount in 1 until index.channels.size

        val categoryCount = (if (hasFavs) 1 else 0) + topGroups.size + (if (hasUncategorised) 1 else 0)
        if (categoryCount < 2) return emptyList()

        val chips = ArrayList<LiveChip>(1 + categoryCount)
        chips.add(LiveChip.All)
        if (hasFavs) chips.add(LiveChip.Favourites)
        for (g in topGroups) {
            chips.add(LiveChip.Group(g))
        }
        if (hasUncategorised) chips.add(LiveChip.Uncategorised)
        return chips
    }
}

object ChannelFilter {
    fun apply(
        index: PlaylistIndex,
        query: String,
        chip: LiveChip,
        favorites: Set<FavKey>,
        isActive: () -> Boolean = { true },
    ): List<LiveChannel> {
        val trimmed = query.trim()
        val hasQuery = trimmed.isNotEmpty()
        val groupIndex = if (chip is LiveChip.Group) index.groups.indexOf(chip.name) else -1
        val n = index.channels.size
        val result = ArrayList<LiveChannel>()

        for (i in 0 until n) {
            if ((i and 1023) == 0 && !isActive()) {
                throw CancellationException("ChannelFilter.apply cancelled")
            }
            val matchesChip = when (chip) {
                is LiveChip.All -> true
                is LiveChip.Favourites -> index.favKey(i) in favorites
                is LiveChip.Group -> if (groupIndex >= 0) index.hasGroup(i, groupIndex) else false
                is LiveChip.Uncategorised -> index.isUngrouped(i)
            }
            if (!matchesChip) continue

            val c = index.channels[i]
            if (hasQuery) {
                val matchesText = containsQuery(c.name, trimmed) ||
                    (c.group != null && containsQuery(c.group, trimmed))
                if (!matchesText) continue
            }
            result.add(c)
        }
        return result
    }

    private fun containsQuery(target: String, query: String): Boolean {
        val qLen = query.length
        val max = target.length - qLen
        for (i in 0..max) {
            if (target.regionMatches(i, query, 0, qLen, ignoreCase = true)) {
                return true
            }
        }
        return false
    }
}

class ChannelFilterRunner(
    private val scope: CoroutineScope,           // results are delivered on scope's dispatcher
    private val worker: CoroutineDispatcher,      // Dispatchers.Default in production
    private val debounceMs: Long = 150,
    private val filter: (PlaylistIndex, String, LiveChip, Set<FavKey>, () -> Boolean) -> List<LiveChannel> = ChannelFilter::apply,
    private val onError: (Throwable) -> Unit = {},
    private val onResult: (List<LiveChannel>) -> Unit,
) {
    constructor(
        scope: CoroutineScope,
        worker: CoroutineDispatcher,
        debounceMs: Long = 150,
        filter: (PlaylistIndex, String, LiveChip, Set<FavKey>, () -> Boolean) -> List<LiveChannel> = ChannelFilter::apply,
        onResult: (List<LiveChannel>) -> Unit,
    ) : this(scope, worker, debounceMs, filter, {}, onResult)

    private var job: Job? = null
    @Volatile private var latestSeq = 0L

    fun submit(index: PlaylistIndex, query: String, chip: LiveChip, favorites: Set<FavKey>) {
        job?.cancel()
        val submitSeq = ++latestSeq
        job = scope.launch {
            if (debounceMs > 0) delay(debounceMs)
            if (!isActive || submitSeq != latestSeq) return@launch
            val result = try {
                withContext(worker) {
                    filter(index, query, chip, favorites) { coroutineContext.isActive && submitSeq == latestSeq }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                onError(t)
                emptyList()
            }
            if (isActive && submitSeq == latestSeq) {
                onResult(result)
            }
        }
    }

    fun cancel() {
        latestSeq++
        job?.cancel()
        job = null
    }
}

enum class FavouritesState { NONE, PLAYABLE, NONE_PLAYABLE_UNAVAILABLE_ONLY, ALL_MISSING }

object FavouritesView {
    data class Counts(val playable: Int, val missing: Int, val unavailable: Int)

    /** playable = saved keys present in the index; missing = saved keys not present; unavailable = legacy unavailable entries. */
    fun counts(
        index: PlaylistIndex,
        saved: Set<FavKey>,
        unavailable: Int,
        isActive: () -> Boolean = { true },
    ): Counts {
        if (saved.isEmpty()) return Counts(0, 0, unavailable)
        val found = HashSet<FavKey>(saved.size)
        val n = index.channels.size
        for (i in 0 until n) {
            if ((i and 1023) == 0 && !isActive()) {
                throw CancellationException("FavouritesView.counts cancelled")
            }
            val key = index.favKey(i)
            if (key in saved) {
                found.add(key)
                if (found.size == saved.size) break
            }
        }
        val playable = found.size
        val missing = saved.size - playable
        return Counts(playable, missing, unavailable)
    }

    fun revert(set: MutableSet<FavKey>, key: FavKey, wasOn: Boolean): Boolean {
        return if (wasOn) set.add(key) else set.remove(key)
    }

    fun state(c: Counts): FavouritesState = when {
        c.playable > 0 -> FavouritesState.PLAYABLE
        c.unavailable > 0 -> FavouritesState.NONE_PLAYABLE_UNAVAILABLE_ONLY
        c.missing > 0 -> FavouritesState.ALL_MISSING
        else -> FavouritesState.NONE
    }

    fun missingNote(missing: Int): String? = when {
        missing <= 0 -> null
        missing == 1 -> "1 saved favourite isn't in the current playlist. It'll show again if the playlist lists it."
        else -> "%,d saved favourites aren't in the current playlist. They'll show again if the playlist lists them.".format(java.util.Locale.US, missing)
    }

    fun filterUnavailable(list: List<UnavailableFavourite>, query: String): List<UnavailableFavourite> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return list
        val qLen = trimmed.length
        val result = ArrayList<UnavailableFavourite>()
        for (item in list) {
            val target = item.name
            val max = target.length - qLen
            for (i in 0..max) {
                if (target.regionMatches(i, trimmed, 0, qLen, ignoreCase = true)) {
                    result.add(item)
                    break
                }
            }
        }
        return result
    }
}

/**
 * Validation for links opened outside Zinc Cast.
 */
object UnavailableLinks {
    val ALLOWED_SCHEMES = setOf(
        "rtmp", "rtmps", "rtsp", "rtsps", "udp", "rtp", "http", "https", "mms", "mmsh"
    )

    fun canOpen(url: String): Boolean {
        val colon = url.indexOf(':')
        if (colon <= 0) return false
        val scheme = url.substring(0, colon).trim().lowercase(java.util.Locale.ROOT)
        return scheme in ALLOWED_SCHEMES
    }
}

/**
 * Channel → existing playback/casting. The stream URL is handed over **unchanged** (query
 * strings can carry tokens). The engine validates it again before casting.
 */
object ChannelHandoff {
    data class Plan(
        val url: String,
        val title: String,
        val kind: String,
        val warning: String?,
        /** Sent by the phone player, and by the phone's relay/proxy for a DLNA TV (ADR-0002). */
        val headers: StreamRequestHeaders? = null,
    )

    fun plan(c: LiveChannel): Plan = Plan(
        url = c.streamUrl,
        title = c.name,
        kind = Input.mediaKind(c.streamUrl).takeIf { it.endsWith("stream") } ?: "Live stream",
        warning = when {
            c.requestHeaders != null ->
                "This channel needs special request headers. The phone sends them, and passes them on for a DLNA TV when the source allows it; a Chromecast can't, so it won't play there."
            c.needsHeaders ->
                "This channel asks for special request headers that couldn't be used, so it may not play."
            else -> null
        },
        headers = c.requestHeaders,
    )

    /** Whether the channel list should label [c] "may not play" (headers asked for but unusable). */
    fun mayNotPlay(c: LiveChannel): Boolean = c.needsHeaders && c.requestHeaders == null
}
