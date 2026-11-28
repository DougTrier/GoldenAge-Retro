/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.Sealed
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sealed relay messages and their envelopes, attacked byte by byte (IMPLEMENTATION-BASELINE-65; INV-251). */
class SealedTest {
    private val recipient = P256Dh.generateKeyPair()
    private val now = 1_800_000_000L
    private val toBbs = "to-bbs"
    private val toCaller = "to-caller"

    @Test fun aSealedMessageOpensOnlyForItsRecipientAndContext() {
        val message = "hello".toByteArray()
        val sealed = Sealed.seal(recipient.public, message, toBbs)
        assertArrayEquals(message, Sealed.open(recipient, sealed, toBbs))
        assertNull("another key", Sealed.open(P256Dh.generateKeyPair(), sealed, toBbs))
        assertNull("the other direction", Sealed.open(recipient, sealed, toCaller))
        for (i in sealed.indices step 7) {
            val t = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("byte $i changed", Sealed.open(recipient, t, toBbs))
        }
        assertNull("truncated", Sealed.open(recipient, sealed.copyOf(sealed.size - 1), toBbs))
    }

    /** A fresh ephemeral key per message: every AES key is used once, so the fixed nonce never repeats under a key. */
    @Test fun everySealUsesAFreshKey() {
        val a = Sealed.seal(recipient.public, "same".toByteArray(), toBbs)
        val b = Sealed.seal(recipient.public, "same".toByteArray(), toBbs)
        assertTrue("different ephemeral keys", !a.copyOfRange(1, 66).contentEquals(b.copyOfRange(1, 66)))
    }

    /** Relays see only a few sizes (NIP-44's padding lesson). */
    @Test fun sealedSizesRevealOnlyABucket() {
        val sizes = (0..Sealed.MAX_PLAINTEXT step 997).map { Sealed.seal(recipient.public, ByteArray(it), toBbs).size - 66 - 16 }.toSet()
        assertTrue("only the fixed sizes: $sizes", Sealed.SIZES.toSet().containsAll(sizes))
        assertEquals(Sealed.SIZES.first(), Sealed.seal(recipient.public, ByteArray(1), toBbs).size - 66 - 16)
        try { Sealed.seal(recipient.public, ByteArray(Sealed.MAX_PLAINTEXT + 1), toBbs); throw AssertionError("too large sealed") } catch (_: IllegalArgumentException) { }
    }

    @Test fun paddingIsStrict() {
        val padded = Sealed.pad("abc".toByteArray())
        assertArrayEquals("abc".toByteArray(), Sealed.unpad(padded))
        assertNull("a non-zero padding byte", Sealed.unpad(padded.copyOf().also { it[100] = 1 }))
        assertNull("a length beyond the size", Sealed.unpad(padded.copyOf().also { it[0] = 0x7f }))
        assertNull("not a fixed size", Sealed.unpad(padded.copyOf(padded.size - 1)))
    }

    @Test fun anEphemeralKeyOffTheCurveIsRefused() {
        val sealed = Sealed.seal(recipient.public, "x".toByteArray(), toBbs)
        val offCurve = sealed.copyOf().also { it[40] = (it[40].toInt() xor 0x55).toByte() }
        assertNull(Sealed.open(recipient, offCurve, toBbs))
    }

    @Test fun envelopesCarryExactlySealedBytes() {
        val sealed = Sealed.seal(recipient.public, "x".toByteArray(), toBbs)
        val e = Envelope.event("tag", sealed, Bip340.newSecretKey(), now)
        assertArrayEquals(sealed, Envelope.sealedOf(e))
        val loose = NostrEvent.signed(Bip340.newSecretKey(), now, Envelope.KIND, listOf(listOf("t", "tag")), e.content + "=")
        assertNull(Envelope.sealedOf(loose))
        val otherKind = NostrEvent.signed(Bip340.newSecretKey(), now, 1, listOf(listOf("t", "tag")), e.content)
        assertNull(Envelope.sealedOf(otherKind))
    }

    @Test fun randomBytesNeverOpenOrThrow() {
        val r = Random(65)
        repeat(3_000) {
            val junk = ByteArray(r.nextInt(0, 700)).also(r::nextBytes).also { if (it.isNotEmpty() && r.nextBoolean()) it[0] = 1 }
            assertNull(Sealed.open(recipient, junk, toBbs))
        }
    }
}
