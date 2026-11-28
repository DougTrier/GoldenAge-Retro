/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.security.ProviderException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Real HMAC keys; exception injection is separately labeled, never physical invalidation. */
class KeystoreRequestMacTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val mac = KeystoreRequestMac(context)
    private val owned = mutableListOf<EpochKeyReservation>()
    private val requests = mutableListOf<SecretRequest>()
    private lateinit var reservation: EpochKeyReservation

    @Before fun prepare() { reservation = fresh() }
    @After fun cleanup() {
        requests.forEach(SecretRequest::close)
        owned.forEach { success(mac.deleteRetired(it.key)) }
    }

    @Test fun exactRetryMatchesAndComparisonIsFixedLength() {
        success(mac.provision(reservation))
        val receipt = success(mac.digest(reservation.key, request()))
        assertEquals(32, receipt.size)
        assertTrue(success(mac.matches(reservation.key, request(), receipt)))
        failure(CryptoFailure.InvalidInput, mac.matches(reservation.key, request(), receipt.copyOf(31)))
        failure(CryptoFailure.InvalidInput, mac.matches(reservation.key, request(), receipt + 0))
        for (index in receipt.indices) {
            val changed = receipt.copyOf()
            changed[index] = (changed[index].toInt() xor 1).toByte()
            assertFalse(success(mac.matches(reservation.key, request(), changed)))
        }
    }

    @Test fun everyIdentityFieldAndScopeAndSecretAreBound() {
        success(mac.provision(reservation))
        val receipt = success(mac.digest(reservation.key, request(secret = ByteArray(0))))
        val identities = listOf(
            identity(vault = UUID(0, 9)), identity(epoch = UUID(0, 9)),
            identity(operation = UUID(0, 9)), identity(binding = UUID(0, 9)),
            identity(bindingRevision = 2), identity(secretRevision = 2),
            identity(purpose = SecretPurpose.RememberedPeer), identity(kind = SecretOperationKind.Forget),
        )
        for (identity in identities) assertFalse(success(mac.matches(reservation.key, request(identity, secret = ByteArray(0)), receipt)))
        assertFalse(success(mac.matches(reservation.key, request(scope = byteArrayOf(8), secret = ByteArray(0)), receipt)))
        assertFalse(success(mac.matches(reservation.key, request(secret = byteArrayOf(8)), receipt)))
    }

    @Test fun separateEpochKeysProduceIndependentReceipts() {
        success(mac.provision(reservation))
        val other = fresh()
        success(mac.provision(other))
        val request = request()
        val receipt = success(mac.digest(reservation.key, request))
        assertFalse(success(mac.matches(other.key, request, receipt)))
        assertFalse(receipt.contentEquals(success(mac.digest(other.key, request))))
    }

    @Test fun missingOrRetiredKeyCannotRecreateReceipts() {
        val request = request()
        failure(CryptoFailure.MissingKey, mac.digest(reservation.key, request))
        success(mac.provision(reservation))
        val receipt = success(mac.digest(reservation.key, request))
        success(mac.deleteRetired(reservation.key))
        failure(CryptoFailure.MissingKey, mac.matches(reservation.key, request, receipt))
        failure(CryptoFailure.InvalidInput, mac.provision(reservation))
        success(mac.deleteRetired(reservation.key))
    }

    @Test fun generationKeyDeletionDoesNotChangeEpochEquality() {
        success(mac.provision(reservation))
        val aes = KeystoreRecords(context)
        val generation = KeyReservation.fresh()
        try {
            success(aes.provision(generation))
            val request = request()
            val receipt = success(mac.digest(reservation.key, request))
            success(aes.deleteRevoked(generation.key))
            assertTrue(success(mac.matches(reservation.key, request, receipt)))
        } finally { success(aes.deleteRevoked(generation.key)) }
    }

    @Test fun epochDeletionDoesNotDeleteActiveCiphertextKey() {
        success(mac.provision(reservation))
        val aes = KeystoreRecords(context)
        val generation = KeyReservation.fresh()
        val binding = VaultContext(UUID(0, 1), UUID(0, 2), UUID(0, 3), 1, SecretPurpose.ProviderCredential)
        try {
            success(aes.provision(generation))
            val encrypted = success(aes.encrypt(generation.key, binding, byteArrayOf(5)))
            success(mac.deleteRetired(reservation.key))
            val plain = success(aes.decrypt(generation.key, binding, encrypted))
            assertArrayEquals(byteArrayOf(5), plain)
            plain.fill(0)
        } finally { success(aes.deleteRevoked(generation.key)) }
    }

    @Test fun newOwnerReconcilesExactRequestWithoutProvisioning() {
        success(mac.provision(reservation))
        val receipt = success(mac.digest(reservation.key, request()))
        val reopened = KeystoreRequestMac(context)
        assertTrue(success(reopened.matches(EpochKey(reservation.key.id), request(), receipt)))
        failure(CryptoFailure.InvalidInput, reopened.provision(reservation))
    }

    @Test fun closedRequestNeverProducesReceipt() {
        success(mac.provision(reservation))
        val request = request()
        request.close()
        failure(CryptoFailure.InvalidInput, mac.digest(reservation.key, request))
    }

    @Test fun maximumRequestIsBoundedAndVerifiable() {
        success(mac.provision(reservation))
        val request = request(scope = ByteArray(8_192) { 3 }, secret = ByteArray(57_319) { 7 })
        val receipt = success(mac.digest(reservation.key, request))
        assertTrue(success(mac.matches(reservation.key, request, receipt)))
    }

    @Test fun existingAliasCannotBeOverwrittenAndWrongPolicyIsRefused() {
        val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(reservation.key.alias, KeyProperties.PURPOSE_SIGN).setKeySize(128).build())
        generator.generateKey()
        failure(CryptoFailure.AliasAlreadyExists, mac.provision(reservation))
        failure(CryptoFailure.CorruptOrUnsupported, mac.digest(reservation.key, request()))
    }

    @Test fun expiredPlatformKeyIsNotOperationalEvenWhenMetadataCanBeRead() {
        val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(reservation.key.alias, KeyProperties.PURPOSE_SIGN)
            .setKeySize(256).setKeyValidityForOriginationEnd(java.util.Date(1)).build())
        generator.generateKey()
        failure(CryptoFailure.CorruptOrUnsupported, mac.digest(reservation.key, request()))
        failure(CryptoFailure.CorruptOrUnsupported, mac.inspect(reservation.key))
        assertTrue(java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(reservation.key.alias))
    }

    @Test fun futurePlatformKeyIsNotOperationalEvenWhenMetadataCanBeRead() {
        val generator = KeyGenerator.getInstance("HmacSHA256", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(reservation.key.alias, KeyProperties.PURPOSE_SIGN)
            .setKeySize(256).setKeyValidityStart(java.util.Date(Long.MAX_VALUE / 2)).build())
        generator.generateKey()
        failure(CryptoFailure.CorruptOrUnsupported, mac.digest(reservation.key, request()))
        failure(CryptoFailure.CorruptOrUnsupported, mac.inspect(reservation.key))
        assertTrue(java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(reservation.key.alias))
    }

    @Test fun repeatedOperationalInspectionDoesNotAlterRequestEqualityOrKeyIdentity() {
        val capability = success(mac.provision(reservation)); val request = request(); val receipt = success(mac.digest(reservation.key, request))
        repeat(8) { assertEquals(capability, success(mac.inspect(reservation.key))) }
        assertArrayEquals(receipt, success(mac.digest(reservation.key, request)))
        assertTrue(success(mac.matches(reservation.key, request, receipt)))
    }

    @Test fun mainThreadRefusalDoesNotConsumeReservation() {
        instrumentation.runOnMainSync { failure(CryptoFailure.InvalidInput, mac.provision(reservation)) }
        success(mac.provision(reservation))
    }

    @Test fun bothAlgorithmsShareImmediateBackpressureAndRecoverAfterRelease() {
        val executor = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val owner = executor.submit<VaultCryptoResult<Unit>> {
            KeystoreAccess(context).run {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS)) { "Test release timeout" }
                VaultCryptoResult.Success(Unit)
            }
        }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            failure(CryptoFailure.Busy, mac.provision(reservation))
            failure(CryptoFailure.Busy, KeystoreRecords(context).inspect(GenerationKey(UUID.randomUUID())))
        } finally {
            release.countDown()
            success(owner.get(5, TimeUnit.SECONDS))
            executor.shutdownNow()
        }
        success(mac.provision(reservation))
    }

    @Test fun syntheticExceptionsAreRedactedAndAlwaysReleaseLane() {
        val access = KeystoreAccess(context)
        val fixtures = listOf(
            KeyPermanentlyInvalidatedException() to CryptoFailure.ReauthenticationRequired,
            AEADBadTagException("synthetic-canary") to CryptoFailure.CorruptOrUnsupported,
            IOException("synthetic-canary") to CryptoFailure.TemporarilyUnavailable,
            ProviderException("synthetic-canary") to CryptoFailure.TemporarilyUnavailable,
        )
        for ((error, expected) in fixtures) {
            val result = access.run<Unit> { throw error }
            failure(expected, result)
            assertFalse(result.toString().contains("synthetic-canary"))
            success(access.run { VaultCryptoResult.Success(Unit) })
        }
        assertThrows(IllegalStateException::class.java) {
            access.run<Unit> { throw IllegalStateException("programming-error") }
        }
        success(access.run { VaultCryptoResult.Success(Unit) })
    }

    @Test fun authenticatedPayloadRequiresExactCurrentScope() {
        val aes = KeystoreRecords(context)
        val generation = KeyReservation.fresh()
        val binding = VaultContext(UUID(0, 1), UUID(0, 2), UUID(0, 3), 1, SecretPurpose.ProviderCredential)
        try {
            success(aes.provision(generation))
            val encoded = SecretPayload.create(byteArrayOf(8), byteArrayOf(9))!!.use { it.encode()!! }
            val ciphertext = success(aes.encrypt(generation.key, binding, encoded))
            encoded.fill(0)
            val decrypted = success(aes.decrypt(generation.key, binding, ciphertext))
            SecretPayload.decode(decrypted)!!.use {
                decrypted.fill(0)
                assertNull(it.copySecretForScope(byteArrayOf(7)))
                val secret = it.copySecretForScope(byteArrayOf(8))!!
                assertArrayEquals(byteArrayOf(9), secret)
                secret.fill(0)
            }
        } finally { success(aes.deleteRevoked(generation.key)) }
    }

    private fun fresh() = EpochKeyReservation.fresh().also(owned::add)
    private fun request(
        identity: SecretRequestIdentity = identity(),
        scope: ByteArray = byteArrayOf(1),
        secret: ByteArray = byteArrayOf(2),
    ) = SecretRequest.create(identity, scope, secret)!!.also(requests::add)

    private fun identity(
        vault: UUID = UUID(0, 1), epoch: UUID = UUID(0, 2),
        operation: UUID = UUID(0, 3), binding: UUID = UUID(0, 4),
        bindingRevision: Long = 1, secretRevision: Long = 1,
        purpose: SecretPurpose = SecretPurpose.ProviderCredential,
        kind: SecretOperationKind = SecretOperationKind.Put,
    ) = SecretRequestIdentity(vault, epoch, operation, binding, bindingRevision, secretRevision, purpose, kind)

    private fun failure(expected: CryptoFailure, result: VaultCryptoResult<*>) {
        assertTrue("Expected fixed failure but received $result", result is VaultCryptoResult.Failure)
        assertEquals(expected, (result as VaultCryptoResult.Failure).reason)
    }
    private fun <T> success(result: VaultCryptoResult<T>): T {
        assertTrue("Expected success but received $result", result is VaultCryptoResult.Success)
        return (result as VaultCryptoResult.Success<T>).value
    }
}
