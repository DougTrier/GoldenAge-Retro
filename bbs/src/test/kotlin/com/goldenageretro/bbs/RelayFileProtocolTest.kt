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

import org.junit.Assert.*
import org.junit.Test

/** Synthetic wire controls, not an actual encrypted relay or endpoint-permission qualification. */
class RelayFileProtocolTest {
    private val base = SessionProtocol.FileReceipt("1".repeat(16), "2".repeat(16), "upload", 65_536L, "a".repeat(64), "test.bin")
    private fun parse(fields: Map<String, Any?> = base.fields(), type: String = SessionProtocol.FILE_SAVED,
        limit: Long = 65_536L): SessionProtocol.FileReceipt? {
        val decoded = SessionProtocol.decode(SessionProtocol.encode(type, fields), SessionProtocol.FILE_TYPES)
        return (decoded as? SessionProtocol.Decoded.Message)?.let { SessionProtocol.fileReceipt(it, limit) }
    }
    @Test fun savedAndAckHaveExactDifferentKeySets() {
        assertEquals(base, parse())
        assertEquals(base.copy(name = null), parse(base.copy(name = null).fields(), SessionProtocol.FILE_SAVED_ACK))
        assertNull(parse(base.fields() + ("extra" to true)))
        assertNull(parse(base.fields() - "name"))
        assertNull(parse(base.fields(), SessionProtocol.FILE_SAVED_ACK))
    }
    @Test fun everyRequiredTupleFieldIsMandatory() {
        for (key in listOf("request", "transfer", "direction", "size", "sha256")) {
            assertNull("missing $key", parse(base.fields() - key))
        }
    }
    @Test fun identifiersAreWholeLowercaseSixteenHexFields() {
        for (key in listOf("request", "transfer")) for (bad in listOf("", "A".repeat(16), "1".repeat(15), "1".repeat(17), 1L)) {
            assertNull("$key=$bad", parse(base.fields() + (key to bad)))
        }
    }
    @Test fun fullLowercaseShaAndAbsoluteDirectionAreRequired() {
        for (bad in listOf("A".repeat(64), "a".repeat(63), "a".repeat(65), 1L)) {
            assertNull(parse(base.fields() + ("sha256" to bad)))
        }
        for (bad in listOf("UPLOAD", "host", "", 1L)) assertNull(parse(base.fields() + ("direction" to bad)))
        assertNotNull(parse(base.fields() + ("direction" to "download")))
    }
    @Test fun sizeIsIntegralNonnegativeAndWithinConfirmedLimit() {
        assertNotNull(parse(base.fields() + ("size" to 0L)))
        for (bad in listOf(-1L, 65_537L, "65536")) assertNull(parse(base.fields() + ("size" to bad)))
        val fractional = String(SessionProtocol.encode(SessionProtocol.FILE_SAVED, base.fields()), Charsets.UTF_8)
            .replace("\"size\":65536", "\"size\":65536.0")
        assertTrue(SessionProtocol.decode(fractional.toByteArray(), SessionProtocol.FILE_TYPES) is SessionProtocol.Decoded.Malformed)
        assertNull(parse(limit = 65_535L))
        assertNull(parse(limit = 65_537L))
        assertNull(parse(limit = 0L))
    }
    @Test fun savedDisplayNameCannotChangeReceiptIdentity() {
        assertTrue(base.sameIdentity(base.copy(name = "another.bin")))
        assertFalse(base.sameIdentity(base.copy(request = "3".repeat(16))))
        assertFalse(base.sameIdentity(base.copy(transfer = "3".repeat(16))))
        assertFalse(base.sameIdentity(base.copy(direction = "download")))
        assertFalse(base.sameIdentity(base.copy(size = 0L)))
        assertFalse(base.sameIdentity(base.copy(sha256 = "b".repeat(64))))
        assertNull(parse(base.fields() + ("name" to "")))
        assertNull(parse(base.fields() + ("name" to "x".repeat(200))))
    }
    @Test fun wrongVersionAndDuplicateJsonFieldsRemainMalformed() {
        val body = String(SessionProtocol.encode(SessionProtocol.FILE_SAVED, base.fields()), Charsets.UTF_8)
        assertTrue(SessionProtocol.decode(body.replace("\"v\":1", "\"v\":2").toByteArray(), SessionProtocol.FILE_TYPES) !is SessionProtocol.Decoded.Message)
        val duplicate = body.dropLast(1) + ",\"request\":\"${base.request}\"}"
        assertTrue(SessionProtocol.decode(duplicate.toByteArray(), SessionProtocol.FILE_TYPES) is SessionProtocol.Decoded.Malformed)
    }
    @Test fun legacyCompletionIsNotASavedReceipt() {
        assertNull(parse(base.fields(), SessionProtocol.UPLOADED))
        assertNull(parse(base.fields(), SessionProtocol.UPLOAD_FAILED))
    }
}
