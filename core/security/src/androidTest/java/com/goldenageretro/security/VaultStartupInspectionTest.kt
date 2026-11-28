/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

/** Real bounded metadata acquisition; tests never treat unexamined payloads as valid journals. */
class VaultStartupInspectionTest {
    @Test fun payloadSizeNamesAndAccessDoNotBecomeStartupTraversal() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val root = root(f, 1)
            VaultArchiveFixture.write(File(root, "journal.anchor"), anchor())
            val database = File(root, "journal.db")
            RandomAccessFile(database, "rw").use { it.setLength(64L * 1024 * 1024) }
            Os.chmod(database.path, 0)
            val records = File(root, "records")
            VaultArchiveFixture.mkdir(records)
            VaultArchiveFixture.write(File(records, "not-an-envelope"), byteArrayOf(3, 5, 7))
            Os.chmod(records.path, 0)
            try {
                val observed = observe(f.context)
                assertEquals(UUID(0, 101), observed.roots.single().identity.vault)
                assertTrue(VaultLayoutInspection.inspect(f.context) is VaultFileResult.Failure)
                assertEquals(64L * 1024 * 1024, database.length())
                assertNull(VaultStartupSelection.inspect(observed))
            } finally { Os.chmod(database.path, 384); Os.chmod(records.path, 448) }
            assertArrayEquals(byteArrayOf(3, 5, 7), File(records, "not-an-envelope").readBytes())
        }
    }

    @Test fun allBoundedSlotsAndFourOrderedRootsAreCapturedExactly() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val legacy = File(f.container.parentFile, "v1")
            VaultArchiveFixture.mkdir(legacy)
            for (n in 1L..3L) VaultArchiveFixture.write(File(root(f, n), "journal.anchor"), anchor(n + 100))
            for (slot in VaultControlSlot.entries) f.source(slot, byteArrayOf(slot.ordinal.toByte()))
            val found = observe(f.context)
            assertEquals(listOf(null, UUID(0, 1), UUID(0, 2), UUID(0, 3)), found.roots.map { it.identity.root })
            assertEquals(9, found.controls.size)
            for (slot in VaultControlSlot.entries) {
                assertArrayEquals(byteArrayOf(slot.ordinal.toByte()), found.controls.getValue(slot).file!!.copyBytes())
            }
            assertTrue(found.sameEvidence(observe(f.context)))
            assertEquals("VaultStartupSnapshot", found.toString())
            assertEquals("VaultStartupRoot", found.roots.first().toString())
        }
    }

    @Test fun excessRootsBytesAndUnknownNamesRefuseWithoutPartialEvidence() = runBlocking<Unit> {
        for (scenario in 0..5) VaultArchiveFixture().use { f ->
            when (scenario) {
                0 -> for (n in 1L..5L) root(f, n)
                1 -> VaultArchiveFixture.write(File(f.container, "unknown"), byteArrayOf(1))
                2 -> f.source(VaultControlSlot.Selected, ByteArray(513))
                3 -> VaultArchiveFixture.write(File(root(f, 1), "journal.anchor"), ByteArray(513))
                4 -> {
                    val stage = f.source(VaultControlSlot.SelectedPending, null)
                    VaultArchiveFixture.write(File(stage, "other"), byteArrayOf(1))
                }
                5 -> root(f, 0)
            }
            val expected = if (scenario in listOf(0, 2, 3)) VaultFileFailure.BudgetExceeded
                else VaultFileFailure.CorruptOrUnsafe
            failure(expected, VaultStartupInspection.inspect(f.context))
        }
    }

    @Test fun absentMalformedAndZeroAnchorsNeverManufactureIdentity() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val root = root(f, 1)
            assertNull(observe(f.context).roots.single().anchor)
            for (bytes in listOf(byteArrayOf(), ByteArray(21), anchor(0), anchor().also { it[4] = 2 })) {
                VaultArchiveFixture.write(File(root, "journal.anchor"), bytes)
                val observed = observe(f.context).roots.single()
                assertNull(observed.identity.vault)
                assertArrayEquals(bytes, observed.anchor!!.copyBytes())
            }
        }
    }

    @Test fun symlinksHardlinksAndUnsafeModesNeverBecomeAbsence() = runBlocking<Unit> {
        for (scenario in 0..3) VaultArchiveFixture().use { f ->
            val source = File(f.sandbox, "link-source")
            VaultArchiveFixture.write(source, anchor())
            val root = root(f, 1)
            val anchor = File(root, "journal.anchor")
            var hardlinkAvailable = true
            when (scenario) {
                0 -> Os.symlink(source.path, anchor.path)
                1 -> try { Os.link(source.path, anchor.path) } catch (error: android.system.ErrnoException) {
                    assertTrue(error.errno in listOf(android.system.OsConstants.EACCES, android.system.OsConstants.EPERM))
                    hardlinkAvailable = false
                    val status = android.os.Bundle().apply {
                        putString("stream", "\nSTARTUP_HARDLINK_FIXTURE_UNAVAILABLE OS_DENIED; reader hardlink rejection NOT_RUN\n")
                    }
                    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(0, status)
                }
                2 -> { VaultArchiveFixture.write(anchor, anchor()); Os.chmod(anchor.path, 420) }
                3 -> { assertTrue(root.delete()); Os.symlink(f.sandbox.path, root.path) }
            }
            if (hardlinkAvailable) failure(VaultFileFailure.CorruptOrUnsafe, VaultStartupInspection.inspect(f.context))
            else { assertFalse(anchor.exists()); assertNull(observe(f.context).roots.single().anchor) }
            assertArrayEquals(anchor(), source.readBytes())
        }
    }

    @Test fun changedAnchorAndSameByteControlInodeBetweenCapturesRefuse() = runBlocking<Unit> {
        for (changeAnchor in listOf(false, true)) VaultArchiveFixture().use { f ->
            val root = root(f, 1)
            val anchor = File(root, "journal.anchor")
            VaultArchiveFixture.write(anchor, anchor())
            val control = f.source(VaultControlSlot.Selected, byteArrayOf(1, 2, 3))
            var acquisitions = 0
            val context = object : ContextWrapper(f.context) {
                override fun getNoBackupFilesDir(): File {
                    if (++acquisitions == 2) {
                        if (changeAnchor) VaultArchiveFixture.write(anchor, anchor(102)) else {
                            Os.rename(control.path, File(f.sandbox, "held-control").path)
                            VaultArchiveFixture.write(control, byteArrayOf(1, 2, 3))
                        }
                    }
                    return f.sandbox
                }
            }
            failure(VaultFileFailure.Conflict, VaultStartupInspection.inspect(context))
            assertEquals(2, acquisitions)
            assertTrue(observe(f.context).roots.single().identity.vault != null)
        }
    }

    @Test fun cancellationAndReadFailureNeverYieldSuccessOrMutateControls() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val file = f.source(VaultControlSlot.Selected, byteArrayOf(1, 2, 3))
            VaultObservationProbe.callback = { throw IOException("synthetic-read") }
            failure(VaultFileFailure.TemporarilyUnavailable, VaultStartupInspection.inspect(f.context))
            val job = Job()
            VaultObservationProbe.callback = { job.cancel() }
            var cancelled = false
            try { withContext(job) { VaultStartupInspection.inspect(f.context) } }
            catch (_: CancellationException) { cancelled = true }
            finally { VaultObservationProbe.callback = null; job.cancel() }
            assertTrue(cancelled)
            assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
            assertTrue(observe(f.context).controls.containsKey(VaultControlSlot.Selected))
        }
    }

    @Test fun descriptorPositiveControlAndRepeatedSuccessFailureCloseOwnedHandles() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val control = f.source(VaultControlSlot.Selected, byteArrayOf(1))
            val prefix = f.sandbox.canonicalPath + "/"
            fun count() = File("/proc/self/fd").listFiles()!!.count {
                try { Os.readlink(it.path).startsWith(prefix) } catch (_: android.system.ErrnoException) { false }
            }
            val before = count()
            control.inputStream().use { assertEquals(before + 1, count()) }
            repeat(40) {
                observe(f.context)
                VaultObservationProbe.callback = { throw IOException("synthetic-read") }
                try { failure(VaultFileFailure.TemporarilyUnavailable, VaultStartupInspection.inspect(f.context)) }
                finally { VaultObservationProbe.callback = null }
                assertEquals(before, count())
            }
        }
    }

    private suspend fun observe(context: Context) = when (val result = VaultStartupInspection.inspect(context)) {
        is VaultFileResult.Success -> result.value
        is VaultFileResult.Failure -> error("Startup observation failed: ${result.reason}")
    }
    private fun failure(expected: VaultFileFailure, result: VaultFileResult<*>) {
        assertTrue(result is VaultFileResult.Failure)
        assertEquals(expected, (result as VaultFileResult.Failure).reason)
    }
    private fun root(f: VaultArchiveFixture, id: Long) = File(f.container, UUID(0, id).toString()).also {
        VaultArchiveFixture.mkdir(it)
    }
    private fun anchor(id: Long = 101) = ByteBuffer.allocate(21).putInt(0x47525649).put(1)
        .putLong(0).putLong(id).array()
}
