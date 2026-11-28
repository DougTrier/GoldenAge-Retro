/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Actual bounded allocation; all roots/markers are synthetic and no key is provisioned. */
class VaultCandidateAllocatorTest {
    @After fun clearProbe() { VaultAllocationProbe.callback = null }

    @Test fun allocationPreservesThreeSourcesAndRequiresFreshRequestToResynchronize() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            VaultArchiveFixture.mkdir(File(f.container.parentFile, "v1"))
            repeat(2) { VaultArchiveFixture.mkdir(File(f.container, UUID(0, 100L + it).toString())) }
            val intent = publishIntent(f)
            val request = allocation(f, intent)
            val result = success(VaultJournal.allocateReplacementCandidate(f.context, request))
            assertEquals(4, result.roots.size)
            assertEquals(intent.sources.map { it.manifest }, result.roots.filter { it.identity.root != intent.candidate.root }.map { it.manifest })
            val root = root(f, intent)
            val inode = Os.lstat(root.path).st_ino
            assertTrue(root.list()!!.isEmpty())
            failure(VaultJournalFailure.Conflict, VaultJournal.allocateReplacementCandidate(f.context, request))
            val fresh = allocation(f, intent)
            repeat(3) { success(VaultJournal.allocateReplacementCandidate(f.context, fresh)) }
            assertEquals(inode, Os.lstat(root.path).st_ino)
            assertEquals(1, f.observe().controls.size)
        }
    }

    @Test fun appearedOrSubstitutedEmptyCandidateCannotBeAdoptedByOldRequest() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val absent = allocation(f, intent)
            val root = root(f, intent); VaultArchiveFixture.mkdir(root)
            failure(VaultJournalFailure.Conflict, VaultJournal.allocateReplacementCandidate(f.context, absent))
            val observed = allocation(f, intent)
            Os.rename(root.path, File(f.sandbox, "retained-empty").path)
            VaultArchiveFixture.mkdir(root)
            failure(VaultJournalFailure.Conflict, VaultJournal.allocateReplacementCandidate(f.context, observed))
            assertTrue(File(f.sandbox, "retained-empty").isDirectory)
            success(VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent)))
        }
    }

    @Test fun zeroLengthFileAndEmptyRecordsDirectoryAreNotAnEmptyCandidate() = runBlocking<Unit> {
        for (directory in listOf(false, true)) VaultArchiveFixture().use { f ->
            val intent = publishIntent(f)
            val root = root(f, intent); VaultArchiveFixture.mkdir(root)
            val content = File(root, if (directory) "records" else "journal.db")
            if (directory) VaultArchiveFixture.mkdir(content) else VaultArchiveFixture.write(content, byteArrayOf())
            failure(VaultJournalFailure.Conflict, VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent)))
            assertTrue(content.exists())
        }
    }

    @Test fun everyInjectedCutRetainsExactIntentAndFreshInspectionResumes() = runBlocking<Unit> {
        for (cut in VaultAllocationStep.entries) VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val request = allocation(f, intent)
            var reached = false
            VaultAllocationProbe.callback = { if (it == cut) { reached = true; throw IOException("synthetic allocation fault") } }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.allocateReplacementCandidate(f.context, request))
            VaultAllocationProbe.callback = null
            assertTrue(cut.name, reached)
            assertArrayEquals(VaultControlCodec.encode(intent), File(f.container, "replacement.bin").readBytes())
            success(VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent)))
            assertTrue(root(f, intent).list()!!.isEmpty())
        }
    }

    @Test fun changedControlOrSourceDuringAllocationNeverBecomesSuccess() = runBlocking<Unit> {
        for (control in listOf(false, true)) VaultArchiveFixture().use { f ->
            val source = File(f.container.parentFile, "v1"); VaultArchiveFixture.mkdir(source)
            val intent = publishIntent(f); val request = allocation(f, intent)
            val changed = if (control) File(f.container, "replacement.bin") else File(source, "journal.db")
            VaultAllocationProbe.callback = { if (it == VaultAllocationStep.BeforeCandidateSync) VaultArchiveFixture.write(changed, byteArrayOf(99)) }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.allocateReplacementCandidate(f.context, request))
            assertArrayEquals(byteArrayOf(99), changed.readBytes())
            assertTrue(root(f, intent).isDirectory)
        }
    }

    @Test fun replacedOrPopulatedNewDirectoryRemainsPreservedAndCannotBeAcknowledged() = runBlocking<Unit> {
        for (replace in listOf(false, true)) VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val request = allocation(f, intent)
            val root = root(f, intent)
            VaultAllocationProbe.callback = { if (it == VaultAllocationStep.DirectoryCreated) {
                if (replace) { Os.rename(root.path, File(f.sandbox, "retained-root").path); VaultArchiveFixture.mkdir(root) }
                else VaultArchiveFixture.write(File(root, "journal.db"), byteArrayOf(31))
            } }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.allocateReplacementCandidate(f.context, request))
            if (replace) assertTrue(File(f.sandbox, "retained-root").isDirectory)
            else assertArrayEquals(byteArrayOf(31), File(root, "journal.db").readBytes())
        }
    }

    @Test fun unsafeLinkAndPermissionsRefuseWithoutTouchingExternalTarget() = runBlocking<Unit> {
        for (link in listOf(false, true)) VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val request = allocation(f, intent)
            val root = root(f, intent)
            if (link) Os.symlink(f.marker.path, root.path)
            else { VaultArchiveFixture.mkdir(root); Os.chmod(root.path, 511) }
            try { failure(VaultJournalFailure.RecoveryRequired, VaultJournal.allocateReplacementCandidate(f.context, request)) }
            finally { if (!link) Os.chmod(root.path, 448) }
            assertArrayEquals(f.retained, f.marker.readBytes())
        }
    }

    @Test fun actualWriteDenialAndInjectedEnospcPreserveRecoveryState() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val request = allocation(f, intent)
            Os.chmod(f.container.path, 320)
            try { failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.allocateReplacementCandidate(f.context, request)) }
            finally { Os.chmod(f.container.path, 448) }
            assertFalse(root(f, intent).exists())
            success(VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent)))
        }
        VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val request = allocation(f, intent)
            VaultAllocationProbe.callback = { if (it == VaultAllocationStep.DirectoryCreated) throw ErrnoException("synthetic", OsConstants.ENOSPC) }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.allocateReplacementCandidate(f.context, request))
            VaultAllocationProbe.callback = null
            assertTrue(root(f, intent).isDirectory)
            success(VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent)))
        }
    }

    @Test fun cancellationBeforeAdmissionHasNoEffectAndAdmittedWorkKeepsOpeningExclusive() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = publishIntent(f); val request = allocation(f, intent)
            launch { currentCoroutineContext().cancel(); VaultJournal.allocateReplacementCandidate(f.context, request) }.join()
            assertFalse(root(f, intent).exists())
            val reached = CountDownLatch(1); val release = CountDownLatch(1)
            VaultAllocationProbe.callback = { if (it == VaultAllocationStep.DirectoryCreated) {
                reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val writer = launch(Dispatchers.Default) { VaultJournal.allocateReplacementCandidate(f.context, request) }
            try {
                assertTrue(reached.await(10, TimeUnit.SECONDS))
                failure(VaultJournalFailure.Busy, VaultJournal.open(f.context))
                failure(VaultJournalFailure.Busy, VaultJournal.allocateReplacementCandidate(f.context, request))
                writer.cancel()
            } finally { release.countDown(); writer.join() }
            VaultAllocationProbe.callback = null
            success(VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent)))
        }
    }

    @Test fun canonicalPositiveControlProvesRepeatedAllocationClosesOwnedHandles() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            fun descriptors(): List<String> = File("/proc/self/fd").listFiles()!!.mapNotNull {
                val target = try { Os.readlink(it.path) } catch (_: ErrnoException) { return@mapNotNull null }
                target.takeIf { name -> name.startsWith(f.sandbox.canonicalPath + "/") }
            }.sorted()
            assertTrue(descriptors().isEmpty())
            val fd = Os.open(f.marker.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
            try { assertEquals(listOf(f.marker.canonicalPath), descriptors()) } finally { Os.close(fd) }
            val intent = publishIntent(f)
            repeat(5) { success(VaultJournal.allocateReplacementCandidate(f.context, allocation(f, intent))) }
            assertTrue(descriptors().isEmpty())
        }
    }

    companion object {
        internal suspend fun publishIntent(f: VaultArchiveFixture): VaultControlRecord.Replacement {
            val intent = VaultIntentPublisherTest.intent(f.observe())
            success(VaultJournal.publishReplacementIntent(f.context, VaultIntentPublisherTest.request(f, intent)))
            return intent
        }
        internal suspend fun allocation(f: VaultArchiveFixture, intent: VaultControlRecord.Replacement) =
            checkNotNull(VaultCandidateAllocation.create(f.observe(), intent))
        internal fun root(f: VaultArchiveFixture, intent: VaultControlRecord.Replacement) = File(f.container, intent.candidate.root.toString())
    }
}
