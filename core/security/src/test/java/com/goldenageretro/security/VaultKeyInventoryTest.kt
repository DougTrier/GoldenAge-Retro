/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.security.ProviderException
import java.util.Collections
import java.util.Enumeration
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Exact work/capacity boundaries without an Android dependency or an alias-owning test abstraction. */
class VaultKeyInventoryTest {
    @Test fun emptyCompleteEnumerationHasCapacity() {
        val inventory = read(emptyList())
        assertEquals(0, inventory.records); assertEquals(0, inventory.epochs); assertEquals(0, inventory.examined)
        assertTrue(inventory.canProvisionRecord); assertTrue(inventory.canProvisionEpoch)
    }

    @Test fun prefixCountingIsConservativeButDoesNotAdoptSimilarNames() {
        val inventory = read(listOf(GenerationKey.PREFIX, GenerationKey.PREFIX + "malformed",
            EpochKey.PREFIX + "malformed", "other." + GenerationKey.PREFIX, "GOLDENAGERETRO.vault.v1.mac.x",
            "goldenageretro.vault.v1.aes", "", "unrelated-private-canary"))
        assertEquals(2, inventory.records); assertEquals(1, inventory.epochs); assertEquals(8, inventory.examined)
    }

    @Test fun aliasCompatibilityIsUnchanged() {
        val id = UUID(0, 1)
        assertEquals("goldenageretro.vault.v1.aes.00000000-0000-0000-0000-000000000001", GenerationKey(id).alias)
        assertEquals("goldenageretro.vault.v1.mac.00000000-0000-0000-0000-000000000001", EpochKey(id).alias)
        val inventory = read(listOf(GenerationKey(id).alias, EpochKey(id).alias))
        assertEquals(1, inventory.records); assertEquals(1, inventory.epochs)
    }

    @Test fun recordCeilingAndOverageNeverGrantAnotherSlot() {
        for (count in listOf(351, 352, 353)) {
            val inventory = read(List(count) { GenerationKey.PREFIX + it })
            assertEquals(count, inventory.records)
            assertEquals(count < 352, inventory.canProvisionRecord)
            assertTrue(inventory.canProvisionEpoch)
        }
    }

    @Test fun epochCeilingAndOverageNeverGrantAnotherSlot() {
        for (count in listOf(3, 4, 5)) {
            val inventory = read(List(count) { EpochKey.PREFIX + it })
            assertEquals(count, inventory.epochs)
            assertEquals(count < 4, inventory.canProvisionEpoch)
            assertTrue(inventory.canProvisionRecord)
        }
    }

    @Test fun exactEnumerationBoundIsComplete() {
        val inventory = read(List(1_024) { "unrelated-$it" })
        assertEquals(1_024, inventory.examined)
        assertEquals(0, inventory.records); assertEquals(0, inventory.epochs)
    }

    @Test fun excessEnumerationNeverFetchesTheExtraAliasOrReturnsPartialCounts() {
        var fetched = 0
        val aliases = object : Enumeration<String> {
            override fun hasMoreElements(): Boolean = fetched < 1_025
            override fun nextElement(): String {
                fetched++
                check(fetched <= 1_024) { "Unbounded alias read" }
                return if (fetched == 1) GenerationKey.PREFIX else "unrelated"
            }
        }
        failure(CryptoFailure.BudgetExceeded, VaultKeyInventory.read(aliases))
        assertEquals(1_024, fetched)
    }

    @Test fun infiniteProviderEnumerationHasBoundedApplicationWork() {
        var fetched = 0
        val aliases = object : Enumeration<String> {
            override fun hasMoreElements() = true
            override fun nextElement(): String { fetched++; return EpochKey.PREFIX }
        }
        failure(CryptoFailure.BudgetExceeded, VaultKeyInventory.read(aliases))
        assertEquals(1_024, fetched)
    }

    @Test fun nullProviderElementIsNotAbsence() {
        failure(CryptoFailure.CorruptOrUnsupported,
            VaultKeyInventory.read(Collections.enumeration(listOf(GenerationKey.PREFIX, null))))
    }

    @Test fun providerFailureCannotReturnPartialSuccess() {
        for (onNext in listOf(false, true)) {
            var called = false
            val aliases = object : Enumeration<String> {
                override fun hasMoreElements(): Boolean {
                    if (called && !onNext) throw ProviderException("private-canary")
                    return true
                }
                override fun nextElement(): String {
                    if (called && onNext) throw ProviderException("private-canary")
                    called = true
                    return GenerationKey.PREFIX
                }
            }
            assertThrows(ProviderException::class.java) { VaultKeyInventory.read(aliases) }
        }
    }

    @Test fun countsAndResultsDoNotRenderAliasesOrValues() {
        val result = VaultKeyInventory.read(Collections.enumeration(listOf(GenerationKey.PREFIX + "private-canary")))
        assertEquals("CryptoSuccess", result.toString())
        assertEquals("VaultKeyInventory", success(result).toString())
        assertEquals("CryptoFailure(BudgetExceeded)", VaultCryptoResult.Failure(CryptoFailure.BudgetExceeded).toString())
    }

    private fun read(aliases: List<String>): VaultKeyInventory = success(VaultKeyInventory.read(Collections.enumeration(aliases)))
    private fun success(result: VaultCryptoResult<VaultKeyInventory>): VaultKeyInventory {
        assertTrue(result is VaultCryptoResult.Success)
        return (result as VaultCryptoResult.Success).value
    }
    private fun failure(expected: CryptoFailure, result: VaultCryptoResult<*>) {
        assertTrue(result is VaultCryptoResult.Failure)
        assertEquals(expected, (result as VaultCryptoResult.Failure).reason)
    }
}
