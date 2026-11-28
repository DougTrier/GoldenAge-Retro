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
import org.junit.Assert.*
import org.junit.Test

/** Actual prefix completion/publication/cleanup; synthetic fixtures never allocate a candidate vault. */
class VaultIntentPublisherTest {
    @Test fun alreadyPublishedIntentRequestRefusesSameBytesInADifferentFinalInode() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = intent(f.observe())
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
            val observed = request(f, intent)
            val target = File(f.container, "replacement.bin")
            val retained = File(f.sandbox, "retained-intent")
            Os.rename(target.path, retained.path); VaultArchiveFixture.write(target, retained.readBytes())
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementIntent(f.context, observed))
            assertArrayEquals(VaultControlCodec.encode(intent), target.readBytes()); assertTrue(retained.exists())
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
        }
    }

    @Test fun everyPrefixOfMaximumIntentIsCompletedWithoutChangingItsExistingInode() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            repeat(3) { VaultArchiveFixture.mkdir(File(f.container, UUID(0, 100L + it).toString())) }
            val base = f.observe()
            val rootDigests = base.roots.map { it.manifest }
            for (length in 0..492) {
                val intent = intent(base, UUID(0, 1000L + length))
                val bytes = VaultControlCodec.encode(intent)
                assertEquals(492, bytes.size)
                val stage = f.source(VaultControlSlot.ReplacementPending, bytes.copyOf(length))
                val inode = Os.lstat(File(stage, "record.bin").path).st_ino
                val request = request(f, intent)
                success(VaultJournal.publishReplacementIntent(f.context, request))
                assertFalse(stage.exists())
                val final = File(f.container, "replacement.bin")
                assertEquals(inode, Os.lstat(final.path).st_ino)
                assertArrayEquals(bytes, final.readBytes())
                assertEquals(rootDigests, f.observe().roots.map { it.manifest })
                success(VaultJournal.publishReplacementIntent(f.context, request))
                check(final.delete()) // Exact successful synthetic result only, before the next independent prefix fixture.
            }
        }
    }

    @Test fun absentAndEmptyStagesPublishDurablyWithoutCreatingCandidateOrJournal() = runBlocking<Unit> {
        for (empty in listOf(false, true)) VaultArchiveFixture().use { f ->
            if (empty) f.source(VaultControlSlot.ReplacementPending, null)
            val intent = intent(f.observe())
            val request = request(f, intent)
            success(VaultJournal.publishReplacementIntent(f.context, request))
            val snapshot = f.observe()
            assertTrue(snapshot.roots.isEmpty()); assertEquals(1, snapshot.controls.size)
            assertEquals(0L, snapshot.journalBytes); assertEquals(0L, snapshot.cipherBytes)
            assertArrayEquals(VaultControlCodec.encode(intent), snapshot.controls.getValue(VaultControlSlot.Replacement).file!!.copyBytes())
            success(VaultJournal.publishReplacementIntent(f.context, request))
        }
    }

    @Test fun everyInjectedBoundaryPreservesPrefixOrFinalAndFreshExplicitRetryCompletes() = runBlocking<Unit> {
        for (cut in VaultPublicationStep.entries) VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            val bytes = VaultControlCodec.encode(intent)
            var reached = false
            VaultPublicationProbe.callback = { if (it == cut) { reached = true; throw IOException("synthetic") } }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementIntent(f.context, request))
            VaultPublicationProbe.callback = null
            assertTrue(cut.name, reached)
            val current = f.observe()
            val file = current.controls[VaultControlSlot.Replacement]?.file ?: current.controls[VaultControlSlot.ReplacementPending]?.file
            file?.copyBytes()?.let { prefix -> assertArrayEquals(bytes.copyOf(prefix.size), prefix) }
            assertTrue(current.roots.isEmpty())
            val retry = request(f, intent)
            success(VaultJournal.publishReplacementIntent(f.context, retry))
            assertArrayEquals(bytes, File(f.container, "replacement.bin").readBytes())
            assertFalse(File(f.container, "replacement.pending").exists())
        }
    }

    @Test fun changedPrefixAndPriorControlsCannotBeOverwritten() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = intent(f.observe())
            val bytes = VaultControlCodec.encode(intent)
            val stage = f.source(VaultControlSlot.ReplacementPending, bytes.copyOf(20))
            val request = request(f, intent)
            val changed = bytes.copyOf(20).also { it[19] = (it[19].toInt() xor 1).toByte() }
            VaultArchiveFixture.write(File(stage, "record.bin"), changed)
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementIntent(f.context, request))
            assertNull(VaultIntentPublication.create(f.observe(), intent))
            assertArrayEquals(changed, File(stage, "record.bin").readBytes())
            assertFalse(File(f.container, "replacement.bin").exists())
        }
        VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            val later = f.source(VaultControlSlot.Selected, byteArrayOf(9))
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementIntent(f.context, request))
            assertArrayEquals(byteArrayOf(9), later.readBytes())
            assertFalse(File(f.container, "replacement.pending").exists())
        }
    }

    @Test fun changedSourcesBeforeAppendOrPublicationStopWithoutDeletingThem() = runBlocking<Unit> {
        for (cut in listOf(VaultPublicationStep.DirectoryCreated, VaultPublicationStep.BeforePublish)) VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            val added = File(f.container, UUID(0, 90).toString())
            VaultPublicationProbe.callback = { if (it == cut) VaultArchiveFixture.mkdir(added) }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementIntent(f.context, request))
            assertTrue(added.isDirectory); assertFalse(File(f.container, "replacement.bin").exists())
            assertTrue(File(f.container, "replacement.pending").exists())
        }
    }

    @Test fun cleanupCannotDeleteSubstitutedOrNonemptyStage() = runBlocking<Unit> {
        for (substitute in listOf(false, true)) VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            val stage = File(f.container, "replacement.pending")
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.BeforeStageRemoval) {
                if (substitute) {
                    Os.rename(stage.path, File(f.sandbox, "retained-stage").path)
                    VaultArchiveFixture.mkdir(stage)
                } else VaultArchiveFixture.write(File(stage, "record.bin"), byteArrayOf(99))
            } }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementIntent(f.context, request))
            assertTrue(stage.isDirectory)
            if (!substitute) assertArrayEquals(byteArrayOf(99), File(stage, "record.bin").readBytes())
            assertArrayEquals(VaultControlCodec.encode(intent), File(f.container, "replacement.bin").readBytes())
        }
    }

    @Test fun realWriteDenialAndInjectedStorageFailureNeverBecomeSuccessOrReset() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            Os.chmod(f.container.path, 320)
            try { failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementIntent(f.context, request)) }
            finally { Os.chmod(f.container.path, 448) }
            assertTrue(f.container.list()!!.isEmpty())
            success(VaultJournal.publishReplacementIntent(f.context, request))
        }
        for (errno in listOf(OsConstants.ENOSPC, OsConstants.EIO)) VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.FirstAppendWritten) throw ErrnoException("synthetic", errno) }
            failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementIntent(f.context, request))
            val prefix = File(f.container, "replacement.pending/record.bin").readBytes()
            assertTrue(prefix.isNotEmpty() && prefix.size < VaultControlCodec.encode(intent).size)
            VaultPublicationProbe.callback = null
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
        }
    }

    @Test fun cancelledAdmissionHasNoEffectAndAdmittedCancellationFinishesWithExclusiveOpening() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = intent(f.observe()); val request = request(f, intent)
            val cancelled = launch {
                currentCoroutineContext().cancel()
                try { VaultJournal.publishReplacementIntent(f.context, request); fail("Cancelled request") }
                catch (_: CancellationException) { /* Expected before admission. */ }
            }
            cancelled.join(); assertTrue(f.container.list()!!.isEmpty())
            val reached = CountDownLatch(1); val release = CountDownLatch(1)
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.FirstAppendWritten) {
                reached.countDown(); check(release.await(10, TimeUnit.SECONDS))
            } }
            val writer = launch(Dispatchers.Default) { VaultJournal.publishReplacementIntent(f.context, request) }
            try {
                assertTrue(reached.await(10, TimeUnit.SECONDS))
                failure(VaultJournalFailure.Busy, VaultJournal.open(f.context))
                failure(VaultJournalFailure.Busy, VaultJournal.inspectRecoveryLayout(f.context))
                failure(VaultJournalFailure.Busy, VaultJournal.publishReplacementIntent(f.context, request))
                writer.cancel()
            } finally { release.countDown(); writer.join() }
            VaultPublicationProbe.callback = null
            assertArrayEquals(VaultControlCodec.encode(intent), File(f.container, "replacement.bin").readBytes())
            assertFalse(File(f.container, "replacement.pending").exists())
        }
    }

    @Test fun existingExactFinalWithEmptyStageIsCleanedAndDifferentFinalRefuses() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val intent = intent(f.observe())
            f.source(VaultControlSlot.Replacement, VaultControlCodec.encode(intent))
            f.source(VaultControlSlot.ReplacementPending, null)
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
            assertFalse(File(f.container, "replacement.pending").exists())
            val later = intent(f.observe(), UUID(0, 200))
            assertNull(VaultIntentPublication.create(f.observe(), later))
        }
    }

    companion object {
        internal fun intent(snapshot: VaultLayoutSnapshot, operation: UUID = UUID.randomUUID()) = VaultControlRecord.Replacement(
            operation, VaultRootIdentity(UUID(0, 500), UUID(0, 600)),
            VaultNamespaceObservation(snapshot.base, snapshot.parent!!, snapshot.container!!),
            VaultControlObservation(snapshot.controls[VaultControlSlot.Selected]?.file?.digest),
            VaultControlObservation(snapshot.controls[VaultControlSlot.Completed]?.file?.digest), snapshot.roots)
        internal suspend fun request(f: VaultArchiveFixture, intent: VaultControlRecord.Replacement) =
            checkNotNull(VaultIntentPublication.create(f.observe(), intent))
    }
}
