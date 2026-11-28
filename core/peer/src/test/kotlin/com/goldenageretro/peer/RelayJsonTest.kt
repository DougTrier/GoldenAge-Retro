/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.JsonException
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.WebSocket
import java.net.InetAddress
import java.net.URI
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The relay JSON reader/writer and NIP-01 event ids (IMPLEMENTATION-BASELINE-61; INV-218, INV-219). */
class RelayJsonTest {
    @Test fun valuesRoundTrip() {
        val text = """["EVENT","sub",{"a":[1,-2,true,false,null],"b":"line\nquote\"back\\slash\ttab é😀é"}]"""
        val value = Json.parse(text)
        assertEquals(listOf("EVENT", "sub", mapOf("a" to listOf(1L, -2L, true, false, null), "b" to "line\nquote\"back\\slash\ttab é😀é")), value)
        assertEquals(value, Json.parse(Json.write(value)))
    }

    @Test fun everyBrokenRuleIsRefused() {
        val deep = "[".repeat(Json.MAX_DEPTH + 2) + "]".repeat(Json.MAX_DEPTH + 2)
        val many = "[" + (1..Json.MAX_ITEMS + 1).joinToString(",") { "0" } + "]"
        val cases = mapOf(
            "too deep" to deep, "too many values" to many,
            "fraction" to "[1.5]", "exponent" to "[1e3]", "leading zero" to "[01]", "out of range" to "[99999999999999999999]",
            "duplicate key" to """{"a":1,"a":2}""", "raw control character" to "[\"a\u0001b\"]",
            "lone high surrogate escaped" to """["\ud800"]""", "lone low surrogate escaped" to """["\udc00x"]""",
            "reversed pair" to """["\udc00\ud800"]""", "bad escape" to """["\x"]""", "short unicode escape" to """["\u12"]""",
            "signed unicode escape" to """["\u+123"]""", "trailing text" to "[] x", "unterminated" to """["abc""",
            "missing comma" to "[1 2]", "bare word" to "[nul]", "empty" to "",
        )
        for ((name, text) in cases) {
            try { Json.parse(text); throw AssertionError("$name was accepted") } catch (_: JsonException) { }
        }
    }

    @Test fun randomTextOnlyEverFailsCleanly() {
        val r = Random(62)
        val alphabet = "[]{}\",:0123456789-.eEtruefalsn\\u \n\ud800abc"
        repeat(50_000) {
            val text = String(CharArray(r.nextInt(0, 60)) { alphabet[r.nextInt(alphabet.length)] })
            try { Json.parse(text) } catch (_: JsonException) { }
        }
    }

    /** NIP-01: control characters without a named escape go in verbatim for the id, but never raw onto the wire. */
    @Test fun hashingAndWireFormsDifferOnlyInOtherControlCharacters() {
        assertEquals("[\"a\u0001b\"]", Json.writeForHash(listOf("a\u0001b")))
        assertEquals("[\"a\\u0001b\"]", Json.write(listOf("a\u0001b")))
        assertEquals(listOf("a\u0001b"), Json.parse(Json.write(listOf("a\u0001b"))))
        // We never write a string that another implementation would hash differently.
        for (lone in listOf("\ud800", "x\udc00", "\udc00\ud800")) {
            try { Json.writeForHash(listOf(lone)); throw AssertionError("wrote an unpaired surrogate") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun anEventWithAWrongIdOrFieldIsRefused() {
        val pubkey = "a".repeat(64)
        val id = NostrEvent.idOf(pubkey, 1_700_000_000, 1, listOf(listOf("t", "x")), "hello")
        fun event(vararg changes: Pair<String, Any?>) = mutableMapOf<String, Any?>("id" to id, "pubkey" to pubkey, "created_at" to 1_700_000_000L,
            "kind" to 1L, "tags" to listOf(listOf("t", "x")), "content" to "hello", "sig" to "b".repeat(128)).apply { putAll(changes) }

        /** A field changed and the id recomputed to match, so only the field's own rule can refuse it (found by forced red). */
        @Suppress("UNCHECKED_CAST")
        fun consistent(vararg changes: Pair<String, Any?>) = event(*changes).also {
            it["id"] = NostrEvent.idOf(it["pubkey"] as String, it["created_at"] as Long, (it["kind"] as Long).toInt(),
                it["tags"] as List<List<String>>, it["content"] as String)
        }
        assertTrue(NostrEvent.parse(event()) != null)
        assertTrue("the helper makes valid events", NostrEvent.parse(consistent("content" to "other")) != null)
        fun refusal(e: Map<String, Any?>) = (NostrEvent.read(e) as? NostrEvent.Read.Refused)?.why
        val wrongId = NostrEvent.Refusal.WRONG_ID
        val malformed = NostrEvent.Refusal.MALFORMED
        val tooLarge = NostrEvent.Refusal.TOO_LARGE
        assertEquals("content changed", wrongId, refusal(event("content" to "hellO")))
        assertEquals("tag changed", wrongId, refusal(event("tags" to listOf(listOf("t", "y")))))
        assertEquals("uppercase id", malformed, refusal(event("id" to id.uppercase())))
        assertEquals("short signature", malformed, refusal(event("sig" to "b".repeat(127))))
        assertEquals("kind out of range", malformed, refusal(consistent("kind" to 70_000L)))
        assertEquals("negative time", malformed, refusal(consistent("created_at" to -1L)))
        assertEquals("tag not a list", malformed, refusal(event("tags" to listOf("t"))))
        assertEquals("empty tag", malformed, refusal(consistent("tags" to listOf(emptyList<String>()))))
        assertEquals("tag too long", tooLarge, refusal(consistent("tags" to listOf(List(NostrEvent.MAX_TAG_VALUES + 1) { "v" }))))
        assertEquals("too many tags", tooLarge, refusal(consistent("tags" to List(NostrEvent.MAX_TAGS + 1) { listOf("t") })))
        assertEquals("content too long", tooLarge, refusal(consistent("content" to "c".repeat(NostrEvent.MAX_CONTENT + 1))))
        assertEquals("missing field", malformed, refusal(event().apply { remove("content") }))
    }

    /**
     * Real events written by other people's Nostr software: our serialization must reproduce every id. This is the
     * cross-implementation check NIP-01 needs, on live data rather than a hand-made sample.
     */
    @Test fun idsOfRealEventsFromAPublicRelayMatch() {
        assumeTrue("no network", runCatching { InetAddress.getByName("nos.lol") }.isSuccess)
        val ws = WebSocketLiveTest.RELAYS.firstNotNullOfOrNull { runCatching { WebSocket.connect(URI(it), 10_000) }.getOrNull() }
            ?: throw AssertionError("no relay answered")
        val events = mutableListOf<Map<*, *>>()
        try {
            ws.sendText("""["REQ","goldenage-ids",{"kinds":[0,1,3,7],"limit":60}]""")
            while (true) {
                val m = ws.receive() as? WebSocket.Message.Text ?: break
                val msg = runCatching { Json.parse(m.text) }.getOrNull() as? List<*> ?: continue
                if (msg.firstOrNull() == "EOSE") break
                if (msg.firstOrNull() == "EVENT" && msg.size == 3) (msg[2] as? Map<*, *>)?.let(events::add)
            }
        } finally { ws.close() }
        assertTrue("the relay sent events: ${events.size}", events.size >= 20)
        // Size refusals are allowed (other people's events can be big); a wrong id never (found on the emulator: a 9-value
        // media tag was counted as an id mismatch).
        val reasons = events.map { (NostrEvent.read(it) as? NostrEvent.Read.Refused)?.why }
        assertEquals("events whose id we could not reproduce", 0, reasons.count { it == NostrEvent.Refusal.WRONG_ID })
        assertEquals("malformed events", 0, reasons.count { it == NostrEvent.Refusal.MALFORMED })
        assertTrue("most events kept", reasons.count { it == null } >= events.size * 9 / 10)
    }
}
