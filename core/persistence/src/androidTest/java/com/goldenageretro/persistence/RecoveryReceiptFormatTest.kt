/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Recovery receipt bytes (baseline 194; research flyway/flyway#4063): GARREC1 keeps its exact bytes and parse meaning,
 * GARREC2 binds its fingerprint schema with strict canonical fields. Pure: no file or store is touched. Expected bytes
 * are written here independently, never by the production encoder.
 */
@RunWith(AndroidJUnit4::class)
class RecoveryReceiptFormatTest {
    private val request = "a".repeat(64)
    private val fingerprint = "b".repeat(64)
    // 194 C1 (F1): fixed generations containing a-f, so an uppercased one is genuinely non-canonical.
    private val logical = UUID.fromString("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d")
    private val previous = UUID.fromString("f0e1d2c3-b4a5-4968-8776-655443322110")

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** An independently written receipt: [body] lines joined with newlines, then its own digest line. */
    private fun literal(vararg body: String): ByteArray {
        val text = body.joinToString("\n", postfix = "\n")
        return (text + sha(text) + "\n").toByteArray()
    }

    private fun legacyBytes(revision: String = "5", state: String = "prepared") =
        literal("GARREC1", request, "$logical", revision, "$previous", fingerprint, state)

    private fun currentBytes(revision: String = "5", schema: String = "56", state: String = "prepared") =
        literal("GARREC2", request, "$logical", revision, "$previous", schema, fingerprint, state)

    /** The refusal [bytes] meet, by message; a parse that is not refused is null. */
    private fun refusal(bytes: ByteArray): String? = runCatching { RecoveryReceipts.decode(bytes) }
        .exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }

    @Test fun p01ALegacyReceiptKeepsItsExactBytesAndMeaning() {
        val legacy = DatabaseRecovery.Receipt(request, logical, 5, previous, fingerprint, false, null)
        assertArrayEquals("GARREC1 bytes are exactly the old ones", legacyBytes(), RecoveryReceipts.encode(legacy))
        assertEquals("and read back unchanged, with no schema", legacy, RecoveryReceipts.decode(legacyBytes()))
        assertArrayEquals("applied stays GARREC1", legacyBytes(state = "applied"),
            RecoveryReceipts.encode(legacy.copy(applied = true)))
        assertEquals("the legacy parse meaning is kept (toLong accepts a sign)", 5L,
            RecoveryReceipts.decode(legacyBytes(revision = "+5")).revision)
    }

    @Test fun p02ACurrentReceiptBindsItsFingerprintSchema() {
        val current = DatabaseRecovery.Receipt(request, logical, 5, previous, fingerprint, false, 56)
        assertArrayEquals("GARREC2 lays out the schema after previous", currentBytes(),
            RecoveryReceipts.encode(current))
        assertEquals("and reads it back", current, RecoveryReceipts.decode(currentBytes()))
        assertEquals(56, RecoveryReceipts.decode(currentBytes(state = "applied")).schema)
        assertNull(RecoveryReceipts.decode(legacyBytes()).schema)
    }

    @Test fun p03MalformedCurrentReceiptsAreRefusedByName() {
        val schemaCases = listOf("056", "+56", "-1", "", "2147483648", "99999999999999999999")
        for (schema in schemaCases) {
            assertEquals("schema '$schema' is refused", "Non-canonical recovery receipt fingerprint schema",
                refusal(currentBytes(schema = schema)))
        }
        assertEquals("a non-canonical revision is refused", "Non-canonical recovery receipt revision",
            refusal(currentBytes(revision = "05")))
        val good = String(currentBytes())
        val cases = mapOf(
            "a digest mismatch" to good.replace("prepared", "applied").toByteArray(),
            "a missing line" to literal("GARREC2", request, "$logical", "5", "$previous", "56", fingerprint),
            "trailing bytes" to (good + "x").toByteArray(),
            "uppercase hex" to literal("GARREC2", request.uppercase(), "$logical", "5", "$previous", "56",
                fingerprint, "prepared"),
            "a non-canonical generation" to literal("GARREC2", request, "$logical".uppercase(), "5", "$previous", "56",
                fingerprint, "prepared"),
            "an unknown format" to literal("GARREC3", request, "$logical", "5", "$previous", "56", fingerprint,
                "prepared"),
            "empty input" to ByteArray(0),
        )
        val refused = cases.mapValues { refusal(it.value) }
        assertTrue("every malformed receipt is refused by name ($refused)", refused.values.all { it != null })
        assertEquals("Unsupported recovery receipt format", refused["an unknown format"])
        assertEquals("Recovery receipt digest mismatch", refused["a digest mismatch"])
        assertEquals("Non-canonical recovery receipt generation", refused["a non-canonical generation"])
    }

    // 194 C1 (F1)
    @Test fun p04AnUppercasedGenerationInEitherPositionIsRefusedByName() {
        val canonical = currentBytes()
        val upperLogical = literal("GARREC2", request, "$logical".uppercase(), "5", "$previous", "56", fingerprint,
            "prepared")
        val upperPrevious = literal("GARREC2", request, "$logical", "5", "$previous".uppercase(), "56", fingerprint,
            "prepared")
        assertTrue("prerequisite: the uppercased logical bytes differ", !upperLogical.contentEquals(canonical))
        assertTrue("prerequisite: the uppercased previous bytes differ", !upperPrevious.contentEquals(canonical))
        assertEquals("a non-canonical logical generation is refused", "Non-canonical recovery receipt generation",
            refusal(upperLogical))
        assertEquals("a non-canonical previous generation is refused", "Non-canonical recovery receipt generation",
            refusal(upperPrevious))
    }
}
