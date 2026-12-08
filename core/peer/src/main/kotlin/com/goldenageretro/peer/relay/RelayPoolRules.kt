/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

/** Parsed NIP-01 relay text frame dispatched by [RelayPool]. */
internal sealed interface RelayTextFrame {
    data class Event(val subscription: String, val raw: Any?) : RelayTextFrame
    data class Closed(val subscription: String?, val reason: String) : RelayTextFrame
    data class Notice(val text: String) : RelayTextFrame
    data class Ok(val accepted: Boolean, val reason: String, val validReport: Boolean) : RelayTextFrame
}

/**
 * Equal jitter: the delay d doubles from [base] per failure up to [max], and the wait is d/2 plus a random share
 * ([r] in 0..1) of d/2 — spread out, so many devices never retry in lockstep, and never faster than d/2.
 */
internal fun relayBackoffMs(failures: Int, base: Long, max: Long, r: Double): Long {
    val d = minOf(max, base * (1L shl (failures - 1).coerceIn(0, 30)))
    return d / 2 + (r * (d / 2)).toLong()
}

/**
 * Whether [event] matches a NIP-01 [filter]; the relay's word is not taken for it. A filter key this client
 * does not understand matches nothing, so an unchecked condition never lets an event through.
 */
internal fun relayMatchesFilter(filter: Map<String, Any?>, event: NostrEvent): Boolean = filter.all { (key, value) ->
    val list = value as? List<*>
    when {
        key == "limit" -> true
        key == "kinds" -> list != null && list.any { (it as? Number)?.toLong() == event.kind.toLong() }
        key == "authors" -> list != null && event.pubkey in list
        key == "ids" -> list != null && event.id in list
        key == "since" -> (value as? Number)?.let { event.createdAt >= it.toLong() } ?: false
        key == "until" -> (value as? Number)?.let { event.createdAt <= it.toLong() } ?: false
        key.length == 2 && key[0] == '#' -> list != null &&
            event.tags.any { it.size >= 2 && it[0] == key.substring(1) && it[1] in list }
        else -> false
    }
}

/** Validates a NIP-01 OK frame carries a 64-hex event ID and four total fields. */
internal fun isValidRelayPublicationReport(message: List<*>): Boolean {
    val id = message.getOrNull(1) as? String ?: return false
    return message.size == 4 && id.length == 64 && id.all { it in '0'..'9' || it in 'a'..'f' }
}

/** Parses a raw relay JSON text message into a bounded [RelayTextFrame], or null if unrecognized/invalid. */
internal fun parseRelayTextFrame(text: String): RelayTextFrame? {
    val message = try {
        Json.parse(text)
    } catch (_: JsonException) {
        return null
    } as? List<*> ?: return null
    return when (message.firstOrNull()) {
        "EVENT" -> if (message.size == 3) {
            (message[1] as? String)?.let { RelayTextFrame.Event(it, message[2]) }
        } else null
        "CLOSED" -> RelayTextFrame.Closed(
            subscription = message.getOrNull(1) as? String,
            reason = (message.getOrNull(2) as? String)?.take(120).orEmpty(),
        )
        "NOTICE" -> RelayTextFrame.Notice((message.getOrNull(1) as? String)?.take(120).orEmpty())
        "OK" -> when (message.getOrNull(2)) {
            true -> RelayTextFrame.Ok(
                accepted = true,
                reason = (message.getOrNull(3) as? String)?.take(120).orEmpty(),
                validReport = isValidRelayPublicationReport(message),
            )
            false -> RelayTextFrame.Ok(
                accepted = false,
                reason = (message.getOrNull(3) as? String)?.take(120).orEmpty(),
                validReport = isValidRelayPublicationReport(message),
            )
            else -> null
        }
        else -> null
    }
}
