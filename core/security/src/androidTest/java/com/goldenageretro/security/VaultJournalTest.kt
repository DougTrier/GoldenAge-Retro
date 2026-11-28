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
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real Room/bundled SQLite + AndroidKeyStore + immutable files; staging grants no use authority. */
class VaultJournalTest {
    @Test fun bootstrapQualifiesActualWriterAndReopensSameIdentity() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val policies = mutableListOf<VaultWriterPolicy>()
            VaultJournalProbe.callback = { _, policy -> if (policy != null) policies.add(policy) }
            val owner = success(f.open())
            assertSame(owner, success(VaultJournal.open(f.context)))
            val before = success(owner.status())
            val after = success(success(f.reopen()).status())
            assertEquals(before.vault, after.vault)
            assertEquals(before.epoch, after.epoch)
            assertEquals(before.revision, after.revision)
            assertTrue(policies.isNotEmpty())
            policies.forEach {
                assertEquals(2L, it.synchronous); assertEquals(1L, it.foreignKeys)
                assertEquals("wal", it.journal); assertTrue(it.sqlite.isNotEmpty())
            }
            assertEquals(1L, f.count("admission_epochs"))
        }
    }

    @Test fun exactRetryAfterReopenKeepsGenerationCiphertextAndRevision() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                val first = success(f.stage(request))
                val bytes = f.record().readBytes()
                val revision = success(f.owner!!.status()).revision
                success(f.reopen())
                val retry = success(f.stage(request))
                assertEquals(first.context.generation, retry.context.generation)
                assertArrayEquals(bytes, f.record().readBytes())
                assertEquals(revision, success(f.owner!!.status()).revision)
                assertEquals(1L, f.count("secret_operations"))
                f.query { db -> db.prepare("SELECT currentGeneration,bindingRevision FROM secret_bindings").use {
                    assertTrue(it.step()); assertTrue(it.isNull(0)); assertEquals(0L, it.getLong(1))
                } }
            }
        }
    }

    @Test fun macConflictPreservesOriginalReceiptAndCiphertext() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { first ->
                success(f.stage(first)); val bytes = f.record().readBytes()
                for ((scope, secret) in listOf("different" to "synthetic-secret-canary", "synthetic-provider-scope" to "different")) {
                    SecretRequest.create(first.identity, scope.toByteArray(), secret.toByteArray())!!.use {
                        failure(VaultJournalFailure.Conflict, f.stage(it))
                    }
                }
                assertArrayEquals(bytes, f.record().readBytes())
                assertEquals(1L, f.count("secret_generations"))
            }
        }
    }

    @Test fun sameBindingCannotAccumulateNonterminalOperations() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val binding = UUID.randomUUID()
            f.request(binding = binding).use { success(f.stage(it)) }
            f.request(binding = binding).use { failure(VaultJournalFailure.Busy, f.stage(it)) }
            assertEquals(1L, f.count("secret_operations"))
        }
    }

    @Test fun ordinaryRevisionIsRetainedButNeverClaimedCommittedByStaging() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request(expectedBinding = 71).use { success(f.stage(it)) }
            f.query { db -> db.prepare("SELECT expectedBindingRevision,ordinaryReferenceReceipt,terminalResult FROM secret_operations").use {
                assertTrue(it.step()); assertEquals(71L, it.getLong(0)); assertTrue(it.isNull(1)); assertTrue(it.isNull(2))
            } }
        }
    }

    @Test fun sqlitePersistsMacAndOpaqueIdentitiesWithoutScopeOrSecret() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); f.request().use { success(f.stage(it)) }
            f.query { db -> db.prepare("SELECT length(requestMac),encodedBytes FROM secret_operations").use {
                assertTrue(it.step()); assertEquals(32L, it.getLong(0)); assertEquals(512L, it.getLong(1))
            } }
            for (name in listOf("journal.db", "journal.db-wal", "journal.db-shm")) {
                val file = File(f.directory, name)
                if (file.exists()) {
                    val bytes = file.readBytes().toString(Charsets.ISO_8859_1)
                    assertFalse(bytes.contains("synthetic-provider-scope")); assertFalse(bytes.contains("synthetic-secret-canary"))
                }
            }
        }
    }

    @Test fun pendingBudgetReservesRevocationSlotsWithoutDiscardingEarlierStages() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            val first = f.request()
            first.use {
                success(f.stage(it))
                repeat(23) { f.request().use { request -> success(f.stage(request)) } }
                f.request().use { request -> failure(VaultJournalFailure.BudgetExceeded, f.stage(request)) }
                assertEquals(24L, f.count("secret_operations"))
                success(f.stage(it)) // Known exact retry remains admissible at capacity.
            }
        }
    }

    @Test fun missingEpochKeyFencesAdmissionWithoutDeletingIndependentRecord() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); val bytes = f.record().readBytes(); val key = f.generationKey()
                assertTrue(KeystoreRequestMac(f.context).deleteRetired(f.epochKey()) is VaultCryptoResult.Success)
                failure(VaultJournalFailure.EpochKeyUnavailable, f.stage(request))
                assertTrue(KeystoreRecords(f.context).inspect(key) is VaultCryptoResult.Success)
                assertArrayEquals(bytes, f.record().readBytes())
                failure(VaultJournalFailure.EpochKeyUnavailable, f.reopen())
            }
        }
    }

    @Test fun missingGenerationKeyNeverRecreatesItsReservedAlias() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); val key = f.generationKey(); val bytes = f.record().readBytes()
                assertTrue(KeystoreRecords(f.context).deleteRevoked(key) is VaultCryptoResult.Success)
                failure(VaultJournalFailure.ReauthenticationRequired, f.stage(request))
                assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.context).inspect(key) as VaultCryptoResult.Failure).reason)
                assertArrayEquals(bytes, f.record().readBytes())
            }
        }
    }

    @Test fun missingStagedRecordNeverReencryptsIt() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); val record = f.record()
                assertTrue(record.delete()); assertTrue(record.parentFile!!.delete())
                failure(VaultJournalFailure.RecoveryRequired, f.stage(request))
                assertFalse(record.exists()); assertEquals(1L, f.count("secret_generations"))
            }
        }
    }

    @Test fun detachedPendingProvenanceCannotReplayAsSuccess() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); f.mutate("UPDATE secret_generations SET originEpoch=NULL,originOperation=NULL")
                failure(VaultJournalFailure.RecoveryRequired, f.stage(request))
            }
        }
    }

    @Test fun overflowingEnumDoesNotNarrowToValidPhase() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); f.mutate("UPDATE secret_operations SET phase=4294967298")
                failure(VaultJournalFailure.RecoveryRequired, f.stage(request))
            }
        }
    }

    @Test fun closedCallerRequestCannotEnterJournal() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); val request = f.request(); request.close()
            failure(VaultJournalFailure.Invalid, f.stage(request))
            assertEquals(0L, f.count("secret_operations"))
        }
    }

    @Test fun malformedAccountingCannotAdmitNewWork() = runBlocking<Unit> {
        for (sql in listOf(
            "UPDATE secret_generations SET encodedBytes=-1",
            "UPDATE secret_generations SET encodedBytes=9223372036854775807",
            "UPDATE secret_operations SET encodedBytes=-512",
            "UPDATE secret_operations SET encodedBytes=512.5",
        )) VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { success(f.stage(it)) }
            val ciphertext = f.record().readBytes()
            f.mutate(sql)
            f.request().use { failure(VaultJournalFailure.RecoveryRequired, f.stage(it)) }
            assertEquals(1L, f.count("secret_operations"))
            assertArrayEquals(ciphertext, f.record().readBytes())
        }
    }

    @Test fun pendingReceiptCannotClaimTerminalOrOrdinaryCommit() = runBlocking<Unit> {
        for (sql in listOf(
            "UPDATE secret_operations SET terminalResult=1",
            "UPDATE secret_operations SET ordinaryReferenceReceipt=X'01'",
            "UPDATE secret_operations SET encodedBytes=0",
        )) VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); val ciphertext = f.record().readBytes()
                f.mutate(sql)
                failure(VaultJournalFailure.RecoveryRequired, f.stage(request))
                assertArrayEquals(ciphertext, f.record().readBytes())
                assertEquals(1L, f.count("secret_operations"))
            }
        }
    }

    @Test fun replayCannotIgnoreChangedBindingPurpose() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); f.mutate("UPDATE secret_bindings SET purpose=2")
                failure(VaultJournalFailure.RecoveryRequired, f.stage(request))
            }
        }
    }

    @Test fun revisionOrOrdinalExhaustionRefusesBeforeReservation() = runBlocking<Unit> {
        for (field in listOf("revision", "nextOrdinal")) VaultJournalFixture().use { f ->
            success(f.open())
            f.mutate("UPDATE vault_meta SET $field=9223372036854775807")
            f.request().use { failure(VaultJournalFailure.BudgetExceeded, f.stage(it)) }
            assertEquals(0L, f.count("secret_operations"))
            assertEquals(0L, f.count("secret_generations"))
        }
    }

    @Test fun newJournalBudgetRefusalDoesNotLeaveAnAnchor() {
        VaultJournalFixture().use { f ->
            val files = (VaultFiles.open(f.context) as VaultFileResult.Success).value
            assertEquals(VaultFileFailure.BudgetExceeded,
                (files.prepareJournal(allowCreate = false) as VaultFileResult.Failure).reason)
            assertFalse(File(f.directory, "journal.anchor").exists())
            // The refusal left a v1 namespace behind, and normal opening no longer adopts one:
            // an anchorless legacy directory is inconsistent, not an invitation to bootstrap.
            runBlocking { failure(VaultJournalFailure.RecoveryRequired, f.open()) }
        }
    }

    @Test fun forgedAnchorFailsClosedWithoutResettingExistingDatabase() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open()); f.request().use { success(f.stage(it)) }
            val anchor = File(f.directory, "journal.anchor"); val bytes = anchor.readBytes()
            Os.chmod(anchor.path, 384); bytes[20] = (bytes[20].toInt() xor 1).toByte(); anchor.writeBytes(bytes); Os.chmod(anchor.path, 256)
            failure(VaultJournalFailure.RecoveryRequired, f.owner!!.status())
            failure(VaultJournalFailure.RecoveryRequired, f.reopen())
            assertEquals(1L, f.count("secret_operations"))
        }
    }

    @Test fun beforeReservationCommitRollsBackAllMutualForeignKeys() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeReservationCommit) throw IOException("synthetic cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.stage(request))
                VaultJournalProbe.callback = null
                assertEquals(0L, f.count("secret_operations")); assertEquals(0L, f.count("secret_generations"))
                assertEquals(0L, f.count("secret_bindings")); success(f.stage(request))
            }
        }
    }
}
