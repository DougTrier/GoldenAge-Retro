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
import com.goldenageretro.persistence.ProviderResult
import com.goldenageretro.security.VaultJournalFixture.Companion.failure
import com.goldenageretro.security.VaultJournalFixture.Companion.success
import com.goldenageretro.security.VaultRevisionFixtures.activate
import com.goldenageretro.security.VaultRevisionFixtures.rows
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Pressure, hostile stored state and actual OS/ordinary-recovery boundaries remain fail-closed. */
class ProviderForgetBoundaryTest {
    private suspend fun fixture(action: suspend (ProviderActivationFixture) -> Unit) {
        val f = ProviderActivationFixture(); var passed = false
        try { success(f.vault.open()); action(f); passed = true } finally { f.finish(passed) }
    }
    private suspend fun request(f: ProviderActivationFixture, provider: UUID): SecretRequest =
        checkNotNull(success(f.owner.observeProviderForget(provider, f.ordinary))).request(UUID.randomUUID())
    private suspend fun fence(f: ProviderActivationFixture, request: SecretRequest) {
        VaultJournalProbe.callback = { step, _ -> if (step == VaultJournalStep.ForgetFenced) throw IOException("synthetic fence reply") }
        try { failure(VaultJournalFailure.OutcomeUnknown, f.owner.forgetProvider(request, f.ordinary)) }
        finally { VaultJournalProbe.callback = null }
    }

    @Test fun receiptReservationStopsPutBeforeForgetAndPreservesTotalCeiling() = runBlocking {
        for (count in listOf(9_840, 10_000)) fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            request(f, config.providerId).use { forget ->
                fillReceiptAccounting(f, count)
                f.vault.request().use { failure(VaultJournalFailure.BudgetExceeded, f.vault.stage(it)) }
                val before = rows(f)
                if (count == 9_840) {
                    success(f.owner.forgetProvider(forget, f.ordinary)); assertEquals(9_841L, f.vault.count("secret_operations"))
                } else {
                    failure(VaultJournalFailure.BudgetExceeded, f.owner.forgetProvider(forget, f.ordinary))
                    assertEquals(before, rows(f)); assertNotNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                }
            }
        }
    }

    /** Synthetic terminal accounting rows, not10k real cryptographic operations or reclaimable receipts. */
    private suspend fun fillReceiptAccounting(f: ProviderActivationFixture, total: Int) {
        val operation = f.vault.query { db -> db.prepare("SELECT hex(operation) FROM secret_operations").use { check(it.step()); it.getText(0) } }
        f.vault.closeOwner()
        f.vault.execute("WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM n WHERE x<${total - 1}) " +
            "INSERT INTO secret_operations SELECT s.epoch,randomblob(16),100+n.x,s.kind,s.binding,s.expectedBindingRevision," +
            "s.expectedSecretRevision,s.requestMac,s.generation,s.phase,s.ordinaryReferenceReceipt,s.terminalResult,s.encodedBytes " +
            "FROM secret_operations s,n WHERE s.operation=X'$operation'")
        f.vault.execute("UPDATE vault_meta SET nextOrdinal=${total + 100}")
        success(f.vault.open()); assertEquals(total.toLong(), f.vault.count("secret_operations"))
    }

    @Test fun malformedDurableForgetRelationshipsCannotDeleteKeyOrClearOrdinaryState() = runBlocking {
        for (mutation in listOf("UPDATE secret_operations SET expectedSecretRevision=9 WHERE kind=3",
            "UPDATE secret_operations SET terminalResult=4 WHERE kind=3",
            "UPDATE secret_operations SET ordinaryReferenceReceipt=zeroblob(49) WHERE kind=3",
            "UPDATE secret_bindings SET secretRevision=9",
            "UPDATE secret_generations SET lastError=3")) fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config); val key = f.vault.generationKey()
            request(f, config.providerId).use { forget ->
                fence(f, forget); f.vault.mutate(mutation); val before = rows(f)
                failure(VaultJournalFailure.RecoveryRequired, f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
                assertEquals(before, rows(f)); assertEquals(reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun counterExhaustionAfterFenceRetainsMaterialAndOrdinaryReference() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); val reference = activate(f, config); val key = f.vault.generationKey()
            request(f, config.providerId).use { forget ->
                fence(f, forget); f.vault.mutate("UPDATE vault_meta SET revision=${Long.MAX_VALUE}"); val before = rows(f)
                failure(VaultJournalFailure.BudgetExceeded, f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
                assertEquals(before, rows(f)); assertEquals(reference, checkNotNull(f.ordinary.read(config.providerId).record).reference)
                assertTrue(KeystoreRecords(f.vault.context).inspect(key) is VaultCryptoResult.Success)
            }
        }
    }

    @Test fun actualFileRemovalDenialKeepsPendingIntentAndResumesAfterPermissionRestoration() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            request(f, config.providerId).use { forget ->
                val records = File(f.vault.directory, "records"); val mode = Os.lstat(records.path).st_mode and 511
                try {
                    Os.chmod(records.path, 320) // Owned synthetic directory: no write, so final bundle unlink gets EACCES.
                    val result = f.owner.forgetProvider(forget, f.ordinary)
                    assertTrue(result is VaultJournalResult.Failure)
                    assertEquals(5L, VaultRevisionFixtures.scalar(f, "SELECT phase FROM secret_operations WHERE kind=3"))
                    assertNull(checkNotNull(f.ordinary.read(config.providerId).record).reference)
                    assertEquals(CryptoFailure.MissingKey,
                        (KeystoreRecords(f.vault.context).inspect(f.vault.generationKey()) as VaultCryptoResult.Failure).reason)
                } finally { Os.chmod(records.path, mode) }
                f.reopen(); success(f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
                assertEquals(6L, VaultRevisionFixtures.scalar(f, "SELECT phase FROM secret_operations WHERE kind=3"))
            }
        }
    }

    @Test fun unexpectedBundleMemberSurvivesAndBlocksCompletion() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            val extra = File(f.vault.record().parentFile, "unexpected"); extra.writeBytes(byteArrayOf(7, 2, 4))
            request(f, config.providerId).use { forget ->
                failure(VaultJournalFailure.RecoveryRequired, f.owner.forgetProvider(forget, f.ordinary))
                assertArrayEquals(byteArrayOf(7, 2, 4), extra.readBytes())
                assertEquals(5L, VaultRevisionFixtures.scalar(f, "SELECT phase FROM secret_operations WHERE kind=3"))
                assertTrue(extra.delete()) // Only this test-created obstruction, never a production repair.
                success(f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
            }
        }
    }

    @Test fun actualOrdinaryGenerationRecoveryPreservesConfigurationAndPendingForget() = runBlocking {
        fixture { f ->
            val config = f.configuration(enabled = true); activate(f, config)
            request(f, config.providerId).use { forget ->
                fence(f, forget)
                val field = f.ordinary.javaClass.getDeclaredField("owner").apply { isAccessible = true }
                val owner = checkNotNull(field.get(f.ordinary))
                val inventory = checkNotNull(invokeRecovery(owner, "inspectRecovery"))
                val candidates = inventory.javaClass.getMethod("getCandidates").invoke(inventory) as List<*>
                invokeRecovery(owner, "recover", checkNotNull(candidates.single()), UUID.randomUUID())
                val recovered = checkNotNull(f.ordinary.read(config.providerId).record)
                assertNull(recovered.reference); assertArrayEquals(config.encode(), recovered.configuration.encode())
                success(f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
                val after = checkNotNull(f.ordinary.read(config.providerId).record)
                assertEquals(recovered.revision, after.revision); assertArrayEquals(config.encode(), after.configuration.encode())
                val status = f.ordinary.status()
                assertTrue(f.ordinary.change(com.goldenageretro.persistence.ProviderCommand(status.generation, status.epoch,
                    UUID.randomUUID(), after.revision, com.goldenageretro.persistence.ProviderMutation.Remove(config.providerId))) is ProviderResult.Durable)
                success(f.owner.resumeProviderForget(forget.identity.epoch, forget.identity.operation, f.ordinary))
            }
        }
    }

    /** Test-only access to the actual existing recovery adapter; no new production interface. */
    private suspend fun invokeRecovery(owner: Any, name: String, vararg arguments: Any): Any? =
        suspendCoroutineUninterceptedOrReturn { continuation ->
            val method = owner.javaClass.methods.single { it.name == name && it.parameterTypes.size == arguments.size + 1 }
            try { method.invoke(owner, *arguments, continuation) }
            catch (error: InvocationTargetException) { throw checkNotNull(error.cause) }
        }
}
