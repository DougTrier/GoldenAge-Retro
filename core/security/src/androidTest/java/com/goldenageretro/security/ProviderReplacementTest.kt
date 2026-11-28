/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Real replacement fences and cleanup, preserving the replacement and unrelated ordinary intent. */
class ProviderReplacementTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); withTimeout(60_000) { action(f) }; passed = true } finally { f.finish(passed) }
    }

    private suspend fun activate(f: ProviderActivationFixture, config: ProviderConnection,
        prior: ProviderCredentialReference? = null, secret: String = "new-secret"): ProviderCredentialReference {
        success(f.owner.bindProviderStore(f.ordinary))
        val expected = f.ordinary.read(config.providerId).record?.revision ?: 0
        return f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()), secret = secret.toByteArray(),
            expectedBinding = expected, expectedSecret = prior?.secretRevision ?: 0).use { request ->
            val staged = f.commit(request, config); success(f.reconcile(request))
            ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
        }
    }

    private fun key(f: ProviderActivationFixture, ref: ProviderCredentialReference): GenerationKey = f.vault.query { db ->
        db.prepare("SELECT keyId FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(ref.generation)); check(it.step()); GenerationKey(VaultSql.id(it.getBlob(0)))
        }
    }
    private fun record(f: ProviderActivationFixture, ref: ProviderCredentialReference): File = f.vault.query { db ->
        db.prepare("SELECT recordId FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(ref.generation)); check(it.step())
            File(f.vault.directory, "records/${VaultSql.id(it.getBlob(0))}.record/envelope.bin")
        }
    }
    private fun state(f: ProviderActivationFixture, ref: ProviderCredentialReference): Long = f.vault.query { db ->
        db.prepare("SELECT state FROM secret_generations WHERE generation=?").use {
            it.bindBlob(1, VaultSql.bytes(ref.generation)); check(it.step()); it.getLong(0)
        }
    }
    private suspend fun usable(f: ProviderActivationFixture, config: ProviderConnection, ref: ProviderCredentialReference, secret: String = "new-secret") {
        success(f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, bytes -> assertArrayEquals(secret.toByteArray(), bytes) })
    }

    @Test fun replacementReopenAndSecondReplacementPreserveNewAndNeighborCredentials() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config, secret = "old")
            val neighborConfig = f.configuration(enabled = true); val neighbor = activate(f, neighborConfig, secret = "neighbor")
            val oldKey = key(f, old); val oldFile = record(f, old); val oldBytes = oldFile.readBytes()
            val nextConfig = f.configuration(config.providerId, enabled = true, origin = "https://example.org")
            val next = activate(f, nextConfig, old); assertEquals(5L, state(f, old)); assertArrayEquals(oldBytes, oldFile.readBytes())
            assertTrue(KeystoreRecords(f.vault.context).inspect(oldKey) is VaultCryptoResult.Success)
            f.reopen(); usable(f, nextConfig, next); usable(f, neighborConfig, neighbor, "neighbor")
            failure(VaultJournalFailure.Revoked, f.owner.withProviderSecret(f.ordinary, config.providerId, old) { _, _ -> fail("Old use") })
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); assertFalse(oldFile.exists()); assertEquals(6L, state(f, old))
            val last = activate(f, nextConfig, next, "last")
            success(f.owner.retireReplacedProvider(next.generation, f.ordinary)); usable(f, nextConfig, last, "last")
            usable(f, neighborConfig, neighbor, "neighbor"); success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
        }
    }

    @Test fun delayedOldClientCleanupBlocksDeletionButNewUseContinues() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config, secret = "old")
            val oldKey = key(f, old); val oldFile = record(f, old)
            val ready = CompletableDeferred<Unit>(); val cleanup = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            var held: ByteArray? = null
            val worker = launch { f.owner.withProviderSecret(f.ordinary, config.providerId, old) { _, bytes ->
                held = bytes; ready.complete(Unit)
                try { awaitCancellation() } finally { withContext(NonCancellable) {
                    cleanup.complete(Unit); release.await(); assertArrayEquals("old".toByteArray(), bytes)
                } }
            } }
            val next: ProviderCredentialReference
            try {
                ready.await(); next = activate(f, config, old); cleanup.await()
                failure(VaultJournalFailure.Busy, f.owner.retireReplacedProvider(old.generation, f.ordinary))
                assertTrue(oldFile.exists()); assertTrue(KeystoreRecords(f.vault.context).inspect(oldKey) is VaultCryptoResult.Success)
                usable(f, config, next)
            } finally { release.complete(Unit); worker.join() }
            assertTrue(checkNotNull(held).all { it == 0.toByte() }); success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
            usable(f, config, next)
        }
    }

    @Test fun historicalActivationAndOldPutReplayCannotReinstateReplacedAuthority() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true)
            f.request(config).use { first ->
                val staged = f.commit(first, config); val before = success(f.reconcile(first))
                val old = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                val next = activate(f, config, old)
                assertEquals(before.proof, success(f.reconcile(first)).proof)
                failure(VaultJournalFailure.Revoked, f.owner.stage(first))
                success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
                assertEquals(before.proof, success(f.reconcile(first)).proof)
                failure(VaultJournalFailure.Revoked, f.owner.stage(first)); usable(f, config, next)
                assertEquals(next, checkNotNull(f.ordinary.read(config.providerId).record).reference)
            }
        }
    }

    @Test fun laterOrdinaryClearPreventsStagedOrReferencedReplacementActivation() = runBlocking {
        for (referenced in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            val expected = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()), expectedBinding = expected,
                expectedSecret = old.secretRevision).use { request ->
                f.commit(request, config)
                if (referenced) {
                    VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeActivationCommit) throw IOException("Synthetic cut") }
                    failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                }
                val row = checkNotNull(f.ordinary.read(config.providerId).record)
                assertTrue(f.put(config, null, row.revision) is ProviderResult.Durable)
                failure(VaultJournalFailure.Conflict, f.reconcile(request)); assertEquals(4L, state(f, old))
                assertTrue(KeystoreRecords(f.vault.context).inspect(key(f, old)) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun unknownScopeNeverRevokesCurrentGeneration() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            val expected = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = "wrong-scope".toByteArray(), expectedBinding = expected,
                expectedSecret = old.secretRevision).use { request ->
                f.commit(request, config); failure(VaultJournalFailure.Conflict, f.reconcile(request))
                assertEquals(4L, state(f, old)); assertTrue(KeystoreRecords(f.vault.context).inspect(key(f, old)) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun activeTargetWrongStoreAndAliasedOldReferenceRefuseCleanup() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config); val next = activate(f, config, old)
            failure(VaultJournalFailure.UnsupportedState, f.owner.retireReplacedProvider(next.generation, f.ordinary))
            f.withOtherStore { failure(VaultJournalFailure.Conflict, f.owner.retireReplacedProvider(old.generation, it)) }
            val alias = f.configuration(enabled = true)
            assertTrue(f.put(alias, old.copy(secretRevision = 99)) is ProviderResult.Durable)
            failure(VaultJournalFailure.Conflict, f.owner.retireReplacedProvider(old.generation, f.ordinary))
            assertTrue(KeystoreRecords(f.vault.context).inspect(key(f, old)) is VaultCryptoResult.Success)
            val row = checkNotNull(f.ordinary.read(alias.providerId).record)
            assertTrue(f.put(alias, null, row.revision) is ProviderResult.Durable)
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); usable(f, config, next)
        }
    }

    @Test fun everyRetirementFaultPreservesReplacementAndExactRetryCompletes() = runBlocking {
        for (cut in listOf(VaultJournalStep.ReplacedKeyDeleted, VaultJournalStep.ReplacedFilesRemoved,
            VaultJournalStep.BeforeReplacedCommit, VaultJournalStep.ReplacedCommitted)) fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config); val next = activate(f, config, old)
            val currentBytes = record(f, next).readBytes()
            VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("Synthetic cut") }
            failure(VaultJournalFailure.OutcomeUnknown, f.owner.retireReplacedProvider(old.generation, f.ordinary))
            VaultJournalProbe.callback = null; f.reopen()
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); assertEquals(6L, state(f, old))
            assertArrayEquals(currentBytes, record(f, next).readBytes()); usable(f, config, next)
        }
    }

    @Test fun epochExpiryCannotPrunePendingRetirementAndFinishedMixedBatchPreservesActiveKey() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config); val next = activate(f, config, old)
            val epochKey = f.vault.epochKey(); success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            failure(VaultJournalFailure.Busy, f.owner.retireAdmissionEpoch(f.ordinary))
            assertTrue(KeystoreRequestMac(f.vault.context).inspect(epochKey) is VaultCryptoResult.Success)
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
            failure(VaultJournalFailure.RecoveryRequired, f.owner.retireAdmissionEpoch())
            assertEquals(2, success(f.owner.retireAdmissionEpoch(f.ordinary)).removedReceipts)
            assertEquals(1L, f.vault.count("secret_generations")); usable(f, config, next)
        }
    }

    @Test fun detachedOriginalReceiptGetsExplicitTombstoneReclamation() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch)); success(f.owner.retireAdmissionEpoch())
            val next = activate(f, config, old)
            assertEquals(0, success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed)
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
            val alias = f.configuration(); assertTrue(f.put(alias, old) is ProviderResult.Durable)
            failure(VaultJournalFailure.Conflict, f.owner.reclaimReplacedGenerations(f.ordinary))
            val row = checkNotNull(f.ordinary.read(alias.providerId).record)
            assertTrue(f.put(alias, null, row.revision) is ProviderResult.Durable)
            val result = success(f.owner.reclaimReplacedGenerations(f.ordinary)); assertEquals(1, result.removed); assertFalse(result.more)
            assertEquals(0, success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed); usable(f, config, next)
        }
    }

    @Test fun missingMacOrAlreadyMissingOldAesDoesNotBlockDurablyFencedCleanup() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config); val next = activate(f, config, old)
            assertTrue(KeystoreRequestMac(f.vault.context).deleteRetired(f.vault.epochKey()) is VaultCryptoResult.Success)
            assertTrue(KeystoreRecords(f.vault.context).deleteRevoked(key(f, old)) is VaultCryptoResult.Success)
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); usable(f, config, next)
        }
    }

    @Test fun overflowRefusesBeforeOldKeyDeletion() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config); val next = activate(f, config, old)
            val oldKey = key(f, old); f.vault.mutate("UPDATE vault_meta SET revision=9223372036854775807")
            failure(VaultJournalFailure.BudgetExceeded, f.owner.retireReplacedProvider(old.generation, f.ordinary))
            assertTrue(KeystoreRecords(f.vault.context).inspect(oldKey) is VaultCryptoResult.Success); usable(f, config, next)
        }
    }

    @Test fun staleSecretRevisionCannotReplaceCurrentGeneration() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            val current = activate(f, config, old)
            val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                expectedBinding = revision, expectedSecret = old.secretRevision).use { stale ->
                failure(VaultJournalFailure.Conflict, f.owner.stage(stale))
            }
            assertEquals(4L, state(f, current)); usable(f, config, current)
        }
    }

    @Test fun everyReplacementFaultAndLostReplyPreservesAtomicFenceAndExactHistory() = runBlocking {
        for (cut in listOf(VaultJournalStep.ProviderObserved, VaultJournalStep.BeforeReferenceCommit,
            VaultJournalStep.ReferenceCommitted, VaultJournalStep.BeforeActivationCommit, VaultJournalStep.ActivationCommitted)) fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            val oldKey = key(f, old); val oldBytes = record(f, old).readBytes()
            // A later label edit is not a credential revision and must not prevent a valid replacement.
            val row = checkNotNull(f.ordinary.read(config.providerId).record)
            val renamed = f.configuration(config.providerId, "Retained later label", true)
            assertTrue(f.put(renamed, old, row.revision) is ProviderResult.Durable)
            val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(renamed.credentialScope()),
                expectedBinding = revision, expectedSecret = old.secretRevision).use { request ->
                val staged = f.commit(request, renamed)
                val next = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("Synthetic replacement cut") }
                failure(VaultJournalFailure.OutcomeUnknown, f.reconcile(request)); VaultJournalProbe.callback = null
                f.reopen()
                assertEquals(if (cut == VaultJournalStep.ActivationCommitted) 5L else 4L, state(f, old))
                assertArrayEquals(oldBytes, record(f, old).readBytes())
                assertTrue(KeystoreRecords(f.vault.context).inspect(oldKey) is VaultCryptoResult.Success)
                val receipt = success(f.reconcile(request)); val revisionAfter = success(f.owner.status()).revision
                assertEquals(receipt.proof, success(f.reconcile(request)).proof)
                assertEquals(revisionAfter, success(f.owner.status()).revision)
                assertEquals(5L, state(f, old)); usable(f, renamed, next, "synthetic-secret-canary")
            }
        }
    }

    @Test fun cancellationAfterAdmittedReplacementStillLeavesRecoverableFence() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                expectedBinding = revision, expectedSecret = old.secretRevision).use { request ->
                val staged = f.commit(request, config)
                val job = launch(start = CoroutineStart.LAZY) { f.reconcile(request) }
                VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.BeforeActivationCommit) job.cancel() }
                job.start(); job.join(); VaultJournalProbe.callback = null
                assertTrue(job.isCancelled); f.reopen(); assertEquals(5L, state(f, old))
                success(f.reconcile(request)); success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
                usable(f, config, ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision),
                    "synthetic-secret-canary")
            }
        }
    }

    @Test fun replacementAndRetirementPreserveUnrelatedLiveLease() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            val neighborConfig = f.configuration(enabled = true); val neighbor = activate(f, neighborConfig, secret = "neighbor")
            val ready = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var held: ByteArray? = null
            val worker = launch { success(f.owner.withProviderSecret(f.ordinary, neighborConfig.providerId, neighbor) { _, bytes ->
                held = bytes; ready.complete(Unit); release.await(); assertArrayEquals("neighbor".toByteArray(), bytes)
            }) }
            try {
                ready.await(); val next = activate(f, config, old)
                success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); assertTrue(worker.isActive)
                usable(f, config, next); assertArrayEquals("neighbor".toByteArray(), held)
            } finally { release.complete(Unit); worker.join() }
            assertTrue(checkNotNull(held).all { it == 0.toByte() })
        }
    }

    @Test fun detachedReclamationIsBoundedToThirtyTwoAndPreservesThirtyThreeActiveReplacements() = runBlocking {
        fixture { f ->
            val configs = List(33) { f.configuration(enabled = true) }
            val originals = configs.map { activate(f, it) }
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch))
            assertEquals(32, success(f.owner.retireAdmissionEpoch()).removedReceipts)
            assertEquals(1, success(f.owner.retireAdmissionEpoch()).removedReceipts)
            val current = configs.indices.map { index ->
                activate(f, configs[index], originals[index]).also {
                    success(f.owner.retireReplacedProvider(originals[index].generation, f.ordinary))
                }
            }
            val first = success(f.owner.reclaimReplacedGenerations(f.ordinary)); assertEquals(32, first.removed); assertTrue(first.more)
            assertEquals(34L, f.vault.count("secret_generations"))
            f.reopen()
            val last = success(f.owner.reclaimReplacedGenerations(f.ordinary)); assertEquals(1, last.removed); assertFalse(last.more)
            assertEquals(33L, f.vault.count("secret_generations")); assertEquals(33L, f.vault.count("secret_bindings"))
            configs.indices.forEach { usable(f, configs[it], current[it]) }
        }
    }

    @Test fun detachedReclaimCommitFaultsAndOverflowPreserveCurrentCredentials() = runBlocking {
        for (cut in listOf(VaultJournalStep.BeforeReplacedReclaimCommit, VaultJournalStep.ReplacedReclaimed)) fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch)); success(f.owner.retireAdmissionEpoch())
            val next = activate(f, config, old); success(f.owner.retireReplacedProvider(old.generation, f.ordinary))
            val before = success(f.owner.status()).revision
            f.vault.mutate("UPDATE vault_meta SET revision=9223372036854775807")
            failure(VaultJournalFailure.BudgetExceeded, f.owner.reclaimReplacedGenerations(f.ordinary))
            assertEquals(2L, f.vault.count("secret_generations")); f.vault.mutate("UPDATE vault_meta SET revision=$before")
            VaultJournalProbe.callback = { step, _ -> if (step == cut) throw IOException("Synthetic reclaim cut") }
            failure(VaultJournalFailure.OutcomeUnknown, f.owner.reclaimReplacedGenerations(f.ordinary)); VaultJournalProbe.callback = null
            f.reopen(); val removed = success(f.owner.reclaimReplacedGenerations(f.ordinary)).removed
            assertEquals(if (cut == VaultJournalStep.BeforeReplacedReclaimCommit) 1 else 0, removed)
            assertEquals(1L, f.vault.count("secret_generations")); usable(f, config, next)
        }
    }

    @Test fun unexpectedRetiredBundleContentPreventsCompletionAndPreservesReplacement() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config); val next = activate(f, config, old)
            val envelope = record(f, old); val foreign = File(envelope.parentFile, "unexpected")
            foreign.writeBytes(byteArrayOf(17, 18))
            assertTrue(f.owner.retireReplacedProvider(old.generation, f.ordinary) is VaultJournalResult.Failure)
            assertEquals(5L, state(f, old)); assertArrayEquals(byteArrayOf(17, 18), foreign.readBytes())
            usable(f, config, next)
            check(foreign.delete()); success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); usable(f, config, next)
        }
    }
}
