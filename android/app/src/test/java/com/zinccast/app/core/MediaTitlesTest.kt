package com.zinccast.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaTitlesTest {

    @Test
    fun `release-style names get word breaks`() {
        assertEquals(
            "Colony A K A Gunche 2026 KOREAN 1080p 10bit WEBRip",
            MediaTitles.display("Colony.A.K.A.Gunche.2026.KOREAN.1080p.10bit.WEBRip"),
        )
        assertEquals("Scene 2026 1080p x265", MediaTitles.display("Scene.2026.1080p.x265.mkv"))
    }

    @Test
    fun `ordinary titles are unchanged apart from underscores`() {
        assertEquals("Chalre Chalre Waal (Lyrics)", MediaTitles.display("Chalre Chalre Waal (Lyrics)"))
        assertEquals("Dhurandhar.2025.HINDI V2", MediaTitles.display("Dhurandhar.2025.HINDI V2"))
        assertEquals("my holiday clip", MediaTitles.display("my_holiday_clip.mp4"))
        assertEquals("Mr. Robot", MediaTitles.display("Mr. Robot"))
    }

    @Test
    fun `hosts, urls and single-dot names are left alone`() {
        assertEquals("luciferdonghua.in", MediaTitles.display("luciferdonghua.in"))
        assertEquals("www.example.org", MediaTitles.display("www.example.org"))
        assertEquals("https://a.b.c/x.mp4", MediaTitles.display("https://a.b.c/x.mp4"))
        assertEquals("v1.2", MediaTitles.display("v1.2"))
        assertEquals("screen-20261205-182648", MediaTitles.display("screen-20261205-182648.mp4"))
    }

    @Test
    fun `empty and separator-only names never become blank`() {
        assertEquals("", MediaTitles.display("   "))
        assertEquals("...", MediaTitles.display("..."))
    }
}
