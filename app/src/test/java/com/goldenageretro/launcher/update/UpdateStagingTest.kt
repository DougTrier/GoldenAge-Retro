/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * IMPLEMENTATION-BASELINE-495: a download is kept only when it is exactly the published size, and nothing partial,
 * truncated or oversized survives to become an install candidate (INV-138; TUF "endless data"). The bytes are pushed
 * in as the shared client streams them; what the network side does with a broken or endless stream is
 * `UpdateDownloaderWireTest`'s.
 */
class UpdateStagingTest {
    @get:Rule val temporary = TemporaryFolder()
    private val bytes = ByteArray(200_000) { (it % 251).toByte() }

    private fun directory(): File = File(temporary.root, "update")

    private fun leftovers() = directory().listFiles()?.map { it.name }.orEmpty()

    private fun writer(expected: Long = bytes.size.toLong(), progress: (Long) -> Unit = {}): StagingWriter =
        (UpdateStaging.open(expected, ReleaseFeed.MAX_APK_BYTES, directory(), progress) as Opened.Writing).writer

    /** Pushes [data] in network-sized pieces, as the client does; false once the writer stopped it. */
    private fun push(writer: StagingWriter, data: ByteArray): Boolean {
        var at = 0
        while (at < data.size) {
            val count = minOf(PIECE, data.size - at)
            try {
                writer.write(data.copyOfRange(at, at + count), count)
            } catch (_: StagingStoppedException) {
                return false
            }
            at += count
        }
        return true
    }

    @Test fun anExactDownloadIsStagedWithItsDigest() {
        var heard = 0L
        val staged = writer { heard = it }.use { assertTrue(push(it, bytes)); it.finish() } as Staging.Staged
        assertArrayEquals(bytes, staged.file.readBytes())
        assertEquals(UpdateAdmission.hex(MessageDigest.getInstance("SHA-256").digest(bytes)), staged.apk.sha256)
        assertEquals(bytes.size.toLong(), staged.apk.bytes)
        assertEquals(bytes.size.toLong(), heard)
        assertEquals(listOf(UpdateStaging.CANDIDATE), leftovers())
    }

    @Test fun aTruncatedDownloadLeavesNothing() {
        val result = writer().use { push(it, bytes.copyOf(bytes.size - 1)); it.finish() }
        assertEquals(Staging.Failed(StagingFailure.INCOMPLETE), result)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aLongerDownloadIsRefusedAndItsExtraPieceIsNeverWritten() {
        writer().use { writer ->
            assertFalse(push(writer, bytes + ByteArray(100_000)))
            assertEquals(StagingFailure.TOO_LARGE, writer.failure)
            assertTrue("the refused piece was not kept: ${writer.received}", writer.received <= bytes.size)
            assertEquals(Staging.Failed(StagingFailure.TOO_LARGE), writer.finish())
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun oneByteTooManyIsEnoughToRefuseAndNothingIsTakenAfter() {
        writer().use { writer ->
            assertTrue(push(writer, bytes))
            assertFalse(push(writer, byteArrayOf(1)))
            assertEquals(StagingFailure.TOO_LARGE, writer.failure)
            assertFalse("a stopped writer takes nothing more", push(writer, byteArrayOf(2)))
            assertEquals(bytes.size.toLong(), writer.received)
            assertEquals(Staging.Failed(StagingFailure.TOO_LARGE), writer.finish())
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aSizeOverTheCapIsRefusedBeforeAnythingIsWritten() {
        assertEquals(Opened.Failed(StagingFailure.TOO_LARGE),
            UpdateStaging.open(ReleaseFeed.MAX_APK_BYTES + 1, ReleaseFeed.MAX_APK_BYTES, directory()))
        assertEquals(Opened.Failed(StagingFailure.TOO_LARGE), UpdateStaging.open(0, ReleaseFeed.MAX_APK_BYTES, directory()))
        assertFalse("not even the directory", directory().exists())
    }

    @Test fun storageThatCannotBeWrittenIsRefusedBeforeAnyByte() {
        directory().writeBytes(ByteArray(1)) // A file where the directory should be.
        assertEquals(Opened.Failed(StagingFailure.STORAGE), UpdateStaging.open(10, ReleaseFeed.MAX_APK_BYTES, directory()))
    }

    @Test fun anAbandonedDownloadLeavesNothing() {
        writer().use { assertTrue(push(it, bytes.copyOf(70_000))) }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test fun aNewDownloadRemovesAnEarlierSessionsFiles() {
        directory().mkdirs()
        File(directory(), "candidate.apk.partial").writeBytes(ByteArray(10))
        File(directory(), UpdateStaging.CANDIDATE).writeBytes(ByteArray(10))
        writer().use { push(it, bytes.copyOf(10)) }
        assertEquals(emptyList<String>(), leftovers())
        File(directory(), "stale").writeBytes(ByteArray(1))
        assertTrue(UpdateStaging.clear(directory()))
        assertEquals(emptyList<String>(), leftovers())
    }

    private companion object {
        const val PIECE = 16 * 1024
    }
}
