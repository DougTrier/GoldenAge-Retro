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
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.goldenageretro.persistence.*
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real normal-open calls and ordinary credentials against production-prepared selected roots. */
class VaultSelectedOwnerTest {
    private suspend fun selected(action: suspend (VaultPhaseFixture) -> Unit) {
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            success(f.publish(VaultPhaseKind.Completion))
            VaultJournalProbe.failure = { throw AssertionError("Selected-owner failure", it) }
            try { action(f) } finally { VaultJournalProbe.failure = null }
            f.checkPreserved()
        }
    }

    @Test fun normalOpenSupportsActualProviderUseReopenAndForgetInSelectedRoot() = runBlocking {
        selected { f ->
            val ordinaryContext = object : ContextWrapper(f.context) {
                override fun getApplicationContext(): Context = this
                override fun getDatabasePath(name: String): File {
                    if (name == "selected-provider.db") return File(f.layout.sandbox, name)
                    val path = File(name).canonicalFile
                    require(File(name).isAbsolute && path.toPath().startsWith(f.layout.sandbox.canonicalFile.toPath()))
                    require(path.name == "database.db")
                    return path
                }
            }
            val ordinary = ProviderStore.open(ordinaryContext, "selected-provider.db")
            var owner = success(VaultJournal.open(f.context))
            try {
                val status = success(owner.status())
                assertEquals(f.intent.candidate.vault, status.vault)
                assertSame(owner, success(VaultJournal.open(f.context)))
                success(owner.bindProviderStore(ordinary))
                val config = checkNotNull(ProviderConnection.create(UUID.randomUUID(), "Synthetic", true,
                    "https://example.com", ProviderNetworkScope.PublicInternet, ProviderAuthentication.Bearer))
                val secret = byteArrayOf(19, 21, 23)
                val request = checkNotNull(SecretRequest.create(SecretRequestIdentity(status.vault, status.epoch,
                    UUID.randomUUID(), config.providerId, 0, 0, SecretPurpose.ProviderCredential,
                    SecretOperationKind.Put), checkNotNull(config.credentialScope()), secret))
                request.use {
                    val staged = success(owner.stage(it))
                    val reference = ProviderCredentialReference(staged.context.vault, staged.context.generation,
                        staged.context.revision)
                    val state = ordinary.status()
                    assertTrue(ordinary.change(ProviderCommand(state.generation, state.epoch,
                        it.identity.operation, 0, ProviderMutation.Put(config, reference))) is ProviderResult.Durable)
                    success(owner.reconcileProvider(it.identity.epoch, it.identity.operation, ordinary))
                    success(owner.withProviderSecret(ordinary, config.providerId, reference) { _, bytes ->
                        assertArrayEquals(secret, bytes)
                    })
                    val completed = f.target(VaultPhaseKind.Completion)
                    val retained = File(f.layout.sandbox, "handoff-completion")
                    VaultJournalProbe.callback = { step, _ ->
                        if (step == VaultJournalStep.ProviderLeaseReady) Os.rename(completed.path, retained.path)
                    }
                    try {
                        try {
                            owner.withProviderSecret(ordinary, config.providerId, reference) { _, _ ->
                                fail("Changed selection must not release the secret to its caller")
                            }
                            fail("The acquired lease must be cancelled")
                        } catch (_: CancellationException) { /* Structured lease cancellation is observable. */ }
                    } finally {
                        VaultJournalProbe.callback = null
                        Os.rename(retained.path, completed.path)
                    }
                    success(owner.close())
                    owner = success(VaultJournal.open(f.context))
                    assertEquals(status.vault, success(owner.status()).vault)
                    success(owner.withProviderSecret(ordinary, config.providerId, reference) { _, bytes ->
                        assertArrayEquals(secret, bytes)
                    })
                    val target = checkNotNull(success(owner.observeProviderForget(config.providerId, ordinary)))
                    target.request(UUID.randomUUID()).use { forget -> success(owner.forgetProvider(forget, ordinary)) }
                    val after = checkNotNull(ordinary.read(config.providerId).record)
                    assertNull(after.reference)
                    assertEquals(config.name, after.configuration.name)
                }
                assertFalse(File(f.layout.sandbox, "credential-vault/v1").exists())
            } finally {
                try { success(owner.close()) } finally {
                    ordinary.close()
                    // Exact synthetic candidate rows identify keys created by this test only.
                    BundledSQLiteDriver().open(f.prepared.database.path).use { db ->
                        db.prepare("SELECT keyId FROM secret_generations").use { rows ->
                            while (rows.step()) successCrypto(KeystoreRecords(f.context).deleteRevoked(
                                GenerationKey(VaultSql.id(rows.getBlob(0)))))
                        }
                    }
                }
            }
        }
    }

    @Test fun incompleteSelectionNeverFallsBackOrCreatesLegacyRoot() = runBlocking {
        VaultPhaseFixture.create(VaultPhaseKind.Completion).use { f ->
            failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
            assertFalse(File(f.layout.sandbox, "credential-vault/v1").exists())
            f.checkPreserved()
        }
    }

    @Test fun missingSelectedDatabaseRefusesWithoutRecreatingIt() = runBlocking {
        selected { f ->
            val old = File(f.layout.sandbox, "retained-journal")
            Os.rename(f.prepared.database.path, old.path)
            failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
            assertFalse(f.prepared.database.exists())
            assertTrue(old.length() > 0)
        }
    }

    @Test fun changedCachedControlsFenceWorkButStillAllowClose() = runBlocking {
        selected { f ->
            val owner = success(VaultJournal.open(f.context))
            val completed = f.target(VaultPhaseKind.Completion)
            val retained = File(f.layout.sandbox, "retained-completion")
            Os.rename(completed.path, retained.path)
            try {
                failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
                failure(VaultJournalFailure.RecoveryRequired, owner.status())
            } finally {
                success(owner.close())
                Os.rename(retained.path, completed.path)
            }
            val reopened = success(VaultJournal.open(f.context))
            try { assertEquals(f.intent.candidate.vault, success(reopened.status()).vault) }
            finally { success(reopened.close()) }
        }
    }

    @Test fun cachedOwnerRejectsSameBytesInSubstitutedDatabaseInode() = runBlocking {
        selected { f ->
            val owner = success(VaultJournal.open(f.context))
            val database = f.prepared.database
            val retained = File(f.layout.sandbox, "retained-selected-db")
            Os.rename(database.path, retained.path)
            VaultArchiveFixture.write(database, retained.readBytes())
            try {
                failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
                failure(VaultJournalFailure.RecoveryRequired, owner.status())
            } finally {
                success(owner.close())
                // Restore the exact original fixture inode before its ordinary cleanup inspection.
                val substituted = File(f.layout.sandbox, "substituted-selected-db")
                Os.rename(database.path, substituted.path)
                Os.rename(retained.path, database.path)
            }
        }
    }

    /**
     * A legacy cached owner can no longer arise, because normal opening refuses v1 instead of
     * adopting it. That refusal is the security property this replaces the old premise with:
     * retained v1 never becomes an owner, and a refusal leaves no cached owner behind either.
     */
    @Test fun retainedLegacyIsRefusedAndNeverBecomesACachedOwner() = runBlocking {
        VaultJournalFixture().use { f ->
            val files = (VaultFiles.open(f.context, allowCreate = true) as VaultFileResult.Success).value
            assertTrue(files.prepareJournal(allowCreate = true) is VaultFileResult.Success)
            failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
            failure(VaultJournalFailure.RecoveryRequired, VaultJournal.open(f.context))
            assertFalse("refusal must not create a v2 container",
                File(f.sandbox, "credential-vault/v2").exists())
        }
    }

    @Test fun selectionChangedDuringAdmittedOperationCannotAcknowledgeSuccess() = runBlocking {
        selected { f ->
            val owner = success(VaultJournal.open(f.context))
            val completed = f.target(VaultPhaseKind.Completion)
            val retained = File(f.layout.sandbox, "during-operation-completion")
            VaultJournalProbe.callback = { step, _ ->
                if (step == VaultJournalStep.WriterQualified) Os.rename(completed.path, retained.path)
            }
            try { failure(VaultJournalFailure.OutcomeUnknown, owner.status()) }
            finally {
                VaultJournalProbe.callback = null
                success(owner.close())
                Os.rename(retained.path, completed.path)
            }
        }
    }

    private fun successCrypto(result: VaultCryptoResult<Unit>) {
        assertTrue(result is VaultCryptoResult.Success)
    }
}
