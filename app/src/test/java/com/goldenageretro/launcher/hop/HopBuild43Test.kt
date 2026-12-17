/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import com.goldenageretro.hardware.NetworkChoice
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkSession
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.smb.SmbFailure
import com.goldenageretro.launcher.smb.SmbLane
import com.goldenageretro.persistence.CredentialIo
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchPool
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HopBuild43Test {
    @Test fun hop43_26_longAlbumSidesDoNotMapTheSecondSongBackToTheFirst() {
        val lp = RecordShape("record-lp.webp", 158f, 53f, 152f, 63f, 2.6f)
        for (count in 7..24) {
            for (index in 0 until count) {
                val band = GrooveBand.compute(lp, false, 0.0, index, count)
                assertEquals(count - 1, band.dividers.size)
                for (progress in listOf(0.0, 0.5, 0.99)) {
                    assertEquals(index, band.trackAtRadius(band.radiusAt(progress))?.first)
                }
            }
        }
    }

    @Test fun hop43_25_companionSearchUsesPrimaryTypewriterAndGamesPrecedesDownloads() {
        val crate = com.goldenageretro.launcher.SourceRule.wiring(
            "src/main/java/com/goldenageretro/launcher/hop/HopCrateUi.kt",
            until = "Dual-display UI tests can tap Search on either display and check Typewriter ownership",
        )
        assertTrue(crate.contains("bus.hopSlot.act { it.onSearch() }"))
        val dual = crate.substringAfter("internal fun HopUpperDualScreen(").substringBefore("fun HopCrateDrawer(")
        assertTrue(dual.contains("R.string.hop_search_shortcut), active = false, onClick = onSearch"))
        assertFalse(dual.contains("HopMusicSearchButton("))
        val games = crate.indexOf("R.string.hop_games")
        assertTrue(games >= 0 && games < crate.indexOf("Save Track") && games < crate.indexOf("Save Album"))
    }

    @Test fun hop43_24_thorTransportFitsWithSwapAndControls() {
        val available = 1240f * 160f / 369f - 24f
        val vinyl = hopTransportHeight(available, HopDeckMode.VINYL, 1f)
        val cd = hopTransportHeight(available, HopDeckMode.CD, 1f)
        val tape = hopTransportHeight(available, HopDeckMode.TAPE, 1f)
        // Upper bounds for the measured sprite aspect ratios, button gaps and the two text caps.
        assertTrue(vinyl * 8.1f + 5 * 5 + 180 <= available)
        assertTrue(cd * 9.7f + 6 * 5 + 170 <= available)
        assertTrue(tape <= cd)
        assertEquals(30, hopTransportHeight(available, HopDeckMode.VINYL, 1.6f))
    }

    @Test fun hop43_22_exposedRecordFitsTheArtworkAreaThroughoutExtraction() {
        val geometry = HopPhysicalGeometry
        for ((width, height) in listOf(1160f to 705f, 620f to 260f, 426f to 760f, 1720f to 504f)) {
            for (step in 0..100) {
                val progress = step / 100f
                val side = geometry.sleeveSide(width, height, 1f)
                val center = geometry.sleeveCenter(width, side, progress)
                val right = center + side * (geometry.DISC_TRAVEL * progress + geometry.DISC_RADIUS)
                assertTrue(center - side / 2 >= 0f && center + side / 2 <= width)
                assertTrue(right <= width && side <= height)
                if (step == 100) assertTrue(right - (center + side / 2) > side * 0.6f)
            }
        }
    }

    @Test fun hop43_23_returnToCrateRetractsWithoutLoading() {
        val crate = HopCratePhysicsController(listOf("record"))
        assertTrue(crate.beginInspect())
        repeat(90) { crate.step(1f / 60f) }
        crate.toggleExtractDisc()
        repeat(90) { crate.step(1f / 60f) }
        assertTrue(crate.extractProgress > 0.99f)
        crate.returnToCrate()
        assertNull(crate.commitLoadToTurntable())
        repeat(120) { crate.step(1f / 60f) }
        assertEquals(HopCrateMode.BROWSING, crate.mode)
        assertEquals(0f, crate.extractProgress, 0.001f)
    }

    @Test fun hop43_20_shellRestoresDestinationsWithoutTransientCommands() {
        val saver = com.goldenageretro.launcher.ShellRouterState.Saver
        val scope = object : androidx.compose.runtime.saveable.SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        val router = com.goldenageretro.launcher.ShellRouterState()
        fun restored() = requireNotNull(saver.restore(requireNotNull(with(saver) { scope.save(router) })))
        val destinations = listOf<() -> Unit>(
            { router.randomOpen = true }, { router.androidOpen = true }, { router.nativePortsOpen = true },
            { router.collectionsOpen = true }, { router.shortcutsOpen = true }, { router.discoverOpen = true },
            { router.openHop() },
        )
        destinations.forEach { open ->
            open()
            assertEquals(router.overlayFlags(), restored().overlayFlags())
            router.dismissOverlays()
            assertTrue(restored().overlayFlags().none { it })
        }
        router.quickOpen = true
        assertFalse(restored().quickOpen)
    }

    @Test fun hop43_21_composeHostsHandleRotationWithoutLosingNestedScreens() {
        val manifest = com.goldenageretro.launcher.SourceRule.structural(
            "src/main/AndroidManifest.xml", rule = "Compose hosts preserve open screens during rotation",
        )
        for (host in listOf(".MainActivity", ".CompanionActivity")) {
            val element = manifest.substringAfter("android:name=\"$host\"", "").substringBefore('>')
            val handled = element.substringAfter("android:configChanges=\"", "").substringBefore('"').split('|').toSet()
            assertEquals(host, setOf("orientation", "screenSize"), handled)
        }
    }

    @Test fun hop43_18_rotationRestoresDestinationWithoutReplayingIntent() {
        val saver = com.goldenageretro.launcher.ShellRouterState.Saver
        val scope = object : androidx.compose.runtime.saveable.SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        fun snapshot(router: com.goldenageretro.launcher.ShellRouterState) =
            requireNotNull(with(saver) { scope.save(router) })
        val start = com.goldenageretro.launcher.ShellRouterState()
        start.openHop(deckMode = HopDeckMode.TAPE)
        val portrait = requireNotNull(saver.restore(snapshot(start)))
        assertTrue(portrait.hopOpen)
        assertNull(portrait.hopInitialDeckMode)
        assertNull(portrait.hopInitialTrack)
        val landscape = requireNotNull(saver.restore(snapshot(portrait)))
        assertTrue(landscape.hopOpen)
        landscape.dismissOverlays()
        assertFalse(requireNotNull(saver.restore(snapshot(landscape))).hopOpen)
        val legacy = (snapshot(start) as List<*>).take(8)
        assertFalse(requireNotNull(saver.restore(legacy)).hopOpen)
    }

    @Test fun hop43_19_rotationMatchesOnlyTheStillAvailableTrack() {
        val key = HopRotation.key("selected")
        assertEquals(1, HopRotation.find(key, listOf("other", "selected")) { it })
        assertEquals(-1, HopRotation.find(key, listOf("other")) { it })
        assertEquals(-1, HopRotation.find(byteArrayOf(0), listOf("selected")) { it })
    }

    @Test fun hop43_17_discFoldersStayWithTheirParentRelease() {
        val first = HopNetworkScanner.discAlbum("Music/A - Hits/Disc 1", "Disc 1")
        assertEquals("A - Hits", first)
        assertEquals(first, HopNetworkScanner.discAlbum("Music/A - Hits/Disc 2", "Disc 2"))
        assertFalse(first == HopNetworkScanner.discAlbum("Music/B - Hits/Disc 1", "Disc 1"))
        assertEquals(first, HopNetworkScanner.discAlbum("A - Hits/CD1", "CD1"))
        assertEquals("CD1", HopNetworkScanner.discAlbum("CD1", "CD1"))
        assertEquals("Real title", HopNetworkScanner.discAlbum("Music/A - Hits/CD1", "Real title"))
    }

    @Test fun hop43_15_restoreByIdentityAfterInsertAndRespectManualBrowsing() {
        val state = HopShelfMemory()
        val keys = listOf("new", "one", "two", "three")
        for (mode in listOf(CrateViewMode.ALBUMS, CrateViewMode.JEWEL, CrateViewMode.TAPE_CASES, CrateViewMode.LIST)) {
            state.save(mode, HopShelfMemory.Anchor("two", 1, 28, "three"))
            assertEquals(2 to 28, state.restore(mode, keys, "three"))
            assertEquals(1 to 0, state.restore(mode, keys, "one"))
            assertEquals(0 to 0, state.restore(mode, emptyList(), "one"))
            assertEquals(0 to 0, state.restore(mode, listOf("one"), null))
        }
        state.selectSource("LOCAL")
        assertEquals(0 to 0, state.restore(CrateViewMode.ALBUMS, keys, null))
    }

    @Test fun hop43_16_requireAlbumEvidenceForTitleFirstFilenames() {
        fun parsed(folder: String, name: String) = HopNetworkScanner.parseAudioFileMetadata(
            name, "Best", "", "", "$folder/$name",
        )
        val reversed = parsed("Music/Artist - Best/Disc 2", "01. A Song - Artist.flac")
        assertEquals("Artist", reversed.artist)
        assertEquals("A Song", reversed.title)
        assertEquals(2, reversed.discNumber)
        assertEquals("Song", parsed("Music/Mix", "01. Artist - Song.mp3").title)
        assertEquals("Song", parsed("Music/Artist - Best", "Artist - Song.flac").title)
    }

    @Test fun hop43_14_cassetteCaptionFollowsPlaybackAndStop() {
        val tape = HopTapeMachine()
        tape.step(0.03f, true, 0.2f, 180.0)
        assertEquals("PLAY", tape.statusLabel())
        tape.step(0.03f, false, 0.2f, 180.0)
        assertEquals("STOP", tape.statusLabel())
        assertTrue(tape.pressTransport(HopTapeButton.PLAY))
        assertTrue(tape.pressTransport(HopTapeButton.PAUSE))
        assertEquals("PAUSE", tape.statusLabel())
        assertTrue(tape.pressTransport(HopTapeButton.STOP))
        assertEquals("STOP", tape.statusLabel())
    }

    @Test fun hop43_1_saturatedIoReconnection() = runBlocking {
        val limit = System.getProperty("kotlinx.coroutines.io.parallelism")?.toInt()
            ?: maxOf(64, Runtime.getRuntime().availableProcessors())
        val ready = CountDownLatch(limit)
        val go = CountDownLatch(1)
        val lane = SmbLane<Int>()
        val opened = AtomicInteger()
        val results = (1..limit).map {
            async(Dispatchers.IO) {
                ready.countDown()
                check(go.await(15, TimeUnit.SECONDS))
                lane.use("Music", false, { false }, {}, {
                    check(!Thread.holdsLock(lane))
                    readCredential(opened)
                }, { true }, {}) { it }
            }
        }
        try { assertTrue(ready.await(15, TimeUnit.SECONDS)) } finally { go.countDown() }
        withTimeout(15_000) { results.forEach { assertEquals(1, it.await()) } }
        assertEquals(1, opened.get())
    }

    private fun readCredential(counter: AtomicInteger) = runBlocking {
        withContext(CredentialIo) { counter.incrementAndGet() }
    }

    @Test fun hop43_2_retirementDuringSignIn() {
        val lane = SmbLane<Int>()
        val closed = mutableListOf<Int>()
        val result = runCatching {
            lane.use("Music", false, { false }, {}, {
                lane.retire { closed.add(it) }
                7
            }, { true }, { closed.add(it) }) { it }
        }
        assertTrue(result.exceptionOrNull() is SmbFailure)
        assertEquals(listOf(7), closed)
    }

    @Test fun hop43_3_artAdmissionCancellationAndLibraryProgress() = runBlocking {
        val queue = HopArtQueue()
        val scope = CoroutineScope(coroutineContext + HopBackground.online)
        val pending = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val drained = CompletableDeferred<Unit>()
        val accepted = (0 until 1000).count { i ->
            queue.submit(scope, "album$i") {
                if (pending.incrementAndGet() == 8) entered.complete(Unit)
                try { awaitCancellation() } finally {
                    if (pending.decrementAndGet() == 0) drained.complete(Unit)
                }
            }
        }
        assertEquals(8, accepted)
        withTimeout(5000) {
            entered.await()
            assertEquals(42, withContext(Dispatchers.IO) { 42 })
            queue.pause(true)
            assertFalse(queue.submit(scope, "blocked") { error("paused") })
            drained.await()
        }
        queue.pause(false)
        val exited = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        assertTrue(queue.submit(scope, "visible") {
            started.complete(Unit)
            try { awaitCancellation() } finally { exited.complete(Unit) }
        })
        withTimeout(5000) { started.await() }
        assertFalse(queue.submit(scope, "visible") { error("duplicate") })
        queue.cancel()
        withTimeout(5000) { exited.await() }
    }

    @Test fun hop43_4_singleAlbumInvalidationAndReadPolicy() {
        val versions = HopArtVersions()
        val a = MutableStateFlow(0L)
        val b = MutableStateFlow(0L)
        versions.attach("a", a)
        versions.attach("b", b)
        repeat(1000) { versions.publish("a", it + 1L) }
        assertEquals(1000L, a.value)
        assertEquals(0L, b.value)
        versions.detach("a", a)
        versions.publish(null, 1001)
        assertEquals(1000L, a.value)
        assertEquals(1001L, b.value)
        assertFalse(HopBackground.mayReadTags(true, false))
        assertFalse(HopBackground.mayReadTags(false, true))
        assertTrue(HopBackground.mayReadTags(false, false))
        val limiter = HopPreviewPacing()
        assertEquals(2, (0L..9999L).count { limiter.due(it) })
    }

    @Test fun hop43_5_latestQueryOnly() = runBlocking {
        assertEquals("\"Miles*\" \"Blue*\"", HopSearch.expression("  Miles - Blue  "))
        assertEquals("", HopSearch.expression("**'"))
        val input = MutableStateFlow("old")
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val published = CompletableDeferred<String>()
        val job = launch {
            input.latestMusicQuery {
                if (it == "old") {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
                published.complete(it)
            }
        }
        try {
            withTimeout(5000) {
                started.await()
                input.value = "skip"
                yield()
                input.value = "new"
                cancelled.await()
                assertEquals("new", published.await())
            }
        } finally { job.cancelAndJoin() }
    }

    @Test fun hop43_6_gameSearchWithBlockedArtAndScanWorkers() = runBlocking {
        val started = CountDownLatch(5)
        val release = CountDownLatch(1)
        val workers = List(3) { HopBackground.scan } + List(2) { HopBackground.artwork }
        val jobs = workers.map { lane ->
            launch(lane) {
                started.countDown()
                check(release.await(20, TimeUnit.SECONDS))
            }
        }
        try {
            assertTrue(started.await(10, TimeUnit.SECONDS))
            val result = withTimeout(10_000) {
                withContext(Dispatchers.IO) {
                    val games = (1..4788).map { i ->
                        SearchGame(i.toString(), if (i == 4788) "Mario Kart 64" else "Racer $i", "n64")
                    }
                    val pool = SearchPool(games)
                    SearchMatcher.all(SearchInterpreter.parse("Mario Kart", pool), pool)
                }
            }
            assertEquals("4788", result.first().game.gameId)
        } finally {
            release.countDown()
            jobs.forEach { it.join() }
        }
    }

    private val server = HopNetworkProfile("P", "abcd1234", "Demo", "test.invalid")
    private val albumA = HopFolderChoice("Records", "Music/A")
    private val albumB = HopFolderChoice("Records", "Music/B")

    @Test fun hop43_7_selectionAcrossDirectoriesAndRecursiveParents() {
        val second = HopFolderChoice("Second", albumA.subfolder)
        val selected = HopFolderSelection().toggle(albumA).toggle(albumB).toggle(second)
        assertEquals(listOf(albumA, albumB, second), selected.folders)
        assertEquals(listOf(albumB, second), selected.toggle(HopFolderChoice("records", "music/a")).folders)
        val parent = HopFolderChoice("Records", "Music")
        val collapsed = selected.toggle(parent)
        assertTrue(collapsed.covered(albumA))
        assertFalse(collapsed.covered(HopFolderChoice("Records", "Music2")))
        assertEquals(listOf(second, parent), collapsed.toggle(albumB).folders)
        assertEquals(listOf(second), collapsed.toggle(parent).folders)
        assertEquals(null, parent.child("../elsewhere"))
        assertEquals(null, parent.child("a/b"))
    }

    private class BatchFixture {
        val mutex = kotlinx.coroutines.sync.Mutex()
        var rows = emptyList<HopNetworkFolderRoot>()
        var publications = 0
        var writes = 0
        var failed = false
        suspend fun add(
            profile: HopNetworkProfile,
            folders: List<HopFolderChoice>,
            expected: String = profile.endpointFingerprint,
        ) = HopOwnershipTransitionCoordinator.addFolderRootsLocked(
            profile.id, folders, "", true, mutex,
            { HopStoreRead.Ready(listOf(profile)) },
            { HopStoreRead.Ready(rows) },
            {
                writes++
                if (failed) throw java.io.IOException("fixture write failed")
            },
            { ids -> "test-${ids.size}" },
            { rows = it.toList(); publications++ },
            expected,
        )
    }

    @Test fun hop43_8_atomicSaveDedupAndReplay() = runBlocking {
        val f = BatchFixture()
        val a = f.add(server, listOf(albumA, albumB, HopFolderChoice("records", "Music/a")))
        check(a is HopNetworkOpResult.Ok)
        assertEquals(2, a.value.added.size)
        assertEquals(2, f.rows.map { it.id }.distinct().size)
        val b = f.add(server, listOf(albumB, albumA))
        check(b is HopNetworkOpResult.Ok)
        assertTrue(b.value.added.isEmpty())
        assertEquals(2, b.value.existing.size)
        assertEquals(1, f.writes)
        assertEquals(1, f.publications)
    }

    @Test fun hop43_9_invalidStaleDisconnectedAndOverflowRefuseWholeBatch() = runBlocking {
        val f = BatchFixture()
        val both = listOf(albumA, albumB)
        assertTrue(f.add(server, both + HopFolderChoice("Records", "bad/../path")) is HopNetworkOpResult.Failed)
        assertTrue(f.add(server.copy(boundShare = "Records"), both + HopFolderChoice("Other")) is HopNetworkOpResult.Failed)
        assertTrue(f.add(server.copy(host = "changed.invalid"), both, server.endpointFingerprint) is HopNetworkOpResult.Failed)
        assertTrue(f.add(server.copy(enabled = false), both) is HopNetworkOpResult.Failed)
        f.rows = List(HopNetworkRootStore.MAX_ROOTS - 1) { HopNetworkFolderRoot("id$it", "P", "Root", "Other", "sub$it") }
        assertTrue(f.add(server, both) is HopNetworkOpResult.Failed)
        assertEquals(0, f.writes)
        assertEquals(0, f.publications)
    }

    @Test fun hop43_10_failedCommitThenConcurrentRetry() = runBlocking {
        val f = BatchFixture()
        f.failed = true
        assertTrue(f.add(server, listOf(albumA, albumB)) is HopNetworkOpResult.Failed)
        assertEquals(0, f.publications)
        assertTrue(f.rows.isEmpty())
        f.failed = false
        val jobs = List(8) { async(Dispatchers.Default) { f.add(server, listOf(albumA, albumB)) } }
        val receipts = jobs.map { it.await() }
        assertTrue(receipts.all { it is HopNetworkOpResult.Ok })
        assertEquals(2, receipts.sumOf { if (it is HopNetworkOpResult.Ok) it.value.added.size else 0 })
        assertEquals(1, f.publications)
        assertEquals(2, f.rows.size)
    }

    @Test fun hop43_11_shortYIsDeckOnlyAndHoldCannotFireTwice() {
        val gesture = HopYGesture()
        var starts = 0
        val tap = checkNotNull(gesture.arm(3, 0) { starts++ })
        assertEquals(HopYGesture.End.TAP, gesture.end(3, 0, 399))
        tap()
        assertEquals(0, starts)
        val held = checkNotNull(gesture.arm(3, 500) { starts++ })
        assertEquals(null, gesture.arm(3, 500) { error("repeat") })
        held()
        held()
        assertEquals(1, starts)
        assertEquals(HopYGesture.End.IGNORE, gesture.end(4, 500, 601))
        assertEquals(HopYGesture.End.RELEASE, gesture.end(3, 500, 605))
        assertEquals(HopYGesture.End.IGNORE, gesture.end(3, 500, 606))
    }

    @Test fun hop43_12_leavingCancelsTimerAndLateRecognition() {
        val gesture = HopYGesture()
        val stale = checkNotNull(gesture.arm(1, 5) { error("released view") })
        gesture.cancel()
        checkNotNull(gesture.arm(1, 50) { error("delayed timer") })
        stale()
        assertEquals(HopYGesture.End.IGNORE, gesture.end(1, 5, 2))
        assertEquals(HopYGesture.End.IGNORE, gesture.end(1, 50, 400))
        val open = TalkSession.press(TalkState.Idle, 12, 400, true, Recognizer.OnDevice, NetworkChoice.Unasked, VoiceInput.Available)
        val closed = TalkSession.cancel(open.state, open.nextSession)
        val late = TalkSession.result(closed.state, closed.nextSession, 12, "Chicago")
        assertEquals(TalkState.Idle, late.state)
    }

    @Test fun hop43_13_musicWordsAndConsent() {
        fun press(grant: Boolean, choice: NetworkChoice) =
            TalkSession.press(TalkState.Idle, 1, 400, grant, Recognizer.NetworkOnly, choice, VoiceInput.Available)
        assertEquals(TalkState.NeedsPermission, press(false, NetworkChoice.Accepted).state)
        assertEquals(TalkState.NeedsNetworkChoice, press(true, NetworkChoice.Unasked).state)
        val start = press(true, NetworkChoice.Accepted)
        val stop = TalkSession.release(start.state, start.nextSession, 2000)
        val heard = TalkSession.result(stop.state, stop.nextSession, 1, "  Depeche Mode.  ").state
        check(heard is TalkState.Heard)
        assertEquals(HopSearch.expression("Depeche Mode"), HopSearch.expression(heard.text))
    }
}
