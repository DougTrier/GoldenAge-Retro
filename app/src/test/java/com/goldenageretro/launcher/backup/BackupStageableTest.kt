/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Codex release re-audit 17, finding 17-01: a backup is written only when this device's own reader opens it again.
 * The writer's check and the reader's staging are run on the same entries on both sides of each limit (the bytes the
 * reader holds, one entry's bytes, and the number of entries), and must always agree.
 */
class BackupStageableTest {
    private fun zip(entries: List<Pair<String, Int>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for ((name, size) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(ByteArray(size) { (it * 31 + name.length).toByte() })
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun readerRefuses(entries: List<Pair<String, Int>>, limit: Long): Boolean =
        Backups.stage(ByteArrayInputStream(zip(entries)), limit).second == BackupRefusal.TooLarge

    private fun writerRefuses(entries: List<Pair<String, Int>>, limit: Long): Boolean = try {
        Backups.checkStageable(entries.map { (name, size) -> name to size.toLong() }, limit)
        false
    } catch (_: Backups.TooLarge) {
        true
    }

    @Test fun whatTheWriterRefusesIsWhatTheReaderRefusesAtTheByteLimits() {
        val limit = 4_096L
        val cases = listOf(
            listOf("a" to 4_000),
            listOf("a" to 4_094),
            listOf("a" to 4_095),
            listOf("a" to 2_000, "b" to 2_000),
            listOf("a" to 2_000, "b" to 2_092),
            listOf("a" to 2_000, "b" to 2_093),
            listOf("pictures/one" to 1_000, "pictures/two" to 3_000),
            listOf("pictures/one" to 1_000, "pictures/two" to 3_100),
        )
        var refused = 0
        for (entries in cases) {
            val reader = readerRefuses(entries, limit)
            assertEquals("$entries", reader, writerRefuses(entries, limit))
            if (reader) refused++
        }
        assertTrue("both sides of the limit are exercised", refused in 1 until cases.size)
    }

    /** 18-01: what a capture holds is counted before each read, and a picture already held gives its count back. */
    @Test fun aCaptureStopsBeforeItHoldsMoreThanTheReaderOpens() {
        val budget = Backups.CaptureBudget(1_000)
        budget.reserve(600)
        budget.release(600)
        budget.reserve(900)
        try {
            budget.reserve(101)
            throw AssertionError("past the limit is refused before it is read")
        } catch (_: Backups.TooLarge) {
            // Refused, as it should be.
        }
        budget.reserve(100)
    }

    @Test fun tenThousandEntriesOpenAndOneMoreIsNeverWritten() {
        val limit = 64L * 1024 * 1024
        val most = (0 until 10_000).map { "pictures/$it" to 0 }
        assertFalse(readerRefuses(most, limit))
        assertFalse(writerRefuses(most, limit))
        val oneMore = most + ("pictures/extra" to 0)
        assertTrue(readerRefuses(oneMore, limit))
        assertTrue(writerRefuses(oneMore, limit))
    }
}
