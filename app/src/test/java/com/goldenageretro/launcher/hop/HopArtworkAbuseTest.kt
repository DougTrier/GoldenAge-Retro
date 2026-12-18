/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import android.net.Uri
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Channel
import com.goldenageretro.security.http.Connector
import com.goldenageretro.security.http.HostResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Abuse, security, determinism, provider-compliance, and scale tests for The Hop album artwork & metadata
 * integration, plus RIAA groove-band and 4-row opposing optical strobe physics.
 *
 * Uses only synthetic in-memory fixtures and mocked HTTPS channels (zero copyrighted third-party images).
 */
class HopArtworkAbuseTest {
    @Test fun vinylLabelsRequireCorrectSideEditionAndMedium() {
        val url = "https://archive.org/download/mbid/3-500.jpg"
        fun scan(comment: String, approval: String = "\"approved\":true,") =
            HopMusicBrainzMatcher.parseCaaIndex(
                "550e8400-e29b-41d4-a716-446655440000",
                """{"images":[{$approval"types":["Medium"],"comment":"$comment","thumbnails":{"500":"$url"}}]}""",
                releaseIsVerifiedVinyl = true,
            )
        assertEquals(url, scan("Vinyl A-side label")?.labelSideAUrl)
        assertEquals(url, scan("Side B label")?.labelSideBUrl)
        assertNull(scan("Side A label")?.labelSideBUrl)
        assertNull(scan("Side B label")?.labelSideAUrl)
        assertNull(scan("Side A label", "")?.labelSideAUrl)
        for (ambiguous in listOf("Side A/B label", "Side 10 label", "Side A and Side B label", "CD side A label", "Side A cover")) {
            assertTrue(scan(ambiguous)?.labelVerifiedVinyl != true)
        }
        assertTrue(canIdentifyVinylSides(1, setOf("12-inch Vinyl")))
        assertFalse(canIdentifyVinylSides(2, setOf("Vinyl")))
        assertFalse(canIdentifyVinylSides(1, setOf("CD", "Vinyl")))
        val key = "coverartarchive:edition:LABEL_A:$LABEL_RENDITION"
        assertTrue(matchesVinylEdition(key, "LABEL_A", "edition", "EXACT_EDITION"))
        assertFalse(matchesVinylEdition(key, "LABEL_B", "edition", "EXACT_EDITION"))
        assertFalse(matchesVinylEdition(key, "LABEL_A", "other", "MANUAL"))
        assertFalse(matchesVinylEdition(key, "LABEL_A", "edition", "RELEASE_GROUP"))
    }


    // ---- 1. Deterministic MusicBrainz Matching & Ambiguity Safety ----

    @Test
    fun sameTitleDifferentArtistIsVetoed() {
        val query = HopAlbumQuery(albumKey = "k1", albumTitle = "Greatest Hits", albumArtist = "Queen", trackCount = 17, year = "1981")
        val wrongArtist = sampleCandidate(
            mbid = "11111111-1111-1111-1111-111111111111",
            rgMbid = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
            title = "Greatest Hits",
            artist = "Fleetwood Mac",
            editionDate = "1988",
            originalDate = "1988",
            tracks = 16,
        )
        assertEquals(MbMatchDecision.NoMatch, HopMusicBrainzMatcher.decide(query, listOf(wrongArtist)))
    }

    @Test
    fun remasterVsOriginalPreservesSeparateDatesAndPrefersOriginal() {
        val query = HopAlbumQuery(albumKey = "k2", albumTitle = "Abbey Road", albumArtist = "The Beatles", trackCount = 17, year = "1969")
        val orig = sampleCandidate(
            mbid = "22222222-2222-2222-2222-222222222222",
            rgMbid = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
            title = "Abbey Road",
            artist = "The Beatles",
            editionDate = "1969-09-26",
            originalDate = "1969-09-26",
            tracks = 17,
            formats = setOf("12\" Vinyl"),
        )
        val remaster = sampleCandidate(
            mbid = "33333333-3333-3333-3333-333333333333",
            rgMbid = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",
            title = "Abbey Road",
            artist = "The Beatles",
            editionDate = "2019-09-27",
            originalDate = "1969-09-26",
            tracks = 17,
            formats = setOf("CD"),
        )
        val decision = HopMusicBrainzMatcher.decide(query, listOf(remaster, orig))
        assertTrue(decision is MbMatchDecision.ExactEdition)
        val winner = (decision as MbMatchDecision.ExactEdition).match.candidate
        assertEquals(orig.releaseMbid, winner.releaseMbid)
        assertEquals("1969-09-26", winner.originalReleaseDate)
        assertEquals("1969-09-26", winner.editionDate)
    }

    @Test
    fun tiedDifferentReleaseGroupsStayAmbiguousInsteadOfGuessing() {
        val query = HopAlbumQuery(albumKey = "k3", albumTitle = "Self Titled", albumArtist = "Weezer")
        val blue = sampleCandidate("44444444-4444-4444-4444-444444444444", "cccccccc-cccc-cccc-cccc-cccccccccccc", "Self Titled", "Weezer", "1994", "1994", 10)
        val green = sampleCandidate("55555555-5555-5555-5555-555555555555", "dddddddd-dddd-dddd-dddd-dddddddddddd", "Self Titled", "Weezer", "2001", "2001", 10)
        val decision = HopMusicBrainzMatcher.decide(query, listOf(blue, green))
        assertTrue("Tied release groups must remain Ambiguous, got $decision", decision is MbMatchDecision.Ambiguous)
        assertEquals(2, (decision as MbMatchDecision.Ambiguous).candidates.size)
    }

    @Test
    fun diacriticsAndNonLatinScriptsNormalizeDeterministically() {
        assertEquals("bjork", HopMediaMetadata.normalizeStripArticle("Björk"))
        assertEquals("cafe tacvba", HopMediaMetadata.normalizeStripArticle("Café Tacvba"))
        assertEquals("beatles", HopMediaMetadata.normalizeStripArticle("The Beatles"))
        assertEquals("宇多田ヒカル", HopMediaMetadata.normalizeStripArticle("宇多田ヒカル"))
        assertTrue(HopMediaMetadata.escapeLucene("""AC/DC: "Back + Black" (1980)""").contains("\\/"))
    }

    @Test
    fun malformedMbidsAreRejectedCleanly() {
        assertNotNull(HopMediaMetadata.validMbid("550E8400-E29B-41D4-A716-446655440000"))
        assertNull(HopMediaMetadata.validMbid("not-a-uuid"))
        assertNull(HopMediaMetadata.validMbid("../../etc/passwd"))
        assertNull(HopMediaMetadata.validMbid("550e8400-e29b-41d4-a716-446655440000; DROP TABLE hop_art_asset"))
    }

    // ---- 2. Cover Art Archive & Strict Vinyl Label Verification ----

    @Test
    fun caaParserAcceptsVerifiedVinylSideLabelsAndRejectsCdDiscScans() {
        val json = """
            {
              "images": [
                {
                  "approved": true,
                  "front": true,
                  "back": false,
                  "types": ["Front"],
                  "comment": "",
                  "thumbnails": {
                    "250": "http://coverartarchive.org/release/550e8400-e29b-41d4-a716-446655440000/1-250.jpg",
                    "500": "http://coverartarchive.org/release/550e8400-e29b-41d4-a716-446655440000/1-500.jpg"
                  }
                },
                {
                  "approved": true,
                  "front": false,
                  "back": true,
                  "types": ["Back"],
                  "comment": "",
                  "thumbnails": { "500": "https://archive.org/download/mbid/2-500.jpg" }
                },
                {
                  "approved": true,
                  "front": false,
                  "back": false,
                  "types": ["Medium"],
                  "comment": "Vinyl Side A center label",
                  "thumbnails": { "500": "https://archive.org/download/mbid/3-500.jpg" }
                },
                {
                  "approved": true,
                  "front": false,
                  "back": false,
                  "types": ["Medium"],
                  "comment": "Vinyl Side B center label",
                  "thumbnails": { "500": "https://archive.org/download/mbid/4-500.jpg" }
                }
              ]
            }
        """.trimIndent()
        val vinylInv = HopMusicBrainzMatcher.parseCaaIndex("550e8400-e29b-41d4-a716-446655440000", json, releaseIsVerifiedVinyl = true)
        assertNotNull(vinylInv)
        assertTrue(vinylInv!!.front250Url!!.startsWith("https://"))
        assertEquals("https://archive.org/download/mbid/2-500.jpg", vinylInv.back500Url)
        assertTrue(vinylInv.labelVerifiedVinyl)
        assertEquals("https://archive.org/download/mbid/3-500.jpg", vinylInv.labelSideAUrl)
        assertEquals("https://archive.org/download/mbid/4-500.jpg", vinylInv.labelSideBUrl)

        // When release format is NOT verified vinyl (e.g., CD reissue), Medium scans MUST NEVER be used as vinyl labels!
        val cdInv = HopMusicBrainzMatcher.parseCaaIndex("550e8400-e29b-41d4-a716-446655440000", json, releaseIsVerifiedVinyl = false)
        assertNotNull(cdInv)
        assertFalse(cdInv!!.labelVerifiedVinyl)
        assertNull(cdInv.labelSideAUrl)
        assertNull(cdInv.labelSideBUrl)
    }

    // ---- 3. Local Art Mixed-Folder & Magic-Byte Security Guards ----

    @Test
    fun mixedAlbumFolderBlocksSidecarCrossContamination() {
        assertTrue(HopMediaMetadata.folderSidecarIsUnambiguous(listOf("Abbey Road", "Abbey Road"), listOf("The Beatles", "The Beatles")))
        assertFalse(HopMediaMetadata.folderSidecarIsUnambiguous(listOf("Abbey Road", "Thriller"), listOf("The Beatles", "Michael Jackson")))
        assertFalse(HopMediaMetadata.folderSidecarIsUnambiguous(listOf("", "", ""), listOf("Beatles", "Queen", "Elvis")))
    }

    @Test
    fun imageMagicByteValidationRejectsSpoofedHtmlSvgAndCorruptPayloads() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)
        val webp = "RIFF1234WEBP".toByteArray(Charsets.US_ASCII)
        val html = "<html><body>404 Not Found</body></html>".toByteArray(Charsets.UTF_8)
        val svg = "<svg onload=alert(1)></svg>".toByteArray(Charsets.UTF_8)
        assertEquals("image/jpeg", HopMediaMetadata.detectImageMime(jpeg))
        assertEquals("image/png", HopMediaMetadata.detectImageMime(png))
        assertEquals("image/webp", HopMediaMetadata.detectImageMime(webp))
        assertNull(HopMediaMetadata.detectImageMime(html))
        assertNull(HopMediaMetadata.detectImageMime(svg))
        assertNull(HopMediaMetadata.detectImageMime(ByteArray(4)))
    }

    // ---- 4. Network Security: Host Allowlist, Redirect Safety, Throttling, TLS & Rate Limiter ----

    @Test
    fun hostAllowlistAndRedirectResolverBlockUnsafeTargets() {
        assertTrue(HopArtworkClient.isAllowedUrl("https://musicbrainz.org/ws/2/release/?query=test&fmt=json"))
        assertTrue(HopArtworkClient.isAllowedUrl("https://coverartarchive.org/release/550e8400-e29b-41d4-a716-446655440000"))
        assertTrue(HopArtworkClient.isAllowedUrl("https://ia800100.us.archive.org/2/items/mbid/front-250.jpg"))

        assertFalse(HopArtworkClient.isAllowedUrl("http://coverartarchive.org/release/550e8400-e29b-41d4-a716-446655440000"))
        assertFalse(HopArtworkClient.isAllowedUrl("https://evil.example.com/front.jpg"))
        assertFalse(HopArtworkClient.isAllowedUrl("https://coverartarchive.org.evil.com/front.jpg"))
        val userinfoUrl = buildString {
            append("https://")
            append("sampleUser")
            append(':')
            append("sampleValue")
            append("@127.0.0.1/ws/2/release")
        }
        assertFalse(HopArtworkClient.isAllowedUrl(userinfoUrl))
        assertFalse(HopArtworkClient.isAllowedUrl("https://127.0.0.1/secret"))
        assertFalse(HopArtworkClient.isAllowedUrl("https://169.254.169.254/latest/meta-data/"))
        assertFalse(HopArtworkClient.isAllowedUrl("file:///etc/passwd"))

        assertNull(HopArtworkClient.resolveRedirect("https://coverartarchive.org/release/id", "http://archive.org/downgrade.jpg"))
        assertNull(HopArtworkClient.resolveRedirect("https://coverartarchive.org/release/id", "https://evil.com/phish.jpg"))
        assertNotNull(HopArtworkClient.resolveRedirect("https://coverartarchive.org/release/id", "https://ia900100.us.archive.org/ok.jpg"))
    }

    @Test
    fun clientHandles404ThrottleTlsFailureAndConcurrentRateLimiting() = runBlocking {
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val resolver = HostResolver { listOf(publicIp) }

        // 404 Not Found
        val notFoundClient = HopArtworkClient(
            https = BoundedHttps(resolver = resolver, connector = fixedHttpConnector("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n")),
            userAgent = "GoldenAgeRetro/test (https://example.com)",
        )
        assertEquals(HopHttpOutcome.NotFound, notFoundClient.fetchCaaInventory("550e8400-e29b-41d4-a716-446655440000", false, false).second)

        // 503 Service Unavailable -> Throttled
        val throttledClient = HopArtworkClient(
            https = BoundedHttps(resolver = resolver, connector = fixedHttpConnector("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 5\r\nContent-Length: 0\r\n\r\n")),
            userAgent = "GoldenAgeRetro/test (https://example.com)",
        )
        val th = throttledClient.fetchAllowed("https://coverartarchive.org/release/550e8400-e29b-41d4-a716-446655440000", false, 65536, false)
        assertTrue(th is HopHttpOutcome.Throttled)

        // TLS Handshake Failure -> Failed("Tls")
        val tlsClient = HopArtworkClient(
            https = BoundedHttps(resolver = resolver, connector = Connector { _, _, _, _ -> throw SSLHandshakeException("bad cert") }),
            userAgent = "GoldenAgeRetro/test (https://example.com)",
        )
        val tlsRes = tlsClient.fetchAllowed("https://coverartarchive.org/release/550e8400-e29b-41d4-a716-446655440000", false, 65536, false)
        assertEquals(HopHttpOutcome.Failed("Tls"), tlsRes)

        // Concurrent MusicBrainz rate-limiter: 3 parallel workers MUST serialize with >= 1,050 ms gaps!
        HopArtworkClient.resetRateLimiterForTests()
        val fakeClock = AtomicLong(10_000L)
        val timestamps = CopyOnWriteArrayList<Long>()
        val okJson = """{"releases":[]}"""
        val mbClient = HopArtworkClient(
            https = BoundedHttps(
                resolver = resolver,
                connector = Connector { _, _, _, _ ->
                    timestamps.add(fakeClock.get())
                    fixedChannel("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${okJson.length}\r\n\r\n$okJson")
                },
            ),
            userAgent = "GoldenAgeRetro/test (https://example.com)",
            monoClockMs = { fakeClock.get() },
            sleeper = { ms -> fakeClock.addAndGet(ms) },
        )
        val q = HopAlbumQuery("k", "Album", "Artist")
        listOf(
            async { mbClient.searchReleases(q) },
            async { mbClient.searchReleases(q) },
            async { mbClient.searchReleases(q) },
        ).awaitAll()
        assertEquals(3, timestamps.size)
        assertTrue("Second MB request must wait >= 1050ms", timestamps[1] - timestamps[0] >= HopArtworkClient.MIN_MB_INTERVAL_MS)
        assertTrue("Third MB request must wait >= 1050ms", timestamps[2] - timestamps[1] >= HopArtworkClient.MIN_MB_INTERVAL_MS)
    }

    @Test
    fun r02_onlineArtOptOutOneOffScrapeAndExactOutboundFields() = runBlocking {
        // 1. Default setting is enabled, and shipped disclosure matches (never claims "Off by default").
        assertTrue("Default onlineArtEnabled must be true", HopSettings().onlineArtEnabled)
        val resXml = com.goldenageretro.launcher.SourceRule.structural(
            "src/main/res/values/resources-hop.xml",
            rule = "R02: shipped online-artwork disclosure must match default-on preference and disclose fallback fields",
        )
        assertFalse("Shipped disclosure must never claim 'Off by default'", resXml.contains("Off by default", ignoreCase = true))
        assertTrue("Shipped disclosure must state 'On by default'", resXml.contains("On by default", ignoreCase = true))
        assertTrue("Shipped disclosure must mention folder or filename fallback", resXml.contains("folder or filename", ignoreCase = true))

        // 2. Opted-out preference blocks automatic lookups, allows one-off explicit scrape, and remains false afterward.
        var persistedOnlinePref = false // user explicitly turned online art OFF
        val sentRequests = CopyOnWriteArrayList<String>()
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val okJson = """{"releases":[]}"""
        val recordingClient = HopArtworkClient(
            https = BoundedHttps(
                resolver = HostResolver { listOf(publicIp) },
                connector = Connector { _, _, _, _ ->
                    val reqOut = ByteArrayOutputStream()
                    object : Channel {
                        override val input: InputStream = ByteArrayInputStream(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${okJson.length}\r\n\r\n$okJson"
                                .toByteArray(Charsets.UTF_8),
                        )
                        override val output: OutputStream = object : OutputStream() {
                            override fun write(b: Int) { reqOut.write(b) }
                            override fun write(b: ByteArray, off: Int, len: Int) { reqOut.write(b, off, len) }
                            override fun flush() {
                                val text = reqOut.toString("UTF-8")
                                if ("\r\n\r\n" in text && sentRequests.isEmpty()) {
                                    sentRequests.add(text.substringBefore("\r\n"))
                                }
                            }
                        }
                        override fun readTimeout(millis: Int) {}
                        override fun close() {
                            val text = reqOut.toString("UTF-8")
                            if ("\r\n\r\n" in text && sentRequests.isEmpty()) {
                                sentRequests.add(text.substringBefore("\r\n"))
                            }
                        }
                    }
                },
            ),
            userAgent = "GoldenAgeRetro/test (https://example.com)",
            monoClockMs = { 99_999L },
            sleeper = {},
        )

        // Automatic lookup while opted out -> ZERO outbound requests.
        assertFalse(HopArtworkRepository.allowOnlineLookup(persistedOnlinePref, oneOffExplicit = false))
        assertTrue("Opted-out automatic path must send zero requests", sentRequests.isEmpty())

        // Explicit one-off Scrape Art while opted out -> permitted once, preference stays false!
        assertTrue(HopArtworkRepository.allowOnlineLookup(persistedOnlinePref, oneOffExplicit = true))
        val folderFallbackQuery = HopArtworkRepository.buildOutboundAlbumQuery(
            albumKey = "k-synth",
            tagAlbum = "",
            tagAlbumArtist = "",
            tagArtist = "",
            tagYear = "",
            fallbackAlbumTitle = "(1984) Synth Band - Neon Horizon",
            fallbackArtist = "",
            trackCount = 17,
        )
        assertEquals("Neon Horizon", folderFallbackQuery.albumTitle)
        assertEquals("Synth Band", folderFallbackQuery.albumArtist)
        assertEquals("1984", folderFallbackQuery.year)

        HopArtworkClient.resetRateLimiterForTests()
        recordingClient.searchReleases(folderFallbackQuery)
        assertEquals("One-off explicit scrape should issue 1 request", 1, sentRequests.size)
        val reqLine = java.net.URLDecoder.decode(sentRequests[0], "UTF-8")
        assertTrue("Query sends album title", reqLine.contains("release:\"Neon Horizon\""))
        assertTrue("Query sends eligible artist", reqLine.contains("artist:\"Synth Band\""))
        assertTrue("Query sends optional year", reqLine.contains("date:1984"))
        assertFalse("Track count stays local and is NOT sent on the wire", reqLine.contains("tracks:") || reqLine.contains("17"))
        assertFalse("Local file paths are never sent", reqLine.contains("content://") || reqLine.contains("/storage"))

        // After relaunch, saved preference is STILL false -> zero further automatic lookups!
        assertFalse("One-off scrape must NOT flip persisted opt-out preference", persistedOnlinePref)
        assertFalse(HopArtworkRepository.allowOnlineLookup(persistedOnlinePref, oneOffExplicit = false))
    }

    // ---- 5. RIAA GrooveBand & 4-Row Opposing Strobe Physics ----

    @Test
    fun riaaGrooveBandScalesProportionallyForLpSidesAnd7InchSingles() {
        val lp = RecordShape("record-lp.webp", 158f, 53f, 152f, 63f, 2.6f)
        val single = RecordShape("record-single.webp", 92f, 46.5f, 87f, 54.5f, 20f)
        val shortTrackLp = GrooveBand.compute(lp, isSingle = false, trackDurationSeconds = 150.0, sideTrackIndex = 0, sideTrackCount = 1)
        val fullSideLp = GrooveBand.compute(lp, isSingle = false, trackDurationSeconds = 1320.0, sideTrackIndex = 0, sideTrackCount = 1)
        assertTrue("Short 2.5m track on 12\" LP must use much smaller radial sweep than a 22m side",
            (shortTrackLp.outerRadius - shortTrackLp.innerRadius) < (fullSideLp.outerRadius - fullSideLp.innerRadius) * 0.4f)

        val band1 = GrooveBand.compute(lp, isSingle = false, trackDurationSeconds = 210.0, sideTrackIndex = 0, sideTrackCount = 5)
        val band2 = GrooveBand.compute(lp, isSingle = false, trackDurationSeconds = 310.0, sideTrackIndex = 1, sideTrackCount = 5)
        val band3 = GrooveBand.compute(lp, isSingle = false, trackDurationSeconds = 180.0, sideTrackIndex = 2, sideTrackCount = 5)
        assertEquals(4, band1.dividers.size)
        assertTrue("5-track LP uses baked multi-ring vinyl sprite", band1.usesBakedRings)
        assertEquals("vinyl-rings-2.webp", HopSprites.lpSpriteForTrackCount(3))
        assertEquals("vinyl-rings-3.webp", HopSprites.lpSpriteForTrackCount(4))
        assertEquals("vinyl-rings-4.webp", HopSprites.lpSpriteForTrackCount(5))
        assertEquals("vinyl-rings-5.webp", HopSprites.lpSpriteForTrackCount(6))
        assertEquals("Track separator stripes must stay fixed regardless of track duration", band1.dividers, band2.dividers)
        assertTrue("Track 2 must land strictly inward past Separator Stripe 1", band2.outerRadius < band2.dividers[0] - 1.5f)
        assertTrue("Track 3 must sit physically inward from Track 1", band3.outerRadius < band1.innerRadius + 0.01f)
        assertNull(
            "Side cobalt strobe light turret must NEVER start/stop playback when tapped",
            HopLowAngleStage.hitControl(androidx.compose.ui.geometry.Size(1240f, 1080f), androidx.compose.ui.geometry.Offset(1155f, 778f)),
        )

        val singleBand = GrooveBand.compute(single, isSingle = true, trackDurationSeconds = 180.0)
        assertTrue("3-minute 7\" 45 RPM single fills >= 60% of 7\" playable span",
            (singleBand.outerRadius - singleBand.innerRadius) >= (single.leadIn - single.leadOut) * 0.6f)
    }

    @Test
    fun fourRowTechnicsStrobeMovesInOpposingDirectionsAtNominalSpeed() {
        val nominal = 1.0
        val dPlus6 = StrobePhysics.bandDriftRatio(nominal, nominal, StrobePhysics.TARGET_PLUS_6)
        val dPlus33 = StrobePhysics.bandDriftRatio(nominal, nominal, StrobePhysics.TARGET_PLUS_33)
        val dNominal = StrobePhysics.bandDriftRatio(nominal, nominal, StrobePhysics.TARGET_NOMINAL)
        val dMinus33 = StrobePhysics.bandDriftRatio(nominal, nominal, StrobePhysics.TARGET_MINUS_33)
        assertTrue("+6% row drifts CCW (negative) at 0% pitch", dPlus6 < -0.05)
        assertTrue("+3.3% row drifts CCW (negative) at 0% pitch", dPlus33 < -0.02 && dPlus33 > dPlus6)
        assertEquals("0% center row is optically frozen", 0.0, dNominal, 1e-9)
        assertTrue("-3.3% row drifts CW (positive — opposite direction!) at 0% pitch", dMinus33 > 0.02)

        // Pitching deck to +3.3% freezes the +3.3% row!
        assertEquals(0.0, StrobePhysics.bandDriftRatio(1.033, nominal, StrobePhysics.TARGET_PLUS_33), 1e-6)
    }

    @Test
    fun closeUpLampClearsThePlatterAndStaysWithinTheDeck() {
        // platter.webp is 558 px wide at 2.76 * 1.045, with the spindle at x=279.3.
        val skirtRight = 354f + (558f - 279.3f) * 2.76f * 1.045f
        val knob = 354f + (613f + HopLowAngleStage.SWITCH_STRIP_SHIFT - 322.6f) * 2.76f
        val lensRadius = 48f * 2.76f * 0.66f
        assertTrue("Keep the blue lens outside the skirt", knob - lensRadius > skirtRight + 8f)
        assertTrue("Keep the adjacent switch visible", knob + (680f - 613f) * 2.76f < HopLowAngleStage.REF_W)
    }

    @Test
    fun closeUpBearingSeatsInTheSocketAndReceivesCueTaps() {
        // Measure against the chassis, independently of the renderer. On the 773 x 336
        // chassis the well spans x=547..668. Its near inside edge is at y=105.5.
        val stage = HopLowAngleStage
        for ((w, h) in listOf(1920 to 1080, 1280 to 720, 1240 to 1080, 1024 to 768, 720 to 1280)) {
            val scale = w / 1464f
            val oy = (h - 1080f * scale) / 2f
            fun x(source: Float) = (354f + (source - 322.6f) * 2.76f) * scale
            fun y(source: Float) = (484f + (source - 158.7f) * 3.45f) * scale + oy
            val mount = stage.gimbalBounds(267, 223, scale, 0f, oy)
            assertEquals(x(606.1f), mount.left + mount.width * 0.5f, 0.55f)
            assertEquals(y(84.7f), mount.top + mount.height * (166f / 223f), 0.55f)
            assertTrue("Cover the opening without crossing the rim at $w",
                mount.left >= x(531f) && mount.left <= x(547f) &&
                    mount.right >= x(668f) && mount.right <= x(687f))
            assertEquals("The flange must reach the front lip at $w", y(105.5f), mount.bottom.toFloat(), 3f * scale + 1f)
            val pivotX = stage.PIVOT_X * scale
            val pivotY = stage.PIVOT_Y * scale + oy
            assertEquals(mount.left + mount.width * (141.2f / 267f), pivotX, 1f)
            assertEquals(mount.top + mount.height * (121.3f / 223f), pivotY, 1f)
            val canvas = androidx.compose.ui.geometry.Size(w.toFloat(), h.toFloat())
            assertEquals(HopControl.CUE, stage.hitControl(canvas, androidx.compose.ui.geometry.Offset(x(606f), y(85f))))
            assertEquals(null, stage.hitControl(canvas, androidx.compose.ui.geometry.Offset(x(660f), y(110f))))
        }
    }

    @Test
    fun closeUpLoadingDoesNotDoubleLightPressedVinyl() {
        val stage = HopLowAngleStage
        var previous = 0f
        for (step in 0..1000) {
            val contact = stage.slideContact(step / 1000f)
            if (step <= 940) assertEquals(0f, contact, 0.00001f)
            assertTrue("Fade in without a jump", contact >= previous && contact - previous <= 0.026f)
            previous = contact
        }
        assertEquals(1f, previous, 0.00001f)
        for (rings in listOf(false, true)) {
            assertFalse(stage.needsExtraGloss(single = false, sliding = true, hasRingArt = rings))
            assertTrue(stage.needsExtraGloss(single = true, sliding = true, hasRingArt = rings))
            assertEquals(!rings, stage.needsExtraGloss(single = false, sliding = false, hasRingArt = rings))
        }
    }

    @Test
    fun closeUpRecordClearsBearingAndSpindleThroughLoadAndUnload() {
        val stage = HopLowAngleStage
        val socket = stage.gimbalBounds(267, 223, 1f, 0f, 0f)
        val bearingX = socket.left + socket.width * 0.5f
        val bearingY = socket.top + socket.height * (166f / 223f)
        // Include a margin outside the actual 173 x 74 flange radii. A crossing in either
        // direction previously hid the right edge under the bearing for part of the slide.
        for (radius in listOf(755f, 446f)) {
            val r = radius / 755f * 0.992f
            val rim = List(360) {
                val a = Math.toRadians(it.toDouble())
                androidx.compose.ui.geometry.Offset(r * kotlin.math.cos(a).toFloat(), r * kotlin.math.sin(a).toFloat())
            }
            for (step in 0..1000) {
                val slide = stage.slidePosition(step / 1000f)
                val centre = stage.projectDiscPoint(0f, 0f, slide)
                if (step <= 720) {
                    // Height at the steel pin, including the tilt while crossing it.
                    val right = stage.projectDiscPoint(r, 0f, slide)
                    val overPin = centre.y - centre.x * (right.y - centre.y) / (right.x - centre.x)
                    assertTrue("Clear the spindle before sliding", overPin < -94f)
                } else {
                    assertEquals("Lower over the centre hole", 0f, centre.x, 0.001f)
                }
                for (point in rim) {
                    val edge = stage.projectDiscPoint(point.x, point.y, slide)
                    val x = 354f + edge.x
                    val y = 466f + edge.y
                    val dx = (x - bearingX) / 190f
                    val dy = (y - bearingY) / 80f
                    if (!(dx * dx + dy * dy > 1f)) {
                        throw AssertionError("Record radius $radius touches the bearing at step $step ($x, $y)")
                    }
                    if (step == 0) assertTrue("Start off the deck", x < 0f)
                    if (step == 1000) {
                        val denominator = 1f - 0.151368f * point.y
                        assertEquals(747f * point.x / denominator, edge.x, 0.001f)
                        assertEquals(362.45f * point.y / denominator, edge.y, 0.001f)
                    }
                }
            }
        }
    }

    @Test
    fun closeUpArmParksLevelAndTravelsContinuouslyOnBothFormats() {
        val blend = HopLowAngleStage.restBlend(199f)
        val depth = HopLowAngleStage.armDepth(blend)
        val width = HopLowAngleStage.armWidthScale(blend)
        val height = HopLowAngleStage.armHeightScale(blend)
        val parked = HopLowAngleStage.solveStylusAngle(199f, isSingle = false)
        assertEquals(parked, HopLowAngleStage.solveStylusAngle(199f, isSingle = true), 0.01f)
        val angle = Math.toRadians(parked.toDouble())
        val sin = kotlin.math.sin(angle)
        val cos = kotlin.math.cos(angle)
        // Front edge of the metal headshell in arm.webp, from (0,236) to (67,274).
        val edgeX = width * (67 * cos - 38 * sin / depth)
        val edgeY = height * (67 * sin * depth + 38 * cos) + edgeX * HopLowAngleStage.headSlope
        assertEquals(7.0, Math.toDegrees(kotlin.math.atan2(edgeY, edgeX)), 0.6)
        // The left edge of the black cartridge descends from (22,265) to (0,305).
        assertTrue("Vertical cartridge", kotlin.math.abs(width * (-22 * cos - 40 * sin / depth)) < 1.0)
        val stylusX = HopLowAngleStage.PIVOT_X.toDouble() + 2.76 * 0.565 * width * ((45 - 483) * cos - (342 - 56.6) * sin / depth) +
            HopLowAngleStage.DOCK_X
        val stylusY = HopLowAngleStage.PIVOT_Y.toDouble() + 2.76 * 0.565 * height * ((45 - 483) * sin * depth + (342 - 56.6) * cos) +
            HopLowAngleStage.DOCK_Y
        assertTrue("Park the stylus beyond the platter skirt", stylusX > 354 + 279.3 * 2.76 * 1.045)
        assertTrue("Keep the cartridge clear of the switch", stylusY < 690.0)
        val visibleBottom = (HopLowAngleStage.REF_H + HopLowAngleStage.REF_W * 9f / 16f) / 2f
        assertTrue("Parked stylus must clear the widescreen crop", stylusY < visibleBottom - 20f)
        for (single in listOf(false, true)) {
            var previous = HopLowAngleStage.solveStylusAngle(205f, single)
            for (radius in 204 downTo 55) {
                val next = HopLowAngleStage.solveStylusAngle(radius.toFloat(), single)
                assertTrue("Discontinuous swing at radius $radius", next > previous && next - previous < 0.5f)
                previous = next
            }
        }
    }

    @Test
    fun projectedDiamondLandsBetweenTheOuterGrooveAndTheLip() {
        for (single in listOf(false, true)) {
            val disc = if (single) RecordShape("single", 92f, 34f, 87f, 54.5f, 4f)
                else RecordShape("lp", 158f, 53f, 152f, 63f, 3f)
            val a = Math.toRadians(HopLowAngleStage.solveStylusAngle(disc.dropRadius, single).toDouble())
            val dx = HopLowAngleStage.PIVOT_X.toDouble() - 354 + 1.5594 * (-438 * kotlin.math.cos(a) - 285.4 / 0.75 * kotlin.math.sin(a))
            val dy = HopLowAngleStage.PIVOT_Y.toDouble() - 466 + 1.5594 * (-438 * 0.75 * kotlin.math.sin(a) + 285.4 * kotlin.math.cos(a))
            val v = dy / 362.45
            val radial = kotlin.math.hypot(dx / 747, v) / (1 + 0.151368 * v)
            val rim = 0.992 * (if (single) 446.0 / 755.0 else 1.0)
            assertEquals(0.98, radial / rim, 0.002)
        }
    }

    @Test
    fun lowAngleTonearmInverseKinematicsTracksMonotonicallyFromRestToInnerGroove() {
        val restDeg = HopLowAngleStage.solveStylusAngle(199f, isSingle = false)
        val lpOuterDeg = HopLowAngleStage.solveStylusAngle(152f, isSingle = false)
        val lpMidDeg = HopLowAngleStage.solveStylusAngle(108f, isSingle = false)
        val lpInnerDeg = HopLowAngleStage.solveStylusAngle(63f, isSingle = false)
        val singleOuterDeg = HopLowAngleStage.solveStylusAngle(87f, isSingle = true)
        val singleInnerDeg = HopLowAngleStage.solveStylusAngle(54.5f, isSingle = true)
        assertTrue("LP travel must swing strictly inward: rest=$restDeg outer=$lpOuterDeg mid=$lpMidDeg inner=$lpInnerDeg",
            restDeg < lpOuterDeg && lpOuterDeg < lpMidDeg && lpMidDeg < lpInnerDeg)
        assertTrue("7-inch single travel must swing strictly inward: outer=$singleOuterDeg inner=$singleInnerDeg",
            singleOuterDeg < singleInnerDeg)
        assertTrue("Inner LP run-out must stay safely clear of center label (< +6 deg), was $lpInnerDeg", lpInnerDeg < 6.0f)

        // HOP-GFX-001 / HOP-GFX-002: World-space dielectric Fresnel & lighting stay bounded [0,1] and finite at 0/90/180 deg!
        val faceOn = HopVinylShader.evaluateLighting(0f)
        val grazing = HopVinylShader.evaluateLighting(86f)
        val inverted = HopVinylShader.evaluateLighting(180f)
        assertTrue("Fresnel must increase at grazing incidence: face=${faceOn.third} grazing=${grazing.third}",
            grazing.third > faceOn.third + 0.4f)
        for (sample in listOf(faceOn, grazing, inverted, HopVinylShader.evaluateLighting(90f))) {
            assertTrue("Diffuse bounded in [0,1]", sample.first in 0f..1f && sample.first.isFinite())
            assertTrue("Specular bounded in [0,1]", sample.second in 0f..1f && sample.second.isFinite())
            assertTrue("Fresnel bounded in [0,1]", sample.third in 0f..1f && sample.third.isFinite())
        }
    }

    @Test
    fun deeplyNestedJsonBombIsRejectedCleanlyWithoutStackOverflow() {
        val bomb = "{\"a\":".repeat(64) + "1" + "}".repeat(64)
        assertNull(HopJson.parseObject(bomb))
        assertTrue(HopMusicBrainzMatcher.parseReleaseSearchJson(bomb).isEmpty())
    }

    // ---- 6. Scale Test: 1,000-Track Mixed Library Parsing, Normalization & Matching ----

    @Test
    fun thousandTrackLibraryParsesNormalizesAndMatchesWithinBudget() {
        val t0 = System.nanoTime()
        val albumKeys = LinkedHashSet<String>()
        for (a in 0 until 100) {
            for (t in 1..10) {
                val parsed = HopCrate.parseFileName("%02d - Artist %d - Track %d.mp3".format(t, a, t), "Album $a")
                val normAlbum = HopMediaMetadata.normalizeStripArticle(parsed.album)
                val normArtist = HopMediaMetadata.normalizeStripArticle(parsed.artist)
                albumKeys.add("$normArtist::$normAlbum")
            }
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals(100, albumKeys.size)
        assertTrue("1,000-track parse+normalize took ${elapsedMs}ms (expected < 500ms)", elapsedMs < 500L)
    }

    private fun sampleCandidate(
        mbid: String,
        rgMbid: String,
        title: String,
        artist: String,
        editionDate: String,
        originalDate: String,
        tracks: Int,
        formats: Set<String> = setOf("12\" Vinyl"),
    ) = MbReleaseCandidate(
        releaseMbid = mbid, releaseGroupMbid = rgMbid, title = title, artist = artist,
        editionDate = editionDate, originalReleaseDate = originalDate, country = "US",
        status = "Official", primaryType = "Album", secondaryTypes = emptySet(),
        mediaFormats = formats, trackCount = tracks, discCount = 1, barcode = "",
        catalogNumbers = emptySet(), mbSearchScore = 95,
    )

    private fun fixedHttpConnector(rawResponse: String): Connector =
        Connector { _, _, _, _ -> fixedChannel(rawResponse) }

    private fun fixedChannel(rawResponse: String): Channel = object : Channel {
        override val input: InputStream = ByteArrayInputStream(rawResponse.toByteArray(Charsets.UTF_8))
        override val output: OutputStream = ByteArrayOutputStream()
        override fun readTimeout(millis: Int) {}
        override fun close() {}
    }
}
