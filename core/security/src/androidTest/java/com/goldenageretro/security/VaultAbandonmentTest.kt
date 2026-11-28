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
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

/** Reserved-only revocation: a Staged handle may already have an unacknowledged ordinary reference. */
class VaultAbandonmentTest {
    @Test fun keylessReservationCanBeAbandonedWithoutProvisioning() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                reserve(f, request, VaultJournalStep.OperationReserved)
                val generation = f.generationId()
                success(f.owner!!.abandonReservation(request))
                assertEquals(generation, f.generationId())
                completed(f, request)
            }
        }
    }

    @Test fun publishedButUnstagedReservationIsCleanedExactly() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                reserve(f, request)
                val record = f.record(); assertTrue(record.exists())
                success(f.owner!!.abandonReservation(request))
                assertFalse(record.parentFile!!.exists())
                completed(f, request)
                val revision = success(f.owner!!.status()).revision
                success(f.reopen()); success(f.owner!!.abandonReservation(request))
                assertEquals(revision, success(f.owner!!.status()).revision)
            }
        }
    }

    @Test fun partialCiphertextIsRemovedOnlyAfterExplicitRevocation() = runBlocking<Unit> {
        for (cut in listOf(VaultFileStep.PendingCreated, VaultFileStep.PartialWritten, VaultFileStep.FileSynced)) {
            VaultJournalFixture().use { f ->
                success(f.open())
                f.request().use { request ->
                    VaultFileProbe.callback = { if (it == cut) throw IOException("synthetic cut") }
                    failure(VaultJournalFailure.OutcomeUnknown, f.stage(request)); VaultFileProbe.callback = null
                    val pending = File(f.record().parentFile!!.path.replace(".record", ".pending"))
                    assertTrue(pending.exists())
                    success(f.owner!!.abandonReservation(request)); assertFalse(pending.exists()); completed(f, request)
                }
            }
        }
    }

    @Test fun stagedRequestIsRefusedWithoutDeletingKeyOrCiphertext() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                success(f.stage(request)); val bytes = f.record().readBytes()
                failure(VaultJournalFailure.UnsupportedState, f.owner!!.abandonReservation(request))
                assertTrue(KeystoreRecords(f.context).inspect(f.generationKey()) is VaultCryptoResult.Success)
                assertArrayEquals(bytes, f.record().readBytes()); success(f.stage(request))
            }
        }
    }

    @Test fun unknownAndConflictingRequestsCannotAbandon() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                failure(VaultJournalFailure.Invalid, f.owner!!.abandonReservation(request))
                assertEquals(0L, f.count("secret_operations")); reserve(f, request)
                SecretRequest.create(request.identity, byteArrayOf(9), byteArrayOf(8))!!.use {
                    failure(VaultJournalFailure.Conflict, f.owner!!.abandonReservation(it))
                }
                assertTrue(f.record().exists())
                assertTrue(KeystoreRecords(f.context).inspect(f.generationKey()) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun journalFaultsResumeWithoutResurrectingReservation() = runBlocking<Unit> {
        for (cut in listOf(VaultJournalStep.BeforeAbandonFenceCommit, VaultJournalStep.AbandonFenced,
            VaultJournalStep.AbandonKeyDeleted, VaultJournalStep.AbandonFilesRemoved,
            VaultJournalStep.BeforeAbandonCommit, VaultJournalStep.AbandonCommitted)) {
            VaultJournalFixture().use { f ->
                success(f.open())
                f.request().use { request ->
                    reserve(f, request)
                    VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic cut") }
                    failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.abandonReservation(request))
                    VaultJournalProbe.callback = null
                    if (cut != VaultJournalStep.BeforeAbandonFenceCommit) failure(VaultJournalFailure.Revoked, f.stage(request))
                    success(f.reopen()); success(f.owner!!.abandonReservation(request)); completed(f, request)
                }
            }
        }
    }

    @Test fun fileCleanupFaultsRetainFenceAndResume() = runBlocking<Unit> {
        for (cut in listOf(VaultFileStep.RevokedPayloadRemoved, VaultFileStep.RevokedBundleRemoved, VaultFileStep.RevokedCleanupSynced)) {
            VaultJournalFixture().use { f ->
                success(f.open())
                f.request().use { request ->
                    reserve(f, request)
                    VaultFileProbe.callback = { if (it == cut) throw IOException("synthetic cut") }
                    failure(VaultJournalFailure.OutcomeUnknown, f.owner!!.abandonReservation(request))
                    VaultFileProbe.callback = null
                    failure(VaultJournalFailure.Revoked, f.stage(request))
                    success(f.reopen()); success(f.owner!!.abandonReservation(request)); completed(f, request)
                }
            }
        }
    }

    @Test fun unexpectedBundleEntryStopsCleanupAndPreservesNeighbor() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                reserve(f, request)
                val extra = File(f.record().parentFile, "unexpected"); extra.writeBytes(byteArrayOf(7))
                failure(VaultJournalFailure.RecoveryRequired, f.owner!!.abandonReservation(request))
                assertArrayEquals(byteArrayOf(7), extra.readBytes()); assertTrue(f.record().exists())
                failure(VaultJournalFailure.Revoked, f.stage(request))
            }
        }
    }

    @Test fun symlinkPayloadCannotDeleteItsTarget() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                reserve(f, request)
                val file = f.record(); assertTrue(file.delete())
                val target = File(f.sandbox, "neighbor"); target.writeBytes(byteArrayOf(4, 5))
                Os.symlink(target.path, file.path)
                failure(VaultJournalFailure.RecoveryRequired, f.owner!!.abandonReservation(request))
                assertArrayEquals(byteArrayOf(4, 5), target.readBytes())
            }
        }
    }

    @Test fun abandonmentPreservesAnotherBindingAndPermitsFreshIntent() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { abandoned ->
                reserve(f, abandoned)
                f.request().use { other ->
                    val sibling = success(f.stage(other))
                    success(f.owner!!.abandonReservation(abandoned))
                    assertEquals(sibling.context.generation, success(f.stage(other)).context.generation)
                    f.request(binding = abandoned.identity.binding).use { fresh ->
                        success(f.stage(fresh)); failure(VaultJournalFailure.Revoked, f.stage(abandoned))
                    }
                    assertEquals(3L, f.count("secret_operations"))
                }
            }
        }
    }

    @Test fun forgedCurrentReferenceBlocksDeletion() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            success(f.open())
            f.request().use { request ->
                reserve(f, request)
                f.mutate("UPDATE secret_bindings SET currentGeneration=(SELECT generation FROM secret_generations)")
                failure(VaultJournalFailure.RecoveryRequired, f.owner!!.abandonReservation(request))
                assertTrue(f.record().exists())
                assertTrue(KeystoreRecords(f.context).inspect(f.generationKey()) is VaultCryptoResult.Success)
            }
        }
    }

    private suspend fun reserve(f: VaultJournalFixture, request: SecretRequest, cut: VaultJournalStep = VaultJournalStep.BeforeStageCommit) {
        VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("synthetic cut") }
        failure(VaultJournalFailure.OutcomeUnknown, f.stage(request)); VaultJournalProbe.callback = null
    }

    private suspend fun completed(f: VaultJournalFixture, request: SecretRequest) {
        failure(VaultJournalFailure.Revoked, f.stage(request))
        assertEquals(CryptoFailure.MissingKey, (KeystoreRecords(f.context).inspect(f.generationKey()) as VaultCryptoResult.Failure).reason)
        assertFalse(f.record().exists())
        f.query { db -> db.prepare("SELECT phase,terminalResult FROM secret_operations").use {
            check(it.step()); assertEquals(6L, it.getLong(0)); assertEquals(1L, it.getLong(1))
        } }
    }
}
