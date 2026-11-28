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
 * Generation fingerprints keep their historical meaning (baseline 136; INV-36–41/89/90/166): for every source schema
 * version the real DatabaseGenerations.fingerprint equals a normative reference serializer run over the inventories
 * frozen from the original parent before its query construction changed, on actual fingerprint-shaped SQLite files.
 * Order, NULL against empty, embedded NUL and every byte bound keep their meaning; a missing table or column fails
 * rather than giving a hash; reading never changes the file. Uniquely named disposable synthetic files only.
 */
@RunWith(AndroidJUnit4::class)
class GenerationFingerprintParityTest {
    private val latest = 55

    /** The real fingerprint of [file] at [version], which must equal the original reference over its golden. */
    private fun parity(file: java.io.File, version: Int): String {
        val actual = DatabaseGenerations.fingerprint(file, version)
        assertEquals("version $version", parityReference(file, parityGolden(version)), actual)
        return actual
    }

    /** What the real fingerprint and the reference each threw for [file] at [version]. */
    private fun failures(file: java.io.File, version: Int): Pair<Throwable?, Throwable?> =
        runCatching { DatabaseGenerations.fingerprint(file, version) }.exceptionOrNull() to
            runCatching { parityReference(file, parityGolden(version)) }.exceptionOrNull()

    /** A file holding the golden tables of [version] with only [table] given [values]; its fingerprint result. */
    private fun withOneRow(version: Int, table: String, values: Map<String, Any?>, test: (java.io.File) -> Unit) =
        withParityFile { file ->
            parityCreate(file, parityGolden(version))
            parityInsert(file, table, values)
            test(file)
        }

    private fun row(version: Int, table: String, overrides: Map<String, Any?>): Map<String, Any?> =
        paritySeedRow(table, parityGolden(version).getValue(table), 1) + overrides

    @Test fun everyVersionsSeededFileMatchesTheOriginalReferenceAndIsNotChanged() {
        assertEquals((1..latest).toList(), (1..latest).filter { PARITY_GOLDEN.containsKey(it) })
        for (version in 1..latest) {
            withParityFile { file ->
                parityCreate(file, parityGolden(version))
                paritySeed(file, parityGolden(version))
                val before = paritySha(file)
                parity(file, version)
                assertEquals("version $version: reading changes nothing", before, paritySha(file))
            }
        }
    }

    @Test fun emptyTablesKeepEachVersionsOrderedTableMarkers() {
        val hashes = (1..latest).associateWith { version ->
            withParityFile { file -> parityCreate(file, parityGolden(version)); parity(file, version) }
        }
        for (version in 2..latest) {
            // With no rows, the original serialization writes only each table's name and its end marker, never its
            // columns: two versions hash alike exactly when their ordered table names are the same.
            val same = parityGolden(version).keys.toList() == parityGolden(version - 1).keys.toList()
            assertEquals("versions ${version - 1} and $version", same, hashes[version] == hashes[version - 1])
        }
    }

    @Test fun rowInsertionOrderDoesNotChangeTheFingerprint() {
        val forward = withParityFile { file ->
            parityCreate(file, parityGolden(latest)); paritySeed(file, parityGolden(latest), listOf(1, 2, 3))
            parity(file, latest)
        }
        val backward = withParityFile { file ->
            parityCreate(file, parityGolden(latest)); paritySeed(file, parityGolden(latest), listOf(3, 2, 1))
            parity(file, latest)
        }
        assertEquals(forward, backward)
    }

    @Test fun changingAGenreMemberChangesOnlyTheSchema55Fingerprint() = withParityFile { file ->
        parityCreate(file, parityGolden(latest))
        paritySeed(file, parityGolden(latest))
        val before55 = parity(file, latest)
        val before54 = parity(file, 54)
        parityExecute(file, "UPDATE user_game_genre_member SET genreId='puzzle'")
        assertNotEquals(before55, parity(file, latest))
        assertEquals("schema 54 never read genre members", before54, parity(file, 54))
    }

    @Test fun changingATypedGenreReceiptChangesTheSchema55Fingerprint() = withParityFile { file ->
        parityCreate(file, parityGolden(latest))
        paritySeed(file, parityGolden(latest))
        val before = parity(file, latest)
        parityExecute(file, "UPDATE user_game_genre_receipt SET expectedGenreRevision=7, digest='changed'")
        assertNotEquals(before, parity(file, latest))
    }

    @Test fun aSchema54FileFailsAtSchema55InsteadOfHashingEmpty() = withParityFile { file ->
        parityCreate(file, parityGolden(54))
        paritySeed(file, parityGolden(54))
        parity(file, 54)
        val (actual, reference) = failures(file, latest)
        assertTrue("$actual", actual is SQLiteException)
        assertTrue("$reference", reference is SQLiteException)
    }

    @Test fun anEmbeddedNulInDraftInputKeepsEveryByte() {
        val nul = Char(0)
        for (version in listOf(7, latest)) {
            val distinct = listOf("a${nul}b", "a${nul}c", "a").map { raw ->
                var hash = ""
                withOneRow(version, "editor_draft_field", row(version, "editor_draft_field", mapOf("raw" to raw))) {
                    hash = parity(it, version)
                }
                hash
            }
            assertEquals("version $version: each suffix after NUL is kept", 3, distinct.toSet().size)
        }
    }

    /** At [version], [value] of [column] in [table] is accepted at its bound and refused one byte past it. */
    private fun assertBound(version: Int, table: String, column: String, accepted: String, refused: String) {
        withOneRow(version, table, row(version, table, mapOf(column to accepted))) { parity(it, version) }
        withOneRow(version, table, row(version, table, mapOf(column to refused))) { file ->
            val (actual, reference) = failures(file, version)
            assertTrue("$actual", actual is DatabaseRecoveryRequired)
            assertTrue("$reference", reference is DatabaseRecoveryRequired)
        }
    }

    @Test fun theNavigationPayloadBoundHoldsExactly() {
        for (version in listOf(8, latest)) {
            assertBound(version, "navigation_checkpoint", "payload", "x".repeat(32 * 1024), "x".repeat(32 * 1024 + 1))
        }
    }

    @Test fun theProviderConfigurationBoundHoldsExactlyForMultiByteText() {
        for (version in listOf(9, latest)) {
            val full = "é".repeat(512)
            assertEquals(1024, full.toByteArray().size)
            assertBound(version, "provider_connection", "configuration", full, full + "x")
        }
    }

    @Test fun theLocalSourceOriginBoundHoldsExactly() {
        val max = LocalLibraryBindingGuards.MAX_ORIGIN_BYTES
        for (version in listOf(35, latest)) {
            assertBound(version, "local_library_source_identity", "origin", "x".repeat(max), "x".repeat(max + 1))
        }
    }

    @Test fun anOrdinaryFieldBoundHoldsExactly() {
        for (version in listOf(1, latest)) {
            assertBound(version, "user_field", "value", "x".repeat(16 * 1024), "x".repeat(16 * 1024 + 1))
        }
    }

    @Test fun aMissingColumnFailsAndNullEmptyAndChangedValuesAllDiffer() {
        withParityFile { file ->
            parityCreate(file, parityGolden(1), omit = "user_field" to "value")
            val (actual, reference) = failures(file, 1)
            assertTrue("$actual", actual is SQLiteException)
            assertTrue("$reference", reference is SQLiteException)
        }
        val hashes = listOf(null, "", "x", "y").map { value ->
            var hash = ""
            withOneRow(1, "user_field", row(1, "user_field", mapOf("value" to value))) { hash = parity(it, 1) }
            hash
        }
        assertEquals("NULL, empty and each value differ", 4, hashes.toSet().size)
    }
}
