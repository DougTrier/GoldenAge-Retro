/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.shortcuts.GameStreamIdentity
import java.math.BigInteger
import java.net.InetAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * This device's GameStream identity answers a TLS 1.3 server that asks for its certificate (INV-745). Found on the
 * Thor, 2026-11-03: pairing with Doug's Sunshine PC failed at the first HTTPS step with "Incompatible padding mode".
 * Conscrypt signs RSA-PSS by padding the digest itself and asking Keystore for a raw RSA operation, so a key made for
 * signing only cannot complete the handshake (google/conscrypt#1201). On the loopback address only; a disposable
 * emulator's identity is made afresh for the test.
 */
@RunWith(AndroidJUnit4::class)
class GameStreamIdentityTlsTest {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @After fun removeTheServerKey() {
        store.deleteEntry(SERVER_ALIAS)
    }

    @Test fun theIdentityCompletesATls13HandshakeThatAsksForItsCertificate() {
        store.deleteEntry(GameStreamIdentity.ALIAS)
        val identity = checkNotNull(GameStreamIdentity.obtain()) { "no identity" }
        makeServerKey()
        val serverKey = store.getKey(SERVER_ALIAS, null) as PrivateKey
        val serverCertificate = store.getCertificate(SERVER_ALIAS) as X509Certificate
        val seen = arrayOfNulls<X509Certificate>(1)
        val server = SSLContext.getInstance("TLS").apply {
            init(arrayOf(OneKey(SERVER_ALIAS, serverKey, serverCertificate)), arrayOf(Recording(seen)), SecureRandom())
        }.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as SSLServerSocket
        server.enabledProtocols = arrayOf("TLSv1.3")
        server.needClientAuth = true
        val pool = Executors.newSingleThreadExecutor()
        try {
            val accepted = pool.submit<Int> {
                (server.accept() as SSLSocket).use { socket ->
                    socket.soTimeout = 15_000
                    socket.startHandshake()
                    val byte = socket.inputStream.read()
                    socket.outputStream.write(byte)
                    socket.outputStream.flush()
                    byte
                }
            }
            val client = SSLContext.getInstance("TLS").apply {
                init(identity.keyManagers, arrayOf(Recording(arrayOfNulls(1))), SecureRandom())
            }
            (client.socketFactory.createSocket(Socket(InetAddress.getLoopbackAddress(), server.localPort),
                "localhost", server.localPort, true) as SSLSocket).use { socket ->
                socket.soTimeout = 15_000
                socket.enabledProtocols = arrayOf("TLSv1.3")
                socket.startHandshake()
                assertEquals("TLSv1.3", socket.session.protocol)
                socket.outputStream.write(7)
                socket.outputStream.flush()
                assertEquals(7, socket.inputStream.read())
            }
            assertEquals(7, accepted.get(20, TimeUnit.SECONDS))
            val expected = (store.getCertificate(GameStreamIdentity.ALIAS) as X509Certificate).encoded
            assertArrayEquals("the server saw this device's certificate", expected, checkNotNull(seen[0]).encoded)
        } finally {
            server.close()
            pool.shutdownNow()
        }
    }

    /** A key made before the fix, sign-only, is replaced on first use, so a device that tried before can pair now. */
    @Test fun aSignOnlyKeyFromBeforeIsReplaced() {
        store.deleteEntry(GameStreamIdentity.ALIAS)
        val now = System.currentTimeMillis()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(GameStreamIdentity.ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setCertificateSubject(X500Principal("CN=Goldenage Retro"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setCertificateNotBefore(Date(now - 86_400_000L))
                .setCertificateNotAfter(Date(now + 86_400_000L))
                .build())
        }.generateKeyPair()
        checkNotNull(GameStreamIdentity.obtain()) { "no identity" }
        val key = store.getKey(GameStreamIdentity.ALIAS, null) as PrivateKey
        val info = java.security.KeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
            .getKeySpec(key, android.security.keystore.KeyInfo::class.java)
        assertEquals(listOf(KeyProperties.ENCRYPTION_PADDING_NONE), info.encryptionPaddings.toList())
    }

    private fun makeServerKey() {
        val now = System.currentTimeMillis()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(SERVER_ALIAS, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setCertificateSubject(X500Principal("CN=test server"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setCertificateNotBefore(Date(now - 86_400_000L))
                .setCertificateNotAfter(Date(now + 86_400_000L))
                .build())
        }.generateKeyPair()
    }

    private class OneKey(private val alias: String, private val key: PrivateKey, private val certificate: X509Certificate) :
        X509ExtendedKeyManager() {
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = alias
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
        override fun getCertificateChain(alias: String?) = if (alias == this.alias) arrayOf(certificate) else null
        override fun getPrivateKey(alias: String?) = if (alias == this.alias) key else null
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    }

    /** Test-only: records the peer's certificate and accepts it, so the handshake itself is what is tested. */
    @android.annotation.SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private class Recording(private val seen: Array<X509Certificate?>) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) { seen[0] = chain?.firstOrNull() }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) { seen[0] = chain?.firstOrNull() }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val SERVER_ALIAS = "goldenage.test.tls.server"
    }
}
