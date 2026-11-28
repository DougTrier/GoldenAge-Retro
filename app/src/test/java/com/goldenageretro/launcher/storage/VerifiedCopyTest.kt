/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * INV-601 by behaviour: a game copy is flushed, put on storage and closed before it is read back, so the hash the copy
 * is kept on is what the device holds. Real files in a temporary folder; every step is recorded in the order it
 * happens.
 */
class VerifiedCopyTest {
    private val folder: File = Files.createTempDirectory("verified-copy").toFile()
    private val source = File(folder, "game.iso").apply { writeBytes(ByteArray(10_000) { (it % 251).toByte() }) }
    private val part = File(folder, "game.iso.part")
    private val steps = mutableListOf<String>()

    private fun io(readBackFrom: File = part) = object : GameCopies.CopyIo {
        override fun source() = FileInputStream(source).also { steps += "open source" }
        override fun part(): GameCopies.CopyTarget {
            val out = FileOutputStream(part)
            steps += "open part"
            return GameCopies.CopyTarget(out, { out.fd.sync(); steps += "sync" },
                { out.close(); steps += "close part" })
        }
        override fun readBack() = FileInputStream(readBackFrom).also { steps += "read back" }
    }

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun theCopyIsOnStorageAndClosedBeforeItIsReadBack() {
        val hash = GameCopies.verifiedCopy(io(), source.length(), 4096, { }, { }, verifying = { steps += "verifying" })
        assertNotNull(hash)
        assertEquals(listOf("open source", "open part", "sync", "close part", "verifying", "read back"), steps)
    }

    @Test fun aReadBackThatDiffersFromWhatWasWrittenIsNoCopy() {
        val other = File(folder, "other.iso").apply { writeBytes(source.readBytes().also { it[5_000] = 0x7f }) }
        assertNull(GameCopies.verifiedCopy(io(other), source.length(), 4096, { }, { }))
    }

    @Test fun aSourceThatSendsMoreThanItsSizeIsNoCopy() {
        assertNull(GameCopies.verifiedCopy(io(), source.length() - 1, 4096, { }, { }))
        assertEquals("the read-back never starts", false, "read back" in steps)
    }

    /**
     * Codex release re-audit 8: before Play sends a kept copy its bytes are read whole and their SHA-256 compared with
     * the one recorded: exactly the recorded size, no more and no fewer bytes, within the time allowed.
     */
    @Test fun aKeptCopyIsHashedWholeWithinItsSizeAndTime() {
        val bytes = ByteArray(3_000_000) { (it * 7).toByte() }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        fun hash(data: ByteArray, size: Long = bytes.size.toLong(), until: Long = Long.MAX_VALUE,
            now: () -> Long = { 0L }) =
            GameCopies.hashWithin(java.io.ByteArrayInputStream(data), size, until, now)
        assertEquals("the same bytes", expected, hash(bytes))
        assertNotNull(hash(bytes))
        assertEquals("one byte different is another hash", false,
            hash(bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex] + 1).toByte() }) == expected)
        assertNull("a byte more than recorded", hash(bytes + 1))
        assertNull("a byte fewer than recorded", hash(bytes.copyOf(bytes.size - 1)))
        var clock = 0L
        assertNull("still reading when the time is up", hash(bytes, until = 0L) { clock++ })
        // Codex release re-audit 9: a read that reaches the end of the file only after the deadline is not proven.
        var reads = 0
        assertNull("the end of the file reached late", hash(bytes, until = 10L) { if (reads++ < 3) 0L else 11L })
    }
}
