/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import java.util.Base64

/**
 * A sealed first-call message as a relay event (IMPLEMENTATION-BASELINE-65): an ephemeral kind (relayed, not stored),
 * signed by a throwaway key made for this call, tagged only with where it goes, content the sealed bytes in base64.
 */
object Envelope {
    const val KIND = 21_060
    private val MAX_ENCODED = (1 + 65 + Sealed.SIZES.last() + 16 + 2) / 3 * 4 + 4

    fun event(tag: String, sealed: ByteArray, relayKey: ByteArray, now: Long): NostrEvent =
        NostrEvent.signed(relayKey, now, KIND, listOf(listOf("t", tag)), Base64.getEncoder().encodeToString(sealed))

    /** The sealed bytes, or null for anything that is not exactly an envelope's content. */
    fun sealedOf(event: NostrEvent): ByteArray? {
        if (event.kind != KIND || event.content.length > MAX_ENCODED) return null
        val bytes = runCatching { Base64.getDecoder().decode(event.content) }.getOrNull() ?: return null
        return if (Base64.getEncoder().encodeToString(bytes) == event.content) bytes else null
    }

    /** The subscription filter for envelopes addressed to [tag]. */
    fun filter(tag: String): Map<String, Any?> = mapOf("kinds" to listOf(KIND), "#t" to listOf(tag))
}
