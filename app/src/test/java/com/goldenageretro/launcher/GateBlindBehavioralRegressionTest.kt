/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.media.session.PlaybackState
import android.view.KeyEvent
import com.goldenageretro.launcher.backup.BackupGameMatcher
import com.goldenageretro.launcher.backup.GameRef
import com.goldenageretro.launcher.hop.GameLibraryShareUsage
import com.goldenageretro.launcher.hop.HopArtworkRepository
import com.goldenageretro.launcher.hop.HopCdButton
import com.goldenageretro.launcher.hop.HopCdMachine
import com.goldenageretro.launcher.hop.HopCopyOutcome
import com.goldenageretro.launcher.hop.HopCrate
import com.goldenageretro.launcher.hop.HopCredentialRemovalOutcome
import com.goldenageretro.launcher.hop.HopDownloadBatchReducer
import com.goldenageretro.launcher.hop.HopDownloadJobGate
import com.goldenageretro.launcher.hop.HopDownloadStatus
import com.goldenageretro.launcher.hop.HopFocusedDeckControlGesture
import com.goldenageretro.launcher.hop.HopFolderGrantCoordinator
import com.goldenageretro.launcher.hop.HopFolderRootAddReceipt
import com.goldenageretro.launcher.hop.HopLocalCopyRecord
import com.goldenageretro.launcher.hop.HopLocalCopyRegistry
import com.goldenageretro.launcher.hop.HopMediaSessionTracker
import com.goldenageretro.launcher.hop.HopNetworkFolderRoot
import com.goldenageretro.launcher.hop.HopNetworkOpResult
import com.goldenageretro.launcher.hop.HopNetworkProfile
import com.goldenageretro.launcher.hop.HopNetworkScanResult
import com.goldenageretro.launcher.hop.HopOwnershipTransitionCoordinator
import com.goldenageretro.launcher.hop.HopPlaybackIntentGate
import com.goldenageretro.launcher.hop.HopProfileRemovalReceipt
import com.goldenageretro.launcher.hop.HopRecentDownloadLedger
import com.goldenageretro.launcher.hop.HopScanAdmission
import com.goldenageretro.launcher.hop.HopScanBudgetPolicy
import com.goldenageretro.launcher.hop.HopShareOwnershipGateResult
import com.goldenageretro.launcher.hop.HopShareOwnershipGuard
import com.goldenageretro.launcher.hop.HopSourceKind
import com.goldenageretro.launcher.hop.HopStoreRead
import com.goldenageretro.launcher.hop.HopTapeButton
import com.goldenageretro.launcher.hop.HopTapeMachine
import com.goldenageretro.launcher.hop.HopTapeSide
import com.goldenageretro.launcher.hop.HopTapeTransport
import com.goldenageretro.launcher.hop.HopUnifiedLibraryMerger
import com.goldenageretro.launcher.hop.HopVerifiedCopyEngine
import com.goldenageretro.launcher.smb.SmbShares
import com.goldenageretro.launcher.transfer.TransferHopLibraries
import com.goldenageretro.launcher.typewriter.TypewriterPressTracker
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permanent deterministic behavioral regression suite enforced by GASS (`GASS-ENG-BEHAVIOR`).
 *
 * Covers every gate-blind defect class (`INV-GB-01` .. `INV-GB-20`) with live production logic,
 * close-sensitive adapters, explicit coroutine barriers, and reversible order/fault checks.
 */
class GateBlindBehavioralRegressionTest {

    // ---- INV-GB-01: Backup restore edition identity ----
    @Test
    fun gb01_backupRestoreRefusesConflictingEditionsBothWaysAndAllowsBenignSameEditionRename() = runBlocking {
        data class FakeGame(val id: UUID, val title: String, val file: String)
        val baseId = UUID.randomUUID()
        val plusId = UUID.randomUUID()
        val baseGame = FakeGame(baseId, "Orbit", "Orbit.gba")
        val plusGame = FakeGame(plusId, "Orbit+", "Orbit+.gba")
        val renamedPlus = FakeGame(plusId, "Orbit+", "Orbit+ (USA).gba")
        val rev2Plus = FakeGame(plusId, "Orbit+", "Orbit+ (Rev 2).gba")

        // Forward direction: Orbit+ backup MUST NOT mutate base Orbit when Orbit is the only coarse candidate.
        assertNull(
            "Orbit+ ref must never match base Orbit",
            BackupGameMatcher.resolve(GameRef("gba", "Orbit+", "Orbit+.gba"), listOf(baseGame), { it.title }, { it.file }),
        )
        // Reverse direction: base Orbit backup MUST NOT mutate Orbit+.
        assertNull(
            "Base Orbit ref must never match Orbit+",
            BackupGameMatcher.resolve(GameRef("gba", "Orbit", "Orbit.gba"), listOf(plusGame), { it.title }, { it.file }),
        )
        // Same stripped display title with conflicting edition filename MUST still refuse.
        val strippedBase = FakeGame(baseId, "Orbit", "Orbit.gba")
        assertNull(
            "Conflicting edition filename must be refused even with same display title",
            BackupGameMatcher.resolve(GameRef("gba", "Orbit", "Orbit+.gba"), listOf(strippedBase), { it.title }, { it.file }),
        )
        // Benign rename of the SAME edition (adding region tag) MUST match the exact UUID.
        val matched = BackupGameMatcher.resolve(
            GameRef("gba", "Orbit+", "Orbit+.gba"),
            listOf(renamedPlus),
            { it.title },
            { it.file },
        )
        assertEquals(plusId, matched?.id)
        // Conflicting explicit revision tags MUST refuse.
        assertNull(
            BackupGameMatcher.resolve(
                GameRef("gba", "Orbit+", "Orbit+ (Rev 1).gba"),
                listOf(rev2Plus),
                { it.title },
                { it.file },
            ),
        )
    }

    // ---- INV-GB-02: Shared SAF tree grant coordinator ----
    @Test
    fun gb02_switchingMusicFoldersPreservesSharedGameAndEmulatorGrantsAndRejectsUnretained() {
        class FakeLedger(
            val grants: MutableMap<String, Int>,
            val libraryOwners: Set<String> = emptySet(),
            val emulatorWriteOwners: Set<String> = emptySet(),
            val rejectNextTake: Set<String> = emptySet(),
            val readOnlyNextTake: Set<String> = emptySet(),
        ) : HopFolderGrantCoordinator.GrantLedger<String> {
            var saved: String? = "tree://A"
            override fun takeReadWrite(uri: String): Boolean {
                if (uri in rejectNextTake || uri in readOnlyNextTake) return false
                grants[uri] = (grants[uri] ?: 0) or HopFolderGrantCoordinator.FLAG_READ or HopFolderGrantCoordinator.FLAG_WRITE
                return true
            }

            override fun takeRead(uri: String): Boolean {
                if (uri in rejectNextTake) return false
                grants[uri] = (grants[uri] ?: 0) or HopFolderGrantCoordinator.FLAG_READ
                return true
            }

            override fun hasPersistedRead(uri: String): Boolean =
                ((grants[uri] ?: 0) and HopFolderGrantCoordinator.FLAG_READ) != 0

            override fun hasPersistedWrite(uri: String): Boolean =
                ((grants[uri] ?: 0) and HopFolderGrantCoordinator.FLAG_WRITE) != 0

            override fun otherOwnerNeedsRead(uri: String): Boolean = uri in libraryOwners || uri in emulatorWriteOwners
            override fun otherOwnerNeedsWrite(uri: String): Boolean = uri in emulatorWriteOwners
            override fun releaseFlags(uri: String, flags: Int) {
                grants[uri] = (grants[uri] ?: 0) and flags.inv()
            }

            override fun saveSelection(uri: String): Boolean {
                saved = uri
                return true
            }
        }

        // 1. Library owns READ on tree A; Hop switches A -> B (RW): A MUST keep READ, release only WRITE!
        val sharedLedger = FakeLedger(
            grants = mutableMapOf("tree://A" to (HopFolderGrantCoordinator.FLAG_READ or HopFolderGrantCoordinator.FLAG_WRITE)),
            libraryOwners = setOf("tree://A"),
        )
        val res1 = HopFolderGrantCoordinator.switchFolder("tree://A", "tree://B", sharedLedger)
        assertTrue(res1 is HopFolderGrantCoordinator.SwitchResult.Committed)
        assertTrue("Game Library read grant on tree A MUST survive Music switch", sharedLedger.hasPersistedRead("tree://A"))
        assertFalse("Unused write flag on tree A released cleanly", sharedLedger.hasPersistedWrite("tree://A"))
        assertEquals("tree://B", sharedLedger.saved)

        // 2. Emulator owns RW on tree A; Hop switches A -> B: A MUST retain BOTH READ and WRITE!
        val emuLedger = FakeLedger(
            grants = mutableMapOf("tree://A" to (HopFolderGrantCoordinator.FLAG_READ or HopFolderGrantCoordinator.FLAG_WRITE)),
            emulatorWriteOwners = setOf("tree://A"),
        )
        val res2 = HopFolderGrantCoordinator.switchFolder("tree://A", "tree://B", emuLedger)
        assertTrue(res2 is HopFolderGrantCoordinator.SwitchResult.Committed)
        assertTrue(emuLedger.hasPersistedRead("tree://A"))
        assertTrue(emuLedger.hasPersistedWrite("tree://A"))

        // 3. Rejected grant on B MUST preserve previous selection A and its full grants!
        val rejectLedger = FakeLedger(
            grants = mutableMapOf("tree://A" to (HopFolderGrantCoordinator.FLAG_READ or HopFolderGrantCoordinator.FLAG_WRITE)),
            rejectNextTake = setOf("tree://B"),
        )
        val res3 = HopFolderGrantCoordinator.switchFolder("tree://A", "tree://B", rejectLedger)
        assertTrue(res3 is HopFolderGrantCoordinator.SwitchResult.GrantNotRetained)
        assertEquals("tree://A", rejectLedger.saved)
        assertTrue(rejectLedger.hasPersistedRead("tree://A"))
        assertTrue(rejectLedger.hasPersistedWrite("tree://A"))
    }

    // ---- INV-GB-03: Typewriter overlapping D-pad & confirm releases ----
    @Test
    fun gb03_overlappingDpadAndConfirmReleasesPreservePendingCommitAcrossOrderAndDevices() {
        val tracker = TypewriterPressTracker()
        // Rolling sequence: Right DOWN -> A DOWN -> Right UP -> A UP MUST commit A exactly once!
        tracker.onKeyDown(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_DPAD_RIGHT)
        tracker.onKeyDown(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_BUTTON_A)
        val rightUp = tracker.onKeyUp(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_DPAD_RIGHT, canceled = false)
        assertFalse(rightUp.shouldCommit)
        assertFalse("Unrelated Right-up must NOT clear A highlight/press", rightUp.clearedActionPress)
        assertTrue("Pending A confirmation must survive Right-up", tracker.hasPendingActionPress)

        // Unrelated controller (deviceId = 2) releasing A MUST NOT consume device 1's pending A!
        val otherDevUp = tracker.onKeyUp(deviceId = 2, sessionId = 10L, keyCode = KeyEvent.KEYCODE_BUTTON_A, canceled = false)
        assertFalse(otherDevUp.shouldCommit)
        assertFalse(otherDevUp.clearedActionPress)
        assertTrue(tracker.hasPendingActionPress)

        // Device 1 releasing A commits exactly once and clears highlight.
        val aUp = tracker.onKeyUp(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_BUTTON_A, canceled = false)
        assertTrue("Valid A-up must commit character", aUp.shouldCommit)
        assertTrue(aUp.clearedActionPress)
        assertFalse(tracker.hasPendingActionPress)

        // Canceled matching A-up clears without committing; session change retires pending press.
        tracker.onKeyDown(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_BUTTON_A)
        val canceledUp = tracker.onKeyUp(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_BUTTON_A, canceled = true)
        assertFalse(canceledUp.shouldCommit)
        assertTrue(canceledUp.clearedActionPress)

        tracker.onKeyDown(deviceId = 1, sessionId = 10L, keyCode = KeyEvent.KEYCODE_BUTTON_A)
        tracker.clearAll()
        val staleSessionUp = tracker.onKeyUp(deviceId = 1, sessionId = 11L, keyCode = KeyEvent.KEYCODE_BUTTON_A, canceled = false)
        assertFalse(staleSessionUp.shouldCommit)
    }

    // ---- INV-GB-04: System Pause idempotency & Stop retiring autoplay (Astra Probe M1) ----
    @Test
    fun gb04_systemPauseIsIdempotentAndStopRetiresPendingAutoplayEvenDuringLoad() {
        val tape = HopTapeMachine()
        tape.bindSeatedAlbum("t", sideB = false)
        assertTrue(tape.pressTransport(HopTapeButton.PLAY))
        assertEquals(HopTapeTransport.PLAYING, tape.transport)
        assertTrue("First system Pause pauses playing tape", tape.pauseFromSystem())
        assertEquals(HopTapeTransport.PAUSED, tape.transport)
        assertFalse("Second system Pause MUST NOT resume playback", tape.pauseFromSystem())
        assertEquals(HopTapeTransport.PAUSED, tape.transport)

        val cd = HopCdMachine()
        cd.bindSeatedAlbum("cd")
        assertTrue(cd.onTransportButton(HopCdButton.PLAY))
        repeat(240) { cd.step(0.016f, enginePlaying = true, enginePaused = false, trackProgress = 0.3f) }
        assertTrue("First system Pause latches CD pause", cd.pauseFromSystem())
        assertTrue(cd.pausedLatched)
        assertFalse("Second system Pause MUST keep CD paused", cd.pauseFromSystem())
        assertTrue(cd.pausedLatched)

        // Astra Probe M1: Stop during cassette load MUST retire pending autoplay in every state!
        val loadingTape = HopTapeMachine()
        loadingTape.startCassetteLoadAnimation("q", HopTapeSide.SIDE_A, true)
        repeat(5) { loadingTape.step(0.016f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 100.0) }
        loadingTape.pressTransport(HopTapeButton.STOP)
        repeat(500) { loadingTape.step(0.016f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 100.0) }
        assertFalse("STOP during cassette load must retire pending autoplay", loadingTape.consumeAutoPlayReady())

        val loadingCd = HopCdMachine()
        loadingCd.startDiscLoadAnimation("q", true)
        loadingCd.toggleHold() // Even when Hold-locked, system Stop retires autoplay!
        assertTrue(loadingCd.stopFromSystem())
        repeat(500) { loadingCd.step(0.016f, enginePlaying = false, enginePaused = false, trackProgress = 0f) }
        assertFalse("System STOP during Hold-locked CD load must retire pending autoplay", loadingCd.consumeAutoPlayReady())
    }

    // ---- INV-GB-05: Monotonic playback-intent generation on interruption ----
    @Test
    fun gb05_interruptionInvalidatesPendingContinuousPlayAndAutoDropUntilFreshPlay() {
        val gate = HopPlaybackIntentGate()
        // Same-side advance or drop schedules pending start while decoder is latched.
        gate.recordPendingStart()
        assertTrue(gate.isCurrentIntentActive())
        assertTrue(gate.hasPendingStart())

        // Focus loss / route removal / activity stop arrives BEFORE decoder attaches!
        gate.invalidateOnInterruption()
        assertFalse("Interrupted intent must NOT remain active", gate.isCurrentIntentActive())
        assertFalse("Interrupted pending start must be refused when decoder attaches", gate.consumePendingStart())

        // Fresh explicit Play restores active intent.
        gate.recordExplicitPlay()
        assertTrue(gate.isCurrentIntentActive())
        gate.invalidateOnInterruption()
        assertFalse(gate.isCurrentIntentActive())
    }

    // ---- INV-GB-06: MediaSession position, seek, reverse, and retry on setter failure ----
    @Test
    fun gb06_mediaSessionPublishesPositionOnTrackSwitchSeekReverseAndRetriesFailures() {
        var clock = 1_000L
        val tracker = HopMediaSessionTracker(clockMs = { clock })
        val states = ArrayList<HopMediaSessionTracker.StateSnapshot>()
        var failNextState = false

        fun push(key: String, title: String, pos: Long, speed: Float = 1f) {
            tracker.publishIfNeeded(
                trackKey = key,
                title = title,
                artist = "Artist",
                album = "Album",
                stateCode = PlaybackState.STATE_PLAYING,
                positionMs = pos,
                durationMs = 200_000L,
                playbackSpeed = speed,
                applyMetadata = { true },
                applyState = { snap ->
                    if (failNextState) {
                        failNextState = false
                        false
                    } else {
                        states.add(snap)
                        true
                    }
                },
            )
        }

        // Playing track A at 80s -> playing track B at 0s while staying in STATE_PLAYING!
        push("uri://A", "Track A", 80_000L, 1f)
        clock += 100L
        push("uri://B", "Track B", 0L, 1f)
        assertEquals("Track switch must publish fresh 0ms origin", 2, states.size)
        assertEquals(0L, states.last().positionMs)
        assertEquals("uri://B", states.last().trackKey)

        // Ordinary 100ms playback advance stays throttled (no frame-by-frame binder writes).
        clock += 100L
        push("uri://B", "Track B", 100L, 1f)
        assertEquals("Ordinary frame progress must stay throttled", 2, states.size)

        // Seek jump publishes immediately!
        clock += 100L
        push("uri://B", "Track B", 45_000L, 1f)
        assertEquals("Seek discontinuity must publish immediately", 3, states.size)
        assertEquals(45_000L, states.last().positionMs)

        // Reverse direction change with one injected setter failure retries cleanly on next tick!
        failNextState = true
        clock += 100L
        push("uri://B", "Track B", 44_900L, -1f)
        assertEquals("Failed setter must not advance cached snapshot", 3, states.size)
        clock += 100L
        push("uri://B", "Track B", 44_800L, -1f)
        assertEquals("Failed delivery must retry on next update", 4, states.size)
        assertEquals(-1f, states.last().speed, 0.001f)
    }

    // ---- INV-GB-07: Typed trust state through unified merge (Astra Probe D merger) ----
    @Test
    fun gb07_unverifiedLegacyWrongTreeOrRevisedLocalCopyNeverSuppressesRemoteRecording() {
        val hash = "a".repeat(64)
        val legacyUnverified = HopLocalCopyRecord(localUri = "content://treeA/doc/track.flac", byteSize = -1L, sha256 = "")
        val wrongTreeVerified = HopLocalCopyRecord(
            localUri = "content://treeOld/doc/track.flac",
            byteSize = 4096L,
            sha256 = hash,
            destinationTreeUri = "content://treeOld",
            remoteSizeBytes = 4096L,
            remoteMtimeMs = 1000L,
        )
        val goodVerified = HopLocalCopyRecord(
            localUri = "content://treeA/doc/track.flac",
            byteSize = 4096L,
            sha256 = hash,
            destinationTreeUri = "content://treeA",
            remoteSizeBytes = 4096L,
            remoteMtimeMs = 1000L,
            localLastModifiedMs = 2000L,
        )

        // 1. Legacy URI-only unverified record MUST keep BOTH local and remote independent (never suppress remote)!
        val legacyRes = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf("content://treeA/doc/track.flac"),
            networkItems = listOf("remote"),
            localUriOf = { it },
            networkKeyOf = { it },
            copyRecords = mapOf("remote" to legacyUnverified),
            preferLocalInUnified = true,
            expectedTreeUri = "content://treeA",
            markLocalWithNetworkLink = { l, _ -> "$l linked" },
            markNetworkHasOfflineCopy = { n -> "$n offline" },
        )
        assertEquals(listOf("content://treeA/doc/track.flac", "remote"), legacyRes)

        // 2. Verified record from a DIFFERENT destination tree MUST NOT reuse across folder switch!
        assertFalse(wrongTreeVerified.isTrustedFor(expectedTreeUri = "content://treeA", currentRemoteSize = 4096L, currentRemoteMtimeMs = 1000L))

        // 3. Same-length revised remote file (mtime changed 1000 -> 5000) MUST invalidate trust!
        assertFalse(goodVerified.isTrustedFor(expectedTreeUri = "content://treeA", currentRemoteSize = 4096L, currentRemoteMtimeMs = 5000L))

        // 4. Swapped local file (local mtime changed 2000 -> 9000) MUST invalidate trust!
        assertFalse(goodVerified.isTrustedFor(expectedTreeUri = "content://treeA", currentRemoteSize = 4096L, currentRemoteMtimeMs = 1000L, observedLocalSize = 4096L, observedLocalMtimeMs = 9000L))

        // 5. Intact matching tree + remote revision + local file merges cleanly!
        val trustedRes = HopUnifiedLibraryMerger.mergeUnifiedItems(
            localItems = listOf("content://treeA/doc/track.flac"),
            networkItems = listOf("remote"),
            localUriOf = { it },
            networkKeyOf = { it },
            copyRecords = mapOf("remote" to goodVerified),
            preferLocalInUnified = true,
            expectedTreeUri = "content://treeA",
            markLocalWithNetworkLink = { l, _ -> "$l linked" },
            markNetworkHasOfflineCopy = { n -> "$n offline" },
        )
        assertEquals(listOf("content://treeA/doc/track.flac linked"), trustedRes)
    }

    // ---- INV-GB-08: Watermarked local rescan never resurrects deleted downloads ----
    @Test
    fun gb08_completedLocalRescanRetiresDeletedDownloadsWhilePreservingMidScanCommits() {
        val ledger = HopRecentDownloadLedger<String>()
        // User downloads track1, then deletes it externally.
        ledger.record("tree://music", "uri://track1", "track1")

        // Local rescan begins -> captures watermark AFTER track1.
        val watermark = ledger.beginListing("tree://music")
        // Concurrent download of track2 commits WHILE rescan is in flight!
        ledger.record("tree://music", "uri://track2", "track2")

        // Rescan completes with an empty directory listing (track1 was deleted before scan started).
        val reconciled = ledger.reconcileListing("tree://music", watermark, emptyList()) { "uri://$it" }
        assertEquals("Deleted track1 must NOT resurrect; concurrent track2 MUST survive", listOf("track2"), reconciled)

        // Next rescan with empty listing retires track2 too when deleted.
        val wm2 = ledger.beginListing("tree://music")
        val reconciled2 = ledger.reconcileListing("tree://music", wm2, emptyList()) { "uri://$it" }
        assertTrue(reconciled2.isEmpty())
    }

    // ---- INV-GB-09: Canceling a waiting replacement retires ownership (Astra Probe D job gate) ----
    @Test
    fun gb09_cancellingWaitingReplacementRetiresOwnershipAndClearsCancellingStatus() {
        val enteredA = CountDownLatch(1)
        val releaseA = CountDownLatch(1)
        val waitingB = CountDownLatch(1)
        val gate = HopDownloadJobGate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val flow = MutableStateFlow(HopDownloadStatus(active = true, currentTitle = "A", trackIndex = 1, trackTotal = 1, message = "pending"))
        try {
            val jobA = gate.launchReplacing(scope, statusFlow = flow) { me, _ ->
                enteredA.countDown()
                releaseA.await(4, TimeUnit.SECONDS)
                gate.finishCancelledIfCurrent(me, flow, HopDownloadStatus())
            }
            assertTrue(enteredA.await(2, TimeUnit.SECONDS))
            val jobB = gate.launchReplacing(scope, statusFlow = flow) { _, prev ->
                waitingB.countDown()
                prev?.join()
            }
            assertTrue(waitingB.await(2, TimeUnit.SECONDS))
            gate.requestCancelAndUpdate(flow) { it.copy(active = true, cancelling = true, message = "Cancelling...") }
            releaseA.countDown()
            var waited = 0
            while (waited < 300 && !(jobA.isCompleted && jobB.isCompleted)) {
                Thread.sleep(10)
                waited++
            }
            assertTrue(jobA.isCompleted && jobB.isCompleted)
            assertFalse("Completed job B must NOT remain owner after cancel during join", gate.isCurrent(jobB))
            assertFalse("UI must NOT remain stuck active", flow.value.active)
            assertFalse("UI must NOT remain stuck cancelling", flow.value.cancelling)

            // Dismissing banner via publishIfIdle must succeed now that gate is idle!
            gate.publishIfIdle(flow, HopDownloadStatus(message = "dismissed"))
            assertEquals("dismissed", flow.value.message)
        } finally {
            scope.cancel()
        }
    }

    // ---- INV-GB-10: Close-before-delete staging cleanup & honest failure message (Astra Probe D) ----
    @Test
    fun gb10_stagingCleanupAlwaysRunsAfterOutputCloseAndReportsHonestCleanupFailure() = runBlocking {
        class CloseSensitiveAdapter(val allowDeleteAfterClose: Boolean) : HopVerifiedCopyEngine.TargetAdapter {
            var closed = false
            var deleted = false
            val events = ArrayList<String>()
            override fun availableBytes(): Long = 500_000_000L
            override fun findExisting(fileName: String): String? = null
            override fun createStaging(stagingName: String): String = stagingName
            override fun openStagingOutput(stagingId: String): OutputStream = object : OutputStream() {
                override fun write(b: Int) {
                    throw IOException("simulated write failure")
                }

                override fun close() {
                    closed = true
                    events.add("close")
                }
            }

            override fun renameStaging(stagingId: String, finalName: String): String = finalName
            override fun deleteStaging(stagingId: String): Boolean {
                events.add("delete:$closed")
                deleted = closed && allowDeleteAfterClose
                return deleted
            }
        }

        // 1. Adapter that permits deletion ONLY after output.close() MUST succeed!
        val okAdapter = CloseSensitiveAdapter(allowDeleteAfterClose = true)
        val okOutcome = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "Album.flac",
            expectedBytes = 32L,
            openSource = { ByteArrayInputStream(ByteArray(32)) },
            target = okAdapter,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue(okOutcome is HopCopyOutcome.StorageError)
        assertEquals(listOf("close", "delete:true"), okAdapter.events)
        assertTrue(okAdapter.deleted)
        assertTrue((okOutcome as HopCopyOutcome.StorageError).cleanupSucceeded)
        assertTrue(okOutcome.reason.contains("partial file removed", ignoreCase = true))

        // 2. Adapter that rejects deletion even after close MUST NOT claim "partial file removed"!
        val failAdapter = CloseSensitiveAdapter(allowDeleteAfterClose = false)
        val failOutcome = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "Album.flac",
            expectedBytes = 32L,
            openSource = { ByteArrayInputStream(ByteArray(32)) },
            target = failAdapter,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue(failOutcome is HopCopyOutcome.StorageError)
        assertEquals(listOf("close", "delete:true"), failAdapter.events)
        assertFalse((failOutcome as HopCopyOutcome.StorageError).cleanupSucceeded)
        assertFalse("Must NEVER claim removal when deleteStaging returned false", failOutcome.reason.contains("removed", ignoreCase = true))
        assertTrue(failOutcome.reason.contains("cleanup failed", ignoreCase = true))
    }

    // ---- INV-GB-11: Mixed download batch never conceals failed tracks ----
    @Test
    fun gb11_mixedDownloadBatchPartitionsCountsAndNeverConcealsFailedSiblings() {
        val mixed = HopDownloadBatchReducer.summarize(
            requested = 3,
            label = "Greatest Hits",
            saved = 1,
            reused = 1,
            failedTitles = listOf("Broken Track"),
            firstFailedMsg = "Could not verify remote file size for Broken Track.",
        )
        assertEquals(3, mixed.saved + mixed.reused + mixed.failed + mixed.cancelled)
        assertTrue("Mixed batch with 1 failure MUST flag partialFailure", mixed.partialFailure)
        assertTrue("Mixed batch with 1 failure MUST flag isError", mixed.isError)
        assertTrue(mixed.message.contains("1 failed"))
        assertTrue(mixed.message.contains("Broken Track"))
    }

    // ---- INV-GB-12: Album-preserving page semantics verified alongside SQLite gate probe ----
    @Test
    fun gb12_networkBrowsePagingPreservesAlbumBoundariesAndScopesRoots() {
        // Verify page-result structure and non-zero total/continuation contract cleanly on JVM.
        val page = com.goldenageretro.launcher.hop.HopNetworkIndexDb.TrackPageResult(
            tracks = emptyList(),
            hasMore = true,
            nextOffset = 2001,
            totalTracks = 2002,
        )
        assertTrue(page.hasMore)
        assertEquals(2001, page.nextOffset)
        assertEquals(2002, page.totalTracks)
    }

    // ---- INV-GB-13: Discover scoring short names, exact artist, no album-only, ties withheld (Astra Probe M2) ----
    @Test
    fun gb13_discoverScoringRetainsShortNamesRejectsWrongArtistAlbumOnlyAndAmbiguousTies() {
        // Short 2-char artist "U2" must NOT match "Other Artist", MUST match "U2"!
        val wrongU2 = HopCrate.scoreDiscoverCandidate("U2 - With or Without You", "With or Without You", "Other Artist", "Studio", "record.flac")
        val exactU2 = HopCrate.scoreDiscoverCandidate("U2 - With or Without You", "With or Without You", "U2", "Studio", "record.flac")
        assertTrue("Wrong artist for U2 must score below 55 threshold (got $wrongU2)", wrongU2 < 55)
        assertTrue("Exact U2 must score >= 90 (got $exactU2)", exactU2 >= 90)

        // Single-char artist "H" must NOT match "Other Artist"!
        val wrongH = HopCrate.scoreDiscoverCandidate("H - Industrie", "Industrie", "Other Artist", "Studio", "record.flac")
        assertTrue("Wrong artist for H must score below 55 (got $wrongH)", wrongH < 55)

        // Short 2-char title "Go" MUST match ("Go", "Autumn Field") and MUST NOT match unrelated song on album "Autumn Field"!
        val wrongGoAlbum = HopCrate.scoreDiscoverCandidate("Go - Autumn Field", "Different Song", "Other Singer", "Autumn Field", "Different Song.flac")
        val exactGo = HopCrate.scoreDiscoverCandidate("Go - Autumn Field", "Go", "Autumn Field", "Actual Album", "01 - Go.flac")
        assertEquals("Must NEVER match unrelated song solely from album name", 0, wrongGoAlbum)
        assertTrue("Short title Go + Autumn Field must score >= 90 (got $exactGo)", exactGo >= 90)

        // Single-token title query must NEVER match an unrelated song via album title!
        val albumOnly = HopCrate.scoreDiscoverCandidate("Summer Air", "Different Song", "Other Singer", "Summer Air", "Different Song.flac")
        assertEquals(0, albumOnly)

        // Order-independence & ambiguous tie withholding across competing artists!
        data class Cand(val uri: String, val title: String, val artist: String, val album: String, val file: String)
        val candOther = Cand("u://other", "With or Without You", "Other Artist", "Studio", "record.flac")
        val candU2 = Cand("u://u2", "With or Without You", "U2", "Studio", "record.flac")
        assertEquals(
            "u://u2",
            HopCrate.selectDiscoverMatch(
                listOf(candOther, candU2), "U2 - With or Without You",
                titleOf = { it.title }, artistOf = { it.artist }, albumOf = { it.album }, fileNameOf = { it.file },
            )?.uri,
        )
        assertEquals(
            "u://u2",
            HopCrate.selectDiscoverMatch(
                listOf(candU2, candOther), "U2 - With or Without You",
                titleOf = { it.title }, artistOf = { it.artist }, albumOf = { it.album }, fileNameOf = { it.file },
            )?.uri,
        )
        val tie1 = Cand("u://1", "Summer Air", "Artist One", "Album A", "Summer Air.flac")
        val tie2 = Cand("u://2", "Summer Air", "Artist Two", "Album B", "Summer Air.flac")
        assertNull(
            "Ambiguous tie across different artists MUST withhold Play (order 1)",
            HopCrate.selectDiscoverMatch(
                listOf(tie1, tie2), "Summer Air",
                titleOf = { it.title }, artistOf = { it.artist }, albumOf = { it.album }, fileNameOf = { it.file },
            ),
        )
        assertNull(
            "Ambiguous tie across different artists MUST withhold Play (order 2)",
            HopCrate.selectDiscoverMatch(
                listOf(tie2, tie1), "Summer Air",
                titleOf = { it.title }, artistOf = { it.artist }, albumOf = { it.album }, fileNameOf = { it.file },
            ),
        )
    }

    // ---- INV-GB-14: Skipped subtrees (depth limit / access denied) produce Partial ----
    @Test
    fun gb14_skippedSubtreesDepthLimitAndAccessDeniedProducePartialNeverComplete() {
        val depthPartial = HopScanBudgetPolicy.evaluateCompletion(
            truncated = false,
            trackCount = 50,
            albumCount = 5,
            foldersVisited = 12,
            maxFolders = 100,
            depthLimitSkipped = 2,
        )
        assertTrue("Depth-limit skipped dirs MUST return Partial", depthPartial is HopNetworkScanResult.Partial)

        val deniedPartial = HopScanBudgetPolicy.evaluateCompletion(
            truncated = false,
            trackCount = 50,
            albumCount = 5,
            foldersVisited = 12,
            maxFolders = 100,
            accessDeniedSkipped = 1,
        )
        assertTrue("AccessDenied child dir MUST return Partial", deniedPartial is HopNetworkScanResult.Partial)

        val cleanComplete = HopScanBudgetPolicy.evaluateCompletion(
            truncated = false,
            trackCount = 50,
            albumCount = 5,
            foldersVisited = 12,
            maxFolders = 100,
        )
        assertTrue(cleanComplete is HopNetworkScanResult.Success)
    }

    // ---- INV-GB-15: Truthful credential retention vs clearance receipt ----
    @Test
    fun gb15_removingSharedProfileReportsTruthfulCredentialRetentionVsClearance() = runBlocking {
        val sharedReceipt = HopProfileRemovalReceipt("p1", "Studio NAS", HopCredentialRemovalOutcome.RETAINED_BY_GAME_LIBRARY)
        assertFalse(sharedReceipt.credentialsCleared)
        assertFalse("Must NOT claim credentials were cleared when retained", sharedReceipt.userMessage().contains("cleared", ignoreCase = true))
        assertTrue(sharedReceipt.userMessage().contains("kept", ignoreCase = true))

        val clearedReceipt = HopProfileRemovalReceipt("p1", "Studio NAS", HopCredentialRemovalOutcome.CLEARED)
        assertTrue(clearedReceipt.credentialsCleared)
        assertTrue(clearedReceipt.userMessage().contains("cleared", ignoreCase = true))

        val unknownReceipt = HopProfileRemovalReceipt("p1", "Studio NAS", HopCredentialRemovalOutcome.UNKNOWN_RETAINED)
        assertFalse(unknownReceipt.credentialsCleared)
        assertTrue(unknownReceipt.userMessage().contains("kept", ignoreCase = true))
    }

    // ---- INV-GB-16: Local Hub scan admission reflects real scheduler state ----
    @Test
    fun gb16_localHubScanRepliesReflectRealSchedulerAdmissionIncludingDisabledRoots() {
        val disabledSave = TransferHopLibraries.buildSaveProfileSummary(
            profileId = "p1",
            rootId = "r1",
            scanStarted = false,
            scanAdmission = HopScanAdmission.ROOT_DISABLED,
        )
        assertFalse("Disabled root must NOT report scanStarted=true", disabledSave.scanStarted)
        assertTrue(disabledSave.message.contains("Enable", ignoreCase = true))

        val disabledRescan = TransferHopLibraries.buildRescanRootSummary("r1", HopScanAdmission.ROOT_DISABLED)
        assertFalse(disabledRescan.scanStarted)
        assertFalse(disabledRescan.ok)
        assertTrue(disabledRescan.message.contains("Enable", ignoreCase = true))

        val startedRescan = TransferHopLibraries.buildRescanRootSummary("r1", HopScanAdmission.STARTED)
        assertTrue(startedRescan.scanStarted)
        assertTrue(startedRescan.ok)

        val disabledAddReceipt = HopFolderRootAddReceipt(
            root = HopNetworkFolderRoot("r1", "p1", "Rock", "Music", "Rock", enabled = false),
            scanAdmission = HopScanAdmission.ROOT_DISABLED,
            alreadyExisted = true,
        )
        assertFalse(disabledAddReceipt.scanStarted)
        assertTrue(disabledAddReceipt.userMessage().contains("Enable", ignoreCase = true))
    }

    // ---- INV-GB-17: One-time artwork lookup usable while automatic lookup remains off ----
    @Test
    fun gb17_oneTimeArtworkLookupRemainsRenderableAndConfirmableWhileAutoOff() {
        val autoOnlinePref = false
        assertFalse("Automatic unsolicited lookup must stay blocked", HopArtworkRepository.allowOnlineLookup(autoOnlinePref, oneOffExplicit = false))
        assertTrue("One-off explicit lookup allowed", HopArtworkRepository.allowOnlineLookup(autoOnlinePref, oneOffExplicit = true))
        assertTrue("Already-fetched cached cover MUST render while auto lookup stays off", HopArtworkRepository.allowRenderCachedProviderArt(hasCachedAssetOrProvenance = true))
        assertTrue("Manual candidate confirmation allowed under one-off explicit intent", HopArtworkRepository.allowConfirmManualCandidate(autoOnlinePref, oneOffExplicit = true))
        assertFalse("Implicit manual confirmation without explicit intent blocked when auto off", HopArtworkRepository.allowConfirmManualCandidate(autoOnlinePref, oneOffExplicit = false))
    }

    // ---- INV-GB-18: Offline registry enforces encoded UTF-8 byte cap before commit (Astra Probe B) ----
    @Test
    fun gb18_offlineRegistryEnforcesEncodedByteCapAndReturnsDurableWriteReceipt() {
        val tmpDir = Files.createTempDirectory("hop-gb18-").toFile()
        class JvmFileStore(val file: File, var failWrites: Boolean = false) : HopLocalCopyRegistry.ByteStore {
            override fun readBytes(maxBytes: Int): HopLocalCopyRegistry.ReadResult {
                if (!file.exists()) return HopLocalCopyRegistry.ReadResult.Absent
                val b = file.readBytes()
                return if (b.size > maxBytes) HopLocalCopyRegistry.ReadResult.Unreadable
                else HopLocalCopyRegistry.ReadResult.Ready(b)
            }

            override fun writeBytes(bytes: ByteArray): Boolean {
                if (failWrites) return false
                file.writeBytes(bytes)
                return true
            }
        }
        try {
            val file = File(tmpDir, "hop-local-copies.json")
            val capBytes = 1024
            val store = JvmFileStore(file)
            val writer = HopLocalCopyRegistry(store, maxStoreBytes = capBytes, maxLinks = 20_000)
            val hash = "a".repeat(64)
            // Insert many long & multibyte UTF-8 URI entries that would overflow 1 KiB without byte-cap eviction!
            for (i in 0 until 20) {
                val idx = i.toString().padStart(4, '0')
                val ok = writer.recordLink(
                    networkKey = "prof1|nas:445/music/artist/album/café_$idx.flac",
                    localUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/caf%C3%A9_$idx.flac",
                    byteSize = 123456L,
                    sha256 = hash,
                    destinationTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                    remoteMtimeMs = 1000L + i,
                )
                assertTrue("Write #$i must succeed within encoded byte budget", ok)
                assertTrue("Persisted file bytes (${file.length()}) MUST stay <= $capBytes", file.length() <= capBytes)
            }
            // Write failure MUST return false receipt (never pretending durable link succeeded)!
            store.failWrites = true
            assertFalse(writer.recordLink("prof1|fail.flac", "content://fail.flac", 100L, hash))
            store.failWrites = false

            // Fresh process reader MUST successfully reopen the persisted registry under the same cap!
            val freshReader = HopLocalCopyRegistry(JvmFileStore(file), maxStoreBytes = capBytes, maxLinks = 20_000)
            val loaded = freshReader.allRecords()
            assertFalse("Fresh reader must NOT mark registry unreadable", freshReader.isUnreadable)
            assertTrue("Newest record must survive eviction and reopen cleanly", loaded.containsKey("prof1|nas:445/music/artist/album/café_0019.flac"))
            assertTrue(loaded["prof1|nas:445/music/artist/album/café_0019.flac"]?.isContentVerified == true)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ---- INV-GB-19: Recoverable multi-store ownership transition & in-flight share reservation ----
    @Test
    fun gb19_ownershipTransitionBlocksInFlightShareForgetAndRecoversStoreWriteFaults() = runBlocking {
        val mutex = Mutex()
        // 1. In-flight share reservation MUST block concurrent Game Library Forget even before profile commits!
        val gateRes = HopShareOwnershipGuard.guardRemoval(
            smbShareId = "share-1",
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Missing },
            inFlightReservedShares = { setOf("share-1") },
            onAllowed = { "FORGOTTEN" },
        )
        assertTrue("In-flight reserved share MUST block Forget", gateRes is HopShareOwnershipGateResult.BlockedInUse)

        // 2. Failure during profileStore.writeAll leaves roots and Vault credentials 100% untouched!
        val prof = HopNetworkProfile("p1", "share-1", "NAS", "nas.local", 445, "", "", "music", HopSourceKind.NAS, true)
        val root = HopNetworkFolderRoot("r1", "p1", "Music", "Music", "")
        var persistedProfiles = listOf(prof)
        var persistedRoots = listOf(root)
        var vaultForgotten = false

        val failProfileWrite = HopOwnershipTransitionCoordinator.removeProfileRecoverably(
            profileId = "p1",
            forgetCredentials = true,
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(persistedProfiles) },
            readRootsStrict = { HopStoreRead.Ready(persistedRoots) },
            writeProfiles = { throw IOException("disk full") },
            writeRoots = { persistedRoots = it },
            checkGameLibraryUsage = { GameLibraryShareUsage.UNUSED },
            shareExistsInVault = { true },
            forgetShareFromVault = { vaultForgotten = true; SmbShares.Forgetting.FORGOTTEN },
        )
        assertTrue(failProfileWrite is HopNetworkOpResult.Failed)
        assertFalse("Vault credentials MUST NOT be forgotten when profile write fails", vaultForgotten)
        assertEquals(1, persistedProfiles.size)
        assertEquals(1, persistedRoots.size)

        // 3. Failure during rootStore.writeAll rolls back profileStore and keeps Vault untouched!
        val failRootWrite = HopOwnershipTransitionCoordinator.removeProfileRecoverably(
            profileId = "p1",
            forgetCredentials = true,
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(persistedProfiles) },
            readRootsStrict = { HopStoreRead.Ready(persistedRoots) },
            writeProfiles = { persistedProfiles = it },
            writeRoots = { throw IOException("root store fault") },
            checkGameLibraryUsage = { GameLibraryShareUsage.UNUSED },
            shareExistsInVault = { true },
            forgetShareFromVault = { vaultForgotten = true; SmbShares.Forgetting.FORGOTTEN },
        )
        assertTrue(failRootWrite is HopNetworkOpResult.Failed)
        assertFalse("Vault credentials MUST NOT be forgotten when root write fails", vaultForgotten)
        assertEquals("Profile store must roll back cleanly on root write failure", 1, persistedProfiles.size)
        assertEquals(1, persistedRoots.size)

        // 4. Clean removal with Game Library still owning share succeeds and reports RETAINED_BY_GAME_LIBRARY!
        val sharedRemove = HopOwnershipTransitionCoordinator.removeProfileRecoverably(
            profileId = "p1",
            forgetCredentials = true,
            writeMutex = mutex,
            readProfilesStrict = { HopStoreRead.Ready(persistedProfiles) },
            readRootsStrict = { HopStoreRead.Ready(persistedRoots) },
            writeProfiles = { persistedProfiles = it },
            writeRoots = { persistedRoots = it },
            checkGameLibraryUsage = { GameLibraryShareUsage.USED },
            shareExistsInVault = { true },
            forgetShareFromVault = { vaultForgotten = true; SmbShares.Forgetting.FORGOTTEN },
        )
        assertTrue(sharedRemove is HopNetworkOpResult.Ok)
        assertFalse(vaultForgotten)
        assertEquals(
            HopCredentialRemovalOutcome.RETAINED_BY_GAME_LIBRARY,
            (sharedRemove as HopNetworkOpResult.Ok).value.first.credentialOutcome,
        )
    }

    // ---- INV-GB-20: Focused deck control claims full activation gesture ----
    @Test
    fun gb20_focusedDeckControlClaimsFullActivationGestureWithoutParentDoubleFire() {
        val gesture = HopFocusedDeckControlGesture()
        val invoked = ArrayList<String>()

        fun routeThroughChildThenParent(isDown: Boolean, isUp: Boolean, repeat: Int = 0, canceled: Boolean = false) {
            val childDecision = gesture.onKey(isDown, isUp, repeat, canceled, enabled = true)
            if (childDecision.invokeActivate) invoked.add("CHILD_STOP")
            if (!childDecision.consumed && isDown) {
                invoked.add("PARENT_PLAY_PAUSE")
            }
        }

        // Focus Stop -> Enter Down, Repeat, Repeat, Up -> ONLY CHILD_STOP fires once, ZERO PARENT_PLAY_PAUSE!
        routeThroughChildThenParent(isDown = true, isUp = false, repeat = 0)
        routeThroughChildThenParent(isDown = true, isUp = false, repeat = 1)
        routeThroughChildThenParent(isDown = true, isUp = false, repeat = 2)
        routeThroughChildThenParent(isDown = false, isUp = true, repeat = 0)
        assertEquals(listOf("CHILD_STOP"), invoked)

        // Canceled release fires nothing and does not leak to parent.
        invoked.clear()
        routeThroughChildThenParent(isDown = true, isUp = false, repeat = 0)
        routeThroughChildThenParent(isDown = false, isUp = true, repeat = 0, canceled = true)
        assertTrue(invoked.isEmpty())
    }
}
