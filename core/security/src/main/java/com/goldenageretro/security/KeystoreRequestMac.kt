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
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Protected exact-request equality for one admission epoch. MACs are receipts, never
 * credential handles or authorization. Retiring/losing an epoch key fences old requests;
 * callers must not manufacture a replacement under the existing alias.
 */
internal class KeystoreRequestMac(context: Context) {
    private val access = KeystoreAccess(context)

    /** Journal reservation must already be durable; consumes one fresh capability. */
    fun provision(reservation: EpochKeyReservation): VaultCryptoResult<KeySecurity> = access.run { store ->
        if (!reservation.consume()) return@run failure(CryptoFailure.InvalidInput)
        if (store.containsAlias(reservation.key.alias)) return@run failure(CryptoFailure.AliasAlreadyExists)
        val inventory = when (val observed = VaultKeyInventory.read(store.aliases())) {
            is VaultCryptoResult.Success -> observed.value
            is VaultCryptoResult.Failure -> return@run observed
        }
        if (!inventory.canProvisionEpoch) return@run failure(CryptoFailure.BudgetExceeded)
        val generator = KeyGenerator.getInstance(ALGORITHM, KeystoreAccess.PROVIDER)
        generator.init(KeyGenParameterSpec.Builder(reservation.key.alias, KeyProperties.PURPOSE_SIGN)
            .setKeySize(KEY_BITS).build())
        val key = generator.generateKey()
        val info = validatedInfo(key) ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        VaultCryptoResult.Success(access.security(info))
    }

    /** Checks policy and actual MAC readiness without provisioning, retaining output or creating a receipt. */
    fun inspect(key: EpochKey): VaultCryptoResult<KeySecurity> = access.run { store ->
        val raw = store.getKey(key.alias, null) ?: return@run failure(CryptoFailure.MissingKey)
        val secretKey = raw as? SecretKey ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        val info = validatedInfo(secretKey) ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        // KeyInfo alone can succeed for a key that cannot perform an operation (for example, expired).
        val probe = Mac.getInstance(ALGORITHM)
        probe.init(secretKey)
        val output = probe.doFinal("Goldenage Retro admission readiness v1".toByteArray(Charsets.US_ASCII))
        val valid = output.size == MAC_BYTES
        output.fill(0)
        if (!valid) return@run failure(CryptoFailure.CorruptOrUnsupported)
        VaultCryptoResult.Success(access.security(info))
    }

    /** Produces exactly32 bytes without storing an unkeyed digest or retaining request copies. */
    fun digest(key: EpochKey, request: SecretRequest): VaultCryptoResult<ByteArray> = access.run { store ->
        val raw = store.getKey(key.alias, null) ?: return@run failure(CryptoFailure.MissingKey)
        val secretKey = raw as? SecretKey ?: return@run failure(CryptoFailure.CorruptOrUnsupported)
        if (validatedInfo(secretKey) == null) return@run failure(CryptoFailure.CorruptOrUnsupported)
        val canonical = request.copyCanonical() ?: return@run failure(CryptoFailure.InvalidInput)
        try {
            val mac = Mac.getInstance(ALGORITHM)
            mac.init(secretKey)
            val result = mac.doFinal(canonical)
            if (result.size != MAC_BYTES) {
                result.fill(0)
                failure(CryptoFailure.CorruptOrUnsupported)
            } else VaultCryptoResult.Success(result)
        } finally {
            canonical.fill(0)
        }
    }

    /** Fixed-size constant-time comparison; missing keys/errors remain distinct from mismatch. */
    fun matches(key: EpochKey, request: SecretRequest, receipt: ByteArray): VaultCryptoResult<Boolean> {
        if (receipt.size != MAC_BYTES) return failure(CryptoFailure.InvalidInput)
        return when (val computed = digest(key, request)) {
            is VaultCryptoResult.Failure -> computed
            is VaultCryptoResult.Success -> try {
                VaultCryptoResult.Success(MessageDigest.isEqual(computed.value, receipt))
            } finally {
                computed.value.fill(0)
            }
        }
    }

    /** Only after durable epoch retirement; never a general cleanup or Forget implementation. */
    fun deleteRetired(key: EpochKey): VaultCryptoResult<Unit> = access.run { store ->
        store.deleteEntry(key.alias)
        if (store.containsAlias(key.alias)) failure(CryptoFailure.TemporarilyUnavailable)
        else VaultCryptoResult.Success(Unit)
    }

    private fun validatedInfo(key: SecretKey): KeyInfo? {
        if (key.algorithm != ALGORITHM) return null
        val info = access.info(key)
        val correctPolicy = info.keySize == KEY_BITS && info.purposes == KeyProperties.PURPOSE_SIGN &&
            info.digests.toSet() == setOf(KeyProperties.DIGEST_SHA256)
        val noCipherPolicy = info.blockModes.isEmpty() && info.encryptionPaddings.isEmpty() &&
            info.signaturePaddings.isEmpty()
        return if (correctPolicy && noCipherPolicy && info.origin == KeyProperties.ORIGIN_GENERATED &&
            access.permitsBackgroundUse(info)) info else null
    }

    private fun failure(reason: CryptoFailure) = VaultCryptoResult.Failure(reason)

    companion object {
        const val MAC_BYTES = 32
        private const val KEY_BITS = 256
        private const val ALGORITHM = KeyProperties.KEY_ALGORITHM_HMAC_SHA256
    }
}
