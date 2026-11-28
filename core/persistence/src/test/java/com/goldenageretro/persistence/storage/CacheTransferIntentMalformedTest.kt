/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.CacheTransferIntentDecoding.Reason
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.LITERAL_BODY_SHA256
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.LITERAL_LINES
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.STATE
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.body
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.decoded
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.edited
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.literal
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.reason
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.reseal
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.resealBytes
import com.goldenageretro.persistence.storage.CacheTransferIntentFixtures.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hostile bytes and structure (baseline 241; research: CWE-20, CWE-400): the size bound first, the byte gate, every
 * truncation boundary, trailing lines, magic and state, and an exact digest of every preceding byte. A deliberately bad
 * body is resealed with an independent digest whenever the guard under test sits behind the digest check.
 */
class CacheTransferIntentMalformedTest {
    private val visible = 'x'.code.toByte()

    /** The literal body with [bytes] inserted before the magic line's LF, resealed. */
    private fun injected(vararg bytes: Int): ByteArray {
        val body = body(LITERAL_LINES)
        val at = CacheTransferIntentCodec.MAGIC.length
        return resealBytes(body.copyOfRange(0, at) + ByteArray(bytes.size) { bytes[it].toByte() } +
            body.copyOfRange(at, body.size))
    }

    @Test fun oversizedInputIsRefusedBeforeParsing() {
        val oversized = ByteArray(CacheTransferIntentCodec.MAX_RECORD_BYTES + 1) { visible }
        assertEquals("an input one byte over the bound is refused as too large", Reason.TooLarge, reason(oversized))
    }

    @Test fun inputExactlyAtTheBoundIsParsedNotRefusedAsTooLarge() {
        val atBound = ByteArray(CacheTransferIntentCodec.MAX_RECORD_BYTES) { visible }
        assertEquals("an input exactly at the bound is parsed, not refused as too large", Reason.Truncated,
            reason(atBound))
    }

    @Test fun wrongMagicAndFutureVersionAreUnknownFormats() {
        assertEquals("a future version is an unknown format", Reason.UnknownFormat, reason(edited(0, "GARCACHE2")))
        assertEquals("other magics are unknown formats", listOf(Reason.UnknownFormat, Reason.UnknownFormat),
            listOf(reason(edited(0, "garcache1")), reason(edited(0, "GARCACHE"))))
    }

    @Test fun nonIntentStatesAreRefused() {
        val states = listOf("staged", "ready", "complete", "applied", "INTENT", "intent2")
        assertEquals("every state other than intent is refused", states.map { Reason.UnsupportedState },
            states.map { reason(edited(STATE, it)) })
    }

    @Test fun carriageReturnIsAnInvalidByte() {
        assertEquals("a carriage return is refused as an invalid byte", Reason.InvalidByte, reason(injected(CR)))
    }

    @Test fun bomControlNonAsciiSpaceAndDeleteAreInvalidBytes() {
        val bom = resealBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body(LITERAL_LINES))
        val cases = listOf(bom, injected(0), injected(TAB), injected(0xC3, 0xA9), injected(SPACE), injected(DELETE))
        assertEquals("every forbidden byte is refused as invalid", cases.map { Reason.InvalidByte },
            cases.map { reason(it) })
    }

    @Test fun everyTruncationBoundaryIsRefused() {
        val record = literal()
        val decodedPrefixes = (0 until record.size).filter { decoded(record.copyOf(it)) != null }
        assertEquals("no proper prefix of the record decodes", emptyList<Int>(), decodedPrefixes)
        val reasons = (0 until record.size).mapNotNull { reason(record.copyOf(it)) }.toSet()
        assertTrue("every prefix is refused as truncated or by its digest: $reasons",
            setOf(Reason.Truncated, Reason.MalformedDigest, Reason.DigestMismatch).containsAll(reasons))
    }

    @Test fun aLoneNewlineAndEmptyInputAreTruncated() {
        assertEquals("a lone newline is truncated", Reason.Truncated, reason(byteArrayOf(LF)))
        assertEquals("empty input is truncated", Reason.Truncated, reason(ByteArray(0)))
    }

    @Test fun aMissingFinalNewlineIsTruncated() {
        val record = literal()
        assertEquals("a missing final newline is truncated", Reason.Truncated,
            reason(record.copyOf(record.size - 1)))
    }

    @Test fun trailingLinesAndFieldsAreRefused() {
        val record = literal()
        assertEquals("trailing lines and fields are refused",
            listOf(Reason.MalformedDigest, Reason.MalformedDigest, Reason.LineCountMismatch, Reason.LineCountMismatch),
            listOf(reason(record + byteArrayOf(LF)), reason(record + "x\n".toByteArray(Charsets.US_ASCII)),
                reason(reseal(LITERAL_LINES + LITERAL_LINES.last())), reason(reseal(LITERAL_LINES.dropLast(1)))))
    }

    @Test fun theDigestMustBeExactLowercaseAndCoverEveryPrecedingByte() {
        val body = body(LITERAL_LINES)
        assertEquals("an uppercase digest is malformed", Reason.MalformedDigest,
            reason(body + "${LITERAL_BODY_SHA256.uppercase()}\n".toByteArray(Charsets.US_ASCII)))
        val changed = body(LITERAL_LINES.toMutableList().also { it[3] = "8" })
        assertEquals("a changed body byte fails its digest", Reason.DigestMismatch,
            reason(changed + "$LITERAL_BODY_SHA256\n".toByteArray(Charsets.US_ASCII)))
        val withoutLastLf = sha256(body.copyOf(body.size - 1))
        assertEquals("a digest that omits the body's last LF does not match", Reason.DigestMismatch,
            reason(body + "$withoutLastLf\n".toByteArray(Charsets.US_ASCII)))
    }

    private companion object {
        const val CR = 0x0D
        const val TAB = 0x09
        const val SPACE = 0x20
        const val DELETE = 0x7F
        const val LF: Byte = 0x0A
    }
}
