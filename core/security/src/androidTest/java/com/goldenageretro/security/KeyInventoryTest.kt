/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.SystemClock
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.security.ProviderException
import java.util.Enumeration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Real app-key resource pressure; fixture cleanup names only newly generated owned aliases. */
class KeyInventoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val access = KeystoreAccess(context)
    private val mac = KeystoreRequestMac(context)

    @Test fun readOnlyCensusRecordsCompleteCountsAndLatency() {
        val start = SystemClock.elapsedRealtimeNanos()
        val first = success(access.inventory())
        val second = success(access.inventory())
        assertEquals(first.records, second.records); assertEquals(first.epochs, second.epochs)
        assertEquals(first.examined, second.examined)
        report("KEY_CENSUS records=${first.records} epochs=${first.epochs} examined=${first.examined} " +
            "twoCallsNanos=${SystemClock.elapsedRealtimeNanos() - start}")
    }

    @Test fun fullRecordBudgetPreservesKeysAndConsumesOnlyTheAttemptedToken() {
        KeyBudgetFixture(context).use { pool ->
            val start = SystemClock.elapsedRealtimeNanos()
            pool.fillRecords()
            val before = pool.inventory()
            val cipher = KeystoreRecords(context)
            val candidate = KeyReservation.fresh()
            val later = KeyReservation.fresh()
            try {
                fixed(CryptoFailure.BudgetExceeded, cipher.provision(candidate))
                fixed(CryptoFailure.MissingKey, cipher.inspect(candidate.key))
                pool.assertOwnedKeysPresent()
                assertEquals(before.records, pool.inventory().records)
                pool.deleteRecord(0)
                fixed(CryptoFailure.InvalidInput, cipher.provision(candidate))
                success(cipher.provision(later))
                assertEquals(before.records, pool.inventory().records)
                val scope = VaultContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, SecretPurpose.ProviderCredential)
                val encrypted = success(cipher.encrypt(later.key, scope, byteArrayOf(4)))
                val plain = success(cipher.decrypt(later.key, scope, encrypted))
                assertArrayEquals(byteArrayOf(4), plain); plain.fill(0)
                report("KEY_AES_PRESSURE count=${before.records} fillRefuseFreeProvisionNanos=${SystemClock.elapsedRealtimeNanos() - start}")
            } finally {
                success(cipher.deleteRevoked(candidate.key)); success(cipher.deleteRevoked(later.key))
            }
        }
    }

    @Test fun freedEpochCapacityRequiresANewReservationAndDoesNotBlockAes() {
        KeyBudgetFixture(context).use { pool ->
            pool.fillEpochs()
            val candidate = EpochKeyReservation.fresh()
            val later = EpochKeyReservation.fresh()
            val record = KeyReservation.fresh()
            try {
                fixed(CryptoFailure.BudgetExceeded, mac.provision(candidate))
                success(KeystoreRecords(context).provision(record))
                pool.deleteEpoch(0)
                fixed(CryptoFailure.InvalidInput, mac.provision(candidate))
                success(mac.provision(later))
                success(mac.inspect(later.key))
            } finally {
                success(mac.deleteRetired(candidate.key)); success(mac.deleteRetired(later.key))
                success(KeystoreRecords(context).deleteRevoked(record.key))
            }
        }
    }

    @Test fun aliasConflictPrecedesCapacityAndDoesNotReplaceTheExistingKey() {
        KeyBudgetFixture(context).use { pool ->
            val candidate = EpochKeyReservation.fresh()
            rawMac(candidate.key.alias)
            try {
                pool.fillEpochs()
                fixed(CryptoFailure.AliasAlreadyExists, mac.provision(candidate))
                success(mac.inspect(candidate.key))
                pool.assertOwnedKeysPresent()
            } finally { success(mac.deleteRetired(candidate.key)) }
        }
    }

    @Test fun malformedPrefixAndUnrelatedActualKeysRemainUntouched() {
        val malformed = EpochKey.PREFIX + "malformed-" + UUID.randomUUID()
        val unrelated = "goldenageretro.test.census." + UUID.randomUUID()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val before = success(access.inventory())
        try {
            rawMac(malformed); rawMac(unrelated)
            val after = success(access.inventory())
            assertEquals(before.epochs + 1, after.epochs); assertEquals(before.examined + 2, after.examined)
            assertEquals(before.records, after.records)
            repeat(3) { success(access.inventory()); assertTrue(store.containsAlias(malformed)); assertTrue(store.containsAlias(unrelated)) }
        } finally { store.deleteEntry(malformed); store.deleteEntry(unrelated) }
    }

    @Test fun censusUsesTheSharedLaneAndMainThreadRefusal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { fixed(CryptoFailure.InvalidInput, access.inventory()) }
        val executor = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val owner = executor.submit<VaultCryptoResult<Unit>> { access.run {
            entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); VaultCryptoResult.Success(Unit)
        } }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            fixed(CryptoFailure.Busy, access.inventory())
        } finally { release.countDown(); success(owner.get(5, TimeUnit.SECONDS)); executor.shutdownNow() }
        success(access.inventory())
    }

    @Test fun censusProviderExceptionsAreUnavailableAndReleaseTheLane() {
        val aliases = object : Enumeration<String> {
            override fun hasMoreElements(): Boolean = throw ProviderException("private-census-canary")
            override fun nextElement(): String = error("Must not read after provider failure")
        }
        val result = access.run { VaultKeyInventory.read(aliases) }
        fixed(CryptoFailure.TemporarilyUnavailable, result)
        assertFalse(result.toString().contains("private-census-canary"))
        success(access.inventory())
    }

    @Test fun bootstrapBudgetFailureIsDurableAndExplicitlyRepairable() = runBlocking<Unit> {
        KeyBudgetFixture(context).use { pool ->
            pool.fillEpochs()
            VaultJournalFixture().use { f ->
                // Genesis cannot provision an admission key while the pool is full. The failure
                // is durable and resumable rather than repairable: the half-built vault is
                // recognized and completed on retry once the budget frees, which is the same
                // property the old bootstrap expressed through an explicit repair.
                VaultJournalFixture.failure(VaultJournalFailure.BudgetExceeded, f.open())
                VaultJournalFixture.failure(VaultJournalFailure.BudgetExceeded, f.open())
                pool.deleteEpoch(0)
                val owner = VaultJournalFixture.success(f.open())
                assertEquals(1L, f.count("admission_epochs")); assertEquals(0L, f.count("secret_generations"))
                VaultJournalFixture.success(owner.status())
                // The key the completed genesis provisioned is live, not a stranded alias.
                assertTrue(mac.inspect(f.epochKey()) is VaultCryptoResult.Success)
                f.closeOwner(); VaultJournalFixture.success(f.open())
            }
        }
    }

    @Test fun stageBudgetFailureCannotRegenerateItsMissingReservedKey() = runBlocking<Unit> {
        VaultJournalFixture().use { f ->
            val owner = VaultJournalFixture.success(f.open())
            KeyBudgetFixture(context).use { pool ->
                pool.fillRecords()
                f.request().use { request ->
                    VaultJournalFixture.failure(VaultJournalFailure.BudgetExceeded, f.stage(request))
                    val original = f.generationKey()
                    fixed(CryptoFailure.MissingKey, KeystoreRecords(context).inspect(original))
                    assertEquals(1L, f.count("secret_operations")); assertFalse(f.record().exists())
                    pool.deleteRecord(0)
                    VaultJournalFixture.failure(VaultJournalFailure.ReauthenticationRequired, f.stage(request))
                    VaultJournalFixture.success(owner.abandonReservation(request))
                    f.request().use { fresh -> VaultJournalFixture.success(f.stage(fresh)) }
                    fixed(CryptoFailure.MissingKey, KeystoreRecords(context).inspect(original))
                }
            }
        }
    }

    private fun fixed(expected: CryptoFailure, result: VaultCryptoResult<*>) {
        assertTrue("Expected fixed failure: $result", result is VaultCryptoResult.Failure)
        assertEquals(expected, (result as VaultCryptoResult.Failure).reason)
    }

    @Test fun competingProvisionersCannotBothConsumeTheLastEpochSlot() {
        KeyBudgetFixture(context).use { pool ->
            pool.fillEpochs(); pool.deleteEpoch(0)
            val first = EpochKeyReservation.fresh(); val second = EpochKeyReservation.fresh()
            val executor = Executors.newFixedThreadPool(2)
            val start = CountDownLatch(1)
            try {
                val attempts = listOf(first, second).map { reservation -> executor.submit<VaultCryptoResult<KeySecurity>> {
                    check(start.await(5, TimeUnit.SECONDS)); KeystoreRequestMac(context).provision(reservation)
                } }
                start.countDown()
                val results = attempts.map { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, results.count { it is VaultCryptoResult.Success })
                val refused = results.filterIsInstance<VaultCryptoResult.Failure>().single()
                assertTrue(refused.reason in setOf(CryptoFailure.Busy, CryptoFailure.BudgetExceeded))
                assertEquals(4, pool.inventory().epochs)
            } finally {
                start.countDown(); executor.shutdownNow()
                success(mac.deleteRetired(first.key)); success(mac.deleteRetired(second.key))
            }
        }
    }

    @Test fun refusedReplacementPreservesActualOrdinaryReferenceAndActiveUse() = runBlocking<Unit> {
        val f = ProviderActivationFixture(); var passed = false
        try {
            VaultJournalFixture.success(f.vault.open())
            val config = f.configuration(enabled = true)
            val reference = VaultRevisionFixtures.activate(f, config)
            val before = f.ordinary.read(config.providerId)
            KeyBudgetFixture(context).use { pool ->
                pool.fillRecords()
                f.vault.request(binding = config.providerId, scope = checkNotNull(config.credentialScope()),
                    expectedBinding = checkNotNull(before.record).revision, expectedSecret = reference.secretRevision).use { request ->
                    VaultJournalFixture.failure(VaultJournalFailure.BudgetExceeded, f.vault.stage(request))
                    val current = checkNotNull(f.ordinary.read(config.providerId).record)
                    assertEquals(before.record!!.revision, current.revision)
                    assertEquals(reference, current.reference)
                    VaultJournalFixture.success(f.owner.withProviderSecret(f.ordinary, config.providerId, reference) { actual, bytes ->
                        assertArrayEquals(config.encode(), actual.encode())
                        assertArrayEquals("synthetic-secret-canary".toByteArray(), bytes)
                    })
                    VaultJournalFixture.success(f.owner.abandonReservation(request))
                }
            }
            passed = true
        } finally { f.finish(passed) }
    }

    private fun report(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "\n$message\n") })
    }

    @Test fun fullMacBudgetRefusesBeforeGeneratingANewKey() {
        val owned = mutableListOf<EpochKeyReservation>()
        try {
            val initial = success(access.inventory())
            repeat((4 - initial.epochs).coerceAtLeast(0)) {
                val reservation = EpochKeyReservation.fresh().also(owned::add)
                rawMac(reservation.key.alias)
            }
            val before = success(access.inventory())
            val candidate = EpochKeyReservation.fresh().also(owned::add)
            val result = mac.provision(candidate)
            assertTrue("Expected capacity refusal: $result", result is VaultCryptoResult.Failure)
            assertEquals(CryptoFailure.BudgetExceeded, (result as VaultCryptoResult.Failure).reason)
            assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(candidate.key.alias))
            val after = success(access.inventory())
            assertEquals(before.epochs, after.epochs); assertEquals(before.records, after.records)
        } finally { owned.forEach { success(mac.deleteRetired(it.key)) } }
    }

    private fun rawMac(alias: String) {
        val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setKeySize(256).build())
        generator.generateKey()
    }

    private fun <T> success(result: VaultCryptoResult<T>): T {
        assertTrue("Expected success: $result", result is VaultCryptoResult.Success)
        return (result as VaultCryptoResult.Success<T>).value
    }
}
