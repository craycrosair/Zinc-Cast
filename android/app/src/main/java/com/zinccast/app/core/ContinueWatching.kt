package com.zinccast.app.core

import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.ResumePolicy

/** One "Continue watching" for what was watched on this phone and on a TV. Pure. */
object ContinueWatching {
    /** How far a video was watched, and when. [finished]: to its end, wherever it would begin again. */
    data class Watched(val positionMs: Long, val durationMs: Long, val at: Long, val finished: Boolean = false)

    /** Where the phone keeps [Watched]; null for a video it doesn't know. */
    fun interface OnPhone { fun of(uri: String): Watched? }

    data class Item(
        val uri: String,
        val title: String,
        /** Where to go on; 0 for the next episode. */
        val positionMs: Long,
        /** How much of it was watched (0 to 1), or null if its length isn't known. */
        val fraction: Float?,
        val at: Long,
        /** The file on this phone, or null for something from the web. */
        val video: LocalVideo?,
        /** "S3 E13" for an episode of a series. */
        val episode: String? = null,
        /** The episode before was watched to its end, and this one is next. */
        val isNext: Boolean = false,
        /** The cast it comes from, if a TV had it last. */
        val cast: CastRecord? = null,
    )

    /**
     * The newest first, each series once. [videos] is null while the videos aren't known (no
     * permission yet): then casts of phone files are shown as they are. [isChannel] says which
     * casts are live channels; those have no place to go on from.
     */
    fun of(
        videos: List<LocalVideo>?,
        library: VideoSeries.Library,
        onPhone: OnPhone,
        casts: List<CastRecord>,
        isChannel: (String) -> Boolean = { false },
        max: Int = MAX,
    ): List<Item> {
        val castOf = casts.associateBy { PlaybackKeys.of(it.url) }
        val out = ArrayList<Item>()
        val inSeries = HashMap<String, MutableList<Pair<Episode, Seen>>>()
        for (v in videos.orEmpty()) {
            val seen = seen(v, onPhone.of(v.uri), castOf[PlaybackKeys.of(v.uri)])?.takeIf { it.goesOn || it.finished } ?: continue
            val series = library.seriesOf(v.uri)
            if (series == null) {
                if (seen.goesOn) out += item(v, seen, null)
            } else {
                inSeries.getOrPut(series.key) { ArrayList() } += series.episodeOf(v.uri)!! to seen
            }
        }
        for (s in library.series) {
            val (episode, seen) = inSeries[s.key]?.maxByOrNull { it.second.at } ?: continue
            when {
                seen.goesOn -> out += item(episode.video, seen, episode.label)
                seen.finished -> s.next(episode)?.let { next ->
                    out += Item(next.video.uri, next.video.title, 0, null, seen.at, next.video, next.label, isNext = true)
                }
            }
        }
        val known = videos?.mapTo(HashSet()) { it.uri }
        for (c in casts) {
            if (known != null && c.url in known) continue
            if (known != null && c.url.startsWith(PHONE_VIDEOS)) continue // the file is gone
            if (OTHER_MEDIA.any(c.url::startsWith) || !c.isUnfinished || c.needsHeaders || isChannel(c.url)) continue
            val length = c.durationMs?.takeIf { it > 0 }
            out += Item(c.url, c.title, c.positionMs, length?.let { fraction(c.positionMs, it) }, c.at, null, cast = c)
        }
        return out.sortedByDescending { it.at }.distinctBy { PlaybackKeys.of(it.uri) }.take(max)
    }

    private class Seen(val positionMs: Long, val durationMs: Long, val at: Long, val cast: CastRecord?, ended: Boolean = false) {
        val finished = ended || ResumePolicy.isFinished(positionMs, durationMs)
        val goesOn = !finished && durationMs > 0 && ResumePolicy.shouldResume(positionMs, durationMs)
    }

    /** The last place in [v], wherever it was watched. */
    private fun seen(v: LocalVideo, phone: Watched?, tv: CastRecord?): Seen? = when {
        // A TV that has only just been given it knows no length yet; what the phone knows says more.
        tv != null && tv.at > (phone?.at ?: Long.MIN_VALUE) && (tv.durationMs != null || phone == null) ->
            Seen(tv.positionMs, tv.durationMs?.takeIf { it > 0 } ?: v.durationMs, tv.at, tv)
        phone != null -> Seen(phone.positionMs, phone.durationMs.takeIf { it > 0 } ?: v.durationMs, phone.at, null, phone.finished)
        else -> null
    }

    private fun item(v: LocalVideo, s: Seen, episode: String?) =
        Item(v.uri, v.title, s.positionMs, fraction(s.positionMs, s.durationMs), s.at, v, episode, cast = s.cast)

    private fun fraction(position: Long, length: Long) = (position.toFloat() / length).coerceIn(0f, 1f)

    const val MAX = 20
    private const val PHONE_VIDEOS = "content://media/external/video/"
    private val OTHER_MEDIA = listOf("content://media/external/audio/", "content://media/external/images/")
}
