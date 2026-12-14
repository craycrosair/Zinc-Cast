package com.zinccast.app

import com.zinccast.app.player.SubtitleImport
import com.zinccast.app.player.SubtitleImport.Format
import com.zinccast.app.player.SubtitleImport.Rejection
import com.zinccast.app.player.SubtitleImport.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class SubtitleImportTest {

    @Test
    fun decodesUtf8WithAndWithoutBomAndUtf16WithBom() {
        val srt = "1\n00:00:01,000 --> 00:00:03,000\nHello, world!\n"

        val utf8NoBom = SubtitleImport.process(srt.toByteArray(Charsets.UTF_8)) as Result.Ok
        assertEquals("UTF-8", utf8NoBom.charset)
        assertEquals(Format.SRT, utf8NoBom.format)
        assertEquals(srt, utf8NoBom.text)
        assertEquals(1, utf8NoBom.cues)

        val utf8BomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + srt.toByteArray(Charsets.UTF_8)
        val utf8WithBom = SubtitleImport.process(utf8BomBytes) as Result.Ok
        assertEquals("UTF-8", utf8WithBom.charset)
        assertEquals(srt, utf8WithBom.text)
        assertFalse(utf8WithBom.text.startsWith("\uFEFF"))

        val utf16LeBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + srt.toByteArray(Charsets.UTF_16LE)
        val utf16Le = SubtitleImport.process(utf16LeBytes) as Result.Ok
        assertEquals("UTF-16LE", utf16Le.charset)
        assertEquals(srt, utf16Le.text)

        val utf16BeBytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + srt.toByteArray(Charsets.UTF_16BE)
        val utf16Be = SubtitleImport.process(utf16BeBytes) as Result.Ok
        assertEquals("UTF-16BE", utf16Be.charset)
        assertEquals(srt, utf16Be.text)
    }

    @Test
    fun decodesWindows1251CyrillicAndWindows1252French() {
        val cyrillicSrt = "1\n00:00:01,000 --> 00:00:02,000\nПривет, мир\n"
        val cp1251 = Charset.forName("windows-1251")
        val cyrillicRes = SubtitleImport.process(cyrillicSrt.toByteArray(cp1251)) as Result.Ok
        assertEquals("windows-1251", cyrillicRes.charset)
        assertEquals(cyrillicSrt, cyrillicRes.text)
        assertEquals(Format.SRT, cyrillicRes.format)

        val frenchSrt = "1\n00:00:01,000 --> 00:00:02,000\nOù est la café ?\n"
        val cp1252 = Charset.forName("windows-1252")
        val frenchRes = SubtitleImport.process(frenchSrt.toByteArray(cp1252)) as Result.Ok
        assertEquals("windows-1252", frenchRes.charset)
        assertEquals(frenchSrt, frenchRes.text)
        assertEquals(Format.SRT, frenchRes.format)
    }

    @Test
    fun rejectsOversizedBinaryUnrecognisedEmptyTooManyCuesAndTtmlDoctype() {
        val oversized = ByteArray(SubtitleImport.MAX_BYTES.toInt() + 1)
        assertEquals(Result.Rejected(Rejection.TOO_LARGE), SubtitleImport.process(oversized))

        val pngWithNuls = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0,
        )
        assertEquals(Result.Rejected(Rejection.BINARY), SubtitleImport.process(pngWithNuls))

        val prose = "This is just plain prose with no timestamps at all.\nSecond line.\n"
        assertEquals(Result.Rejected(Rejection.UNRECOGNISED), SubtitleImport.process(prose.toByteArray(Charsets.UTF_8)))

        val emptyVtt = "WEBVTT\n\nNOTE comment without cues\n"
        assertEquals(Result.Rejected(Rejection.EMPTY), SubtitleImport.process(emptyVtt.toByteArray(Charsets.UTF_8)))

        val tooManyCues = buildString(20_001 * 36) {
            repeat(20_001) { idx ->
                append(idx + 1).append("\n00:00:01,000 --> 00:00:02,000\nHi\n")
            }
        }
        assertEquals(
            Result.Rejected(Rejection.TOO_MANY_CUES),
            SubtitleImport.process(tooManyCues.toByteArray(Charsets.UTF_8)),
        )

        val ttmlDoctype =
            """<?xml version="1.0"?><!DOCTYPE tt><tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="0s" end="1s">Hi</p></div></body></tt>"""
        assertEquals(
            Result.Rejected(Rejection.UNRECOGNISED),
            SubtitleImport.process(ttmlDoctype.toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun detectsSrtWebvttAssAndTtmlFormats() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nLine\n"
        assertEquals(Format.SRT, SubtitleImport.detectFormat(srt))
        assertEquals(Format.SRT, (SubtitleImport.process(srt.toByteArray()) as Result.Ok).format)

        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nLine\n"
        assertEquals(Format.VTT, SubtitleImport.detectFormat(vtt))
        assertEquals(Format.VTT, (SubtitleImport.process(vtt.toByteArray()) as Result.Ok).format)

        val ass = "[Script Info]\nTitle: Test\n\n[Events]\nFormat: Layer, Start, End, Style, Text\nDialogue: 0,0:00:01.00,0:00:02.00,Default,Hello\n"
        assertEquals(Format.SSA, SubtitleImport.detectFormat(ass))
        assertEquals(Format.SSA, (SubtitleImport.process(ass.toByteArray()) as Result.Ok).format)

        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:00:01.00" end="00:00:02.00">Hello</p></div></body></tt>"""
        assertEquals(Format.TTML, SubtitleImport.detectFormat(ttml))
        assertEquals(Format.TTML, (SubtitleImport.process(ttml.toByteArray()) as Result.Ok).format)
    }

    @Test
    fun sanitisesScriptsDangerousSchemesUnsafeTagsAndAssDrawings() {
        val dirtySrt = """
            1
            00:00:01,000 --> 00:00:04,000
            <i>Hello</i> <font color="#ff0000" onclick="x">Red</font>
            <script type="text/javascript">
            alert(1)
            </script>
            <img src=x>javascript:alert(2)
        """.trimIndent()
        val cleanSrt = SubtitleImport.sanitise(dirtySrt, Format.SRT)
        assertFalse(cleanSrt.contains("<script", ignoreCase = true))
        assertFalse(cleanSrt.contains("alert(1)"))
        assertFalse(cleanSrt.contains("javascript:", ignoreCase = true))
        assertFalse(cleanSrt.contains("<img", ignoreCase = true))
        assertFalse(cleanSrt.contains("onclick", ignoreCase = true))
        assertTrue(cleanSrt.contains("<i>Hello</i>"))
        assertTrue(cleanSrt.contains("""<font color="#ff0000">Red</font>"""))

        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n<c.yellow>Speaker</c>"
        val cleanVtt = SubtitleImport.sanitise(vtt, Format.VTT)
        assertTrue(cleanVtt.contains("<c.yellow>Speaker</c>"))

        val ass = """
            [Script Info]
            Title: Drawing test

            [Events]
            Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\p1}m 0 0 l 10 10
            Dialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,Normal dialogue line
        """.trimIndent()
        val cleanAss = SubtitleImport.sanitise(ass, Format.SSA)
        assertFalse(cleanAss.contains("""{\p1}m 0 0 l 10 10"""))
        assertTrue(cleanAss.contains("Dialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,Normal dialogue line"))
    }

    @Test
    fun safeLabelStripsPathsControlCharsAndCapsLength() {
        assertEquals("passwd.srt", SubtitleImport.safeLabel("../../etc/passwd.srt"))
        assertEquals("sub.vtt", SubtitleImport.safeLabel("""C:\dir\sub.vtt"""))
        assertEquals("Subtitle", SubtitleImport.safeLabel(null))
        assertEquals("Subtitle", SubtitleImport.safeLabel("\u0000\u0007\n "))
        assertEquals("mysub.srt", SubtitleImport.safeLabel("my\u0000\u0007sub\n.srt"))

        val longName = "a".repeat(80)
        val capped = SubtitleImport.safeLabel(longName)
        assertEquals(64, capped.length)
        assertEquals("a".repeat(64), capped)
    }

    @Test
    fun languageFromNameExtractsAndNormalisesTags() {
        assertEquals("en", SubtitleImport.languageFromName("movie.en.srt"))
        assertEquals("pt-BR", SubtitleImport.languageFromName("Film.pt_BR.srt"))
        assertEquals("fr", SubtitleImport.languageFromName("""C:\videos\Film.FR.vtt"""))
        assertNull(SubtitleImport.languageFromName("Show.S01E01.srt"))
        assertNull(SubtitleImport.languageFromName("movie.srt"))
        assertNull(SubtitleImport.languageFromName("movie.srt.srt"))
        assertNull(SubtitleImport.languageFromName(null))
        // A bare two-letter name is a title, not a language tag.
        assertNull(SubtitleImport.languageFromName("en.srt"))
        assertNull(SubtitleImport.languageFromName("up.srt"))
    }

    @Test
    fun hostileMarkupIsProcessedInLinearTime() {
        val head = "1\n00:00:01,000 --> 00:00:02,000\n"
        val payloads = listOf(
            // Lines stay under MAX_LINE_CHARS so the sanitiser itself is exercised.
            head + ("<a".repeat(2_000) + "\n").repeat(200),
            head + ("<script>".repeat(500) + "\n").repeat(200),
            head + ("<" + " ".repeat(4_000) + "\n").repeat(150),
            head + ("<font " + "x".repeat(4_000) + "\n").repeat(150),
            "[Script Info]\n[Events]\nDialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,," + "{".repeat(7_000) + "\n",
        )
        for (payload in payloads) {
            val started = System.nanoTime()
            SubtitleImport.process(payload.toByteArray(Charsets.UTF_8))
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("took $ms ms", ms < 3_000)
        }
    }

    @Test
    fun scriptBlocksAreRemovedAndUnclosedScriptDropsTheRest() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHi<script>alert(1)</script> there\n\n" +
            "2\n00:00:03,000 --> 00:00:04,000\nok <SCRIPT src=x> never closed\n"
        val ok = SubtitleImport.process(srt.toByteArray(Charsets.UTF_8)) as Result.Ok
        assertTrue(ok.text.contains("Hi there"))
        assertFalse(ok.text.contains("alert", ignoreCase = true))
        assertFalse(ok.text.contains("script", ignoreCase = true))
        assertFalse(ok.text.contains("never closed"))
    }

    @Test
    fun overlongLinesDeepTtmlAndImageTtmlAreRejected() {
        val longLine = "1\n00:00:01,000 --> 00:00:02,000\n" + "x".repeat(SubtitleImport.MAX_LINE_CHARS + 1) + "\n"
        assertEquals(Result.Rejected(Rejection.MALFORMED), SubtitleImport.process(longLine.toByteArray(Charsets.UTF_8)))

        val deep = "<?xml version=\"1.0\"?><tt><body><div><p begin=\"0s\" end=\"1s\">" +
            "<span>".repeat(SubtitleImport.MAX_TTML_DEPTH) + "x" + "</span>".repeat(SubtitleImport.MAX_TTML_DEPTH) +
            "</p></div></body></tt>"
        assertEquals(Result.Rejected(Rejection.MALFORMED), SubtitleImport.process(deep.toByteArray(Charsets.UTF_8)))

        val image = "<tt xmlns:smpte=\"http://www.smpte-ra.org/schemas/2052-1/2010/smpte-tt\"><head><metadata>" +
            "<smpte:image imageType=\"PNG\" encoding=\"Base64\" xml:id=\"i1\">AAAA</smpte:image></metadata></head>" +
            "<body><div><p begin=\"0s\" end=\"1s\">x</p></div></body></tt>"
        assertEquals(Result.Rejected(Rejection.MALFORMED), SubtitleImport.process(image.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun ttmlIsStoredWithUtf8DeclarationAndNormalNestingPasses() {
        val ttml = "<?xml version=\"1.0\" encoding=\"windows-1252\"?>\n<tt><body><div>" +
            "<p begin=\"0s\" end=\"1s\"><span>caf\u00e9</span><br/></p>" +
            "<!-- a comment with <tags> --></div></body></tt>"
        val ok = SubtitleImport.process(ttml.toByteArray(Charset.forName("windows-1252"))) as Result.Ok
        assertEquals(Format.TTML, ok.format)
        assertTrue(ok.text.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(ok.text.contains("caf\u00e9"))
    }

    @Test
    fun safeLabelDropsInvisibleFormatCharacters() {
        assertEquals("abc.srt", SubtitleImport.safeLabel("a\u202Eb\u200Bc.srt"))
    }
}
