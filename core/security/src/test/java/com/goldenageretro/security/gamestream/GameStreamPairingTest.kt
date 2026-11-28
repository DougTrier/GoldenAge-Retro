/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.gamestream

import com.goldenageretro.security.gamestream.GameStreamPairing.Companion.aes
import com.goldenageretro.security.gamestream.GameStreamPairing.Companion.hex
import com.goldenageretro.security.gamestream.GameStreamPairing.Companion.sha256
import com.goldenageretro.security.gamestream.GameStreamPairing.Companion.unhex
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import javax.crypto.Cipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-550 (baseline 645): pairing keeps nothing until all five steps verify. The host side here is written from the
 * protocol as Sunshine's handlers describe it (docs/plans/SUNSHINE-PAIRING-DESIGN.md), with real keys and signatures,
 * so each check is exercised by an actual mismatch rather than a stubbed answer. A real host is the device test.
 */
class GameStreamPairingTest {
    private val random = SecureRandom()
    private fun rsa(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.genKeyPair()
    private fun sign(pair: KeyPair, data: ByteArray) =
        Signature.getInstance("SHA256withRSA").run { initSign(pair.private); update(data); sign() }
    private fun bytes(n: Int) = ByteArray(n).also(random::nextBytes)

    private val clientKeys = rsa()
    private val identity = object : GameStreamClientIdentity {
        override val certificatePem = "-----BEGIN CERTIFICATE-----client".toByteArray()
        override val certificateSignature = bytes(256)
        override fun sign(data: ByteArray) = sign(clientKeys, data)
    }

    private class Cert(val keys: KeyPair, override val encoded: ByteArray, override val signature: ByteArray) :
        GameStreamHostCertificate {
        override fun verifies(data: ByteArray, signature: ByteArray): Boolean =
            Signature.getInstance("SHA256withRSA").run { initVerify(keys.public); update(data); verify(signature) }
    }

    /** A GameStream host following the protocol; each knob makes one thing go wrong. */
    private inner class Host(
        val typedPin: String,
        val busy: Boolean = false,
        val refuseStep: Int = 0,
        val signer: KeyPair = rsa(),
        val sent: Cert = Cert(signer, bytes(300), bytes(256)),
        val tamperSignature: Boolean = false,
    ) : GameStreamPairingHost {
        val phases = mutableListOf<String>()
        var unpaired = 0
        var pinnedSeen: ByteArray? = null
        private var key = ByteArray(16)
        private val secret = bytes(16)
        private val challenge = bytes(16)
        private var clientHash = ByteArray(0)
        private var clientVerified = false
        private val pem = "-----BEGIN CERTIFICATE-----host".toByteArray()

        private fun reply(paired: Boolean, vararg fields: Pair<String, String>) =
            ("<?xml version=\"1.0\" encoding=\"utf-8\"?><root status_code=\"200\"><paired>${if (paired) 1 else 0}</paired>" +
                fields.joinToString("") { "<${it.first}>${it.second}</${it.first}>" } + "</root>").toByteArray()

        override fun pair(query: String): ByteArray? {
            val params = query.split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val phrase = params["phrase"] ?: params.keys.first { it != "devicename" && it != "updateState" }
            phases += phrase
            if (phases.size == refuseStep) return null
            return when (phrase) {
                "getservercert" -> {
                    key = sha256(unhex(params.getValue("salt"))!! + typedPin.toByteArray()).copyOf(16)
                    if (busy) reply(true) else reply(true, "plaincert" to hex(pem))
                }
                "clientchallenge" -> {
                    val theirs = aes(key, unhex(params.getValue("clientchallenge"))!!, Cipher.DECRYPT_MODE)
                    val hash = sha256(theirs + sent.signature + secret)
                    reply(true, "challengeresponse" to hex(aes(key, hash + challenge, Cipher.ENCRYPT_MODE)))
                }
                "serverchallengeresp" -> {
                    clientHash = aes(key, unhex(params.getValue("serverchallengeresp"))!!, Cipher.DECRYPT_MODE)
                    val signature = sign(signer, secret).also { if (tamperSignature) it[0] = (it[0] + 1).toByte() }
                    reply(true, "pairingsecret" to hex(secret + signature))
                }
                "clientpairingsecret" -> {
                    val value = unhex(params.getValue("clientpairingsecret"))!!
                    val theirSecret = value.copyOfRange(0, 16)
                    clientVerified = sha256(challenge + identity.certificateSignature + theirSecret).contentEquals(clientHash) &&
                        Signature.getInstance("SHA256withRSA").run {
                            initVerify(clientKeys.public); update(theirSecret); verify(value.copyOfRange(16, value.size))
                        }
                    reply(clientVerified)
                }
                else -> null
            }
        }

        override fun pairChallenge(pinned: ByteArray): ByteArray? {
            phases += "pairchallenge"
            pinnedSeen = pinned
            return reply(clientVerified)
        }

        override fun unpair() { unpaired++ }

        override fun certificate(pem: ByteArray): GameStreamHostCertificate? = sent.takeIf { pem.contentEquals(this.pem) }
    }

    @Test fun theRightPinPairsBothWaysAndPinsTheStepOneCertificate() {
        val host = Host("4821")
        val result = GameStreamPairing().pair(host, identity, "4821")
        assertTrue(result is GameStreamPairingResult.Paired)
        assertArrayEquals(host.sent.encoded, (result as GameStreamPairingResult.Paired).hostCertificate)
        assertArrayEquals("the HTTPS step trusts only the step-1 certificate", host.sent.encoded, host.pinnedSeen)
        assertEquals(listOf("getservercert", "clientchallenge", "serverchallengeresp", "clientpairingsecret", "pairchallenge"),
            host.phases)
        assertEquals(0, host.unpaired)
    }

    @Test fun aWrongPinKeepsNothingSendsNoSecretAndUnpairs() {
        val host = Host(typedPin = "1111")
        assertEquals(GameStreamPairingResult.WrongPin, GameStreamPairing().pair(host, identity, "4821"))
        assertFalse("this device's secret is never sent after a failed check", "clientpairingsecret" in host.phases)
        assertNull(host.pinnedSeen)
        assertEquals(1, host.unpaired)
    }

    /** CVE-2024-45407's attack: a certificate in step 1 that is not the key signing step 3. */
    @Test fun aSwappedCertificateIsRefusedBeforeAnySecret() {
        val host = Host("4821", sent = Cert(rsa(), bytes(300), bytes(256)))
        assertEquals(GameStreamPairingResult.BadSignature, GameStreamPairing().pair(host, identity, "4821"))
        assertFalse("clientpairingsecret" in host.phases)
        assertEquals(1, host.unpaired)
    }

    @Test fun aTamperedSignatureIsRefused() {
        val host = Host("4821", tamperSignature = true)
        assertEquals(GameStreamPairingResult.BadSignature, GameStreamPairing().pair(host, identity, "4821"))
        assertEquals(1, host.unpaired)
    }

    @Test fun aHostPairingWithAnotherDeviceSaysSo() {
        val host = Host("4821", busy = true)
        assertEquals(GameStreamPairingResult.AlreadyPairing, GameStreamPairing().pair(host, identity, "4821"))
        assertEquals(listOf("getservercert"), host.phases)
    }

    @Test fun eachStepUnansweredFailsAtThatStepAndKeepsNothing() {
        for (step in 1..4) {
            val host = Host("4821", refuseStep = step)
            assertEquals("step $step", GameStreamPairingResult.Failed(step), GameStreamPairing().pair(host, identity, "4821"))
            assertNull(host.pinnedSeen)
            assertEquals("a failure after step 1 unpairs", if (step == 1) 0 else 1, host.unpaired)
        }
    }

    /**
     * Codex release re-audit 16, finding 16-02: for a host this device is already paired with, no failure of the
     * protocol (a busy host, an unanswered step, a wrong PIN, a bad signature) sends unpair, so the earlier pairing the
     * launcher keeps is never asked away. The results are the same as for a new host.
     */
    @Test fun aHostAlreadyPairedIsNeverAskedToForgetThisDeviceOnAFailure() {
        val busy = Host("4821", busy = true)
        assertEquals(GameStreamPairingResult.AlreadyPairing, GameStreamPairing().pair(busy, identity, "4821", false))
        assertEquals(0, busy.unpaired)
        for (step in 1..4) {
            val host = Host("4821", refuseStep = step)
            assertEquals("step $step", GameStreamPairingResult.Failed(step),
                GameStreamPairing().pair(host, identity, "4821", unpairOnFailure = false))
            assertEquals("step $step", 0, host.unpaired)
        }
        val wrong = Host(typedPin = "1111")
        assertEquals(GameStreamPairingResult.WrongPin, GameStreamPairing().pair(wrong, identity, "4821", false))
        assertEquals(0, wrong.unpaired)
        val swapped = Host("4821", sent = Cert(rsa(), bytes(300), bytes(256)))
        assertEquals(GameStreamPairingResult.BadSignature, GameStreamPairing().pair(swapped, identity, "4821", false))
        assertEquals(0, swapped.unpaired)
        val tampered = Host("4821", tamperSignature = true)
        assertEquals(GameStreamPairingResult.BadSignature, GameStreamPairing().pair(tampered, identity, "4821", false))
        assertEquals(0, tampered.unpaired)
    }

    /** A new host's busy reply still unpairs, as before: nothing of this device is left on it. */
    @Test fun aNewHostThatIsBusyIsAskedToKeepNothing() {
        val host = Host("4821", busy = true)
        assertEquals(GameStreamPairingResult.AlreadyPairing, GameStreamPairing().pair(host, identity, "4821"))
        assertEquals(1, host.unpaired)
    }

    @Test fun thePinIsFourDigitsFromSecureRandom() {
        repeat(200) { assertTrue(Regex("[0-9]{4}").matches(GameStreamPairing.newPin(random))) }
        assertTrue(runCatching { GameStreamPairing().pair(Host("12345"), identity, "12345") }.isFailure)
    }

    /** Audit A-07 (INV-594): a device language with its own digits must not change what is hashed and typed. */
    @Test fun thePinStaysAsciiDigitsInEveryDeviceLanguage() {
        val before = java.util.Locale.getDefault()
        try {
            for (tag in listOf("ar-EG", "fa-IR", "bn-BD", "mr-IN", "my-MM")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(tag))
                repeat(50) { assertTrue(tag, Regex("[0-9]{4}").matches(GameStreamPairing.newPin(random))) }
            }
        } finally { java.util.Locale.setDefault(before) }
    }

    @Test fun hexIsAsciiOnlyAndExact() {
        assertArrayEquals(byteArrayOf(0x0a, 0xff.toByte()), unhex("0AfF"))
        assertNull(unhex("0"))
        assertNull("another script's digits are not hex", unhex("١٢"))
        assertEquals("00FF10", hex(byteArrayOf(0, -1, 16)))
    }
}
