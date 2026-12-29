package com.zinccast.app.core.queue

enum class QueueKind(val label: String, val fileKey: String) {
    MUSIC("Music", "music"),
    VIDEOS("Videos", "videos"),
    PHOTOS("Photos", "photos"),
}

enum class RepeatMode { OFF, ALL }

data class QueueItem(
    val entryId: Long,
    val kind: QueueKind,
    val uri: String,
    val title: String,
    val mime: String?,
    val durationMs: Long,
    val mediaId: Long,
)

data class MediaQueue(
    val kind: QueueKind,
    val items: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0,
    val repeat: RepeatMode = RepeatMode.OFF,
    val nextEntryId: Long = 1,
    val revision: Long = 0,
) {
    val current: QueueItem? get() = items.getOrNull(currentIndex)
    val isEmpty: Boolean get() = items.isEmpty()
    val size: Int get() = items.size

    fun indexOf(entryId: Long): Int = items.indexOfFirst { it.entryId == entryId }

    fun isValid(): Boolean {
        if (items.size > QueueLimits.MAX_ITEMS) return false
        if (items.isEmpty()) {
            if (currentIndex != -1) return false
        } else {
            if (currentIndex !in items.indices) return false
        }
        if (positionMs < 0L) return false

        val seenIds = HashSet<Long>(items.size)
        for (item in items) {
            if (item.kind != kind) return false
            if (item.entryId <= 0L || item.entryId >= nextEntryId) return false
            if (!seenIds.add(item.entryId)) return false
            if (!isValidQueueUri(item.uri)) return false
            val mime = item.mime
            if (mime != null && mime.length > QueueLimits.MAX_MIME) return false
        }
        return true
    }
}

sealed class QueueResult {
    data class Ok(val queue: MediaQueue) : QueueResult()
    data class Rejected(val reason: Reason) : QueueResult()
    enum class Reason { WRONG_QUEUE, QUEUE_FULL, BAD_URI, NOT_FOUND, NO_CHANGE, LOAD_FAILED, PENDING }
}

object QueueLimits {
    const val MAX_ITEMS = 2_000
    const val MAX_TITLE = 512
    const val MAX_URI = 4_096
    const val MAX_MIME = 256
}

object QueueOps {

    fun sanitize(item: QueueItem): QueueItem? {
        if (!isValidQueueUri(item.uri)) return null
        val cleanTitle = item.title
            .trim()
            .take(QueueLimits.MAX_TITLE)
            .ifEmpty { "Untitled" }
        val cleanMime = item.mime
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= QueueLimits.MAX_MIME }
        return item.copy(
            title = cleanTitle,
            mime = cleanMime,
            durationMs = item.durationMs.coerceAtLeast(0L),
            mediaId = item.mediaId.coerceAtLeast(0L),
        )
    }

    fun add(q: MediaQueue, item: QueueItem): QueueResult = addAll(q, listOf(item))

    fun addAll(q: MediaQueue, items: List<QueueItem>): QueueResult {
        if (items.isEmpty()) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        for (item in items) {
            if (item.kind != q.kind) return QueueResult.Rejected(QueueResult.Reason.WRONG_QUEUE)
        }
        val sanitized = ArrayList<QueueItem>(items.size)
        for (item in items) {
            val clean = sanitize(item) ?: return QueueResult.Rejected(QueueResult.Reason.BAD_URI)
            sanitized.add(clean)
        }
        if (q.items.size + sanitized.size > QueueLimits.MAX_ITEMS) {
            return QueueResult.Rejected(QueueResult.Reason.QUEUE_FULL)
        }

        var nextId = q.nextEntryId
        val assigned = sanitized.map { it.copy(entryId = nextId++) }
        val wasEmpty = q.items.isEmpty()
        return QueueResult.Ok(
            q.copy(
                items = q.items + assigned,
                currentIndex = if (wasEmpty) 0 else q.currentIndex,
                positionMs = if (wasEmpty) 0L else q.positionMs,
                nextEntryId = nextId,
                revision = q.revision + 1L,
            )
        )
    }

    /** Puts [items] in place of everything in the queue and begins with the first one at [startMs]. */
    fun replaceAll(q: MediaQueue, items: List<QueueItem>, startMs: Long): QueueResult {
        val empty = q.copy(items = emptyList(), currentIndex = -1, positionMs = 0L)
        return when (val r = addAll(empty, items)) {
            is QueueResult.Ok -> QueueResult.Ok(r.queue.copy(positionMs = startMs.coerceAtLeast(0L)))
            is QueueResult.Rejected -> r
        }
    }

    fun playNext(q: MediaQueue, item: QueueItem): QueueResult {
        if (item.kind != q.kind) return QueueResult.Rejected(QueueResult.Reason.WRONG_QUEUE)
        val clean = sanitize(item) ?: return QueueResult.Rejected(QueueResult.Reason.BAD_URI)
        if (q.items.size + 1 > QueueLimits.MAX_ITEMS) {
            return QueueResult.Rejected(QueueResult.Reason.QUEUE_FULL)
        }

        val assigned = clean.copy(entryId = q.nextEntryId)
        val wasEmpty = q.items.isEmpty()
        val insertIndex = if (wasEmpty) 0 else (q.currentIndex + 1).coerceIn(0, q.items.size)
        val newItems = q.items.toMutableList().apply { add(insertIndex, assigned) }.toList()
        return QueueResult.Ok(
            q.copy(
                items = newItems,
                currentIndex = if (wasEmpty) 0 else q.currentIndex,
                positionMs = if (wasEmpty) 0L else q.positionMs,
                nextEntryId = q.nextEntryId + 1L,
                revision = q.revision + 1L,
            )
        )
    }

    fun remove(q: MediaQueue, entryId: Long): QueueResult {
        val idx = q.indexOf(entryId)
        if (idx < 0) return QueueResult.Rejected(QueueResult.Reason.NOT_FOUND)

        val newItems = q.items.toMutableList().apply { removeAt(idx) }.toList()
        val newIndex: Int
        val newPosition: Long
        when {
            newItems.isEmpty() -> {
                newIndex = -1
                newPosition = 0L
            }
            idx < q.currentIndex -> {
                newIndex = q.currentIndex - 1
                newPosition = q.positionMs
            }
            idx > q.currentIndex -> {
                newIndex = q.currentIndex
                newPosition = q.positionMs
            }
            else -> {
                newIndex = idx.coerceAtMost(newItems.lastIndex)
                newPosition = 0L
            }
        }
        return QueueResult.Ok(
            q.copy(
                items = newItems,
                currentIndex = newIndex,
                positionMs = newPosition,
                revision = q.revision + 1L,
            )
        )
    }

    fun move(q: MediaQueue, from: Int, to: Int): QueueResult {
        if (from !in q.items.indices || to !in q.items.indices) {
            return QueueResult.Rejected(QueueResult.Reason.NOT_FOUND)
        }
        if (from == to) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)

        val newItems = q.items.toMutableList().apply {
            val moved = removeAt(from)
            add(to, moved)
        }.toList()

        val newCurrent = when {
            q.currentIndex == from -> to
            from < q.currentIndex && to >= q.currentIndex -> q.currentIndex - 1
            from > q.currentIndex && to <= q.currentIndex -> q.currentIndex + 1
            else -> q.currentIndex
        }

        return QueueResult.Ok(
            q.copy(
                items = newItems,
                currentIndex = newCurrent,
                revision = q.revision + 1L,
            )
        )
    }

    fun clear(q: MediaQueue): QueueResult {
        if (q.items.isEmpty()) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        return QueueResult.Ok(
            q.copy(
                items = emptyList(),
                currentIndex = -1,
                positionMs = 0L,
                revision = q.revision + 1L,
            )
        )
    }

    fun select(q: MediaQueue, entryId: Long): QueueResult {
        if (q.items.isEmpty()) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        val idx = q.indexOf(entryId)
        if (idx < 0) return QueueResult.Rejected(QueueResult.Reason.NOT_FOUND)
        if (idx == q.currentIndex) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        return QueueResult.Ok(
            q.copy(
                currentIndex = idx,
                positionMs = 0L,
                revision = q.revision + 1L,
            )
        )
    }

    fun next(q: MediaQueue): QueueResult {
        if (q.items.isEmpty()) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        val targetIndex = if (q.currentIndex < q.items.lastIndex) {
            q.currentIndex + 1
        } else if (q.repeat == RepeatMode.ALL) {
            0
        } else {
            return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        }
        return QueueResult.Ok(
            q.copy(
                currentIndex = targetIndex,
                positionMs = 0L,
                revision = q.revision + 1L,
            )
        )
    }

    fun previous(q: MediaQueue): QueueResult {
        if (q.items.isEmpty()) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        val targetIndex = if (q.currentIndex > 0) {
            q.currentIndex - 1
        } else if (q.repeat == RepeatMode.ALL) {
            q.items.lastIndex
        } else {
            return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        }
        return QueueResult.Ok(
            q.copy(
                currentIndex = targetIndex,
                positionMs = 0L,
                revision = q.revision + 1L,
            )
        )
    }

    fun onEnded(q: MediaQueue): QueueResult = next(q)

    fun setPosition(q: MediaQueue, ms: Long): QueueResult {
        if (q.items.isEmpty()) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        val clamped = ms.coerceAtLeast(0L)
        if (clamped == q.positionMs) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        return QueueResult.Ok(
            q.copy(
                positionMs = clamped,
                revision = q.revision + 1L,
            )
        )
    }

    fun setRepeat(q: MediaQueue, mode: RepeatMode): QueueResult {
        if (q.repeat == mode) return QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
        return QueueResult.Ok(
            q.copy(
                repeat = mode,
                revision = q.revision + 1L,
            )
        )
    }
}

private const val CONTENT_SCHEME = "content://"

private fun isValidQueueUri(uri: String): Boolean {
    if (uri.length <= CONTENT_SCHEME.length || uri.length > QueueLimits.MAX_URI) return false
    if (!uri.startsWith(CONTENT_SCHEME)) return false
    for (i in 0 until uri.length) {
        val ch = uri[i]
        if (ch.isWhitespace() || ch.isISOControl()) return false
    }
    return true
}
