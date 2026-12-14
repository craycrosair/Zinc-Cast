package com.zinccast.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.IndexSeekMap
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mkv.MatroskaExtractor

/**
 * Makes Matroska/WebM files without `Cues` seekable in Media3.
 *
 * [ZincPlayers.prepareItem] scans local Matroska files with [MatroskaIndex] and registers the
 * result here under the item's URI. When Media3's `MatroskaExtractor` for that URI reports
 * `SeekMap.Unseekable`, the forwarding output substitutes an [IndexSeekMap] built from the
 * cluster positions. Media3 then seeks exactly as it does with `Cues` (the extractor's own
 * `seek()` resets its parser and resumes at a cluster boundary), so no Media3 code is copied.
 * Files that already have `Cues`, other containers and URIs with no registered index are
 * untouched.
 */
@OptIn(UnstableApi::class)
object MatroskaSeeking {

    private const val MAX_ENTRIES = 8
    private val registry = object : LinkedHashMap<String, MatroskaIndex.Layout>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MatroskaIndex.Layout>?) = size > MAX_ENTRIES
    }

    @Synchronized fun register(uri: String, layout: MatroskaIndex.Layout) { registry[uri] = layout }
    @Synchronized fun lookup(uri: String): MatroskaIndex.Layout? = registry[uri]

    /** Wraps [delegate] so Matroska extractors for registered URIs use the cluster index. */
    fun extractorsFactory(delegate: ExtractorsFactory): ExtractorsFactory = object : ForwardingExtractorsFactory(delegate) {
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
            val extractors = super.createExtractors(uri, responseHeaders)
            val layout = lookup(uri.toString())?.takeIf { it.canIndex } ?: return extractors
            return Array(extractors.size) { i ->
                val e = extractors[i]
                if (e.underlyingImplementation is MatroskaExtractor) indexed(e, layout) else e
            }
        }
    }

    internal fun seekMapFor(layout: MatroskaIndex.Layout, reportedDurationUs: Long): SeekMap {
        val duration = when {
            reportedDurationUs != C.TIME_UNSET && reportedDurationUs > 0 -> reportedDurationUs
            layout.durationUs > 0 -> layout.durationUs
            else -> C.TIME_UNSET
        }
        return IndexSeekMap(layout.clusterPositions, layout.clusterTimesUs, duration)
    }

    private fun indexed(e: Extractor, layout: MatroskaIndex.Layout): Extractor = object : ForwardingExtractor(e) {
        override fun init(output: ExtractorOutput) {
            super.init(object : ForwardingExtractorOutput(output) {
                override fun seekMap(seekMap: SeekMap) {
                    super.seekMap(if (!seekMap.isSeekable) seekMapFor(layout, seekMap.durationUs) else seekMap)
                }
            })
        }
    }
}
