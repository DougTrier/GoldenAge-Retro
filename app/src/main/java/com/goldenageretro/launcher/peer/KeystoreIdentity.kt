/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.peer

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.goldenageretro.peer.IdentityKey
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** Where the identity's private key lives, as Android reports it. */
enum class KeyHome { STRONGBOX, TRUSTED_ENVIRONMENT, SOFTWARE, UNKNOWN }

/** Reading the identity: the key, or why it could not be used. Never a silently new key (IMPLEMENTATION-BASELINE-58). */
sealed interface IdentityRead {
    class Ready(val identity: KeystoreIdentity) : IdentityRead
    /** No identity yet: the BBS has never been set up on this device. */
    data object None : IdentityRead
    /** The key exists but Android will not use it (seen on some devices after updates). Only the SYSOP may replace it. */
    data object Unusable : IdentityRead
}

/**
 * The device's peer identity (INV-221): an ECDSA P-256 key made in Android Keystore, signing with SHA256withECDSA. The
 * private key never leaves Keystore. It is never bound to the lock screen or fingerprints, so changing them never wipes it
 * (the failure research: auth-bound keys are invalidated). StrongBox is used where the device has it, else the trusted
 * environment. A key that stops working is reported as [IdentityRead.Unusable]; a new one is made only when the SYSOP
 * chooses, because a new key is a new BBS number that every friend sees as a new caller.
 */
class KeystoreIdentity private constructor(private val alias: String, private val private: PrivateKey, override val publicKey: ByteArray) : IdentityKey {

    override fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(private); update(data); sign() }

    /** Where Android says the key lives. */
    val home: KeyHome get() = try {
        val info = KeyFactory.getInstance(private.algorithm, PROVIDER).getKeySpec(private, KeyInfo::class.java)
        when {
            Build.VERSION.SDK_INT >= 31 -> when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> KeyHome.STRONGBOX
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> KeyHome.TRUSTED_ENVIRONMENT
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> KeyHome.SOFTWARE
                else -> KeyHome.UNKNOWN
            }
            // Below Android 12 there is no security level; this older flag is all Android reports.
            @Suppress("DEPRECATION") info.isInsideSecureHardware -> KeyHome.TRUSTED_ENVIRONMENT
            else -> KeyHome.SOFTWARE
        }
    } catch (_: GeneralSecurityException) { KeyHome.UNKNOWN }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "goldenage.peer.identity"
        private const val CREATE_ATTEMPTS = 3

        /** The existing identity, if any. Never creates one. */
        fun read(alias: String = ALIAS): IdentityRead = try {
            val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
            if (!store.containsAlias(alias)) IdentityRead.None
            else {
                val private = store.getKey(alias, null) as? PrivateKey
                val public = store.getCertificate(alias)?.publicKey?.encoded
                if (private == null || public == null) IdentityRead.Unusable
                else KeystoreIdentity(alias, private, public).let { identity ->
                    // A key that is present but will not sign is unusable, not absent.
                    if (runCatching { identity.sign(byteArrayOf(0)) }.isSuccess) IdentityRead.Ready(identity) else IdentityRead.Unusable
                }
            }
        } catch (_: GeneralSecurityException) { IdentityRead.Unusable } catch (_: java.io.IOException) { IdentityRead.Unusable }

        /**
         * Makes the identity when there is none. Refuses to replace one that exists (use [replace]). Retries a failed
         * generation, which some devices do intermittently; StrongBox first, then the trusted environment.
         */
        fun create(alias: String = ALIAS): IdentityRead {
            when (val existing = read(alias)) {
                is IdentityRead.Ready, IdentityRead.Unusable -> return existing
                IdentityRead.None -> Unit
            }
            repeat(CREATE_ATTEMPTS) {
                for (strongBox in listOf(true, false)) {
                    try {
                        generate(alias, strongBox)
                        val made = read(alias)
                        if (made is IdentityRead.Ready) return made
                    } catch (_: StrongBoxUnavailableException) {
                        // This device has no StrongBox; the trusted environment is next.
                    } catch (_: GeneralSecurityException) {
                        forget(alias)
                    } catch (_: java.security.ProviderException) {
                        forget(alias)
                    }
                }
            }
            return read(alias)
        }

        /** The SYSOP's explicit choice to start over with a new key (and so a new number). */
        fun replace(alias: String = ALIAS): IdentityRead { forget(alias); return create(alias) }

        fun forget(alias: String = ALIAS) {
            try { KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(alias) } catch (_: GeneralSecurityException) { }
        }

        private fun generate(alias: String, strongBox: Boolean) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setUserAuthenticationRequired(false)
                .apply { if (strongBox) setIsStrongBoxBacked(true) }
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).apply { initialize(spec) }.generateKeyPair()
        }
    }
}
