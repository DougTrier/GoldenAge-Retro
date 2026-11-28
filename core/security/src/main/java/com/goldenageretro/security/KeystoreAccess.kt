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
import android.os.Build
import android.os.Looper
import android.os.UserManager
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.InvalidAlgorithmParameterException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/**
 * Shared AES/HMAC platform boundary: no main-thread use, locked-user bypass, queued wait,
 * implicit retry or exception text in results. The journal later owns durable admission.
 */
internal class KeystoreAccess(context: Context) {
    private val users = context.applicationContext.getSystemService(UserManager::class.java)

    /** Read-only complete counts; retained/unowned aliases are never candidates for cleanup. */
    fun inventory(): VaultCryptoResult<VaultKeyInventory> = run { VaultKeyInventory.read(it.aliases()) }

    /** Executes synchronously only when the single process lane is available. */
    fun <T> run(action: (KeyStore) -> VaultCryptoResult<T>): VaultCryptoResult<T> {
        if (Looper.myLooper() == Looper.getMainLooper()) return failure(CryptoFailure.InvalidInput)
        if (!lane.tryLock()) return failure(CryptoFailure.Busy)
        return try {
            if (users?.isUserUnlocked != true) failure(CryptoFailure.TemporarilyUnavailable)
            else action(KeyStore.getInstance(PROVIDER).apply { load(null) })
        } catch (_: KeyPermanentlyInvalidatedException) {
            failure(CryptoFailure.ReauthenticationRequired)
        } catch (_: AEADBadTagException) {
            failure(CryptoFailure.CorruptOrUnsupported)
        } catch (_: BadPaddingException) {
            failure(CryptoFailure.CorruptOrUnsupported)
        } catch (_: InvalidKeyException) {
            failure(CryptoFailure.CorruptOrUnsupported)
        } catch (_: InvalidAlgorithmParameterException) {
            failure(CryptoFailure.CorruptOrUnsupported)
        } catch (_: GeneralSecurityException) {
            // The result never contains provider messages, paths or credential material.
            failure(CryptoFailure.TemporarilyUnavailable)
        } catch (_: ProviderException) {
            failure(CryptoFailure.TemporarilyUnavailable)
        } catch (_: IOException) {
            failure(CryptoFailure.TemporarilyUnavailable)
        } catch (_: SecurityException) {
            failure(CryptoFailure.TemporarilyUnavailable)
        } finally {
            lane.unlock()
        }
    }

    /** Call only inside [run], so provider failures keep the same safe classification. */
    fun info(key: SecretKey): KeyInfo = SecretKeyFactory.getInstance(key.algorithm, PROVIDER)
        .getKeySpec(key, KeyInfo::class.java) as KeyInfo

    /** Common no-prompt policy; old APIs cannot expose the newer unlocked-device getter. */
    fun permitsBackgroundUse(info: KeyInfo): Boolean {
        val requiresInteraction = info.isUserAuthenticationRequired ||
            info.isUserConfirmationRequired || info.isTrustedUserPresenceRequired
        return !requiresInteraction && !(Build.VERSION.SDK_INT >= 37 && info.isUnlockedDeviceRequired)
    }

    /** Actual capability observation, never inferred from model or successful encryption. */
    fun security(info: KeyInfo): KeySecurity =
        if (Build.VERSION.SDK_INT >= 31) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeySecurity.Software
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeySecurity.TrustedEnvironment
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeySecurity.StrongBox
                else -> KeySecurity.Unknown
            }
        } else legacySecurity(info)

    // API30 has no securityLevel getter; only this compatibility branch uses the old API.
    @Suppress("DEPRECATION")
    private fun legacySecurity(info: KeyInfo): KeySecurity =
        if (info.isInsideSecureHardware) KeySecurity.HardwareUndifferentiated else KeySecurity.Software

    private fun failure(reason: CryptoFailure) = VaultCryptoResult.Failure(reason)

    companion object {
        const val PROVIDER = "AndroidKeyStore"
        private val lane = ReentrantLock()
    }
}
