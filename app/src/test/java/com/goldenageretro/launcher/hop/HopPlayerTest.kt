/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.launcher.catalog.timemachine.HistoricalArchiveRecord
import com.goldenageretro.launcher.catalog.timemachine.HistoricalCategory
import com.goldenageretro.launcher.catalog.timemachine.HistoricalConflictStatus
import com.goldenageretro.launcher.catalog.timemachine.HistoricalDatePrecision
import com.goldenageretro.launcher.catalog.timemachine.HistoricalEvidenceTier
import com.goldenageretro.launcher.catalog.timemachine.HistoricalVerificationStatus
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HopPlayerTest {
    @Test fun phoneAndTvTransportFollowsTheCurrentViewport() {
        val phone = HopConsoleLayout(portrait = true, stackTransport = true)
        val wide = HopConsoleLayout(portrait = false, stackTransport = false)
        val short = HopConsoleLayout(portrait = false, stackTransport = true)
        for (scale in listOf(1f, 1.3f, 1.5f, 2f)) {
            assertEquals(phone, hopConsoleLayout(360f, 780f, scale))
            assertEquals(phone, hopConsoleLayout(320f, 568f, scale))
            assertEquals(short, hopConsoleLayout(568f, 320f, scale))
            assertEquals(phone, hopConsoleLayout(720f, 1200f, scale))
        }
        assertEquals(wide, hopConsoleLayout(780f, 360f, 1f))
        assertEquals(wide, hopConsoleLayout(960f, 540f, 1f))
        assertEquals(short, hopConsoleLayout(780f, 360f, 1.3f))
        assertEquals(phone, hopConsoleLayout(360f, 780f, 1f))
    }

    @Test fun discIdMatchesPublishedMusicBrainzExample() {
        val offsets = listOf(150, 15363, 32314, 46592, 63414, 80489, 95462)
        val id = HopDiscLayout.discId(offsets.zipWithNext { a, b -> b - a })
        assertEquals("49HHV7Eb8UKF3aQiNmu1GR8vKTY-", id)
        assertNull(HopDiscLayout.discId(listOf(0, 1)))
        assertNull(HopDiscLayout.discId(List(100) { 500 }))
        assertNull(HopDiscLayout.discId(listOf(450000, 2)))
    }

    @Test fun readsOnlyStreamInfoAndNeverRoundsSamples() {
        fun header(samples: Long, rate: Long = 44100L): java.io.ByteArrayInputStream {
            val data = java.nio.ByteBuffer.allocate(48)
            data.putInt(0x664c6143).putInt(34).position(18)
            data.putLong((rate shl 44) or (1L shl 41) or (15L shl 36) or samples)
            return data.array().inputStream()
        }
        val stream = header(44100)
        assertEquals(75, HopDiscLayout.frames(stream))
        assertEquals(6, stream.available())
        assertNull(HopDiscLayout.frames(header(0)))
        assertNull(HopDiscLayout.frames(header(44101)))
        assertNull(HopDiscLayout.frames(header(44100, 48000)))
        assertNull(HopDiscLayout.frames(ByteArray(42).inputStream()))
    }

    @Test fun discBoundariesAndIncompleteRipsFailClosed() {
        val positions = listOf(2 to 1, 1 to 2, 1 to 1)
        assertEquals(listOf(listOf(2, 1), listOf(0)), HopDiscLayout.order(positions, 2, listOf(2, 1)))
        assertNull(HopDiscLayout.order(positions.drop(1), 2, emptyList()))
        assertNull(HopDiscLayout.order(positions.dropLast(1), 2, emptyList()))
        assertNull(HopDiscLayout.order(positions + (2 to 1), 2, emptyList()))
        assertNull(HopDiscLayout.order(positions, 2, listOf(1, 2)))
        val ids = listOf("49HHV7Eb8UKF3aQiNmu1GR8vKTY-", "lwHl8fGzJyLXQR33ug60E8jhf4k-")
        val raw = """{"releases":[{"title":"Collection","id":"f26ee315-c6b6-4518-9ac9-a90d6a9712bd",
            "media":[{"position":1,"discs":[{"id":"49HHV7Eb8UKF3aQiNmu1GR8vKTY-"}]},
            {"position":2,"discs":[{"id":"lwHl8fGzJyLXQR33ug60E8jhf4k-"}]}]}]}"""
        val published = HopMusicBrainzMatcher.parseReleaseSearchJson(raw).single().discIds
        assertTrue(HopDiscLayout.compare(ids, published).contains("matches"))
        assertTrue(HopDiscLayout.compare(ids.reversed(), published).contains("differs"))
        assertTrue(HopDiscLayout.compare(ids, published.drop(1)).contains("no complete"))
    }

    @Test fun abbreviatedCompilationRequiresIndependentEvidence() {
        val song = track.copy(album = "Chicago - The Best of (2 CD) 2007 [FLAC] - LocalCopy",
            albumArtist = "Chicago", artist = "Chicago", title = "Questions 67 And 68", yearTag = "")
        val titles = listOf(song.title, "If You Leave Me Now") + List(28) { "Track $it" }
        val lines = SourceRule.structural(
            "src/main/assets/time-machine/album_references.txt",
            "The packaged two-disc reference must retain a sourced date, aliases and track evidence.",
        ).lines()
        fun match(s: WatchTrack, names: List<String> = titles) = HopAlbumIdentity.identify(s, names, lines.asSequence(), today)
        val reference = requireNotNull(match(song))
        assertEquals("2007-10-02", reference.date.label)
        assertEquals("The Best of Chicago: 40th Anniversary Edition", reference.title)
        val result = requireNotNull(MusicEdition.resolve(song.copy(reference = reference), emptyList(), today))
        assertEquals("2007-10-02", result.destination.label)
        assertNull(result.singleDate)
        assertNull(match(song.copy(yearTag = "1970")))
        assertNull(match(song.copy(albumArtist = "Someone Else")))
        assertNull(match(song.copy(discCount = 3)))
        assertNull(match(song, titles.dropLast(1)))
        assertNull(match(song, List(30) { song.title }))
        assertNull(match(song.copy(releaseId = "9bd2c2ad-c98a-42a7-b368-516a6d8ade3b")))
        assertEquals("Folder year", MusicEdition.resolve(song, emptyList(), today)?.destinationKind)
        assertEquals("The Best of", watchQuery(song)?.albumTitle)
        assertNull(watchQuery(song.copy(album = "smb://host/share")))
        assertNull(watchQuery(song.copy(albumArtist = "user@host")))
        assertEquals("1989", HopAlbumIdentity.clean("1989", "Artist").title)
    }

    @Test fun watchRejectsConflictingProviderMetadataAndKeepsTimingsLocal() {
        val raw = """{"releases":[{"title":"Collection","status":"Official","artist-credit":[{"name":"Group"}],
            "id":"f26ee315-c6b6-4518-9ac9-a90d6a9712bd","media":[{"track-count":15},{"track-count":15}]}]}"""
        val release = HopMusicBrainzMatcher.parseReleaseSearchJson(raw).single()
        val query = requireNotNull(watchQuery(track.copy(album = "Group - Collection (2 CD) 2007 - LocalCopy")))
        assertEquals("release:\"Collection\" AND artist:\"Group\"", HopMusicBrainzMatcher.buildReleaseLuceneQuery(query))
        assertTrue(matchesWatchQuery(query, release, 30))
        assertTrue(!matchesWatchQuery(query, release, 29))
        assertTrue(!matchesWatchQuery(query, release.copy(artist = "Another Group"), 30))
        assertTrue(!matchesWatchQuery(query, release.copy(title = "Collection Live"), 30))
        assertTrue(!matchesWatchQuery(query, release.copy(status = "Bootleg"), 30))
        assertTrue(!matchesWatchQuery(query, release.copy(discCount = 1), 30))
        assertTrue(!matchesWatchQuery(query.copy(mbReleaseId = "other"), release, 30))
    }

    @Test fun musicReturnSurvivesRotationAndCannotHijackDiscoverOrGameHandoff() {
        val router = com.goldenageretro.launcher.ShellRouterState()
        val focus = MusicFocus(track, null, null, null, "Chosen by you", MusicDate(1986), "Selected year")
        router.openMusicEdition(focus)
        assertTrue(!router.discoverOpen)
        router.openHop()
        router.openMusicEdition(focus)
        val visit = requireNotNull(router.hopVisit)
        assertEquals(visit, router.discoverLaunch?.requestId)
        assertTrue(router.discoverOpen && !router.hopOpen)
        val saver = com.goldenageretro.launcher.ShellRouterState.Saver
        val scope = object : androidx.compose.runtime.saveable.SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        val saved = requireNotNull(with(saver) { scope.save(router) })
        val restored = requireNotNull(saver.restore(saved))
        assertNull(restored.discoverLaunch)
        assertEquals(visit, restored.hopVisit)
        restored.finishDiscover(visit, returnToHop = true)
        assertTrue(restored.hopOpen && !restored.discoverOpen)
        assertNull(restored.hopInitialTrack)
        assertNull(restored.hopVisit)
        router.finishDiscover(visit, returnToHop = true)
        router.finishDiscover(visit, returnToHop = true)
        assertTrue(router.hopOpen && !router.discoverOpen)
        assertNull(router.discoverLaunch)
        router.openMusicEdition(focus)
        val next = requireNotNull(router.hopVisit)
        router.finishDiscover(next - 1, returnToHop = true)
        assertTrue(router.discoverOpen && !router.hopOpen)
        router.finishDiscover(next) // Emulator handoff
        assertTrue(router.overlayFlags().none { it })
        router.discoverOpen = true
        router.finishDiscover(next, returnToHop = true)
        assertTrue(router.discoverOpen && !router.hopOpen)
        router.finishDiscover(null)
        assertTrue(router.overlayFlags().none { it })
    }

    private val today = LocalDate.of(2026, 12, 17)
    private val track = WatchTrack("Sun", "Group", "Collection", "Group", "2007", null, listOf("First"))
    private fun record(name: String, type: String, year: Int) = HistoricalArchiveRecord(
        1L, 1L, HistoricalCategory.MUSIC, "$name — Group", null, null, null, "US", null, type,
        "ORIGINAL_RELEASE", year, null, null, HistoricalDatePrecision.YEAR_ONLY,
        HistoricalVerificationStatus.SOURCED_SECONDARY, HistoricalEvidenceTier.C, HistoricalConflictStatus.NONE,
        "musicbrainz", "MusicBrainz", name, null, null, 1, null, null, null, null, "", "", "abc",
    )

    @Test fun musicFeatureUsesExactCreditsAndDoesNotLeakFutureMilestones() {
        val history = MusicEdition.artistTimeline(
            "Group", listOf(record("Sun", "SINGLE", 1985)), today,
            mapOf(1990 to listOf("Group - Radio title", "Group Two - Another track")),
            sequenceOf("Group|1980|First album|Label|https://example.org/credits", "Group Two|1970|Wrong|Label|https://example.org"),
        )
        assertEquals(listOf(1980, 1985, 1990), history.map { it.year })
        val song = track.copy(history = history, yearTag = "")
        val manual = MusicFocus(song, null, null, null, "Chosen by you", MusicDate(1986), "Selected year")
        assertEquals(listOf(1980, 1985), manual.timeline.map { it.year })
        assertNull(manual.albumDate)
        assertTrue(manual.copy(destination = MusicDate(1979)).timeline.isEmpty())
    }

    @Test fun albumFirstAndSingleDateIndependent() {
        val album = record("Collection", "ALBUM", 2004)
        val single = record("Sun", "SINGLE", 1985)
        val result = requireNotNull(MusicEdition.resolve(track, listOf(album, single), today))
        assertEquals("2004", result.destination.label)
        assertEquals("1985", result.singleDate?.label)
        val request = result.request()
        assertNull(request.targetMonth)
        assertNull(request.targetDay)
        assertNull(request.spotlightFocus)
        assertEquals(result, request.musicFocus)
    }

    @Test fun ambiguousArtistTitleConflictAndFutureAreNotFacts() {
        val single = record("Sun", "SINGLE", 1985)
        val album = record("Collection", "ALBUM", 2004)
        val other = single.copy(title = "Sun — Another")
        val disputed = single.copy(verificationStatus = HistoricalVerificationStatus.DISPUTED)
        val future = single.copy(year = 2028)
        val wrong = requireNotNull(MusicEdition.resolve(track, listOf(other, disputed, future), today))
        assertNull(wrong.singleDate)
        assertEquals("Library year", wrong.destinationKind)
        val ambiguous = requireNotNull(MusicEdition.resolve(track, listOf(single, single.copy(primaryRecordId = "another")), today))
        assertNull(ambiguous.singleDate)
        assertNull(MusicEdition.resolve(track, listOf(album, album.copy(year = 2005)), today))
        assertNull(MusicEdition.resolve(track.copy(yearTag = ""), emptyList(), today))
    }

    @Test fun ignoresInventedDayAndRejectsInvalidCalendarDates() {
        for (bad in listOf("1993-02-29", "2025-00", "1987-10-00", "12/1982", "2026-12-18", "unknown", "1920")) {
            assertNull(MusicDate.parse(bad, today))
        }
        assertEquals("2024-02-29", MusicDate.parse("2024-02-29", today)?.label)
        val row = record("Collection", "ALBUM", 1999).copy(month = 1, day = 1)
        val focus = requireNotNull(MusicEdition.resolve(track, listOf(row), today))
        assertEquals("1999", focus.destination.label)
    }

    @Test fun livePlayerReachesBothEdgesAfterRotationWithoutReopening() {
        val viewport = PlayerViewport()
        val button = 110
        fun check(width: Int, height: Int, reserved: Int = 0) {
            viewport.resize(width, height)
            val safe = viewport.bounds(14, 22, 32, 14 + reserved)
            for (w in listOf(button, minOf(safe.width, button * 12))) {
                val h = if (w == button) button else 2 * button
                val start = safe.place(0f, 0f, w, h)
                val end = safe.place(1f, 1f, w, h)
                assertEquals(14, start.x)
                assertEquals(22, start.y)
                assertEquals(width - 32, end.x + w)
                assertEquals(height - 14 - reserved, end.y + h)
                assertEquals(start.x + (end.x - start.x + 1) / 2, safe.place(0.5f, 0.5f, w, h).x)
            }
        }
        check(1920, 1080)
        repeat(8) {
            check(1080, 1920)
            viewport.resize(0, 0)
            assertEquals(0, viewport.bounds(14, 22, 32, 14).width)
            check(1920, 1080)
            check(1240, 1080)
            check(1920, 1080, reserved = button * 2)
        }
    }

    @Test fun turntableDrawOrderProjectionAndStopStayWiredToBothDecks() {
        val hop = "src/main/java/com/goldenageretro/launcher/hop/"
        val deck = SourceRule.structural(
            hop + "HopStage.kt",
            "The pitch plate must be drawn below the moving tonearm in the dual-screen deck.",
        ).substringAfter("fun DrawScope.drawHopDeckOnly(").substringBefore("\n}")
        val slider = deck.indexOf("drawDeckPitchSlider(scene)")
        assertTrue(slider >= 0 && slider < deck.indexOf("drawTonearm(scene)"))
        val closeUp = SourceRule.structural(
            hop + "HopLowAngleStage.kt",
            "Both seated and animated records must draw the arm in its projected plane.",
        )
        assertEquals(2, closeUp.split("drawPivotedTonearm(scene,").size - 1)
        val slide = closeUp.substringAfter("fun DrawScope.drawSlidingLoadUnloadRecord(").substringBefore("\n    }")
        assertTrue("Use the clearance-tested projection when loading or unloading",
            "withPlatterPerspective(centerPx, discRadius, scale, slide = slidePosition(arrival))" in slide)
        val swing = closeUp.substringAfter("fun DrawScope.drawPivotedTonearm(").substringBefore("\n    }")
        assertTrue("scale(armWidthScale(blend), armHeightScale(blend) * depth" in swing)
        assertTrue("rotate(swingDeg, pivotPx)" in swing && "scale(1f, 1f / depth, pivotPx)" in swing)
        val controls = SourceRule.structural(
            hop + "HopCrateUi.kt",
            "Close-up Stop must park the arm instead of sending the Play/Pause toggle.",
        ).substringAfter("fun HopVinylCloseUpOverlay(").substringBefore("\n}")
        assertTrue("onDeckControl(if (playing) HopControl.STOP else HopControl.START)" in controls)
    }

    @Test fun miniPlayerObservesAndReleasesTheCurrentHostLayout() {
        val source = SourceRule.structural(
            "src/main/java/com/goldenageretro/launcher/hop/HopMiniPlayer.kt",
            "Floating player geometry must follow measured view layouts and release its listener with the host.",
        )
        assertTrue("rememberPlayerViewport(host)" in source && "viewport.bounds(" in source)
        assertTrue("view.addOnLayoutChangeListener(listener)" in source)
        assertTrue("viewport.resize(right - left, bottom - top)" in source)
        assertTrue("view.removeOnLayoutChangeListener(listener)" in source)
        assertTrue("LocalWindowInfo.current.containerSize" !in source)
    }

    @Test fun draggingAndRotationKeepThePlayerInBounds() {
        for (width in listOf(320, 640, 1240, 1920)) {
            val bounds = PlayerBounds(12, 48, width - 12, 730)
            for (f in listOf(Float.NaN, -1f, 0f, 0.5f, 1f, 3f)) {
                val p = bounds.place(f, f, 96, 96)
                assertTrue(p.x in 12..width - 108)
                assertTrue(p.y in 48..634)
            }
        }
    }

    @Test fun newDecoderOnSameSideKeepsDiscPhaseButReplacingDiscStartsFresh() {
        val phase = HopPlatterPhase()
        phase.update(2.65, true, 1.0, 0.016)
        phase.switchingTrack()
        phase.update(2.66, false, 1.0, 0.016)
        phase.update(0.0, true, 0.0, 0.016)
        assertEquals(237.6f, phase.degrees(0.0), 0.01f)
        phase.update(0.01, true, 1.0, 0.016)
        assertEquals(241.2f, phase.degrees(0.01), 0.01f)
        phase.replaceDisc()
        assertEquals(0f, phase.degrees(0.0), 0f)
    }

    @Test fun pausedClockDoesNotAdvanceWithThePlatter() {
        for (rolling in listOf(200.0, 1500.0, 2180.0)) {
            assertEquals(140.0, trackClockFrame(ArmMode.CUED, rolling, 140.0, 2200), 0.0)
            assertEquals(140.0, trackClockFrame(ArmMode.LANDING, rolling, 140.0, 2200), 0.0)
            assertEquals(rolling, trackClockFrame(ArmMode.DOWN, rolling, 140.0, 2200), 0.0)
            assertEquals(0.0, trackClockFrame(ArmMode.REST, rolling, 140.0, 2200), 0.0)
        }
        assertEquals(730.0, trackClockFrame(ArmMode.CUED, 400.0, 730.0, 2200), 0.0)
        assertEquals(0.0, trackClockFrame(ArmMode.CUED, 400.0, 730.0, 0), 0.0)
    }

    @Test fun closingDuringDigitalLoadCancelsDeferredStart() {
        for (cancel in listOf(false, true)) {
            val cd = HopCdMachine()
            val tape = HopTapeMachine()
            cd.startDiscLoadAnimation("demo", autoPlayAfterLoad = true)
            tape.startCassetteLoadAnimation("demo", HopTapeSide.SIDE_A, autoPlayAfterLoad = true)
            assertTrue(cd.wantsPlayback && tape.wantsPlayback)
            if (cancel) {
                cd.clearPendingAutoPlay()
                tape.clearPendingAutoPlay()
            }
            repeat(240) {
                cd.step(0.05f, false, false, 0f)
                tape.step(0.05f, false, 0f, 180.0)
            }
            assertEquals(!cancel, cd.consumeAutoPlayReady())
            assertEquals(!cancel, tape.consumeAutoPlayReady())
            assertTrue(!cd.wantsPlayback && !tape.wantsPlayback)
        }
    }

    @Test fun invHopDiscover002_externalReferenceBrowsePreservesPlaybackUntilReturnOrGameHandoff() {
        HopHandoff.clearExternalReferenceBrowse()
        assertFalse("INV-HOP-DISCOVER-002: normal ON_STOP must not preserve background playback",
            HopHandoff.shouldPreservePlaybackOnStop())

        // Opening an allowlisted Discovery external reference link marks one-shot background preservation
        HopHandoff.beginExternalReferenceBrowse()
        assertTrue("INV-HOP-DISCOVER-002: external reference browse must preserve Hop playback on ON_STOP",
            HopHandoff.shouldPreservePlaybackOnStop())

        // Returning to foreground clears the one-shot flag
        HopHandoff.clearExternalReferenceBrowse()
        assertFalse(HopHandoff.shouldPreservePlaybackOnStop())

        // Launching a game immediately clears preservation so games never share audio with Hop
        HopHandoff.beginExternalReferenceBrowse()
        HopHandoff.beforeGame()
        assertFalse("INV-HOP-DISCOVER-002: beforeGame must always clear external browse flag",
            HopHandoff.shouldPreservePlaybackOnStop())
    }

    @Test fun invHopVinyl012_needleHitboxAndDeckOnlyNeighbourStaySafe() {
        val size = androidx.compose.ui.geometry.Size(1920f, 1080f)
        // Invisible gimbal CUE hitbox must NEVER trigger while Needle View is active!
        val gimbalCenter = androidx.compose.ui.geometry.Offset(1186f * (1920f / 1464f), 296f * (1920f / 1464f))
        assertNull("INV-HOP-VINYL-012: Close-Up gimbal CUE hitbox must be disabled in Needle View",
            HopLowAngleStage.hitControl(size, gimbalCenter, needleCamera = true))
    }
}
