/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * INV-726 (IMP-24.05, CAP-17/18; baseline 1098): the game keeps priority over capture, and only the game's display is
 * recorded. Every thread capture and streaming start runs at Android's background priority, and the recording mirrors
 * the default display, where the game runs, never another. A JVM source check, as `AuditFixes1044Test`'s capture
 * threading check is; the Thor's recordings (baseline 778, one 1920x1080 screen of two) show the display half on a device.
 */
class CapturePriority1098Test {
    private val root: File? = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").exists() }

    private fun source(name: String): String =
        File(requireNotNull(root), "app/src/main/java/com/goldenageretro/launcher/capture/$name").readText()

    /** The bodies of the functions a capture or stream thread runs, each of which must lower its own priority first. */
    private fun threadBodies(text: String, functions: List<String>): Map<String, String> = functions.associateWith { name ->
        val start = text.indexOf("private fun $name(")
        check(start >= 0) { "no function $name" }
        text.substring(start, minOf(text.length, start + BODY_WINDOW))
    }

    @Test fun everyStreamThreadRunsBelowTheGame() {
        assumeTrue("no source tree on this machine", root != null)
        val publisher = source("RtmpPublisher.kt")
        val notLowered = threadBodies(publisher, listOf("run", "drainServer"))
            .filterValues { !it.contains("setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)") }.keys
        assertEquals("stream threads at the game's own priority", emptySet<String>(), notLowered)
    }

    @Test fun captureThreadsRunBelowTheGame() {
        assumeTrue("no source tree on this machine", root != null)
        val service = source("CaptureService.kt")
        assertTrue("the capture thread starts at background priority",
            "HandlerThread(\"goldenage-capture\", android.os.Process.THREAD_PRIORITY_BACKGROUND)" in service)
        assertTrue("the audio and muxer workers lower their own priority",
            Regex("setThreadPriority\\(android\\.os\\.Process\\.THREAD_PRIORITY_BACKGROUND\\)").findAll(service).count() >= 2)
    }

    @Test fun onlyTheGamesDisplayIsRecorded() {
        assumeTrue("no source tree on this machine", root != null)
        val service = source("CaptureService.kt")
        val displays = Regex("getDisplay\\(([^)]*)\\)").findAll(service).map { it.groupValues[1].trim() }.toSet()
        assertEquals("the recording mirrors the default display only", setOf("android.view.Display.DEFAULT_DISPLAY"), displays)
    }

    private companion object {
        /** Enough of a function's opening to see what its thread does first. */
        const val BODY_WINDOW = 400
    }

    /**
     * INV-762: once publishing starts, the server read has no time limit, set before the live reader starts. Found on the
     * Thor, 2026-11-03: YouTube is quiet while live, and the 15 s connecting timeout ended the stream as "Connection lost".
     */
    @Test fun aLiveStreamHasNoServerReadLimit() {
        assumeTrue("no source tree on this machine", root != null)
        val publisher = source("RtmpPublisher.kt")
        assertTrue("LIVE_READ_TIMEOUT_MS is 0", publisher.lines().any { it.trim() == "const val LIVE_READ_TIMEOUT_MS = 0" })
        val connect = publisher.substringAfter("private fun connect(").substringBefore("private fun handshake(")
        val lifted = connect.indexOf("readTimeout(LIVE_READ_TIMEOUT_MS)")
        assertTrue("the live read limit is lifted in connect", lifted >= 0)
        assertTrue("after the publish answer", lifted > connect.indexOf("awaitStatus(input)"))
        assertTrue("before the live reader starts", lifted < connect.indexOf("drainServer(input)"))
    }

    /**
     * INV-764: with game sound off or refused, a stream still carries a sound track, of silence, and it never reaches a
     * recording. Found on the Thor, 2026-11-03: YouTube said "No data" for a stream with no sound track.
     */
    @Test fun aStreamWithoutGameSoundCarriesASilentTrackThatNeverReachesARecording() {
        assumeTrue("no source tree on this machine", root != null)
        val service = source("CaptureService.kt")
        val prepare = service.substringAfter("private fun prepare(").substringBefore("private fun startAudio(")
        assertTrue("silence starts when there is no game sound and there are streams",
            prepare.contains("if (!expectAudio && publishers.isNotEmpty()) startSilence()"))
        assertTrue("after game sound was tried", prepare.indexOf("startSilence()") > prepare.indexOf("if (expectAudio) startAudio()"))
        val addTrack = service.substringAfter("private fun addTrack(").substringBefore("private fun startJournalIfReady(")
        val early = addTrack.indexOf("if (!video && silent) return")
        assertTrue("the silent track stops before the recording's tracks", early in 0 until addTrack.indexOf("audioFormat = format"))
        assertTrue("its packets skip the recording", service.contains("if (!(silent && !video) && !recordPacket("))
    }

    /**
     * INV-765: a stream gets a steady picture: the last frame repeated at the chosen rate, a key frame at least every two
     * seconds, and a constant bitrate where the encoder offers it. Found on the Thor, 2026-11-03: a still screen streamed at
     * 204 Kbps with key frames nine seconds apart, and YouTube stalled.
     */
    @Test fun aStreamGetsASteadyPictureOnAStillScreen() {
        assumeTrue("no source tree on this machine", root != null)
        val prepare = source("CaptureService.kt").substringAfter("private fun prepare(").substringBefore("private fun startAudio(")
        assertTrue("frames repeat", prepare.contains("if (publishers.isNotEmpty()) setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps)"))
        assertTrue("key frames are asked for", prepare.contains("putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)") &&
            prepare.contains("handler.postDelayed(this, KEY_FRAME_MS)"))
        assertTrue("a constant bitrate where offered", prepare.contains("isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)"))
        assertTrue("before the encoder is configured",
            prepare.indexOf("BITRATE_MODE_CBR)") < prepare.indexOf("encoder.configure(format"))
    }
}
