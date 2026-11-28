/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The fingerprint serialization keeps every historical byte (baseline 138; INV-36–41/89/90/166): on actual
 * fingerprint-shaped files the real DatabaseGenerations.fingerprint equals the frozen baseline 136 reference for each
 * special BLOB column's bound, NUL suffix and NULL/empty distinction, for ordinary text's byte bound and CAST meaning,
 * and fails, without changing the file, for a missing column or table. Uniquely named disposable synthetic files.
 */
@RunWith(AndroidJUnit4::class)
class GenerationFingerprintEncodingTest {
    private val latest = 55
    private val nul = Char(0)
    private val draft = "editor_draft_field"
    private val browse = "library_browse_entry"
    private val field = "user_field"

    /** [column] of [table] at [version] accepts [accepted] and refuses [refused], in product and reference alike. */
    private fun assertBound(version: Int, table: String, column: String, accepted: String, refused: String) {
        encodingFingerprint(version, table, mapOf(column to accepted))
        val (actual, reference) = encodingRefusal(version, table, mapOf(column to refused))
        assertTrue("$actual", actual is DatabaseRecoveryRequired)
        assertTrue("$reference", reference is DatabaseRecoveryRequired)
        assertEquals("Unbounded field in migration source", actual?.message)
    }

    /** The fingerprints of [values] for [column] of [table] at [version], each checked against the reference. */
    private fun hashes(version: Int, table: String, column: String, values: List<Any?>): List<String> =
        values.map { encodingFingerprint(version, table, mapOf(column to it)) }

    @Test fun draftInputAcceptsSixteenKibOfAsciiAndRefusesOneMore() {
        for (version in listOf(7, latest)) {
            assertBound(version, draft, "raw", "x".repeat(16 * 1024), "x".repeat(16 * 1024 + 1))
        }
    }

    @Test fun draftInputCountsMultiByteTextInBytes() {
        val full = encodingRepeat(0xe9, 8 * 1024)
        assertEquals(16 * 1024, full.toByteArray().size)
        for (version in listOf(7, latest)) assertBound(version, draft, "raw", full, full + "x")
    }

    @Test fun draftInputKeepsNullAndEmptyApart() {
        for (version in listOf(7, latest)) {
            assertEquals(2, hashes(version, draft, "raw", listOf(null, "")).toSet().size)
        }
    }

    @Test fun draftInputKeepsEveryByteAfterANulUpToItsBound() {
        for (version in listOf(7, latest)) {
            assertEquals(3, hashes(version, draft, "raw", listOf("a${nul}b", "a${nul}c", "a")).toSet().size)
            assertBound(version, draft, "raw", "$nul" + "x".repeat(16 * 1024 - 1), "$nul" + "x".repeat(16 * 1024))
        }
    }

    @Test fun aSortKeyAcceptsSixteenKibOfAsciiAndRefusesOneMore() {
        for (version in listOf(40, latest)) {
            assertBound(version, browse, "sortKey", "x".repeat(16 * 1024), "x".repeat(16 * 1024 + 1))
        }
    }

    @Test fun aSortKeyCountsMultiByteTextInBytes() {
        val full = encodingRepeat(0x3042, 16 * 1024 / 3) + "x"
        assertEquals(16 * 1024, full.toByteArray().size)
        for (version in listOf(40, latest)) assertBound(version, browse, "sortKey", full, full + "x")
    }

    @Test fun aSortKeyKeepsNullAndEmptyApart() {
        for (version in listOf(40, latest)) {
            assertEquals(2, hashes(version, browse, "sortKey", listOf(null, "")).toSet().size)
        }
    }

    @Test fun aSortKeyKeepsEveryByteAfterANul() {
        for (version in listOf(40, latest)) {
            assertEquals(3, hashes(version, browse, "sortKey", listOf("k${nul}1", "k${nul}2", "k")).toSet().size)
        }
    }

    @Test fun ordinaryTextCountsFourByteCharactersInBytes() {
        val full = encodingRepeat(0x1f600, 4 * 1024)
        assertEquals(16 * 1024, full.toByteArray().size)
        for (version in listOf(1, latest)) assertBound(version, field, "value", full, full + "x")
    }

    @Test fun anIntegerAndItsTextShareTheOriginalCastMeaning() {
        for (version in listOf(1, latest)) {
            val (integer, text, padded) = hashes(version, field, "value", listOf(1L, "1", "001"))
            assertEquals("CAST(1 AS TEXT) is the text 1", integer, text)
            assertNotEquals(text, padded)
        }
    }

    @Test fun ordinaryNullEmptyNegativeAndZeroAreAllDistinct() {
        for (version in listOf(1, latest)) {
            assertEquals(4, hashes(version, field, "value", listOf(null, "", -1L, 0L)).toSet().size)
        }
    }

    @Test fun exchangingTwoOrdinaryValuesBetweenColumnsChangesTheFingerprint() {
        for (version in listOf(1, latest)) {
            val first = encodingFingerprint(version, field, mapOf("type" to "a", "value" to "b"))
            val swapped = encodingFingerprint(version, field, mapOf("type" to "b", "value" to "a"))
            assertNotEquals(first, swapped)
        }
    }

    @Test fun aBoundBlobOfValidUtf8ReadsAsItsText() {
        val text = encodingRepeat(0xe9, 3) + "x"
        for (version in listOf(1, latest)) {
            val (blob, same) = hashes(version, field, "value", listOf(text.toByteArray(), text))
            assertEquals("CAST of valid UTF-8 bytes AS TEXT is that text", same, blob)
        }
    }

    @Test fun aMissingSpecialColumnFailsInProductAndReference() {
        val (actual, reference) = withParityFile { file ->
            parityCreate(file, parityGolden(latest), omit = draft to "raw")
            encodingFailures(file, latest)
        }
        assertTrue("$actual", actual is SQLiteException)
        assertTrue("$reference", reference is SQLiteException)
    }

    @Test fun aMissingTableNeverHashesPartiallyOrEmpty() {
        val (actual, reference) = withParityFile { file ->
            parityCreate(file, parityGolden(latest))
            parityInsert(file, field, encodingRow(latest, field, emptyMap()))
            parityExecute(file, "DROP TABLE $browse")
            encodingFailures(file, latest)
        }
        assertTrue("$actual", actual is SQLiteException)
        assertTrue("$reference", reference is SQLiteException)
    }

    @Test fun providerConfigurationAndNavigationPayloadKeepTheirNulSuffixes() {
        for (version in listOf(9, latest)) {
            assertEquals(3, hashes(version, "provider_connection", "configuration",
                listOf("c${nul}1", "c${nul}2", "c")).toSet().size)
        }
        for (version in listOf(8, latest)) {
            assertEquals(3, hashes(version, "navigation_checkpoint", "payload",
                listOf("p${nul}1", "p${nul}2", "p")).toSet().size)
        }
    }
}
