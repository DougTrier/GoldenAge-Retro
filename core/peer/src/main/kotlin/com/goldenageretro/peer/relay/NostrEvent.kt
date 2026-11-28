/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import java.security.MessageDigest

/**
 * A Nostr event (NIP-01) as relays carry it (IMPLEMENTATION-BASELINE-61; INV-218, INV-219). The id is the SHA-256 of
 * `[0,pubkey,created_at,kind,tags,content]` serialized exactly as NIP-01 says; [parse] recomputes it and refuses any
 * event whose id does not match. The signature is checked separately (BIP-340), and a relay is never trusted for
 * either: an event is only as good as its own id and signature.
 */
class NostrEvent private constructor(
    val id: String,
    val pubkey: String,
    val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
    val sig: String,
) {
    /** Why an event was refused: the bounds, the fields, or an id that does not match its contents. */
    enum class Refusal { MALFORMED, TOO_LARGE, WRONG_ID }

    sealed interface Read {
        data class Ok(val event: NostrEvent) : Read
        data class Refused(val why: Refusal) : Read
    }

    /** True when [sig] is a valid BIP-340 signature by [pubkey] over the id (NIP-01). */
    fun signatureValid(): Boolean = Bip340.verify(unhex(pubkey), unhex(id), unhex(sig))

    /** The event as a JSON object, for `["EVENT", {...}]`. */
    fun toMap(): Map<String, Any?> = linkedMapOf("id" to id, "pubkey" to pubkey, "created_at" to createdAt, "kind" to kind,
        "tags" to tags, "content" to content, "sig" to sig)

    companion object {
        /** A new event signed with the throwaway [secretKey] (INV-214, INV-247). */
        fun signed(secretKey: ByteArray, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): NostrEvent {
            val pubkey = hex(Bip340.publicKey(secretKey))
            val id = idOf(pubkey, createdAt, kind, tags, content)
            return NostrEvent(id, pubkey, createdAt, kind, tags, content, hex(Bip340.sign(secretKey, unhex(id))))
        }

        private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

        const val MAX_TAGS = 256
        const val MAX_TAG_VALUES = 32
        const val MAX_CONTENT = 64 * 1024

        /** The NIP-01 id for these fields: lowercase hex SHA-256 of the canonical serialization. */
        fun idOf(pubkey: String, createdAt: Long, kind: Int, tags: List<List<String>>, content: String): String {
            val serialized = Json.writeForHash(listOf(0, pubkey, createdAt, kind, tags, content))
            return hex(MessageDigest.getInstance("SHA-256").digest(serialized.toByteArray(Charsets.UTF_8)))
        }

        /** An event from a relay's `["EVENT", subscription, {...}]`, or null when any field or the id is wrong. */
        fun parse(value: Any?): NostrEvent? = (read(value) as? Read.Ok)?.event

        fun read(value: Any?): Read {
            val malformed = Read.Refused(Refusal.MALFORMED)
            val tooLarge = Read.Refused(Refusal.TOO_LARGE)
            val m = value as? Map<*, *> ?: return malformed
            val id = m["id"] as? String ?: return malformed
            val pubkey = m["pubkey"] as? String ?: return malformed
            val sig = m["sig"] as? String ?: return malformed
            val createdAt = m["created_at"] as? Long ?: return malformed
            val kind = (m["kind"] as? Long)?.takeIf { it in 0..65535 }?.toInt() ?: return malformed
            val content = m["content"] as? String ?: return malformed
            if (!isHex(id, 64) || !isHex(pubkey, 64) || !isHex(sig, 128) || createdAt < 0) return malformed
            if (content.length > MAX_CONTENT) return tooLarge
            val rawTags = m["tags"] as? List<*> ?: return malformed
            if (rawTags.size > MAX_TAGS) return tooLarge
            val tags = rawTags.map { tag ->
                val values = tag as? List<*> ?: return malformed
                if (values.isEmpty()) return malformed
                if (values.size > MAX_TAG_VALUES) return tooLarge
                values.map { it as? String ?: return malformed }
            }
            if (idOf(pubkey, createdAt, kind, tags, content) != id) return Read.Refused(Refusal.WRONG_ID)
            return Read.Ok(NostrEvent(id, pubkey, createdAt, kind, tags, content, sig))
        }

        private fun isHex(s: String, length: Int) = s.length == length && s.all { it in '0'..'9' || it in 'a'..'f' }

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}
