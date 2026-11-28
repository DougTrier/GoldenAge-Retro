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

package com.goldenageretro.bbs

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest

class RelayResumeStoreTest {
    private val bytes = ByteArray(2 * 1024 * 1024 + 123) { (it * 31 + it / 97).toByte() }
    private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
    private inline fun folder(block: (java.io.File, DirectoryFolder) -> Unit) {
        val root = Files.createTempDirectory("bbs-resume").toFile()
        try { block(root, DirectoryFolder(root)) } finally { root.deleteRecursively() }
    }
    private fun start(folder: DirectoryFolder, scope: String = "peer:upload:area", now: Long = 1000) =
        checkNotNull(RelayResumeStore.open(folder, scope, "large.bin", bytes.size.toLong(), sha(bytes)) { now })
    private fun write(store: RelayResumeStore, data: ByteArray) { store.output.write(data); store.wrote(data, data.size) }

    @Test fun aClosedCheckpointReopensAtItsExactNonzeroOffsetAndCompletesWithoutResendingThePrefix() = folder { root, f ->
        val n = 1024 * 1024 + 19
        val first = start(f); write(first, bytes.copyOfRange(0, n)); assertTrue(first.pause())
        val second = start(DirectoryFolder(root)); assertEquals(n.toLong(), second.offset)
        write(second, bytes.copyOfRange(n, bytes.size)); assertTrue(second.pause())
        assertArrayEquals(sha(bytes), FileInbox.hash(root.resolve(second.partial.name)))
        second.discard(); second.partial.delete()
    }
    @Test fun aCorruptedSavedPrefixIsNeverOpenedForAppend() = folder { root, f ->
        val first = start(f); write(first, bytes.copyOfRange(0, 65536)); assertTrue(first.pause())
        java.io.RandomAccessFile(root.resolve(first.partial.name), "rw").use { it.write(4) }
        val before = root.resolve(first.partial.name).readBytes()
        assertTrue(runCatching { start(f) }.isFailure)
        assertArrayEquals(before, root.resolve(first.partial.name).readBytes())
    }
    @Test fun uncheckpointedTailIsTruncatedRatherThanClaimedAsSaved() = folder { root, f ->
        val n = 1200000; val first = start(f); write(first, bytes.copyOfRange(0, n)); assertTrue(first.pause())
        root.resolve(first.partial.name).appendBytes(byteArrayOf(9, 8, 7))
        val second = start(f); assertEquals(n.toLong(), second.offset)
        assertEquals(n.toLong(), root.resolve(first.partial.name).length()); assertTrue(second.pause())
    }
    @Test fun anotherLiveWriterCannotAdoptTheCheckpoint() = folder { _, f ->
        val first = start(f); assertNull(RelayResumeStore.open(f, "peer:upload:area", "large.bin", bytes.size.toLong(), sha(bytes)) { 1000 })
        assertTrue(first.pause()); val second = start(f); assertTrue(second.pause())
    }
    @Test fun changedPeerAndAreaNeverAdoptAnotherTransfersBytes() = folder { _, f ->
        val first = start(f); write(first, bytes.copyOfRange(0, 1000)); assertTrue(first.pause())
        val otherPeer = start(f, "other:upload:area"); assertEquals(0L, otherPeer.offset); assertTrue(otherPeer.pause())
        val otherArea = start(f, "peer:upload:other"); assertEquals(0L, otherArea.offset); assertTrue(otherArea.pause())
    }
    @Test fun aChangedFullDigestNeverAdoptsTheOldPrefix() = folder { _, f ->
        val first = start(f); write(first, bytes.copyOfRange(0, 2000)); assertTrue(first.pause())
        val changed = bytes.copyOf().also { it[it.lastIndex] = 5 }
        val next = checkNotNull(RelayResumeStore.open(f, "peer:upload:area", "large.bin", changed.size.toLong(), sha(changed)) { 1000 })
        assertEquals(0L, next.offset); assertTrue(next.pause())
    }
    @Test fun anotherDirectoryNeverAdoptsTheOldCheckpoint() = folder { _, f -> folder { _, other ->
        val first = start(f); write(first, bytes.copyOfRange(0, 2000)); assertTrue(first.pause())
        val next = start(other); assertEquals(0L, next.offset); assertTrue(next.pause())
    } }
    @Test fun expiryDoesNotRenewWhenAnAttemptReopens() = folder { _, f ->
        val first = start(f); write(first, bytes.copyOfRange(0, 1000)); assertTrue(first.pause())
        val second = start(f, now = 1000 + FileInbox.STALE_MS - 1); assertTrue(second.pause())
        val fresh = start(f, now = 1000 + FileInbox.STALE_MS + 1)
        assertEquals(0L, fresh.offset); assertTrue(fresh.pause())
    }
    @Test fun malformedJournalIsRefusedWithoutDeletingItsPartialOrUserFiles() = folder { root, f ->
        val first = start(f); write(first, bytes.copyOfRange(0, 2000)); assertTrue(first.pause())
        val user = root.resolve("personal.bin").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        root.listFiles()!!.single { it.name.startsWith(".bbs-resume-") && !it.name.endsWith(".lock") }.writeBytes(byteArrayOf(0))
        assertTrue(runCatching { start(f) }.isFailure)
        assertEquals(2000L, root.resolve(first.partial.name).length()); assertArrayEquals(byteArrayOf(1, 2, 3), user.readBytes())
    }
    @Test fun copiedCheckpointInADifferentDirectoryIsNeverAdopted() = folder { root, f -> folder { dest, other ->
        val first = start(f); write(first, bytes.copyOfRange(0, 2000)); assertTrue(first.pause())
        root.listFiles()!!.filter { it.name != ".bbs-resume.lock" }.forEach { it.copyTo(dest.resolve(it.name)) }
        val next = start(other); assertEquals(0L, next.offset); assertTrue(next.pause())
    } }
    @Test fun checkpointCountAndLockArtifactsStayBounded() = folder { root, f ->
        repeat(8) { n -> val transfer = start(f, "peer:upload:area$n"); assertTrue(transfer.pause()) }
        assertTrue(runCatching { start(f, "peer:upload:ninth") }.isFailure)
        assertEquals(8, root.listFiles()!!.count { FileInbox.isPartial(it.name) })
        assertEquals(1, root.listFiles()!!.count { it.name.endsWith(".lock") })
        val next = start(f, "peer:upload:new", 1000 + FileInbox.STALE_MS + 1)
        assertEquals(0L, next.offset); assertTrue(next.pause())
        assertEquals(1, root.listFiles()!!.count { FileInbox.isPartial(it.name) })
    }

}
