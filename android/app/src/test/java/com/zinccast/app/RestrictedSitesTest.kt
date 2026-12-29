package com.zinccast.app

import com.zinccast.app.core.Handoff
import com.zinccast.app.core.RestrictedSites
import com.zinccast.app.core.Stores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RestrictedSitesTest {

    @Test fun m1_matchesYouTube() {
        val matches = listOf(
            "https://youtube.com/",
            "https://www.youtube.com/watch?v=x",
            "https://m.youtube.com/",
            "https://music.youtube.com/",
            "https://YOUTUBE.COM/",
            "https://www.youtube.com./watch",
            "https://youtu.be/abc",
            "https://rr3---sn-x.googlevideo.com/videoplayback?x=1",
            "https://www.youtube-nocookie.com/embed/x",
            "https://www.youtubekids.com/",
        )
        for (url in matches) {
            val site = RestrictedSites.match(url)
            assertNotNull("Expected match for $url", site)
            assertEquals("YouTube", site?.provider)
            assertTrue("Expected isRestricted for $url", RestrictedSites.isRestricted(url))
        }
    }

    @Test fun m2_lookalikesReturnNull() {
        val nonMatches = listOf(
            "https://notyoutube.com/",
            "https://youtube.com.evil.example/",
            "https://youtube-nocookie.com.example/",
            "https://myyoutube.com/",
            "https://youtube.com@evil.example/",
            "https://evil.example/?u=https://youtube.com/",
        )
        for (url in nonMatches) {
            assertNull("Expected null match for $url", RestrictedSites.match(url))
            assertFalse("Expected not restricted for $url", RestrictedSites.isRestricted(url))
        }
    }

    @Test fun m3_invalidAndNonHttpUrlsReturnNull() {
        val invalid = listOf(
            "ftp://youtube.com/",
            "javascript:alert(1)",
            "intent://youtube.com",
            "",
            "not a url",
            "https://",
            null,
        )
        for (url in invalid) {
            assertNull("Expected null host for $url", RestrictedSites.host(url))
            assertNull("Expected null match for $url", RestrictedSites.match(url))
            assertFalse("Expected not restricted for $url", RestrictedSites.isRestricted(url))
        }
        // An IP literal has a real host but is never a restricted service.
        val ip = "https://192.0.2.1/"
        org.junit.Assert.assertEquals("192.0.2.1", RestrictedSites.host(ip))
        assertNull("Expected null match for $ip", RestrictedSites.match(ip))
        assertFalse("Expected not restricted for $ip", RestrictedSites.isRestricted(ip))
    }

    @Test fun m4_d6HostsMatchTheirProviders() {
        val cases = listOf(
            "https://netflix.com/" to "Netflix",
            "https://www.netflix.com/" to "Netflix",
            "https://nflxvideo.net/" to "Netflix",
            "https://www.nflxvideo.net/" to "Netflix",
            "https://hotstar.com/" to "JioHotstar",
            "https://www.hotstar.com/" to "JioHotstar",
            "https://jiohotstar.com/" to "JioHotstar",
            "https://www.jiohotstar.com/" to "JioHotstar",
            "https://primevideo.com/" to "Prime Video",
            "https://www.primevideo.com/" to "Prime Video",
            "https://aiv-cdn.net/" to "Prime Video",
            "https://www.aiv-cdn.net/" to "Prime Video",
            "https://disneyplus.com/" to "Disney+",
            "https://www.disneyplus.com/" to "Disney+",
            "https://dssott.com/" to "Disney+",
            "https://www.dssott.com/" to "Disney+",
        )
        for ((url, expected) in cases) {
            val site = RestrictedSites.match(url)
            assertNotNull("Expected match for $url", site)
            assertEquals("Mismatch for $url", expected, site?.provider)
            assertTrue("Expected isRestricted for $url", RestrictedSites.isRestricted(url))
        }
    }

    @Test fun m5_officialAppUrl() {
        assertEquals("https://m.youtube.com/watch?v=abc", RestrictedSites.officialAppUrl("https://m.youtube.com/watch?v=abc"))
        assertEquals("https://www.netflix.com/title/1", RestrictedSites.officialAppUrl("https://www.netflix.com/title/1"))

        assertNull(RestrictedSites.officialAppUrl("http://m.youtube.com/watch?v=abc"))
        assertNull(RestrictedSites.officialAppUrl("https://r1.googlevideo.com/videoplayback"))
        assertNull(RestrictedSites.officialAppUrl("https://www.youtube-nocookie.com/embed/x"))
        assertNull(RestrictedSites.officialAppUrl("https://x.nflxvideo.net/a"))
        assertNull(RestrictedSites.officialAppUrl("https://rumble.com/v1"))
        assertNull(RestrictedSites.officialAppUrl(null))
    }

    @Test fun m6_noPirateHostsAndCleanSuffixes() {
        val forbidden = listOf("streamtape", "dood", "mixdrop", "filemoon", "voe", "streamwish", "vidhide")
        for (site in RestrictedSites.SITES) {
            for (entry in site.suffixes + site.appHosts) {
                for (f in forbidden) {
                    assertFalse("$entry must not contain $f", entry.contains(f))
                }
            }
            for (suffix in site.suffixes) {
                assertEquals("suffix must be lowercase: $suffix", suffix.lowercase(), suffix)
                assertFalse("suffix must not start with dot: $suffix", suffix.startsWith("."))
                assertFalse("suffix must not end with dot: $suffix", suffix.endsWith("."))
            }
        }
    }

    @Test fun m7_lenientHostAndMatch() {
        val matches = listOf(
            "https://%79outube.com/v.mp4",
            "https://ｙｏｕｔｕｂｅ.com/v",
            "https://youtube.com../",
            "https:\\\\www.youtube.com\\v.mp4",
            "https://www.youtube.com/watch?v={x}",
            "https://www.youtube.com/?q=a|b",
            "https:youtube.com/x",
            "https:///youtube.com/x",
            "https://youtube.com:443/",
            " https://youtube.com/\n",
            "https://you\ttube.com/",
            "HTTPS://WWW.YOUTUBE.COM/",
            "https://a@b@youtube.com/",
            "https://rr1---sn.googlevideo.com%2E/",
        )
        for (url in matches) {
            val site = RestrictedSites.match(url)
            assertNotNull("Expected match for $url", site)
            assertEquals("YouTube", site?.provider)
            val h = RestrictedSites.handoff(url)
            assertTrue("Expected Refused for $url but got $h", h is Handoff.Refused)
        }
    }

    /**
     * M-11: UTS-46 compatibility mapping. Expected hosts verified 2026-11-24 against the engine's
     * `url` 2.5.9 (`Url::parse(..).host_str()`): squared, circled and math-bold letters map to
     * youtube.com; negative-squared letters are not mapped (punycode), so they stay unrestricted.
     */
    @Test fun m11_compatibilityLettersMapLikeTheEngine() {
        val squared = "https://🅈🄾🅄🅃🅄🄱🄴.com/"
        val circled = "https://ⓨoutube.com/"
        val mathBold = "https://y𝐨utube.com/"
        for (u in listOf(squared, circled, mathBold)) {
            assertEquals("youtube.com", RestrictedSites.host(u))
            assertEquals("YouTube", RestrictedSites.match(u)?.provider)
            assertTrue(RestrictedSites.handoff(u) is Handoff.Refused)
        }
        val negativeSquared = "https://🆈outube.com/"
        assertEquals("xn--outube-9c14e.com", RestrictedSites.host(negativeSquared))
        assertNull(RestrictedSites.match(negativeSquared))
        // A compatibility character that NFKC maps to a forbidden code point (fullwidth solidus) fails closed.
        assertNull(RestrictedSites.host("https://you／tube.com/"))
        assertTrue(RestrictedSites.handoff("https://you／tube.com/") is Handoff.Malformed)
    }

    @Test fun m8_parserDifferentialNonMatches() {
        assertEquals("youtube.com.evil.example", RestrictedSites.host("https://youtube.com%2eevil.example/"))
        assertNull(RestrictedSites.match("https://youtube.com%2eevil.example/"))
        assertEquals(Handoff.Allowed, RestrictedSites.handoff("https://youtube.com%2eevil.example/"))

        assertEquals("evil.example", RestrictedSites.host("https://evil.example\\@youtube.com/"))
        assertNull(RestrictedSites.match("https://evil.example\\@youtube.com/"))
        assertEquals(Handoff.Allowed, RestrictedSites.handoff("https://evil.example\\@youtube.com/"))

        assertEquals("[::1]", RestrictedSites.host("https://[::1]/"))
        assertNull(RestrictedSites.match("https://[::1]/"))
        assertEquals(Handoff.Allowed, RestrictedSites.handoff("https://[::1]/"))
    }

    @Test fun m9_malformedHandoff() {
        val malformed = listOf(
            "https://exa mple.com/",
            "https://%zz.com/",
            "https://",
            "https://exa<mple.com/",
        )
        for (url in malformed) {
            assertTrue("Expected isHttp for $url", RestrictedSites.isHttp(url))
            assertNull("Expected null host for $url", RestrictedSites.host(url))
            assertEquals("Expected Malformed for $url", Handoff.Malformed, RestrictedSites.handoff(url))
        }
        val contentUrl = "content://media/external/video/1"
        assertFalse(RestrictedSites.isHttp(contentUrl))
        assertEquals(Handoff.Allowed, RestrictedSites.handoff(contentUrl))
    }

    @Test fun m10_officialAppUrlParserAgreement() {
        assertNull(RestrictedSites.officialAppUrl("https:\\\\m.youtube.com\\watch?v=a"))
        assertEquals("https://m.youtube.com/watch?v=a", RestrictedSites.officialAppUrl("https://m.youtube.com/watch?v=a"))
    }

    @Test fun g1_handoff() {
        val ytHandoff = RestrictedSites.handoff("https://m.youtube.com/watch?v=abc")
        assertTrue(ytHandoff is Handoff.Refused)
        val ytRefused = ytHandoff as Handoff.Refused
        assertEquals("YouTube", ytRefused.site.provider)
        assertEquals("https://m.youtube.com/watch?v=abc", ytRefused.appUrl)

        val cdnHandoff = RestrictedSites.handoff("https://r1.googlevideo.com/videoplayback")
        assertTrue(cdnHandoff is Handoff.Refused)
        val cdnRefused = cdnHandoff as Handoff.Refused
        assertEquals("YouTube", cdnRefused.site.provider)
        assertNull(cdnRefused.appUrl)

        val allowed = listOf(
            "https://rumble.com/embed/x",
            "https://archive.org/download/a/b.mp4",
            "http://192.168.1.10:8200/v.mkv",
            "https://cdn.example/v/master.m3u8",
        )
        for (url in allowed) {
            assertEquals("Expected Allowed for $url", Handoff.Allowed, RestrictedSites.handoff(url))
        }
    }

    @Test fun s1_defaultShortcutsContainNoRestrictedUrls() {
        for (s in Stores.DEFAULT_SHORTCUTS) {
            assertFalse("${s.url} must not be restricted", RestrictedSites.isRestricted(s.url))
        }
        val titles = Stores.DEFAULT_SHORTCUTS.map { it.title }
        assertTrue("Must contain Vimeo", titles.contains("Vimeo"))
        assertTrue("Must contain Internet Archive", titles.contains("Internet Archive"))
        assertTrue("Must contain Dailymotion", titles.contains("Dailymotion"))
        assertFalse("Must not contain YouTube", titles.contains("YouTube"))
    }

    @Test fun s3_shortcutsSaveLocationIsOnlyInSaveFunction() {
        val file = listOf(
            File("src/main/java/com/zinccast/app/core/Stores.kt"),
            File("android/app/src/main/java/com/zinccast/app/core/Stores.kt"),
        ).firstOrNull { it.exists() } ?: File("src/main/java/com/zinccast/app/core/Stores.kt")
        val text = file.readText()
        val matches = Regex("""putString\(\s*K_SHORTCUTS""").findAll(text).toList()
        assertEquals("putString(K_SHORTCUTS should appear exactly once in saveShortcuts", 1, matches.size)

        val warmUpBody = text.substringAfter("fun warmUp()").substringBefore("fun addListener")
        assertFalse("warmUp must not write shortcuts", warmUpBody.contains("putString"))
        assertFalse("warmUp must not write shortcuts", warmUpBody.contains("edit()"))
    }

    @Test fun refusalNamesProvider() {
        for (site in RestrictedSites.SITES) {
            val r = RestrictedSites.refusal(site)
            assertTrue(r.contains(site.provider))
            assertEquals(
                "Zinc Cast can't cast or play ${site.provider} videos. Watch them in the Browser or the ${site.provider} app.",
                r,
            )
        }
    }

    private fun readSrc(relPath: String): String {
        val candidates = listOf(
            File("src/main/$relPath"),
            File("android/app/src/main/$relPath"),
        )
        return (candidates.firstOrNull { it.exists() } ?: File("src/main/$relPath")).readText()
    }

    private fun body(src: String, signatureStart: String): String {
        val startIndex = src.indexOf(signatureStart)
        assertTrue("Signature '$signatureStart' not found in source", startIndex >= 0)
        val after = src.substring(startIndex)
        val lines = after.lines()
        val b = StringBuilder()
        for ((index, line) in lines.withIndex()) {
            if (index > 0 && (
                line.startsWith("    fun ") ||
                line.startsWith("    private fun ") ||
                line.startsWith("    override fun ") ||
                line.startsWith("    private companion") ||
                line.startsWith("    companion")
            )) {
                break
            }
            b.append(line).append("\n")
        }
        return b.toString()
    }

    @Test fun g2_handoffGuardsInMainActivity() {
        val src = readSrc("java/com/zinccast/app/MainActivity.kt")

        val castMediaBody = body(src, "private fun castMedia(")
        val cmRefuse = castMediaBody.indexOf("refuseRestricted(")
        val cmExec = castMediaBody.indexOf("executeCast(")
        assertTrue("castMedia must call refuseRestricted", cmRefuse >= 0)
        assertTrue("castMedia must call executeCast", cmExec >= 0)
        assertTrue("refuseRestricted must be called before executeCast in castMedia", cmRefuse < cmExec)

        val playOnPhoneBody = body(src, "private fun playOnPhone(")
        val popRefuse = playOnPhoneBody.indexOf("refuseRestricted(")
        val popPlayer = playOnPhoneBody.indexOf("PlayerActivity")
        assertTrue("playOnPhone must call refuseRestricted", popRefuse >= 0)
        assertTrue("playOnPhone must reference PlayerActivity", popPlayer >= 0)
        assertTrue("refuseRestricted must be called before PlayerActivity in playOnPhone", popRefuse < popPlayer)

        val handleInputBody = body(src, "private fun handleInput(")
        val hiRefuse = handleInputBody.indexOf("refuseRestricted(")
        val hiSheet = handleInputBody.indexOf("MediaLinkSheet(")
        assertTrue("handleInput must call refuseRestricted", hiRefuse >= 0)
        assertTrue("handleInput must reference MediaLinkSheet", hiSheet >= 0)
        assertTrue("refuseRestricted must be called before MediaLinkSheet in handleInput", hiRefuse < hiSheet)

        val execCastBody = body(src, "private fun executeCast(")
        val execRefuse = execCastBody.indexOf("refuseRestricted(")
        val execCastJob = execCastBody.indexOf("castJob")
        assertTrue("executeCast must call refuseRestricted", execRefuse >= 0)
        assertTrue("executeCast must reference castJob", execCastJob >= 0)
        assertTrue("refuseRestricted must be the first statement inside executeCast before castJob", execRefuse < execCastJob)

        val unavIdx = src.indexOf("live.onUnavailableAction")
        assertTrue("live.onUnavailableAction must be present", unavIdx >= 0)
        val playIdx = src.indexOf("PhonePlayback.play(", unavIdx)
        assertTrue("PhonePlayback.play must be present in onUnavailableAction", playIdx >= 0)
        val preceding = src.substring((playIdx - 300).coerceAtLeast(0), playIdx)
        assertTrue("Live unavailable-entry PhonePlayback.play call must have refuseRestricted within preceding 300 characters", preceding.contains("refuseRestricted("))
    }

    @Test fun g3_engineCastOccursOnlyInExecuteCast() {
        val src = readSrc("java/com/zinccast/app/MainActivity.kt")
        val occurrences = Regex("""engine\.cast(With|WithHeaders)?\(""").findAll(src).toList()
        assertEquals("a link must be cast at exactly one place in MainActivity.kt", 1, occurrences.size)

        val execCastBody = body(src, "private fun executeCast(")
        assertTrue("engine.castWith( must occur inside executeCast", execCastBody.contains("engine.castWith("))
        // Films from this phone, converted on the way: only from there as well.
        assertEquals(1, Regex("""\bcastFilm\(""").findAll(src).count())
        assertTrue(execCastBody.contains("castFilm("))
        assertFalse(src.contains("engine.castConverted("))
        val sender = readSrc("java/com/zinccast/app/cast/PhoneSender.kt")
        assertEquals(1, Regex("""engine\.castConverted\(""").findAll(sender).count())
        assertFalse("links are not cast there", sender.contains("engine.castWith("))
    }

    /** Without a main screen the queue goes on by itself: the same sites stay refused. */
    @Test fun g3b_theQueueWithoutAScreenAsksFirstToo() {
        val src = readSrc("java/com/zinccast/app/cast/TvAlone.kt")
        val cast = body(src, "private suspend fun cast(")
        val refused = cast.indexOf("RestrictedSites.isRestricted(")
        assertTrue(refused >= 0)
        for (call in listOf("engine.castWith(", "castFilm(", "sender.share(", "tvQueue.began(")) {
            assertTrue(call, cast.indexOf(call) > refused)
            assertEquals(call, 1, src.split(call).size - 1)
        }
    }

    @Test fun g4_openLiveChannelFiltersRestricted() {
        val src = readSrc("java/com/zinccast/app/MainActivity.kt")
        val openLiveBody = body(src, "private fun openLiveChannel(")
        assertTrue("openLiveChannel body must contain filterNot", openLiveBody.contains("filterNot"))
        assertTrue("openLiveChannel body must contain RestrictedSites.isRestricted", openLiveBody.contains("RestrictedSites.isRestricted"))
    }

    @Test fun a1_pauseAllMediaOnHostPauseAndVisibilityChanged() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        val pauseBody = body(src, "fun onHostPause(")
        val pauseIdx = pauseBody.indexOf("pauseAllMedia()")
        val onPauseIdx = pauseBody.indexOf("onPause()")
        assertTrue("onHostPause must contain pauseAllMedia()", pauseIdx >= 0)
        assertTrue("onHostPause must contain onPause()", onPauseIdx >= 0)
        assertTrue("pauseAllMedia() must occur before onPause() in onHostPause", pauseIdx < onPauseIdx)

        val visBody = body(src, "override fun onVisibilityChanged(")
        val elseIdx = visBody.indexOf("} else {")
        val visPauseIdx = visBody.indexOf("pauseAllMedia()")
        assertTrue("onVisibilityChanged must contain '} else {'", elseIdx >= 0)
        assertTrue("onVisibilityChanged must contain pauseAllMedia()", visPauseIdx >= 0)
        assertTrue("pauseAllMedia() must occur after '} else {' in onVisibilityChanged", visPauseIdx > elseIdx)
    }

    @Test fun a2_reporterScriptSafetyAndFeatures() {
        val script = readSrc("assets/zinc_video_reporter.js")
        assertTrue("Reporter must contain 'zinc:pause'", script.contains("'zinc:pause'"))
        assertTrue("Reporter must contain mediaKeys", script.contains("mediaKeys"))
        assertTrue("Reporter must contain 'encrypted'", script.contains("'encrypted'"))

        val forbidden = listOf(
            "fetch(",
            "XMLHttpRequest",
            "sendBeacon",
            ".play(",
            "requestMediaKeySystemAccess",
            "setMediaKeys",
            "localStorage",
        )
        for (f in forbidden) {
            assertFalse("Reporter must not contain '$f'", script.contains(f))
        }
    }

    @Test fun a3_installReporterProxyRegistration() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        val b = body(src, "private fun installReporter(")
        val seenIdx = b.indexOf("proxies.seen(")
        val reportIdx = b.indexOf("onFrameReport(")
        assertTrue("installReporter must contain proxies.seen(", seenIdx >= 0)
        assertTrue("installReporter must contain onFrameReport(", reportIdx >= 0)
        assertTrue("proxies.seen( must occur before onFrameReport(", seenIdx < reportIdx)
        assertFalse("installReporter body must not contain isRestrictedPage", b.contains("isRestrictedPage"))
    }

    @Test fun a4_browserScreenDoesNotContainPauseTimers() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        assertFalse("BrowserScreen.kt must not contain pauseTimers", src.contains("pauseTimers"))
    }

    @Test fun p6_frameChannelsAndProxyLifecycle() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        val resetBody = body(src, "private fun resetDetection(")
        assertTrue("resetDetection must contain proxies.clear()", resetBody.contains("proxies.clear()"))

        val closeTabBody = body(src, "private fun closeTab(")
        assertTrue("closeTab must contain proxies.clear()", closeTabBody.contains("proxies.clear()"))

        val destroyBody = body(src, "fun destroy(")
        assertTrue("destroy must contain proxies.clear()", destroyBody.contains("proxies.clear()"))

        assertFalse("BrowserScreen.kt must not contain proxies[", src.contains("proxies["))
        assertFalse("BrowserScreen.kt must not contain Map<String, JavaScriptReplyProxy", src.contains("Map<String, JavaScriptReplyProxy"))
        assertTrue("BrowserScreen.kt must use FrameChannels<JavaScriptReplyProxy>", src.contains("FrameChannels<JavaScriptReplyProxy>"))
    }

    @Test fun la_detectionSuppressionOnRestrictedPages() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        val reportBody = body(src, "private fun onFrameReport(")
        val reportRestrictedIdx = reportBody.indexOf("isRestrictedPage(")
        val reportStoreIdx = reportBody.indexOf("t.reports[")
        assertTrue("onFrameReport must contain isRestrictedPage(", reportRestrictedIdx >= 0)
        assertTrue("onFrameReport must contain t.reports[", reportStoreIdx >= 0)
        assertTrue("isRestrictedPage( must occur before t.reports[ in onFrameReport", reportRestrictedIdx < reportStoreIdx)

        val mediaReqBody = body(src, "private fun onMediaRequest(")
        val mediaRestrictedIdx = mediaReqBody.indexOf("isRestrictedPage(")
        val mediaStoreIdx = mediaReqBody.indexOf("t.hits[")
        assertTrue("onMediaRequest must contain isRestrictedPage(", mediaRestrictedIdx >= 0)
        assertTrue("onMediaRequest must contain t.hits[", mediaStoreIdx >= 0)
        assertTrue("isRestrictedPage( must occur before t.hits[ in onMediaRequest", mediaRestrictedIdx < mediaStoreIdx)

        val runDetBody = body(src, "private fun runDetection(")
        assertTrue("runDetection must contain isRestrictedPage(", runDetBody.contains("isRestrictedPage("))
    }

    @Test fun n1_browsingPreservedInWebViewClient() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        val overrideBody = body(src, "override fun shouldOverrideUrlLoading(")
        assertFalse("shouldOverrideUrlLoading must not contain RestrictedSites", overrideBody.contains("RestrictedSites"))
        assertFalse("shouldOverrideUrlLoading must not contain isRestrictedPage", overrideBody.contains("isRestrictedPage"))

        val interceptBody = body(src, "override fun shouldInterceptRequest(")
        assertFalse("shouldInterceptRequest must not contain RestrictedSites", interceptBody.contains("RestrictedSites"))
        assertFalse("shouldInterceptRequest must not contain isRestrictedPage", interceptBody.contains("isRestrictedPage"))
    }

    @Test fun o1_officialAppPlatformWiring() {
        val src = readSrc("java/com/zinccast/app/core/Platform.kt")
        assertTrue("Platform.kt must contain FLAG_ACTIVITY_REQUIRE_NON_BROWSER", src.contains("FLAG_ACTIVITY_REQUIRE_NON_BROWSER"))
        assertTrue("Platform.kt must contain CATEGORY_BROWSABLE", src.contains("CATEGORY_BROWSABLE"))

        val officialAppBody = src.substringAfter("object OfficialApp")
        assertFalse("OfficialApp inner intent must not contain putExtra", officialAppBody.contains("intent.putExtra"))
        assertFalse("OfficialApp body must not contain FLAG_GRANT_", officialAppBody.contains("FLAG_GRANT_"))
    }

    @Test fun o2_officialAppExcludeComponents() {
        val src = readSrc("java/com/zinccast/app/core/Platform.kt")
        val officialAppBody = src.substringAfter("object OfficialApp")
        assertTrue("OfficialApp body must contain EXTRA_EXCLUDE_COMPONENTS", officialAppBody.contains("EXTRA_EXCLUDE_COMPONENTS"))
        assertFalse("OfficialApp body must not contain setClassName", officialAppBody.contains("setClassName"))
        assertFalse("OfficialApp body must not contain setPackage", officialAppBody.contains("setPackage"))
    }

    @Test fun c1_browserScreenPrivateCompanionObject() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        assertTrue("BrowserScreen.kt must contain 'private companion object'", src.contains("private companion object"))
    }

    @Test fun a5_reporterHeartbeatWhilePlaying() {
        val script = readSrc("assets/zinc_video_reporter.js")
        assertTrue("Reporter must contain 'zinc:alive'", script.contains("'zinc:alive'"))
        assertTrue("Reporter must contain setInterval", script.contains("setInterval"))
        assertTrue("Reporter must contain clearInterval(beat)", script.contains("clearInterval(beat)"))
        assertTrue("Reporter must contain addEventListener('play', heartbeat, true)", script.contains("addEventListener('play', heartbeat, true)"))
        assertTrue("Reporter must contain addEventListener('playing', heartbeat, true)", script.contains("addEventListener('playing', heartbeat, true)"))
        assertTrue("Reporter must contain !m.paused && !m.ended", script.contains("!m.paused && !m.ended"))
        assertFalse("Reporter must not contain .play(", script.contains(".play("))
    }

    @Test fun a6_pauseLatchWiring() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        assertTrue("src must contain ALIVE_MESSAGE", src.contains("const val ALIVE_MESSAGE = \"zinc:alive\""))

        val suspendBody = body(src, "private fun isMediaSuspended(")
        assertTrue("isMediaSuspended must contain 't !== tab'", suspendBody.contains("t !== tab"))
        assertTrue("isMediaSuspended must contain 'hostPaused'", suspendBody.contains("hostPaused"))
        assertTrue("isMediaSuspended must contain '!isShown'", suspendBody.contains("!isShown"))

        val installBody = body(src, "private fun installReporter(")
        assertTrue("installReporter must contain 'sendNow = isMediaSuspended(t)'", installBody.contains("sendNow = isMediaSuspended(t)"))
        assertTrue("installReporter must contain 'PAUSE_MESSAGE'", installBody.contains("PAUSE_MESSAGE"))
        assertTrue("installReporter must contain 'ALIVE_MESSAGE'", installBody.contains("ALIVE_MESSAGE"))
        val seenIdx = installBody.indexOf("proxies.seen(")
        val reportIdx = installBody.indexOf("onFrameReport(")
        assertTrue("proxies.seen( must occur before onFrameReport(", seenIdx in 0 until reportIdx)

        val pauseTabBody = body(src, "private fun pauseTabMedia(")
        assertTrue("pauseTabMedia must contain 'proxies.broadcast'", pauseTabBody.contains("proxies.broadcast"))
        assertFalse("pauseTabMedia must not contain 'proxies.forEach'", pauseTabBody.contains("proxies.forEach"))

        val pauseBody = body(src, "fun onHostPause(")
        val hostPausedIdx = pauseBody.indexOf("hostPaused = true")
        val pauseMediaIdx = pauseBody.indexOf("pauseAllMedia()")
        assertTrue("onHostPause must contain 'hostPaused = true'", hostPausedIdx >= 0)
        assertTrue("onHostPause must contain 'pauseAllMedia()'", pauseMediaIdx >= 0)
        assertTrue("'hostPaused = true' must occur before 'pauseAllMedia()'", hostPausedIdx < pauseMediaIdx)

        val resumeBody = body(src, "fun onHostResume(")
        assertTrue("onHostResume must contain 'hostPaused = false'", resumeBody.contains("hostPaused = false"))
    }

    @Test fun a7_reportsReadOnlyStringMessagesAndSkipHeartbeat() {
        val src = readSrc("java/com/zinccast/app/ui/screens/BrowserScreen.kt")
        val b = body(src, "private fun installReporter(")
        assertTrue("installReporter must contain TYPE_STRING check", b.contains("message.type == WebMessageCompat.TYPE_STRING"))
        assertTrue("installReporter must contain ALIVE_MESSAGE check", b.contains("it != ALIVE_MESSAGE"))

        val typeIdx = b.indexOf("message.type == WebMessageCompat.TYPE_STRING")
        val dataIdx = b.indexOf("message.data")
        val seenIdx = b.indexOf("proxies.seen(")

        assertTrue("message.type == WebMessageCompat.TYPE_STRING must be found", typeIdx >= 0)
        assertTrue("message.type must occur before message.data", typeIdx < dataIdx)
        assertTrue("proxies.seen( must be found", seenIdx >= 0)
        assertTrue("proxies.seen( must occur before message.type", seenIdx < typeIdx)

        assertTrue("fallbackScript must skip zinc:alive", b.contains("if(m!=='zinc:alive')window.__zincReport=m"))
    }

    @Test fun a8_heartbeatIsRateLimited() {
        val script = readSrc("assets/zinc_video_reporter.js")
        assertTrue("Reporter must contain rate limit check", script.contains("now - lastAlive < 1000"))
        assertTrue("Reporter must contain lastAlive timestamp update", script.contains("lastAlive = now"))

        val rateLimitIdx = script.indexOf("now - lastAlive < 1000")
        val postAliveIdx = script.indexOf("port.postMessage('zinc:alive')")
        assertTrue("Rate limit check must be found", rateLimitIdx >= 0)
        assertTrue("Rate limit check must occur before postMessage('zinc:alive')", rateLimitIdx < postAliveIdx)
        assertTrue("Heartbeat throttle must use the monotonic clock", script.contains("var now = performance.now();"))
        assertFalse("Heartbeat throttle must not use the wall clock", script.contains("Date.now()"))
    }
}
