/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.system.Os
import android.content.ContextWrapper
import com.goldenageretro.security.VaultIntentPublisherTest.Companion.intent
import com.goldenageretro.security.VaultIntentPublisherTest.Companion.request
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real global MAC pressure around actual intent writes; removes only explicitly created fixture aliases. */
class VaultReplacementAdmissionTest {
    @Test fun fullGlobalMacCapacityRefusesBeforeAnyStageAndOwnedReleaseAllowsRetry() = runBlocking<Unit> {
        VaultArchiveFixture().use { f -> KeyBudgetFixture(f.context).use { keys ->
            val before = keys.inventory()
            keys.fillEpochs(); assertTrue("Owned profile needs a free fixture slot", keys.epochs > 0)
            val intent = intent(f.observe()); val request = request(f, intent)
            failure(VaultJournalFailure.BudgetExceeded, VaultJournal.publishReplacementIntent(f.context, request))
            assertTrue(f.container.list()!!.isEmpty()); keys.assertOwnedKeysPresent()
            assertEquals(4, keys.inventory().epochs)
            keys.deleteEpoch(0)
            success(VaultJournal.publishReplacementIntent(f.context, request))
            assertEquals(3, keys.inventory().epochs); assertEquals(before.records, keys.inventory().records)
            assertArrayEquals(VaultControlCodec.encode(intent), File(f.container, "replacement.bin").readBytes())
            assertEquals(listOf("replacement.bin"), f.container.list()!!.sorted())
        } }
    }

    @Test fun fullCapacityPreservesExactPartialPrefixWithoutAppending() = runBlocking<Unit> {
        VaultArchiveFixture().use { f -> KeyBudgetFixture(f.context).use { keys ->
            val intent = intent(f.observe())
            val bytes = VaultControlCodec.encode(intent).take(19).toByteArray()
            val stage = f.source(VaultControlSlot.ReplacementPending, bytes)
            val file = File(stage, "record.bin"); val inode = Os.lstat(file.path).st_ino
            val request = request(f, intent)
            keys.fillEpochs(); assertTrue(keys.epochs > 0)
            failure(VaultJournalFailure.BudgetExceeded, VaultJournal.publishReplacementIntent(f.context, request))
            assertArrayEquals(bytes, file.readBytes()); assertEquals(inode, Os.lstat(file.path).st_ino)
            assertFalse(File(f.container, "replacement.bin").exists()); keys.assertOwnedKeysPresent()
            keys.deleteEpoch(0)
            success(VaultJournal.publishReplacementIntent(f.context, request))
            assertEquals(inode, Os.lstat(File(f.container, "replacement.bin").path).st_ino)
        } }
    }

    @Test fun capacityLostBeforeRenameLeavesFullStageAndHonestUnknownOutcome() = runBlocking<Unit> {
        VaultArchiveFixture().use { f -> KeyBudgetFixture(f.context).use { keys ->
            val intent = intent(f.observe()); val request = request(f, intent)
            var hit = false
            VaultPublicationProbe.callback = { if (it == VaultPublicationStep.BeforePublish) {
                hit = true; keys.fillEpochs()
            } }
            try { failure(VaultJournalFailure.OutcomeUnknown, VaultJournal.publishReplacementIntent(f.context, request)) }
            finally { VaultPublicationProbe.callback = null }
            assertTrue(hit); assertTrue(keys.epochs > 0); keys.assertOwnedKeysPresent()
            assertFalse(File(f.container, "replacement.bin").exists())
            assertArrayEquals(VaultControlCodec.encode(intent), File(f.container, "replacement.pending/record.bin").readBytes())
            keys.deleteEpoch(0)
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
        } }
    }

    @Test fun alreadyPublishedIntentFinishesExactCleanupWithoutNewKeyHeadroom() = runBlocking<Unit> {
        VaultArchiveFixture().use { f -> KeyBudgetFixture(f.context).use { keys ->
            val intent = intent(f.observe())
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
            keys.fillEpochs()
            f.source(VaultControlSlot.ReplacementPending, null)
            success(VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
            assertEquals(4, keys.inventory().epochs); keys.assertOwnedKeysPresent()
            assertFalse(File(f.container, "replacement.pending").exists())
            assertArrayEquals(VaultControlCodec.encode(intent), File(f.container, "replacement.bin").readBytes())
        } }
    }

    @Test fun aggregateJournalHeadroomIsCheckedBeforePublishingAndDoesNotDeleteSources() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val root = File(f.container, UUID(0, 100).toString()); VaultArchiveFixture.mkdir(root)
            val database = File(root, "journal.db")
            val boundary = 28L * 1024 * 1024
            RandomAccessFile(database, "rw").use { it.setLength(boundary + 1) }; Os.chmod(database.path, 384)
            val intent = intent(f.observe())
            failure(VaultJournalFailure.BudgetExceeded, VaultJournal.publishReplacementIntent(f.context, request(f, intent)))
            assertEquals(boundary + 1, database.length())
            assertEquals(listOf(root.name), f.container.list()!!.sorted())
            RandomAccessFile(database, "rw").use { it.setLength(boundary) }
            val fresh = intent(f.observe())
            success(VaultJournal.publishReplacementIntent(f.context, request(f, fresh)))
            assertEquals(boundary, database.length())
        }
    }

    @Test fun sourceChangedDuringCapacityLookupRefusesBeforeCreatingStage() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val root = File(f.container, UUID(0, 100).toString()); VaultArchiveFixture.mkdir(root)
            val source = File(root, "journal.db"); VaultArchiveFixture.write(source, byteArrayOf(1))
            val request = request(f, intent(f.observe()))
            var accesses = 0
            val context = object : ContextWrapper(f.context) {
                override fun getNoBackupFilesDir(): File {
                    if (++accesses == 3) VaultArchiveFixture.write(source, byteArrayOf(2))
                    return f.sandbox
                }
            }
            failure(VaultJournalFailure.Conflict, VaultJournal.publishReplacementIntent(context, request))
            assertTrue(accesses >= 3)
            assertEquals(listOf(root.name), f.container.list()!!.sorted())
            assertArrayEquals(byteArrayOf(2), source.readBytes())
        }
    }

    @Test fun unavailableSpaceLookupNeverCreatesPartialIntentOrClaimsZeroUsage() = runBlocking<Unit> {
        VaultArchiveFixture().use { f ->
            val request = request(f, intent(f.observe()))
            var accesses = 0
            val context = object : ContextWrapper(f.context) {
                override fun getNoBackupFilesDir(): File = if (++accesses == 3) File(f.sandbox, "absent") else f.sandbox
            }
            failure(VaultJournalFailure.TemporarilyUnavailable, VaultJournal.publishReplacementIntent(context, request))
            assertEquals(3, accesses)
            assertTrue(f.container.list()!!.isEmpty())
        }
    }
}
