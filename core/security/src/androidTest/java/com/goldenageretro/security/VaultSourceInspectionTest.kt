/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.ContextWrapper
import android.system.Os
import android.system.OsConstants
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Synthetic read-only recovery observations; no journal/key opening or fixture ownership inference. */
class VaultSourceInspectionTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var sandbox: File
    private lateinit var root: File
    private lateinit var outside: File
    private val context = object : ContextWrapper(real) {
        override fun getNoBackupFilesDir() = sandbox
    }

    @Before fun setup() {
        sandbox = File(real.noBackupFilesDir, "vault-source-test-${UUID.randomUUID()}")
        mkdir(sandbox)
        val parent = File(sandbox, "credential-vault"); mkdir(parent)
        root = File(parent, "v1"); mkdir(root)
        outside = File(sandbox, "outside"); mkdir(outside)
        write(File(outside, "marker"), byteArrayOf(3, 1, 4))
    }

    @After fun cleanup() {
        VaultObservationProbe.callback = null
        assertArrayEquals(byteArrayOf(3, 1, 4), File(outside, "marker").readBytes())
        check(sandbox.canonicalFile.parentFile == real.noBackupFilesDir.canonicalFile)
        Files.walkFileTree(sandbox.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                Os.chmod(dir.toString(), 448); return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
                if (error != null) throw error
                Files.delete(dir); return FileVisitResult.CONTINUE
            }
        })
    }

    @Test fun emptyMissingAndPartialDirectoriesRemainDistinctAndUnmodified() = runBlocking<Unit> {
        val empty = observe()
        assertEquals(0, root.list()!!.size)
        mkdir(File(root, "records"))
        val records = observe()
        assertNotEquals(empty.manifest, records.manifest)
        val bundle = bundle()
        val partial = observe()
        assertNotEquals(records.manifest, partial.manifest)
        write(File(bundle, "envelope.bin"), byteArrayOf())
        val file = observe()
        assertNotEquals(partial.manifest, file.manifest)
        assertEquals(file.manifest, observe().manifest)
        assertEquals(1, file.bundles)
        assertEquals(0L, file.cipherBytes)
        assertFalse(File(root, "journal.anchor").exists())
    }

    @Test fun missingRootIsFailureAndNeverRecreated() = runBlocking<Unit> {
        Files.delete(root.toPath())
        failure(VaultFileFailure.Missing)
        assertFalse(root.exists())
    }

    @Test fun allKnownSidecarsAndMalformedAnchorAreBoundWithoutOpeningDatabase() = runBlocking<Unit> {
        for (name in listOf("journal.db", "journal.db-wal", "journal.db-shm", "journal.db-journal", "journal.db.lck")) {
            write(File(root, name), byteArrayOf(9, 2, 6))
        }
        write(File(root, "journal.anchor"), byteArrayOf(0, 0))
        val first = observe()
        assertEquals(15L, first.journalBytes)
        assertEquals(2L, first.anchorBytes)
        assertEquals(first.manifest, observe().manifest)
        assertEquals("VaultSourceObservation", first.toString())
        assertArrayEquals(byteArrayOf(9, 2, 6), File(root, "journal.db").readBytes())
        write(File(root, "journal.db-shm"), byteArrayOf(9, 2, 7))
        assertNotEquals(first.manifest, observe().manifest)
    }

    @Test fun generatedRootRouteNeverFallsBackToLegacy() = runBlocking<Unit> {
        val id = UUID.randomUUID()
        val v2 = File(root.parentFile, "v2"); mkdir(v2)
        val generated = File(v2, "$id"); mkdir(generated)
        write(File(root, "journal.db"), byteArrayOf(1))
        assertEquals(0L, success(VaultSourceInspection.inspect(context, id)).journalBytes)
        assertEquals(VaultFileFailure.Missing,
            (VaultSourceInspection.inspect(context, UUID.randomUUID()) as VaultFileResult.Failure).reason)
        assertEquals(VaultFileFailure.InvalidInput,
            (VaultSourceInspection.inspect(context, UUID(0, 0)) as VaultFileResult.Failure).reason)
    }

    @Test fun deviceProtectedContextRefusesBeforeTraversal() = runBlocking<Unit> {
        val protected = object : ContextWrapper(context) { override fun isDeviceProtectedStorage() = true }
        assertEquals(VaultFileFailure.InvalidInput,
            (VaultSourceInspection.inspect(protected) as VaultFileResult.Failure).reason)
    }

    @Test fun unknownRootEntryIsPreservedAndRefused() = runBlocking<Unit> {
        val unexpected = File(root, "unknown"); write(unexpected, byteArrayOf(6))
        failure(VaultFileFailure.CorruptOrUnsafe)
        assertArrayEquals(byteArrayOf(6), unexpected.readBytes())
    }

    @Test fun invalidBundleNamesNeverBecomePaths() = runBlocking<Unit> {
        val records = File(root, "records"); mkdir(records)
        for (name in listOf("not-a-uuid.pending", "00000000-0000-0000-0000-000000000000.record", "UPPER.record")) {
            val invalid = File(records, name); mkdir(invalid)
            failure(VaultFileFailure.CorruptOrUnsafe)
            Files.delete(invalid.toPath())
        }
    }

    @Test fun unexpectedBundleChildRefusesWithoutDeletion() = runBlocking<Unit> {
        val bundle = bundle(); write(File(bundle, "unknown.bin"), byteArrayOf(2))
        failure(VaultFileFailure.CorruptOrUnsafe)
        assertTrue(File(bundle, "unknown.bin").exists())
    }

    @Test fun symlinksAtFileBundleRecordsAndRootAreNotFollowed() = runBlocking<Unit> {
        for (name in listOf("journal.db", "records")) {
            val link = File(root, name); Os.symlink(outside.path, link.path)
            failure(VaultFileFailure.CorruptOrUnsafe); Files.delete(link.toPath())
        }
        mkdir(File(root, "records"))
        val link = File(root, "records/${UUID.randomUUID()}.pending")
        Os.symlink(outside.path, link.path)
        failure(VaultFileFailure.CorruptOrUnsafe); Files.delete(link.toPath())
        val retained = File(root.parentFile, "retained")
        Os.rename(root.path, retained.path); Os.symlink(outside.path, root.path)
        failure(VaultFileFailure.CorruptOrUnsafe)
    }

    @Test fun fifoAndWrongDirectoryShapeRefuseWithoutBlocking() = runBlocking<Unit> {
        val path = File(root, "journal.db")
        Os.mkfifo(path.path, 384)
        failure(VaultFileFailure.CorruptOrUnsafe); Files.delete(path.toPath())
        mkdir(path)
        failure(VaultFileFailure.CorruptOrUnsafe)
    }

    @Test fun unsafeFileAndDirectoryPermissionsRefuse() = runBlocking<Unit> {
        val file = File(root, "journal.db"); write(file, byteArrayOf(1))
        Os.chmod(file.path, 420)
        failure(VaultFileFailure.CorruptOrUnsafe)
        Os.chmod(file.path, 384)
        Os.chmod(root.path, 493)
        try { failure(VaultFileFailure.CorruptOrUnsafe) } finally { Os.chmod(root.path, 448) }
    }

    @Test fun deniedFileReadIsUnavailableNotEmpty() = runBlocking<Unit> {
        val file = File(root, "journal.db"); write(file, byteArrayOf(1)); Os.chmod(file.path, 0)
        try { failure(VaultFileFailure.TemporarilyUnavailable) } finally { Os.chmod(file.path, 384) }
    }

    @Test fun journalAggregateAndExactByteCeiling() = runBlocking<Unit> {
        val db = File(root, "journal.db"); size(db, VaultSourceInspection.MAX_JOURNAL_BYTES)
        assertEquals(VaultSourceInspection.MAX_JOURNAL_BYTES, observe().journalBytes)
        write(File(root, "journal.db-wal"), byteArrayOf(1))
        failure(VaultFileFailure.BudgetExceeded)
        assertEquals(VaultSourceInspection.MAX_JOURNAL_BYTES, db.length())
    }

    @Test fun anchorAndEnvelopeLimitsRefuseBeforeOversizedReads() = runBlocking<Unit> {
        val anchor = File(root, "journal.anchor"); size(anchor, 512)
        assertEquals(512L, observe().anchorBytes)
        size(anchor, 513); failure(VaultFileFailure.BudgetExceeded); Files.delete(anchor.toPath())
        val file = File(bundle(), "envelope.bin"); size(file, 65558)
        assertEquals(65558L, observe().cipherBytes)
        size(file, 65559); failure(VaultFileFailure.BudgetExceeded)
    }

    @Test fun bundleCountCeilingIsCompleteOrRefused() = runBlocking<Unit> {
        val records = File(root, "records"); mkdir(records)
        repeat(VaultSourceInspection.MAX_BUNDLES) { mkdir(File(records, "${UUID(0, it + 1L)}.pending")) }
        assertEquals(VaultSourceInspection.MAX_BUNDLES, observe().bundles)
        mkdir(File(records, "${UUID(0, 1000)}.pending"))
        failure(VaultFileFailure.BudgetExceeded)
        assertEquals(705, records.list()!!.size)
    }

    @Test fun aggregateCipherBytesIncludeEveryPendingAndFinalBundle() = runBlocking<Unit> {
        repeat(384) { index ->
            val folder = bundle()
            size(File(folder, "envelope.bin"), 65536)
            if (index % 2 == 0) Os.rename(folder.path, folder.path.replace(".pending", ".record"))
        }
        val full = observe()
        assertEquals(VaultSourceInspection.MAX_CIPHER_BYTES, full.cipherBytes)
        assertEquals(384, full.bundles)
        val extra = File(bundle(), "envelope.bin"); write(extra, byteArrayOf(1))
        failure(VaultFileFailure.BudgetExceeded)
        assertEquals(1L, extra.length())
    }

    @Test fun completeRealJournalAndCiphertextAreObservedAfterOwnerCloses() = runBlocking<Unit> {
        VaultJournalFixture().use { fixture ->
            VaultJournalFixture.success(fixture.open())
            fixture.request().use { request -> VaultJournalFixture.success(fixture.stage(request)) }
            fixture.closeOwner()
            // Normal opening produces a generation layout now, so the source to inspect is the
            // selected root rather than the fixed legacy one.
            val selected = VaultStartupSelection.inspect(
                (VaultStartupInspection.inspect(fixture.context) as VaultFileResult.Success).value)
            val root = requireNotNull(requireNotNull(selected).root?.root)
            val before = success(VaultSourceInspection.inspect(fixture.context, root))
            assertTrue(before.journalBytes > 0)
            assertTrue(before.cipherBytes > 0)
            assertEquals(21L, before.anchorBytes)
            assertEquals(1, before.bundles)
            assertEquals(before.manifest, success(VaultSourceInspection.inspect(fixture.context, root)).manifest)
        }
    }

    @Test fun truncationAndGrowthDuringStreamingAreConflicts() = runBlocking<Unit> {
        val db = File(root, "journal.db")
        for (newSize in listOf(1L, 32768L)) {
            size(db, 16384)
            once(VaultObservationStep.FileChunk) { RandomAccessFile(db, "rw").use { it.setLength(newSize) } }
            failure(VaultFileFailure.Conflict)
            assertEquals(newSize, db.length())
        }
    }

    @Test fun preCancelledCallCannotReachSourceTraversal() = runBlocking<Unit> {
        var reached = false
        VaultObservationProbe.callback = { reached = true }
        val cancelled = Job().also { it.cancel() }
        try {
            withContext(cancelled) { VaultSourceInspection.inspect(context) }
            fail("Cancellation was swallowed")
        } catch (_: CancellationException) { /* No observation can escape a cancelled call. */ }
        assertFalse(reached)
    }

    @Test fun contentMutationDuringReadIsConflict() = runBlocking<Unit> {
        val db = File(root, "journal.db"); size(db, 16384)
        once(VaultObservationStep.FileChunk) {
            RandomAccessFile(db, "rw").use { it.seek(0); it.write(7) }
        }
        failure(VaultFileFailure.Conflict)
        assertEquals(7, db.inputStream().use { it.read() })
    }

    @Test fun sameBytesDifferentFileIdentityDuringReadIsConflict() = runBlocking<Unit> {
        val db = File(root, "journal.db"); size(db, 16384)
        once(VaultObservationStep.FileChunk) {
            Os.rename(db.path, File(outside, "retained").path); size(db, 16384)
        }
        failure(VaultFileFailure.Conflict)
    }

    @Test fun changedDirectoryListingCannotProducePartialSuccess() = runBlocking<Unit> {
        once(VaultObservationStep.DirectoryListed) { write(File(root, "journal.db"), byteArrayOf(1)) }
        failure(VaultFileFailure.Conflict)
    }

    @Test fun parentSubstitutionCannotRedirectOrReturnDetachedEvidence() = runBlocking<Unit> {
        val db = File(root, "journal.db"); size(db, 16384)
        once(VaultObservationStep.FileChunk) {
            Os.rename(root.path, File(root.parentFile, "retained").path)
            Os.symlink(outside.path, root.path)
        }
        failure(VaultFileFailure.Conflict)
        assertFalse(File(outside, "journal.db").exists())
    }

    @Test fun cancellationDuringStreamingClosesHandlesAndReturnsNoResult() = runBlocking<Unit> {
        val db = File(root, "journal.db"); size(db, 16384)
        val before = descriptors()
        repeat(10) {
            val job = Job()
            once(VaultObservationStep.FileChunk) { job.cancel() }
            try {
                withContext(job) { VaultSourceInspection.inspect(context) }
                fail("Cancellation was swallowed")
            } catch (_: CancellationException) { /* Required propagation, not an unavailable/empty result. */ }
        }
        assertEquals("Owned source descriptors leaked", before, descriptors())
        assertEquals(16384L, observe().journalBytes)
    }

    @Test fun successfulReadsAlsoCloseEverySourceDescriptor() = runBlocking<Unit> {
        write(File(root, "journal.db"), byteArrayOf(1, 2, 3))
        val before = descriptors()
        repeat(10) { observe() }
        assertEquals("Owned source descriptors leaked", before, descriptors())
    }

    private suspend fun observe() = success(VaultSourceInspection.inspect(context))
    private fun success(result: VaultFileResult<VaultSourceInspection.Observation>): VaultSourceInspection.Observation {
        assertTrue(result.toString(), result is VaultFileResult.Success)
        return (result as VaultFileResult.Success).value
    }
    private suspend fun failure(reason: VaultFileFailure) {
        val result = VaultSourceInspection.inspect(context)
        assertTrue(result.toString(), result is VaultFileResult.Failure)
        assertEquals(reason, (result as VaultFileResult.Failure).reason)
    }
    private fun once(step: VaultObservationStep, action: () -> Unit) {
        VaultObservationProbe.callback = { reached -> if (reached == step) {
            VaultObservationProbe.callback = null; action()
        } }
    }
    private fun bundle(): File {
        val records = File(root, "records"); if (!records.exists()) mkdir(records)
        return File(records, "${UUID.randomUUID()}.pending").also(::mkdir)
    }
    private fun mkdir(path: File) { Os.mkdir(path.path, 448) }
    private fun write(path: File, bytes: ByteArray) { path.writeBytes(bytes); Os.chmod(path.path, 384) }
    private fun size(path: File, bytes: Long) { RandomAccessFile(path, "rw").use { it.setLength(bytes) }; Os.chmod(path.path, 384) }
    private fun descriptors() = File("/proc/self/fd").list()!!.count { number ->
        try { Os.readlink("/proc/self/fd/$number").startsWith(sandbox.canonicalPath + "/") }
        catch (_: android.system.ErrnoException) { false } // The enumeration's own handle may have closed.
    }
}
