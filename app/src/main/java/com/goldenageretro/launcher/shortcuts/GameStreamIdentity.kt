/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.shortcuts

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.goldenageretro.security.gamestream.GameStreamClientIdentity
import java.math.BigInteger
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/**
 * This device's GameStream identity (IMP-30.04, baseline 646; INV-550): an RSA 2048 key made in the AndroidKeyStore,
 * never leaving it, with its self-signed certificate. Hosts tell paired clients apart by this certificate. Its key
 * manager offers only this key, never another of the device's (File Transfer's or the BBS's), whatever a host asks.
 * The key also allows a raw RSA operation (INV-745): Conscrypt signs a TLS 1.3 RSA-PSS handshake by padding the digest
 * itself and asking Keystore to apply the key unpadded (google/conscrypt#1201), so a sign-only key cannot answer a
 * host that asks for this certificate (Sunshine on the Thor, 2026-11-03). The input is always PSS-padded by then; the
 * key encrypts nothing and serves GameStream only.
 */
internal class GameStreamIdentity private constructor(private val key: PrivateKey, private val certificate: X509Certificate) :
    GameStreamClientIdentity {
    override val certificatePem: ByteArray = ("-----BEGIN CERTIFICATE-----\n" +
        Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certificate.encoded) +
        "\n-----END CERTIFICATE-----\n").toByteArray(Charsets.US_ASCII)
    override val certificateSignature: ByteArray get() = certificate.signature

    override fun sign(data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withRSA").run { initSign(key); update(data); sign() }

    /** For the HTTPS steps: this key and certificate only. */
    val keyManagers: Array<KeyManager> get() = arrayOf(OnlyThisKey(key, certificate))

    private class OnlyThisKey(private val key: PrivateKey, private val certificate: X509Certificate) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getCertificateChain(alias: String?) = if (alias == ALIAS) arrayOf(certificate) else null
        override fun getPrivateKey(alias: String?) = if (alias == ALIAS) key else null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    companion object {
        const val ALIAS = "goldenage.gamestream.client"
        private const val TWENTY_YEARS = 20L * 365 * 24 * 60 * 60 * 1000
        private const val DAY = 24L * 60 * 60 * 1000

        /** The identity, made the first time; null when Android's keystore will not make or give it. */
        fun obtain(): GameStreamIdentity? = try {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            // A key made before INV-745 cannot complete a TLS 1.3 handshake, so it never finished a pairing (INV-550
            // keeps nothing until all five steps pass): it is replaced, and no host's pairing is lost.
            if (store.containsAlias(ALIAS) && !answersTls(store)) store.deleteEntry(ALIAS)
            if (!store.containsAlias(ALIAS)) generate()
            val key = store.getKey(ALIAS, null) as? PrivateKey
            val certificate = store.getCertificate(ALIAS) as? X509Certificate
            if (key == null || certificate == null) null else GameStreamIdentity(key, certificate)
        } catch (_: GeneralSecurityException) { null } catch (_: ProviderException) { null } catch (_: java.io.IOException) { null }

        /** Whether the kept key allows the raw RSA operation a TLS 1.3 handshake needs (INV-745). */
        private fun answersTls(store: KeyStore): Boolean {
            val key = store.getKey(ALIAS, null) as? PrivateKey ?: return false
            val info = java.security.KeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
                .getKeySpec(key, android.security.keystore.KeyInfo::class.java)
            return KeyProperties.ENCRYPTION_PADDING_NONE in info.encryptionPaddings
        }

        private fun generate() {
            val now = System.currentTimeMillis()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384,
                        KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setCertificateSubject(X500Principal("CN=Goldenage Retro"))
                    .setCertificateSerialNumber(BigInteger(64, SecureRandom()))
                    .setCertificateNotBefore(Date(now - DAY))
                    .setCertificateNotAfter(Date(now + TWENTY_YEARS))
                    .setUserAuthenticationRequired(false)
                    .build())
            }.generateKeyPair()
        }
    }
}
