/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.VoiceLeftovers
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an ended process left mid-recording or mid-play is removed at the next start (IMPLEMENTATION-BASELINE-540;
 * INV-162, INV-323): exactly the recording and playing files, nothing else in the cache, and never a throw that could
 * turn a start into the safe-mode screen. The device proof is ProcessEndPhaseTest's phase two.
 */
class VoiceLeftoversTest {
    private fun cache(): File = Files.createTempDirectory("voice-leftovers").toFile()

    @Test fun aCutRecordingAndAPlayedCopyAreRemovedAndNothingElse() {
        val cache = cache()
        try {
            File(cache, VoiceLeftovers.RECORDING).writeBytes(ByteArray(4_096) { 7 })
            File(cache, VoiceLeftovers.PLAYING).writeBytes(ByteArray(2_048) { 9 })
            val other = File(cache, "bbs-fixture-kept").apply { mkdir() }
            File(other, VoiceLeftovers.RECORDING).writeBytes(ByteArray(16))
            val unrelated = File(cache, "voice-recording.ogg.keep").apply { writeText("kept") }
            assertTrue("both removed", VoiceLeftovers.discard(cache))
            assertFalse(File(cache, VoiceLeftovers.RECORDING).exists())
            assertFalse(File(cache, VoiceLeftovers.PLAYING).exists())
            assertTrue("another folder's file of the same name is not this cache's", File(other, VoiceLeftovers.RECORDING).exists())
            assertEquals("kept", unrelated.readText())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun nothingLeftIsAlreadyClean() {
        val cache = cache()
        try {
            assertTrue(VoiceLeftovers.discard(cache))
            assertTrue("a missing cache folder is clean too", VoiceLeftovers.discard(File(cache, "absent")))
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun whatCannotBeRemovedIsReportedNeverThrown() {
        val cache = cache()
        try {
            // A folder where the recording belongs cannot be deleted while it holds a file.
            File(cache, VoiceLeftovers.RECORDING).apply { mkdir(); File(this, "inside").writeText("x") }
            File(cache, VoiceLeftovers.PLAYING).writeBytes(ByteArray(8))
            assertFalse("not clean", VoiceLeftovers.discard(cache))
            assertFalse("the other file is still removed", File(cache, VoiceLeftovers.PLAYING).exists())
        } finally {
            cache.deleteRecursively()
        }
    }
}
