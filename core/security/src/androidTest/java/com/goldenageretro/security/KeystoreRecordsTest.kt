/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Real platform keys in the disposable instrumentation UID, synthetic content only.
 * Exact owned aliases are cleaned after each case. These are primitive tests, not vault
 * durability, actual process death, device invalidation or full Forget qualification.
 */
class KeystoreRecordsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val crypto = KeystoreRecords(instrumentation.targetContext)
    private val owned = mutableListOf<KeyReservation>()
    private lateinit var reservation: KeyReservation
    private lateinit var context: VaultContext

    @Before fun prepare() {
        reservation = fresh()
        context = VaultContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, SecretPurpose.ProviderCredential)
    }

    @After fun cleanup() {
        for (entry in owned) success(crypto.deleteRevoked(entry.key))
    }

    @Test fun roundTripDoesNotRetainOrMutateCallerBuffer() {
        success(crypto.provision(reservation))
        val source = "synthetic-private-credential".toByteArray()
        val original = source.copyOf()
        val envelope = success(crypto.encrypt(reservation.key, context, source))
        assertArrayEquals(original, source)
        source.fill(0)
        val restored = success(crypto.decrypt(reservation.key, context, envelope))
        assertArrayEquals(original, restored)
        restored.fill(0)
        original.fill(0)
    }

    @Test fun emptyAndMaximumPayloadRoundTrip() {
        success(crypto.provision(reservation))
        for (size in listOf(0, SecretEnvelope.MAX_PLAINTEXT)) {
            val source = ByteArray(size) { (it % 251).toByte() }
            val envelope = success(crypto.encrypt(reservation.key, context, source))
            val restored = success(crypto.decrypt(reservation.key, context, envelope))
            assertArrayEquals(source, restored)
            source.fill(0)
            restored.fill(0)
        }
        failure(CryptoFailure.InvalidInput, crypto.encrypt(reservation.key, context, ByteArray(65_521)))
    }

    @Test fun providerGeneratesDifferentIvs() {
        success(crypto.provision(reservation))
        val first = SecretEnvelope.decode(success(crypto.encrypt(reservation.key, context, byteArrayOf(7))))!!
        val second = SecretEnvelope.decode(success(crypto.encrypt(reservation.key, context, byteArrayOf(7))))!!
        assertEquals(12, first.iv.size)
        assertFalse(first.iv.contentEquals(second.iv))
        assertFalse(first.ciphertext.contentEquals(second.ciphertext))
    }

    @Test fun everyAuthenticatedContextFieldIsBound() {
        success(crypto.provision(reservation))
        val envelope = success(crypto.encrypt(reservation.key, context, byteArrayOf(3, 4)))
        val alternatives = listOf(
            VaultContext(UUID.randomUUID(), context.binding, context.generation, 1, context.purpose),
            VaultContext(context.vault, UUID.randomUUID(), context.generation, 1, context.purpose),
            VaultContext(context.vault, context.binding, UUID.randomUUID(), 1, context.purpose),
            VaultContext(context.vault, context.binding, context.generation, 2, context.purpose),
            VaultContext(context.vault, context.binding, context.generation, 1, SecretPurpose.RememberedPeer),
            VaultContext(context.vault, context.binding, context.generation, 1, SecretPurpose.SecretDraft),
        )
        for (other in alternatives) failure(CryptoFailure.CorruptOrUnsupported, crypto.decrypt(reservation.key, other, envelope))
    }

    @Test fun tamperingEveryEnvelopeByteReleasesNoPlaintext() {
        success(crypto.provision(reservation))
        val envelope = success(crypto.encrypt(reservation.key, context, byteArrayOf(1, 2, 3, 4)))
        for (index in envelope.indices) {
            val modified = envelope.copyOf()
            modified[index] = (modified[index].toInt() xor 1).toByte()
            failure(CryptoFailure.CorruptOrUnsupported, crypto.decrypt(reservation.key, context, modified))
        }
        failure(CryptoFailure.CorruptOrUnsupported, crypto.decrypt(reservation.key, context, envelope + 0))
        failure(CryptoFailure.CorruptOrUnsupported, crypto.decrypt(reservation.key, context, envelope.copyOf(envelope.size - 1)))
    }

    @Test fun differentKeyCannotDecryptRecord() {
        success(crypto.provision(reservation))
        val other = fresh()
        success(crypto.provision(other))
        val envelope = success(crypto.encrypt(reservation.key, context, byteArrayOf(1)))
        failure(CryptoFailure.CorruptOrUnsupported, crypto.decrypt(other.key, context, envelope))
    }

    @Test fun missingKeyDoesNotCreateOne() {
        failure(CryptoFailure.MissingKey, crypto.inspect(reservation.key))
        failure(CryptoFailure.MissingKey, crypto.encrypt(reservation.key, context, byteArrayOf(1)))
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(store.containsAlias(reservation.key.alias))
    }

    @Test fun deletedKeyStaysAbsentAndReservationCannotRegenerateIt() {
        success(crypto.provision(reservation))
        val envelope = success(crypto.encrypt(reservation.key, context, byteArrayOf(1)))
        success(crypto.deleteRevoked(reservation.key))
        failure(CryptoFailure.MissingKey, crypto.decrypt(reservation.key, context, envelope))
        failure(CryptoFailure.InvalidInput, crypto.provision(reservation))
        success(crypto.deleteRevoked(reservation.key))
    }

    @Test fun newObjectCanReadExistingKeyWithoutProvisioning() {
        success(crypto.provision(reservation))
        val envelope = success(crypto.encrypt(reservation.key, context, byteArrayOf(8, 9)))
        val reopened = KeystoreRecords(instrumentation.targetContext)
        val restored = success(reopened.decrypt(GenerationKey(reservation.key.id), context, envelope))
        assertArrayEquals(byteArrayOf(8, 9), restored)
        restored.fill(0)
    }

    @Test fun secondProvisionAttemptPreservesExistingCiphertext() {
        success(crypto.provision(reservation))
        val envelope = success(crypto.encrypt(reservation.key, context, byteArrayOf(6)))
        failure(CryptoFailure.InvalidInput, crypto.provision(reservation))
        val restored = success(crypto.decrypt(reservation.key, context, envelope))
        assertArrayEquals(byteArrayOf(6), restored)
        restored.fill(0)
    }

    @Test fun aliasCollisionRefusesOverwrite() {
        generateForeignPolicyKey(256)
        failure(CryptoFailure.AliasAlreadyExists, crypto.provision(reservation))
        assertEquals(256, success(crypto.inspect(reservation.key)).let {
            val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(reservation.key.alias, null)
            val info = javax.crypto.SecretKeyFactory.getInstance("AES", "AndroidKeyStore")
                .getKeySpec(key as SecretKey, android.security.keystore.KeyInfo::class.java) as android.security.keystore.KeyInfo
            info.keySize
        })
    }

    @Test fun unexpectedKeyPolicyIsRejected() {
        generateForeignPolicyKey(128)
        failure(CryptoFailure.CorruptOrUnsupported, crypto.inspect(reservation.key))
        failure(CryptoFailure.CorruptOrUnsupported, crypto.encrypt(reservation.key, context, byteArrayOf(2)))
    }

    @Test fun actualSecurityCapabilityIsReportedWithoutAssumingHardware() {
        val provisioned = success(crypto.provision(reservation))
        assertEquals(provisioned, success(crypto.inspect(reservation.key)))
        if (Build.VERSION.SDK_INT == 30) {
            assertTrue(provisioned in listOf(KeySecurity.Software, KeySecurity.HardwareUndifferentiated))
        } else {
            assertNotEquals(KeySecurity.HardwareUndifferentiated, provisioned)
        }
        // Fixed enum/API only; synthetic aliases and secret bytes never enter this evidence.
        println("KEY_CAPABILITY api=${Build.VERSION.SDK_INT} level=$provisioned")
    }

    @Test fun platformRejectsCallerSelectedEncryptionIv() {
        success(crypto.provision(reservation))
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val key = store.getKey(reservation.key.alias, null) as SecretKey
        assertThrows(GeneralSecurityException::class.java) {
            Cipher.getInstance("AES/GCM/NoPadding").init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, ByteArray(12)))
        }
    }

    @Test fun mainThreadUseIsRefusedWithoutConsumingReservation() {
        instrumentation.runOnMainSync {
            failure(CryptoFailure.InvalidInput, crypto.provision(reservation))
        }
        success(crypto.provision(reservation))
    }

    private fun fresh(): KeyReservation = KeyReservation.fresh().also(owned::add)

    private fun generateForeignPolicyKey(bits: Int) {
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            reservation.key.alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setKeySize(bits).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        generator.generateKey()
    }

    private fun failure(expected: CryptoFailure, result: VaultCryptoResult<*>) {
        assertTrue("Expected fixed failure but received $result", result is VaultCryptoResult.Failure)
        assertEquals(expected, (result as VaultCryptoResult.Failure).reason)
    }

    private fun <T> success(result: VaultCryptoResult<T>): T {
        assertTrue("Expected success but received $result", result is VaultCryptoResult.Success)
        return (result as VaultCryptoResult.Success<T>).value
    }
}
