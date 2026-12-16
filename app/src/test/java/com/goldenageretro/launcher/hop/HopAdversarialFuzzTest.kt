/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import com.goldenageretro.launcher.smb.SmbClient
import com.goldenageretro.launcher.smb.SmbProblem
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic adversarial, destructive-state, seeded fuzzing, concurrency, and parser qualification suite
 * for The Hop (`HOP-ADV-001` through `HOP-ADV-010`).
 *
 * Every test here reproduces a concrete defect or attack surface audited across Domains A, B, and C
 * and locks the remediated invariant permanently in CI and GASS v1.0 gates.
 */
class HopAdversarialFuzzTest {

    @Test
    fun cdMachine_seeded10000StepAdversarialFuzz_preservesAllMechanicalInvariants() {
        val rng = Random(0x5EED_C0DE)
        val m = HopCdMachine()
        var playing = false
        var paused = false
        val pathologicalDts = floatArrayOf(1f / 60f, 1f / 120f, 0.05f, 0f, -0.5f, Float.NaN, Float.POSITIVE_INFINITY, 5f)
        val pathologicalProgress = floatArrayOf(0f, 0.25f, 0.75f, 1f, -0.2f, 1.5f, Float.NaN, Float.NEGATIVE_INFINITY)

        repeat(10_000) { stepIdx ->
            when (rng.nextInt(13)) {
                0 -> {
                    val invalidBefore = m.holdLocked || m.lidState != HopCdLidState.CLOSED_LATCHED ||
                        m.discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || m.isLoadingDisc
                    val ok = m.onTransportButton(HopCdButton.PLAY)
                    if (invalidBefore) {
                        assertFalse("Step $stepIdx: PLAY must fail when lid open/empty/loading/HOLD", ok)
                    } else if (ok) {
                        playing = true; paused = false
                    }
                }
                1 -> {
                    val invalidBefore = m.holdLocked || m.lidState != HopCdLidState.CLOSED_LATCHED ||
                        m.discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || m.isLoadingDisc
                    val ok = m.onTransportButton(HopCdButton.PAUSE)
                    if (invalidBefore) {
                        assertFalse("Step $stepIdx: PAUSE must fail when open/empty/loading/HOLD", ok)
                    } else if (ok) {
                        paused = m.pausedLatched; playing = !paused
                    }
                }
                2 -> {
                    val ok = m.onTransportButton(HopCdButton.STOP)
                    if (m.holdLocked) {
                        assertFalse("Step $stepIdx: STOP must fail under HOLD", ok)
                    } else if (ok) {
                        playing = false; paused = false
                    }
                }
                3 -> {
                    val invalidBefore = m.holdLocked || m.lidState != HopCdLidState.CLOSED_LATCHED ||
                        m.discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || m.isLoadingDisc
                    val ok = m.onTransportButton(HopCdButton.PREV)
                    if (invalidBefore) assertFalse("Step $stepIdx: PREV must fail when open/empty/loading/HOLD", ok)
                }
                4 -> {
                    val invalidBefore = m.holdLocked || m.lidState != HopCdLidState.CLOSED_LATCHED ||
                        m.discOwner != HopCdDiscOwner.SEATED_IN_PLAYER || m.isLoadingDisc
                    val ok = m.onTransportButton(HopCdButton.NEXT)
                    if (invalidBefore) assertFalse("Step $stepIdx: NEXT must fail when open/empty/loading/HOLD", ok)
                }
                5 -> {
                    val mustStop = m.requestEjectOrToggleLid(audioCurrentlyPlaying = playing)
                    if (mustStop) {
                        playing = false; paused = false
                    }
                }
                6 -> m.toggleHold()
                7 -> m.startDiscLoadAnimation("album-${rng.nextInt(4)}", autoPlayAfterLoad = rng.nextBoolean())
                8 -> {
                    if (m.unloadDiscToCase()) {
                        playing = false; paused = false
                    }
                }
                9 -> m.bindSeatedAlbum(if (rng.nextBoolean()) "album-${rng.nextInt(4)}" else null)
                10 -> m.consumeAutoPlayReady()
                11 -> if (m.lidState == HopCdLidState.OPEN) {
                    playing = false; paused = false
                }
                else -> Unit
            }

            val dt = pathologicalDts[rng.nextInt(pathologicalDts.size)]
            val prog = pathologicalProgress[rng.nextInt(pathologicalProgress.size)]
            m.step(dtSeconds = dt, enginePlaying = playing, enginePaused = paused, trackProgress = prog)

            assertTrue("Step $stepIdx: lidAngleDeg must be finite", m.lidAngleDeg.isFinite())
            assertTrue("Step $stepIdx: lidAngleDeg in [0, LID_OPEN_DEG]", m.lidAngleDeg in 0f..HopCdOptics.LID_OPEN_DEG + 0.01f)
            assertTrue("Step $stepIdx: visualRpm must be finite & >= 0", m.visualRpm.isFinite() && m.visualRpm >= 0f)
            assertTrue("Step $stepIdx: discAngleDeg must be finite", m.discAngleDeg.isFinite())
            assertTrue("Step $stepIdx: pickupRailNorm must be finite & in [0,1]", m.pickupRailNorm.isFinite() && m.pickupRailNorm in 0f..1f)
            assertTrue("Step $stepIdx: loadProgress must be finite & in [0,1]", m.loadProgress.isFinite() && m.loadProgress in 0f..1f)
            assertFalse("Step $stepIdx: must never report PLAY_VISUAL while lid is OPEN", m.lidState == HopCdLidState.OPEN && m.opticalState == HopCdOpticalState.PLAY_VISUAL)
        }
    }

    @Test
    fun tapeMachine_seeded10000StepAdversarialFuzz_preservesAllMechanicalInvariants() {
        val rng = Random(0x5EED_7A9E)
        val m = HopTapeMachine()
        var playing = false
        val pathologicalDts = floatArrayOf(1f / 60f, 1f / 120f, 0.05f, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 4f)
        val pathologicalProgress = floatArrayOf(0f, 0.3f, 0.8f, 1f, -1f, 3f, Float.NaN, Float.POSITIVE_INFINITY)

        repeat(10_000) { stepIdx ->
            when (rng.nextInt(14)) {
                0 -> {
                    val invalidBefore = m.doorState != HopTapeDoorState.CLOSED_LATCHED ||
                        m.tapeOwner != HopTapeOwner.SEATED || m.isLoadingCassette || m.isFlipping
                    val ok = m.pressTransport(HopTapeButton.PLAY)
                    if (invalidBefore) {
                        assertFalse("Step $stepIdx: Tape PLAY must fail when door open/empty/animating", ok)
                    } else if (ok) {
                        playing = true
                    }
                }
                1 -> {
                    val invalidBefore = m.doorState != HopTapeDoorState.CLOSED_LATCHED ||
                        m.tapeOwner != HopTapeOwner.SEATED || m.isLoadingCassette || m.isFlipping ||
                        (m.transport != HopTapeTransport.PLAYING && m.transport != HopTapeTransport.PAUSED)
                    val ok = m.pressTransport(HopTapeButton.PAUSE)
                    if (invalidBefore) {
                        assertFalse("Step $stepIdx: Tape PAUSE must fail when stopped/open/empty/animating", ok)
                    } else if (ok) {
                        playing = m.transport == HopTapeTransport.PLAYING
                    }
                }
                2 -> {
                    val invalidBefore = m.doorState != HopTapeDoorState.CLOSED_LATCHED ||
                        m.tapeOwner != HopTapeOwner.SEATED || m.isLoadingCassette || m.isFlipping
                    val ok = m.pressTransport(HopTapeButton.STOP)
                    if (invalidBefore) {
                        assertFalse("Step $stepIdx: Tape STOP must fail when door open/empty/animating", ok)
                    } else if (ok) {
                        playing = false
                    }
                }
                3 -> m.pressTransport(HopTapeButton.FAST_FORWARD)
                4 -> m.pressTransport(HopTapeButton.REWIND)
                5 -> {
                    if (m.requestEjectOrToggleDoor(audioCurrentlyPlaying = playing)) {
                        playing = false
                    }
                }
                6 -> m.startCassetteLoadAnimation(
                    albumKey = "tape-${rng.nextInt(3)}",
                    side = if (rng.nextBoolean()) HopTapeSide.SIDE_A else HopTapeSide.SIDE_B,
                    autoPlayAfterLoad = rng.nextBoolean(),
                )
                7 -> {
                    if (m.unloadCassetteToCase()) {
                        playing = false
                    }
                }
                8 -> {
                    if (m.startCassetteFlipAnimation(audioCurrentlyPlaying = playing)) {
                        playing = false
                    }
                }
                9 -> {
                    val sideBefore = m.activeSide
                    val flippingOrLoading = m.isFlipping || m.isLoadingCassette
                    m.bindSeatedAlbum("tape-${rng.nextInt(3)}", sideB = sideBefore == HopTapeSide.SIDE_A)
                    if (flippingOrLoading) {
                        assertEquals("Step $stepIdx: bindSeatedAlbum must not clobber activeSide during flip/load", sideBefore, m.activeSide)
                    }
                }
                else -> Unit
            }

            val dt = pathologicalDts[rng.nextInt(pathologicalDts.size)]
            val prog = pathologicalProgress[rng.nextInt(pathologicalProgress.size)]
            m.step(dtSeconds = dt, enginePlaying = playing, engineSideProgress = prog, sideTotalSeconds = 180.0)

            assertTrue("Step $stepIdx: doorAngleDeg must be finite", m.doorAngleDeg.isFinite())
            assertTrue("Step $stepIdx: doorAngleDeg in [0, DOOR_OPEN_DEG]", m.doorAngleDeg in 0f..HopTapePhysics.DOOR_OPEN_DEG + 0.01f)
            assertTrue("Step $stepIdx: leftHubAngleDeg must be finite", m.leftHubAngleDeg.isFinite())
            assertTrue("Step $stepIdx: rightHubAngleDeg must be finite", m.rightHubAngleDeg.isFinite())
            assertTrue("Step $stepIdx: canonicalX must be finite & in [0,1]", m.canonicalX.isFinite() && m.canonicalX in 0f..1f)
            assertTrue("Step $stepIdx: loadProgress finite & in [0,1]", m.loadProgress.isFinite() && m.loadProgress in 0f..1f)
            assertTrue("Step $stepIdx: flipProgress finite & in [0,1]", m.flipProgress.isFinite() && m.flipProgress in 0f..1f)
            assertFalse("Step $stepIdx: tape must not be PLAYING while door OPEN", m.doorState == HopTapeDoorState.OPEN && m.transport == HopTapeTransport.PLAYING)
        }
    }

    @Test
    fun performanceGovernor_adversarialNaNAndInfiniteSamples_neverPoisonEma() {
        val gov = HopPerformanceGovernor(initialMode = HopQualityMode.AUTO)
        val badValues = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -10f, 0f, 50_000f)
        for (v in badValues) {
            gov.recordFrameSample(frameMs = v, dtSec = v)
            assertTrue("EMA must stay finite after sample=$v", gov.smoothedFrameMs.isFinite())
        }
        repeat(60) { gov.recordFrameSample(frameMs = 16.0f, dtSec = 1f / 60f) }
        assertTrue("EMA should converge smoothly after bad samples", gov.smoothedFrameMs in 10f..25f)
    }

    @Test
    fun smbClient_ntstatusMapping_neverMisclassifiesSessionInvalidationAsNotFound() {
        val sessionInvalidations = longArrayOf(
            0xC0000008L, // STATUS_INVALID_HANDLE
            0xC00000C9L, // STATUS_NETWORK_NAME_DELETED
            0xC0000128L, // STATUS_FILE_CLOSED
            0xC0000203L, // STATUS_USER_SESSION_DELETED
            0xC000035CL, // STATUS_NETWORK_SESSION_EXPIRED
        )
        for (status in sessionInvalidations) {
            val mapped = SmbClient.mapUnexpectedStatus("read", status)
            assertEquals("Status 0x${java.lang.Long.toHexString(status)} must map to Closed for reconnect", SmbProblem.Closed, mapped.problem)
        }
        assertEquals(SmbProblem.AccessDenied, SmbClient.mapUnexpectedStatus("open", 0xC0000022L).problem)
        val unknown = SmbClient.mapUnexpectedStatus("read", 0xC000009AL)
        assertEquals(SmbProblem.Unreachable, unknown.problem)
        assertFalse(unknown.problem == SmbProblem.NotFound)
    }

    @Test
    fun hopJsonAndMusicBrainz_adversarialEscapesOverflowDepthAndPortRestrictions() {
        assertNull(HopJson.parseObject("{\"a\":\"\\u-001\"}"))
        assertNull(HopJson.parseObject("{\"a\":\"\\u+001\"}"))
        assertNull(HopJson.parseObject("{\"a\":\"\\uZZZZ\"}"))
        assertNull(HopJson.parseObject("{\"n\":1e400}"))
        val huge = HopJson.parseObject("{\"n\":99999999999999999999999999}")
        assertNotNull(huge)
        assertTrue((huge?.get("n") as? Double)?.isFinite() == true)
        val deep = "{\"a\":".repeat(80) + "1" + "}".repeat(80)
        assertNull(HopJson.parseObject(deep))
        assertEquals(
            "https://coverartarchive.org/release/abc/front-500.jpg",
            HopMusicBrainzMatcher.safeHttpsUrl("HTTP://coverartarchive.org/release/abc/front-500.jpg"),
        )
        assertFalse(HopArtworkClient.isAllowedUrl("https://musicbrainz.org:8443/ws/2/release/"))
        assertTrue(HopArtworkClient.isAllowedUrl("https://musicbrainz.org:443/ws/2/release/"))
        assertTrue(HopArtworkClient.isAllowedUrl("https://ia800100.us.archive.org/items/foo.jpg"))
    }

    @Test
    fun hopCrate_isAudio_blocksAllPlaylistAndNonDecodableFormats() {
        val blocked = listOf(
            "mix.m3u" to "audio/x-mpegurl",
            "mix.m3u8" to "application/vnd.apple.mpegurl",
            "stream.pls" to "audio/x-scpls",
            "album.cue " to "application/octet-stream",
            "playlist.wax" to "audio/x-ms-wax",
            "radio.ram" to "audio/x-pn-realaudio",
            "list.b4s" to null,
            "list.fpl" to null,
            "list.zpl" to null,
            "list.kpl" to null,
            "list.mpcpl" to null,
            "chiptune.mid" to "audio/midi",
            ".hidden.mp3" to "audio/mpeg",
            "track.flac.hoppart" to "audio/flac",
        )
        for ((name, mime) in blocked) {
            assertFalse("Must reject non-playable file '$name' (mime=$mime)", HopCrate.isAudio(name, mime))
        }
        assertTrue(HopCrate.isAudio("01 Heat of the Moment.flac", null))
        assertTrue(HopCrate.isAudio("02 Track.MP3", "audio/mpeg"))
        assertTrue(HopCrate.isAudio("stream_no_ext", "audio/flac"))
        assertFalse(HopCrate.isAudio("stream_no_ext", "audio/midi"))
    }

    @Test
    fun hopNetworkPathsAndDownloadPaths_adversarialInputsPreservationAndBidiDefense() {
        val smbUrl = HopNetworkPaths.parseInput("smb://192.168.1.50/Music/Rock")
        assertNotNull(smbUrl)
        assertEquals("192.168.1.50", smbUrl?.host)
        assertEquals("Music", smbUrl?.share)
        assertEquals("Rock", smbUrl?.subfolder)

        val ipv6 = HopNetworkPaths.parseInput("\\\\[fe80::1]\\Music\\Vinyl")
        assertNotNull(ipv6)
        assertEquals("fe80::1", ipv6?.host)
        assertEquals("Music", ipv6?.share)
        assertEquals("Vinyl", ipv6?.subfolder)

        assertEquals("Music/ Leading Space", HopNetworkPaths.joinRelative("Music", " Leading Space"))
        assertNull(HopNetworkPaths.joinRelative("Music", ".."))
        assertNull(HopNetworkPaths.joinRelative("Music", " .. "))
        assertNull(HopNetworkPaths.joinRelative("Music", "evil\u202Edir"))

        val bidiClean = HopDownloadPaths.sanitizeFolderSegment("Artist\u202E\u0085Name", "Unknown")
        assertFalse("BiDi override must be stripped", bidiClean.contains('\u202E'))
        assertFalse("C1 control must be stripped", bidiClean.contains('\u0085'))
        assertEquals("_CON .txt", HopDownloadPaths.sanitizeFolderSegment("CON .txt", "Unknown"))
        assertEquals("01 Track (2).flac", HopDownloadPaths.disambiguateAudioFileName("01 Track.flac", 2))
    }

    @Test
    fun verifiedCopyEngine_abortsHostileOversizedStreamMidFlightAndDistinguishesStorageError() = runBlocking {
        val bytesWritten = AtomicLong(0L)
        val deletedStaging = AtomicInteger(0)
        val target = object : HopVerifiedCopyEngine.TargetAdapter {
            override fun availableBytes(): Long = 512L * 1024L * 1024L
            override fun findExisting(fileName: String): String? = null
            override fun createStaging(stagingName: String): String = "stg-1"
            override fun openStagingOutput(stagingId: String): OutputStream = object : OutputStream() {
                override fun write(b: Int) { bytesWritten.incrementAndGet() }
                override fun write(b: ByteArray, off: Int, len: Int) { bytesWritten.addAndGet(len.toLong()) }
            }
            override fun renameStaging(stagingId: String, finalName: String): String = "final-1"
            override fun deleteStaging(stagingId: String): Boolean { deletedStaging.incrementAndGet(); return true }
        }
        val hostileSource = ByteArrayInputStream(ByteArray(500 * 1024) { 0x42 })
        val overRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "01 Song.flac",
            expectedBytes = 4096L,
            openSource = { hostileSource },
            target = target,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Hostile oversized stream must fail", overRes is HopCopyOutcome.Failed)
        assertTrue("Must abort before writing > expectedBytes (wrote=${bytesWritten.get()})", bytesWritten.get() <= 4096L)
        assertEquals("Staging file must be deleted on oversized stream abort", 1, deletedStaging.get())

        val failWriteDeleted = AtomicInteger(0)
        val failingTarget = object : HopVerifiedCopyEngine.TargetAdapter {
            override fun availableBytes(): Long = 512L * 1024L * 1024L
            override fun findExisting(fileName: String): String? = null
            override fun createStaging(stagingName: String): String = "stg-2"
            override fun openStagingOutput(stagingId: String): OutputStream = object : OutputStream() {
                override fun write(b: Int) { throw IOException("ENOSPC") }
                override fun write(b: ByteArray, off: Int, len: Int) { throw IOException("ENOSPC") }
            }
            override fun renameStaging(stagingId: String, finalName: String): String = "final-2"
            override fun deleteStaging(stagingId: String): Boolean { failWriteDeleted.incrementAndGet(); return true }
        }
        val storageRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "02 Song.mp3",
            expectedBytes = 1024L,
            openSource = { ByteArrayInputStream(ByteArray(1024) { 1 }) },
            target = failingTarget,
            isCancelled = { false },
            isPlaybackActive = { false },
        )
        assertTrue("Local write IOException must return StorageError", storageRes is HopCopyOutcome.StorageError)
        assertEquals("Staging file must be deleted on local storage error", 1, failWriteDeleted.get())
    }

    @Test
    fun r05_blockedReadClosesImmediatelyOnCancelAndReportsCleanupStatus() = runBlocking {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val deletedIds = java.util.Collections.synchronizedList(ArrayList<String>())
        val target = object : HopVerifiedCopyEngine.TargetAdapter {
            override fun availableBytes(): Long = 512L * 1024L * 1024L
            override fun findExisting(fileName: String): String? = null
            override fun createStaging(stagingName: String): String = stagingName
            override fun openStagingOutput(stagingId: String): OutputStream = java.io.ByteArrayOutputStream()
            override fun renameStaging(stagingId: String, finalName: String): String = finalName
            override fun deleteStaging(stagingId: String): Boolean {
                deletedIds.add(stagingId)
                return true
            }
        }
        val blockingStream = object : java.io.InputStream() {
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                entered.countDown()
                try {
                    release.await(4, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    throw IOException("interrupted")
                }
                return -1
            }
            override fun close() {
                closed.countDown()
                release.countDown()
            }
        }
        var outcome: HopCopyOutcome? = null
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            outcome = HopVerifiedCopyEngine.copyVerified(
                safeFileName = "Blocked.flac",
                expectedBytes = 32L,
                openSource = { blockingStream },
                target = target,
                isCancelled = { !coroutineContext[kotlinx.coroutines.Job]!!.isActive },
                isPlaybackActive = { false },
            )
        }
        assertTrue("Worker must enter blocked read()", entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
        job.cancel()
        assertTrue("Blocked stream MUST close immediately (<300ms) on cancel", closed.await(300, java.util.concurrent.TimeUnit.MILLISECONDS))
        withTimeout(1_000L) { job.join() }
        assertEquals(HopCopyOutcome.Cancelled(cleanupSucceeded = true), outcome)
        assertEquals("Owned staging file must be deleted on cancel", 1, deletedIds.size)

        // Verify cleanup-failed distinction when deleteStaging returns false!
        val failCleanupTarget = object : HopVerifiedCopyEngine.TargetAdapter {
            override fun availableBytes(): Long = 512L * 1024L * 1024L
            override fun findExisting(fileName: String): String? = null
            override fun createStaging(stagingName: String): String = stagingName
            override fun openStagingOutput(stagingId: String): OutputStream = java.io.ByteArrayOutputStream()
            override fun renameStaging(stagingId: String, finalName: String): String = finalName
            override fun deleteStaging(stagingId: String): Boolean = false
        }
        val failCleanupRes = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "CleanupFail.flac",
            expectedBytes = 64L,
            openSource = { ByteArrayInputStream(ByteArray(64)) },
            target = failCleanupTarget,
            isCancelled = { true },
            isPlaybackActive = { false },
        )
        // Cancelled before staging creation has nothing to delete (cleanupSucceeded = true).
        assertEquals(HopCopyOutcome.Cancelled(cleanupSucceeded = true), failCleanupRes)
        var calls = 0
        val midCancelFail = HopVerifiedCopyEngine.copyVerified(
            safeFileName = "CleanupFailMid.flac",
            expectedBytes = 64L,
            openSource = { ByteArrayInputStream(ByteArray(64)) },
            target = failCleanupTarget,
            isCancelled = { calls++ >= 2 }, // cancels AFTER staging created and source opened!
            isPlaybackActive = { false },
        )
        assertEquals(HopCopyOutcome.Cancelled(cleanupSucceeded = false), midCancelFail)
    }

    @Test
    fun downloadJobGate_100ConcurrentReplaceAndCancelCycles_neverAllowStaleStatusClobber() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val gate = HopDownloadJobGate()
        val status = MutableStateFlow(HopDownloadStatus())
        val jobs = ArrayList<kotlinx.coroutines.Job>()
        val sawFalseSuccessAfterCancel = java.util.concurrent.atomic.AtomicBoolean(false)

        // Verify requestCancelAndUpdate -> finishCancelledIfCurrent honest ordering first!
        val cleanupLatch = java.util.concurrent.CountDownLatch(1)
        val cancelJob = gate.launchReplacing(scope) { ownerJob, _ ->
            gate.updateStatusIfCurrent(ownerJob, status) {
                HopDownloadStatus(active = true, currentTitle = "slow", message = "downloading")
            }
            try {
                delay(5_000L)
            } finally {
                cleanupLatch.await(2, java.util.concurrent.TimeUnit.SECONDS)
                gate.finishCancelledIfCurrent(
                    ownerJob,
                    status,
                    HopDownloadStatus(active = false, cancelling = false, message = "cleaned"),
                )
            }
        }
        delay(20L)
        gate.requestCancelAndUpdate(status) { it.copy(cancelling = true, message = "cancelling") }
        assertTrue("While cleanup is pending, status must remain active+cancelling, not claim cleaned", status.value.active && status.value.cancelling)
        assertEquals("cancelling", status.value.message)
        cleanupLatch.countDown()
        cancelJob.join()
        assertFalse(status.value.active)
        assertFalse(status.value.cancelling)
        assertEquals("cleaned", status.value.message)

        // Now stress 100 rapid replace/cancel cycles.
        repeat(100) { idx ->
            val job = gate.launchReplacing(scope) { ownerJob, _ ->
                gate.updateStatusIfCurrent(ownerJob, status) {
                    HopDownloadStatus(active = true, currentTitle = "batch-$idx", message = "running-$idx")
                }
                delay(2L)
                gate.updateStatusIfCurrent(ownerJob, status) {
                    HopDownloadStatus(active = false, currentTitle = "batch-$idx", message = "done-$idx")
                }
                gate.releaseIfCurrent(ownerJob)
            }
            jobs.add(job)
            if (idx % 7 == 0) {
                gate.cancelActiveAndUpdate(status) {
                    it.copy(active = false, message = "cancelled-$idx")
                }
            }
        }
        gate.cancelActiveAndUpdate(status) {
            it.copy(active = false, message = "final-cancel")
        }
        jobs.forEach { it.join() }
        if (status.value.message.startsWith("done-")) sawFalseSuccessAfterCancel.set(true)
        assertFalse("No stale done status may surface after final cancel", sawFalseSuccessAfterCancel.get())
        assertFalse("Status must never remain active after final cancel", status.value.active)
        assertEquals("Stale workers must never overwrite final cancel status", "final-cancel", status.value.message)
    }

    @Test
    fun discoverScoring_blocksSelfTitledAlbumAndShortTitleFalsePositives() {
        val selfTitledScore = HopCrate.scoreDiscoverCandidate(
            songEntry = "Asia — Heat of the Moment",
            title = "Only Time Will Tell",
            artist = "Asia",
            album = "Asia",
            fileName = "02 Only Time Will Tell.flac",
        )
        assertTrue(
            "Self-titled album 'Asia' must NOT reach match threshold (>=55) for unrelated song (got $selfTitledScore)",
            selfTitledScore < 55,
        )
        val shortTitleScore = HopCrate.scoreDiscoverCandidate(
            songEntry = "Queen — Another One Bites the Dust",
            title = "One",
            artist = "U2",
            album = "Achtung Baby",
            fileName = "01 One.mp3",
        )
        assertTrue(
            "Short track title 'One' must NOT reach match threshold (>=55) for unrelated song (got $shortTitleScore)",
            shortTitleScore < 55,
        )
        val blankArtistWrongTrack = HopCrate.scoreDiscoverCandidate(
            songEntry = "Queen — Bohemian Rhapsody",
            title = "Bohemian Rhapsody",
            artist = "",
            album = "Covers",
            fileName = "01 Track.mp3",
        )
        val verifiedArtistTrack = HopCrate.scoreDiscoverCandidate(
            songEntry = "Queen — Bohemian Rhapsody",
            title = "Bohemian Rhapsody",
            artist = "Queen",
            album = "A Night at the Opera",
            fileName = "11 Bohemian Rhapsody.flac",
        )
        assertTrue(
            "Verified artist+title match ($verifiedArtistTrack) must strictly outscore blank-artist track ($blankArtistWrongTrack)",
            verifiedArtistTrack >= 90 && verifiedArtistTrack > blankArtistWrongTrack + 20,
        )
        val realMatchScore = HopCrate.scoreDiscoverCandidate(
            songEntry = "Asia — Heat of the Moment",
            title = "Heat of the Moment",
            artist = "Asia",
            album = "Asia",
            fileName = "01 Heat of the Moment.flac",
        )
        assertTrue("Real exact song must match strongly (>=85, got $realMatchScore)", realMatchScore >= 85)
    }
}
