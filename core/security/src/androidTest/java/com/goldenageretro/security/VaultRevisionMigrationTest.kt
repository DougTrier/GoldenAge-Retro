/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import com.goldenageretro.security.VaultRevisionFixtures.activate
import com.goldenageretro.security.VaultRevisionFixtures.schemaTwo
import com.goldenageretro.security.VaultRevisionFixtures.scalar
import com.goldenageretro.security.VaultRevisionFixtures.highWater
import com.goldenageretro.security.VaultRevisionFixtures.rows
import com.goldenageretro.security.VaultRevisionFixtures.materials
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Actual old-schema tables migrate without changing keys, material, ownership, receipts or logical counters. */
class VaultRevisionMigrationTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); action(f); passed = true } finally { f.finish(passed) }
    }
    @Test fun emptyOldVaultPreservesEpochIdentityAndCounters() = runBlocking {
        fixture { f ->
            val before = rows(f); schemaTwo(f); success(f.vault.open())
            assertEquals(before, rows(f)); assertEquals(3L, scalar(f, "PRAGMA user_version"))
            assertEquals(3L, scalar(f, "SELECT schemaVersion FROM vault_meta"))
        }
    }

    @Test fun pendingStageDoesNotBecomeAnActivatedRevisionDuringMigration() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true)
            f.request(config).use { request ->
                val staged = success(f.vault.stage(request)); val before = rows(f); val bytes = f.vault.record().readBytes()
                schemaTwo(f); success(f.vault.open()); assertEquals(before, rows(f)); assertEquals(0L, highWater(f, config.providerId))
                assertArrayEquals(bytes, f.vault.record().readBytes())
                f.commit(request, config); success(f.reconcile(request)); assertEquals(1L, highWater(f, config.providerId))
                val ref = ProviderCredentialReference(staged.context.vault, staged.context.generation, staged.context.revision)
                success(f.owner.withProviderSecret(f.ordinary, config.providerId, ref) { _, secret -> assertArrayEquals("synthetic-secret-canary".toByteArray(), secret) })
            }
        }
    }

    @Test fun activeReplacementAndDetachedReceiptsRetainAllPriorRowsAndMaterial() = runBlocking {
        for (detach in listOf(false, true)) fixture { f ->
            val config = f.configuration(enabled = true); val old = activate(f, config)
            if (detach) { success(f.owner.rotateAdmissionEpoch(success(f.owner.status()).epoch)); success(f.owner.retireAdmissionEpoch()) }
            val current = activate(f, config, old); val ordinary = checkNotNull(f.ordinary.read(config.providerId).record)
            val before = rows(f); val material = materials(f)
            schemaTwo(f); success(f.vault.open()); assertEquals(before, rows(f)); assertEquals(2L, highWater(f, config.providerId))
            val after = materials(f); assertEquals(material.size, after.size)
            material.indices.forEach { index ->
                assertEquals(material[index].first.id, after[index].first.id); assertArrayEquals(material[index].second, after[index].second)
                assertTrue(KeystoreRecords(f.vault.context).inspect(after[index].first) is VaultCryptoResult.Success)
            }
            assertEquals(ordinary.reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
            success(f.owner.withProviderSecret(f.ordinary, config.providerId, current) { _, secret -> assertArrayEquals("synthetic-secret-canary".toByteArray(), secret) })
            success(f.owner.retireReplacedProvider(old.generation, f.ordinary)); val latest = activate(f, config, current)
            assertEquals(3L, latest.secretRevision); assertEquals(3L, highWater(f, config.providerId))
        }
    }

    @Test fun malformedLegacyCurrentRelationshipsRefuseWithoutRewritingSource() = runBlocking {
        for (mutation in listOf("UPDATE secret_bindings SET currentGeneration=zeroblob(16)",
            "UPDATE secret_generations SET state=5,lastError=3", "UPDATE secret_generations SET secretRevision=0")) fixture { f ->
            activate(f, f.configuration(enabled = true)); val material = materials(f); schemaTwo(f); f.vault.execute(mutation)
            val before = rows(f); failure(VaultJournalFailure.OutcomeUnknown, f.vault.open())
            assertEquals(2L, scalar(f, "PRAGMA user_version")); assertEquals(2L, scalar(f, "SELECT schemaVersion FROM vault_meta"))
            assertEquals(before, rows(f))
            assertEquals(0L, scalar(f, "SELECT COUNT(*) FROM pragma_table_info('secret_bindings') WHERE name='secretRevision'"))
            for ((key, _) in material) assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
        }
    }

    @Test fun inconsistentHighWaterCannotAuthorizeUseOrNewStage() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val current = activate(f, config)
            f.vault.mutate("UPDATE secret_bindings SET secretRevision=2")
            failure(VaultJournalFailure.RecoveryRequired, f.owner.withProviderSecret(f.ordinary, config.providerId, current) { _, _ -> fail("Inconsistent use") })
            val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()), expectedBinding = revision, expectedSecret = 2).use {
                failure(VaultJournalFailure.RecoveryRequired, f.owner.stage(it))
            }
            assertEquals(1L, f.vault.count("secret_generations"))
        }
    }

    @Test fun positiveHighWaterWithoutCurrentGenerationRemainsGatedBeforeForgetImplementation() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            f.vault.mutate("UPDATE secret_bindings SET currentGeneration=NULL")
            val revision = checkNotNull(f.ordinary.read(config.providerId).record).revision
            f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()), expectedBinding = revision, expectedSecret = 1).use {
                failure(VaultJournalFailure.RecoveryRequired, f.owner.stage(it))
            }
            assertEquals(1L, f.vault.count("secret_generations")); assertEquals(1L, highWater(f, config.providerId))
        }
    }
}
