/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.Sealed
import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sealed envelopes, call frames and announcements, attacked field by field (IMPLEMENTATION-BASELINE-65). */
class BbsPrimitivesTest {
    private val recipient = P256Dh.generateKeyPair()

    @Test fun randomBytesNeverDecodeIntoAFrameOrThrow() {
        val r = Random(65)
        repeat(3_000) { CallFrame.decode(ByteArray(r.nextInt(0, 700)).also(r::nextBytes)) }
    }

    @Test fun framesRoundTripAndRefuseAnythingElse() {
        val id = ByteArray(16) { it.toByte() }
        val frames = listOf(CallFrame.Call(id, recipient.public, byteArrayOf(1, 2)), CallFrame.Welcome(id, byteArrayOf(3)),
            CallFrame.Proof(id, byteArrayOf(4), "Mike"), CallFrame.Answer(id, byteArrayOf(5)))
        for (f in frames) {
            val bytes = CallFrame.encode(f)
            assertArrayEquals(bytes, CallFrame.encode(CallFrame.decode(bytes)!!))
            assertNull("trailing byte", CallFrame.decode(bytes + 0))
            assertNull("truncated", CallFrame.decode(bytes.copyOf(bytes.size - 1)))
        }
        assertNull("unknown type", CallFrame.decode(byteArrayOf(9) + id + byteArrayOf(0, 1, 1)))
        assertNull("empty noise", CallFrame.decode(byteArrayOf(CallFrame.WELCOME) + id + byteArrayOf(0, 0)))
        assertNull("oversized noise", CallFrame.decode(byteArrayOf(CallFrame.WELCOME) + id + byteArrayOf(0x10, 0x01) + ByteArray(4097)))
        // Whole, valid UTF-8 carrying a right-to-left override (built from ASCII: no raw bidi character in source).
        val override = ("a" + String(Character.toChars(0x202E)) + "b").toByteArray()
        val dirtyName = byteArrayOf(CallFrame.PROOF) + id + byteArrayOf(0, 1, 4) + byteArrayOf(override.size.toByte()) + override
        assertNull("a name that is not clean", CallFrame.decode(dirtyName))
    }

    @Test fun namesAreTextOnly() {
        assertEquals("Mike", CallFrame.cleanName("  Mi\u0000k\u202Ee\u200B  "))
        assertEquals("a line", CallFrame.cleanName("a\u2028 line"))
        assertEquals(32, CallFrame.cleanName("x".repeat(100)).length)
        assertEquals("emoji kept whole", 32, CallFrame.cleanName("😀".repeat(40)).codePointCount(0, CallFrame.cleanName("😀".repeat(40)).length))
    }

    // ---- announcements ---------------------------------------------------------------------------------------------

    private val bbs = SoftwareIdentity()
    private val number = BbsNumber.of(PeerIdentity.fingerprintOf(bbs.publicKey))
    private val now = 1_800_000_000L

    private fun announcement(identity: IdentityKey = bbs, topic: String = Announcement.topicOf(number), at: Long = now, lifetime: Long = 600,
                             sealKey: ByteArray = recipient.public, edit: (MutableMap<String, Any?>) -> Unit = {}): NostrEvent {
        val exp = at + lifetime
        val sig = identity.sign(Announcement.statement(topic, identity.publicKey, sealKey, at, exp))
        val b64 = Base64.getEncoder()
        val content = linkedMapOf<String, Any?>("v" to 1L, "id" to b64.encodeToString(identity.publicKey), "seal" to b64.encodeToString(sealKey),
            "at" to at, "exp" to exp, "sig" to b64.encodeToString(sig)).also(edit)
        return NostrEvent.signed(Bip340.newSecretKey(), at, Announcement.KIND, listOf(listOf("d", topic)), Json.write(content))
    }

    private fun refusal(e: NostrEvent, dialed: String = number, at: Long = now, remembered: ByteArray? = null) =
        (Announcement.check(e, dialed, at, remembered) as? Announcement.Check.Refused)?.why

    @Test fun aGenuineAnnouncementIsAccepted() {
        val made = Announcement.create(bbs, recipient.public, now, 600, Bip340.newSecretKey())
        val ok = Announcement.check(made, number, now + 10, null) as Announcement.Check.Valid
        assertArrayEquals(recipient.public, ok.sealKey)
        assertTrue("carries an expiration tag", made.tags.any { it[0] == "expiration" })
        assertTrue("no name or anything else", Json.parse(made.content).let { (it as Map<*, *>).keys } == setOf("v", "id", "seal", "at", "exp", "sig"))
    }

    @Test fun everyForgedOrStaleAnnouncementIsRefused() {
        val impostor = SoftwareIdentity()
        assertEquals("another number's topic", Announcement.Refusal.WRONG_TOPIC, refusal(announcement(), dialed = "000-000-0000"))
        assertEquals("an impostor signing for this number's topic", Announcement.Refusal.WRONG_NUMBER, refusal(announcement(identity = impostor)))
        assertEquals("expired", Announcement.Refusal.EXPIRED, refusal(announcement(), at = now + 601))
        assertEquals("from the future", Announcement.Refusal.NOT_YET_VALID, refusal(announcement(at = now + 3_600)))
        assertEquals("lifetime over an hour", Announcement.Refusal.MALFORMED, refusal(announcement(lifetime = Announcement.MAX_LIFETIME_S + 1)))
        assertEquals("seal key swapped after signing", Announcement.Refusal.BAD_SIGNATURE, refusal(announcement { it["seal"] = Base64.getEncoder().encodeToString(P256Dh.generateKeyPair().public) }))
        assertEquals("expiry extended after signing", Announcement.Refusal.BAD_SIGNATURE, refusal(announcement { it["exp"] = now + 900 }))
        assertEquals("seal key not on the curve", Announcement.Refusal.MALFORMED, refusal(announcement(sealKey = ByteArray(65).also { it[0] = 4 })))
        assertEquals("an extra field", Announcement.Refusal.MALFORMED, refusal(announcement { it["name"] = "My BBS" }))
        assertEquals("loose base64 (no padding, which Java would accept)", Announcement.Refusal.MALFORMED,
            refusal(announcement { it["id"] = (it["id"] as String).trimEnd('=') }))
        assertEquals("the BBS we remember is another", Announcement.Refusal.IDENTITY_CHANGED, refusal(announcement(), remembered = PeerIdentity.fingerprintOf(impostor.publicKey)))
        assertTrue("the one we remember is fine", Announcement.check(announcement(), number, now, PeerIdentity.fingerprintOf(bbs.publicKey)) is Announcement.Check.Valid)
    }

    /**
     * INV-227 by construction: the first-call code cannot even name an address — no socket, address or direct-connection
     * type appears in it. A source scan, skipped where there are no sources (a device).
     */
    @Test fun theFirstCallCodeHasNoWayToSendAnAddress() {
        val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val dir = java.io.File(root, "bbs/src/main/kotlin/com/goldenageretro/bbs")
        val firstCall = setOf("Announcement.kt", "BbsCall.kt", "BbsDesk.kt", "CallFrames.kt", "TrustStore.kt", "BbsNumber.kt")
        assertTrue("the first-call files are where the scan looks", dir.listFiles()!!.map { it.name }.containsAll(firstCall))
        val offenders = dir.listFiles()!!.filter { it.name in firstCall }.filter { f ->
            val t = f.readText()
            listOf("java.net", "InetAddress", "InetSocketAddress", "DatagramSocket", "DirectConnection", "peer.net.").any { it in t }
        }.map { it.name }
        assertTrue("address-capable code in the first call: $offenders", offenders.isEmpty())
    }
}
