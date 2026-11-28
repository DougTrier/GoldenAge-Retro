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
 * The schema 56 fingerprint keeps the membership clock (baseline 193 C1; INV-36/37/39): recovery and staging
 * fingerprint at the current version, so the clock's row and its exact trigger definitions must be read, never
 * silently omitted.
 * The 56 inventory here is written independently, as the frozen schema 55 golden plus two literal entries; it never
 * calls the production query helper to build its expectation. Schemas 1 to 55 and their frozen goldens are unchanged.
 */
@RunWith(AndroidJUnit4::class)
class GenerationFingerprintSchema56Test {
    private val clockTable = "library_membership_epoch"
    private val triggerTable = "sqlite_master WHERE type='trigger' AND name IN (" +
        "'library_membership_clock_library_root_insert','library_membership_clock_library_root_update'," +
        "'library_membership_clock_library_root_delete','library_membership_clock_library_root_include_insert'," +
        "'library_membership_clock_library_root_include_update'," +
        "'library_membership_clock_library_root_include_delete'," +
        "'library_membership_clock_scan_generation_insert','library_membership_clock_scan_generation_update'," +
        "'library_membership_clock_scan_generation_delete','library_membership_clock_scan_observation_insert'," +
        "'library_membership_clock_scan_observation_update','library_membership_clock_scan_observation_delete'," +
        "'library_membership_clock_guard_insert','library_membership_clock_guard_update'," +
        "'library_membership_clock_guard_delete')"

    /** The independently written schema 56 inventory: the frozen 55 golden, then the clock, then its triggers. */
    private val golden56: Map<String, ParityQuery> = LinkedHashMap(parityGolden(55)).apply {
        put(clockTable, listOf("id", "revision") to "id")
        put(triggerTable, listOf("name", "sql") to "name")
    }

    private fun parity56(file: java.io.File): String {
        val actual = DatabaseGenerations.fingerprint(file, 56)
        assertEquals("version 56", parityReference(file, golden56), actual)
        return actual
    }

    /** A seeded 56-shaped file with one real membership trigger whose body is [body]. */
    private fun seeded(file: java.io.File, body: String = "SELECT 1;") {
        parityCreate(file, golden56)
        paritySeed(file, golden56)
        parityExecute(file, "CREATE TRIGGER library_membership_clock_library_root_insert AFTER INSERT ON " +
            "library_root BEGIN $body END")
    }

    @Test fun s01TheSchema56InventoryIsTheFrozen55OnePlusTheClockAndItsTriggers() {
        val actual = GenerationFingerprintQueries.forVersion(56)
        assertEquals("the 56 inventory reads the membership clock", golden56.toList(), actual.toList())
        assertEquals("schema 55 keeps its frozen inventory", parityGolden(55).toList(),
            GenerationFingerprintQueries.forVersion(55).toList())
    }

    @Test fun s02ASeededSchema56FileMatchesTheIndependentReferenceAndIsNotChanged() = withParityFile { file ->
        seeded(file)
        val before = paritySha(file)
        parity56(file)
        assertEquals("reading changes nothing", before, paritySha(file))
    }

    @Test fun s03TheClockRevisionAndATriggerDefinitionChangeOnlyTheSchema56Fingerprint() {
        withParityFile { file ->
            seeded(file)
            val before56 = parity56(file)
            val before55 = DatabaseGenerations.fingerprint(file, 55)
            parityExecute(file, "UPDATE $clockTable SET revision='7' WHERE id=(SELECT min(id) FROM $clockTable)")
            assertNotEquals("the membership revision is kept in the 56 fingerprint", before56, parity56(file))
            assertEquals("schema 55 never read the clock", before55, DatabaseGenerations.fingerprint(file, 55))
        }
        withParityFile { file ->
            seeded(file)
            val before56 = parity56(file)
            val before55 = DatabaseGenerations.fingerprint(file, 55)
            parityExecute(file, "DROP TRIGGER library_membership_clock_library_root_insert")
            parityExecute(file, "CREATE TRIGGER library_membership_clock_library_root_insert AFTER INSERT ON " +
                "library_root BEGIN SELECT 2; END")
            assertNotEquals("a trigger definition is kept in the 56 fingerprint", before56, parity56(file))
            assertEquals("schema 55 never read it", before55, DatabaseGenerations.fingerprint(file, 55))
        }
    }

    @Test fun s04ASchema55FileFailsAtSchema56InsteadOfHashingEmpty() = withParityFile { file ->
        parityCreate(file, parityGolden(55))
        paritySeed(file, parityGolden(55))
        val actual = runCatching { DatabaseGenerations.fingerprint(file, 56) }.exceptionOrNull()
        val reference = runCatching { parityReference(file, golden56) }.exceptionOrNull()
        assertTrue("a missing clock table refuses rather than hashing empty ($actual)", actual is SQLiteException)
        assertTrue("$reference", reference is SQLiteException)
    }

    @Test fun s05EmptySchema55And56FilesHashDifferently() {
        val empty55 = withParityFile { file ->
            parityCreate(file, parityGolden(55)); DatabaseGenerations.fingerprint(file, 55)
        }
        val empty56 = withParityFile { file -> parityCreate(file, golden56); parity56(file) }
        assertNotEquals("the 56 table markers differ from 55's", empty55, empty56)
    }
}
