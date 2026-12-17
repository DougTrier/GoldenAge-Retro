/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Positive and negative regression tests for TASK-015 (U-017 / GA-IND-012):
 * zero-sample muxer stop guard, partial-file deletion, and VoicePlayer IO/concurrency safety.
 */
class VoiceAudioLifecycleTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun startedMuxerWithSamplesStopsAndCommitsFile() {
        val file = temp.newFile("recording.ogg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val guard = VoiceMuxerGuard(file)
        guard.onStarted()
        guard.onSampleWritten()
        var stopCalled = 0
        val ok = guard.finish { stopCalled++ }
        assertTrue(ok)
        assertTrue(guard.committed)
        assertEquals(1, stopCalled)
        assertTrue(file.isFile)
    }

    @Test fun unstartedZeroSampleStopSkipsMuxerStopAndDeletesPartialFile() {
        val file = temp.newFile("empty-unstarted.ogg").apply { writeBytes(byteArrayOf(0)) }
        val guard = VoiceMuxerGuard(file)
        var stopCalled = 0
        val ok = guard.finish {
            stopCalled++
            throw IllegalStateException("MediaMuxer.stop() called before start()")
        }
        assertFalse(ok)
        assertFalse(guard.committed)
        assertEquals("unstarted muxer must never have stop() called", 0, stopCalled)
        assertFalse("partial recording file must be deleted", file.exists())
    }

    @Test fun startedMuxerWithZeroSamplesSwallowsStopIllegalStateAndDeletesFile() {
        val file = temp.newFile("empty-started.ogg").apply { writeBytes(byteArrayOf(0)) }
        val guard = VoiceMuxerGuard(file)
        guard.onStarted()
        val ok = guard.finish { throw IllegalStateException("Failed to stop the muxer") }
        assertFalse(ok)
        assertFalse(guard.committed)
        assertFalse("empty recording file must be deleted", file.exists())
    }

    @Test fun voicePlayerHandlesRejectedAudioAndConcurrentStopCleanly() {
        val missingDir = File(temp.root, "nonexistent-parent/cache")
        val player = VoicePlayer(missingDir)
        assertFalse(player.play(byteArrayOf(1, 2, 3)))
        assertEquals(0, player.started)
        assertFalse(player.isPlaying)

        val pool = Executors.newFixedThreadPool(4)
        val failed = AtomicBoolean(false)
        val done = CountDownLatch(4)
        try {
            repeat(4) {
                pool.execute {
                    try {
                        repeat(100) {
                            player.play(byteArrayOf(0x4F, 0x67, 0x67))
                            player.stop()
                            player.isPlaying
                        }
                    } catch (_: Throwable) {
                        failed.set(true)
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertFalse("concurrent play/stop must never throw", failed.get())
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * INV-5D-10: Independent VoicePlayer/VoiceRecorder instances allocate unique per-run staging files so overlapping
     * runs never overwrite or delete each other's file, and startup cleanup sweeps both legacy and per-run files.
     */
    @Test fun fd10_voiceStagingFilesAreUniquePerRunAndCleanedOnStartup() {
        val cacheDir = temp.newFolder("voice-cache")
        val playA = VoiceLeftovers.createRunFile(cacheDir, VoiceLeftovers.PLAYING_PREFIX)
        val playB = VoiceLeftovers.createRunFile(cacheDir, VoiceLeftovers.PLAYING_PREFIX)
        val recA = VoiceLeftovers.createRunFile(cacheDir, VoiceLeftovers.RECORDING_PREFIX)
        val recB = VoiceLeftovers.createRunFile(cacheDir, VoiceLeftovers.RECORDING_PREFIX)
        playA.writeBytes(byteArrayOf(1, 2))
        playB.writeBytes(byteArrayOf(3, 4))
        assertFalse("two voice players must never share one staging file", playA.absolutePath == playB.absolutePath)
        assertFalse("two voice recorders must never share one staging file", recA.absolutePath == recB.absolutePath)

        // Deleting player A's file never removes player B's staging file.
        assertTrue(playA.delete())
        assertTrue("player B staging file must survive player A cleanup", playB.isFile)

        // Startup discard sweeps legacy names and all per-run temp files.
        val legacyPlay = File(cacheDir, VoiceLeftovers.PLAYING).apply { writeBytes(byteArrayOf(9)) }
        val legacyRec = File(cacheDir, VoiceLeftovers.RECORDING).apply { writeBytes(byteArrayOf(8)) }
        assertTrue(VoiceLeftovers.discard(cacheDir))
        assertFalse(playB.exists())
        assertFalse(recA.exists())
        assertFalse(recB.exists())
        assertFalse(legacyPlay.exists())
        assertFalse(legacyRec.exists())
    }
}
