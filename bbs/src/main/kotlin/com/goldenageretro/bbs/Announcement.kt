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
import com.goldenageretro.peer.Signatures
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.noise.SymmetricState
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.JsonException
import com.goldenageretro.peer.relay.NostrEvent
import java.util.Base64

/**
 * The BBS's signed "on, at this number" record (IMPLEMENTATION-BASELINE-65; INV-142, INV-227, INV-252).
 *
 * Published while the BBS is on as an addressable Nostr event (kind 30078, `d` = the number's topic) with a NIP-40
 * expiration, signed by a throwaway relay key. What counts is inside: the BBS identity key, the key callers seal their
 * first messages to, and the times, all signed by the **Keystore identity key**. A caller accepts it only when that
 * signature is valid, the identity produces the number dialed, it is current, and — once a BBS is remembered — the
 * identity is the remembered one (a different key is IDENTITY_CHANGED, never the old BBS). It carries no name, board or
 * anything else: before approval a caller learns nothing the number does not already imply.
 */
object Announcement {
    const val KIND = 30_078
    const val VERSION = 1L
    /** Announcements live at most this long; the BBS re-announces well before. */
    const val MAX_LIFETIME_S = 3_600L
    /** Clocks differ: an announcement dated up to this far ahead is accepted. */
    const val CLOCK_SKEW_S = 300L

    enum class Refusal { MALFORMED, WRONG_TOPIC, EXPIRED, NOT_YET_VALID, BAD_SIGNATURE, WRONG_NUMBER, IDENTITY_CHANGED }

    sealed interface Check {
        class Valid(val identity: ByteArray, val fingerprint: ByteArray, val sealKey: ByteArray, val expiresAt: Long) : Check
        data class Refused(val why: Refusal) : Check
    }

    /** The relay meeting place for a number (contract §3). */
    fun topicOf(number: String): String =
        NostrEvent.hex(SymmetricState.sha256("goldenage-bbs-room-v1|$number".toByteArray(Charsets.UTF_8)))

    /** The exact statement the identity key signs; public because it is the published format. */
    fun statement(topic: String, identity: ByteArray, sealKey: ByteArray, at: Long, expires: Long): ByteArray =
        ("goldenage-bbs-announce-v1\n$topic\n" + b64(identity) + "\n" + b64(sealKey) + "\n$at\n$expires").toByteArray(Charsets.UTF_8)

    /** A new announcement for [identity]'s number, sealed-to key [sealKey], valid for [lifetimeS] from [now]. */
    fun create(identity: IdentityKey, sealKey: ByteArray, now: Long, lifetimeS: Long, relayKey: ByteArray): NostrEvent {
        require(lifetimeS in 1..MAX_LIFETIME_S)
        val number = BbsNumber.of(PeerIdentity.fingerprintOf(identity.publicKey))
        val topic = topicOf(number)
        val expires = now + lifetimeS
        val signature = identity.sign(statement(topic, identity.publicKey, sealKey, now, expires))
        val content = Json.write(linkedMapOf("v" to VERSION, "id" to b64(identity.publicKey), "seal" to b64(sealKey), "at" to now,
            "exp" to expires, "sig" to b64(signature)))
        return NostrEvent.signed(relayKey, now, KIND, listOf(listOf("d", topic), listOf("expiration", expires.toString())), content)
    }

    fun check(event: NostrEvent, dialed: String, now: Long, remembered: ByteArray?): Check {
        val topic = topicOf(dialed)
        if (event.kind != KIND) return Check.Refused(Refusal.MALFORMED)
        if (event.tags.none { it.size == 2 && it[0] == "d" && it[1] == topic }) return Check.Refused(Refusal.WRONG_TOPIC)
        val m = try { Json.parse(event.content) as? Map<*, *> } catch (_: JsonException) { null } ?: return Check.Refused(Refusal.MALFORMED)
        if (m.keys != setOf("v", "id", "seal", "at", "exp", "sig") || m["v"] != VERSION) return Check.Refused(Refusal.MALFORMED)
        val identity = unb64(m["id"]) ?: return Check.Refused(Refusal.MALFORMED)
        val sealKey = unb64(m["seal"]) ?: return Check.Refused(Refusal.MALFORMED)
        val signature = unb64(m["sig"]) ?: return Check.Refused(Refusal.MALFORMED)
        val at = m["at"] as? Long ?: return Check.Refused(Refusal.MALFORMED)
        val expires = m["exp"] as? Long ?: return Check.Refused(Refusal.MALFORMED)
        if (identity.size > Signatures.MAX_PUBLIC_KEY || signature.size > Signatures.MAX_SIGNATURE) return Check.Refused(Refusal.MALFORMED)
        if (runCatching { P256Dh.decode(sealKey) }.isFailure) return Check.Refused(Refusal.MALFORMED)
        if (expires <= at || expires - at > MAX_LIFETIME_S) return Check.Refused(Refusal.MALFORMED)
        if (at > now + CLOCK_SKEW_S) return Check.Refused(Refusal.NOT_YET_VALID)
        if (expires <= now) return Check.Refused(Refusal.EXPIRED)
        if (!Signatures.verify(identity, statement(topic, identity, sealKey, at, expires), signature)) return Check.Refused(Refusal.BAD_SIGNATURE)
        val fingerprint = PeerIdentity.fingerprintOf(identity)
        if (BbsNumber.of(fingerprint) != dialed) return Check.Refused(Refusal.WRONG_NUMBER)
        if (remembered != null && !java.security.MessageDigest.isEqual(remembered, fingerprint)) return Check.Refused(Refusal.IDENTITY_CHANGED)
        return Check.Valid(identity, fingerprint, sealKey, expires)
    }

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    /** Strict base64: exactly what our encoder writes, nothing more (no line breaks, no padding games). */
    private fun unb64(v: Any?): ByteArray? {
        val s = v as? String ?: return null
        if (s.length > 1_024) return null
        val bytes = runCatching { Base64.getDecoder().decode(s) }.getOrNull() ?: return null
        return if (b64(bytes) == s) bytes else null
    }
}
