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
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*

/** Synthetic pressure only. Cleanup derives exact owned IDs from this UUID session, never a census. */
internal class KeyBudgetFixture(private val context: Context, private val session: UUID = UUID.randomUUID()) : AutoCloseable {
    var records = 0
        private set
    var epochs = 0
        private set

    fun fillRecords() {
        val needed = (352 - inventory().records).coerceAtLeast(0)
        repeat(needed) {
            val alias = recordKey(records).alias
            requireAbsent(alias)
            records++ // Remember the owned identity even if the provider loses its reply.
            val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
            generator.generateKey()
        }
    }

    fun fillEpochs() {
        val needed = (4 - inventory().epochs).coerceAtLeast(0)
        repeat(needed) {
            val alias = epochKey(epochs).alias
            requireAbsent(alias)
            epochs++
            val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
            generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setKeySize(256).build())
            generator.generateKey()
        }
    }

    fun recordKey(index: Int) = GenerationKey(identity("aes", index))
    fun epochKey(index: Int) = EpochKey(identity("mac", index))
    fun inventory() = success(KeystoreAccess(context).inventory())

    fun restoreOwnedCounts(recordCount: Int, epochCount: Int) {
        check(records == 0 && epochs == 0 && recordCount in 0..352 && epochCount in 0..4)
        records = recordCount; epochs = epochCount
    }

    fun assertOwnedKeysPresent() {
        val store = store()
        repeat(records) { assertTrue(store.containsAlias(recordKey(it).alias)) }
        repeat(epochs) { assertTrue(store.containsAlias(epochKey(it).alias)) }
    }

    fun deleteRecord(index: Int) { check(index in 0 until records); success(KeystoreRecords(context).deleteRevoked(recordKey(index))) }
    fun deleteEpoch(index: Int) { check(index in 0 until epochs); success(KeystoreRequestMac(context).deleteRetired(epochKey(index))) }

    override fun close() {
        repeat(records, ::deleteRecord)
        repeat(epochs, ::deleteEpoch)
    }

    private fun identity(kind: String, index: Int): UUID {
        require(index in 0 until 352)
        return UUID.nameUUIDFromBytes("Goldenage synthetic key budget v1/$session/$kind/$index".toByteArray(Charsets.US_ASCII))
    }
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun requireAbsent(alias: String) { check(!store().containsAlias(alias)) }

    companion object {
        fun <T> success(result: VaultCryptoResult<T>): T {
            assertTrue("Expected success: $result", result is VaultCryptoResult.Success)
            return (result as VaultCryptoResult.Success<T>).value
        }
    }
}
