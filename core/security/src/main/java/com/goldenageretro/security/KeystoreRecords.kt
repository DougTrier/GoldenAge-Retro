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
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AndroidKeyStore record primitives, confined to a single off-main platform operation.
 * This is not a vault: the journal owner must validate current authority, persist
 * reservations and fence leases/revocation. No consumer may infer saved/trusted/forgotten
 * from these results. No retries, diagnostics, plaintext storage or fallback.
 */
internal class KeystoreRecords(context: Context) {
    private val access = KeystoreAccess(context)

    /** Requires a durable journal reservation. An attempted token is never reusable. */
    fun provision(reservation: KeyReservation): VaultCryptoResult<KeySecurity> = access.run { store ->
        if (!reservation.consume()) return@run failure(CryptoFailure.InvalidInput)
        if (store.containsAlias(reservation.key.alias)) {
            return@run failure(CryptoFailure.AliasAlreadyExists)
        }
        val inventory = when (val observed = VaultKeyInventory.read(store.aliases())) {
            is VaultCryptoResult.Success -> observed.value
            is VaultCryptoResult.Failure -> return@run observed
        }
        if (!inventory.canProvisionRecord) return@run failure(CryptoFailure.BudgetExceeded)
        val spec = KeyGenParameterSpec.Builder(reservation.key.alias, PURPOSES)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KeystoreAccess.PROVIDER)
        generator.init(spec)
        val key = generator.generateKey()
        val info = validatedInfo(key) ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        VaultCryptoResult.Success(access.security(info))
    }

    /** Observes the existing key; absence must not trigger provisioning. */
    fun inspect(key: GenerationKey): VaultCryptoResult<KeySecurity> = withKey(key) { _, info ->
        VaultCryptoResult.Success(access.security(info))
    }

    /**
     * Reads caller-owned input synchronously without retaining it. Caller must not mutate it
     * during the call and must clear plaintext afterward. Provider chooses a fresh IV.
     */
    fun encrypt(key: GenerationKey, context: VaultContext, plaintext: ByteArray): VaultCryptoResult<ByteArray> {
        if (plaintext.size > SecretEnvelope.MAX_PLAINTEXT) return failure(CryptoFailure.InvalidInput)
        return withKey(key) { secret, _ ->
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            cipher.updateAAD(context.encode())
            val ciphertext = cipher.doFinal(plaintext)
            val envelope = SecretEnvelope.encode(cipher.iv, ciphertext)
                ?: return@withKey failure(CryptoFailure.CorruptOrUnsupported)
            VaultCryptoResult.Success(envelope)
        }
    }

    /**
     * Authenticates the entire record and supplied identity before returning owned plaintext.
     * No partial/update output is exposed. Payload scope still requires consumer validation.
     */
    fun decrypt(key: GenerationKey, context: VaultContext, bytes: ByteArray): VaultCryptoResult<ByteArray> {
        val envelope = SecretEnvelope.decode(bytes) ?: return failure(CryptoFailure.CorruptOrUnsupported)
        return withKey(key) { secret, _ ->
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, envelope.iv))
            cipher.updateAAD(context.encode())
            VaultCryptoResult.Success(cipher.doFinal(envelope.ciphertext))
        }
    }

    /**
     * Deletes only the journal-proven owned alias and verifies its absence. The caller must
     * first durably revoke/fence clients; this operation alone never acknowledges Forget.
     */
    fun deleteRevoked(key: GenerationKey): VaultCryptoResult<Unit> = access.run { store ->
        store.deleteEntry(key.alias)
        if (store.containsAlias(key.alias)) failure(CryptoFailure.TemporarilyUnavailable)
        else VaultCryptoResult.Success(Unit)
    }

    private fun <T> withKey(
        reference: GenerationKey,
        action: (SecretKey, KeyInfo) -> VaultCryptoResult<T>,
    ): VaultCryptoResult<T> = access.run { store ->
        val raw = store.getKey(reference.alias, null)
            ?: return@run failure(CryptoFailure.MissingKey)
        val key = raw as? SecretKey ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        val info = validatedInfo(key) ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        action(key, info)
    }

    private fun validatedInfo(key: SecretKey): KeyInfo? {
        if (key.algorithm != KeyProperties.KEY_ALGORITHM_AES) return null
        val info = access.info(key)
        if (info.keySize != 256 || info.purposes != PURPOSES ||
            info.blockModes.toSet() != setOf(KeyProperties.BLOCK_MODE_GCM) ||
            info.encryptionPaddings.toSet() != setOf(KeyProperties.ENCRYPTION_PADDING_NONE) ||
            info.origin != KeyProperties.ORIGIN_GENERATED || !access.permitsBackgroundUse(info)) return null
        return info
    }

    private fun failure(reason: CryptoFailure): VaultCryptoResult.Failure = VaultCryptoResult.Failure(reason)

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PURPOSES = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    }
}
