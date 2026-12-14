package com.zinccast.app

import com.zinccast.core.parsePlaylist
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.lang.management.ManagementFactory

/**
 * WP-4b measurement (Q4 paging decision): time and heap to move a 50,000-channel playlist across
 * the UniFFI bridge into Kotlin (host JVM, debug Rust library, so an upper bound). Runs only
 * with `ZC_BENCH=1` in the environment; prints its numbers.
 */
class PlaylistTransferBenchTest {
    private fun list(n: Int): String = buildString {
        append("#EXTM3U\r\n")
        for (i in 0 until n) {
            append("#EXTINF:-1 tvg-id=\"c$i\" tvg-logo=\"https://logo.example/$i.png\" group-title=\"G${i % 20}\",Channel $i\r\n")
            append("https://s.example/live/$i.m3u8?token=abcdef$i\r\n")
        }
    }

    private fun usedHeap(): Long {
        repeat(3) { System.gc(); Thread.sleep(50) }
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    @Test fun transferOf50kChannels() {
        assumeTrue("set ZC_BENCH=1 to run", System.getenv("ZC_BENCH") == "1")
        val text = list(50_000)
        parsePlaylist(list(1_000)) // warm up the bridge
        val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == java.lang.management.MemoryType.HEAP }
        var best = Long.MAX_VALUE
        var retained = 0L
        var peak = 0L
        repeat(5) {
            val before = usedHeap()
            pools.forEach { it.resetPeakUsage() }
            val t0 = System.nanoTime()
            val p = parsePlaylist(text)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val peakNow = pools.sumOf { it.peakUsage.used }
            val after = usedHeap()
            check(p.channels.size == 50_000)
            if (ms < best) best = ms
            retained = after - before
            peak = maxOf(peak, peakNow - before)
        }
        println("WP4B-BENCH parsePlaylist(50k) best_ms=$best retained_mb=${retained / 1_048_576} peak_over_baseline_mb=${peak / 1_048_576} text_mb=${text.length / 1_048_576}")
    }
}
