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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The schema 58 fingerprint keeps the folder-choice clock (baselines 252/302; INV-36–41/89/90/166). Recovery and
 * staging fingerprint at the current version, so the clock's row and its exact guard and event trigger definitions are
 * read, never silently omitted, while every earlier inventory stays exactly as it was.
 * The 56, 57 and 58 inventories here are written independently: the frozen schema 55 golden, then literal entries from
 * baseline 193's membership clock, baseline 226's four provider owners (columns as exported in schema 57/58) and
 * baseline 252's folder-choice clock. No expectation is built from a production query helper or constant.
 */
@RunWith(AndroidJUnit4::class)
class GenerationFingerprintSchema58Test {
    private val folderClock = "library_folder_choice_epoch"
    private val folderTriggers = "sqlite_master WHERE type='trigger' AND name IN (" +
        "'library_folder_choice_clock_library_root_include_insert'," +
        "'library_folder_choice_clock_library_root_include_update'," +
        "'library_folder_choice_clock_library_root_include_delete'," +
        "'library_folder_choice_clock_guard_insert','library_folder_choice_clock_guard_update'," +
        "'library_folder_choice_clock_guard_delete')"

    /** Schema 56: the frozen 55 golden, then the membership clock and its triggers (as GenerationFingerprintSchema56Test). */
    private val golden56: Map<String, ParityQuery> = LinkedHashMap(parityGolden(55)).apply {
        put("library_membership_epoch", listOf("id", "revision") to "id")
        put("sqlite_master WHERE type='trigger' AND name IN (" +
            "'library_membership_clock_library_root_insert','library_membership_clock_library_root_update'," +
            "'library_membership_clock_library_root_delete','library_membership_clock_library_root_include_insert'," +
            "'library_membership_clock_library_root_include_update'," +
            "'library_membership_clock_library_root_include_delete'," +
            "'library_membership_clock_scan_generation_insert','library_membership_clock_scan_generation_update'," +
            "'library_membership_clock_scan_generation_delete','library_membership_clock_scan_observation_insert'," +
            "'library_membership_clock_scan_observation_update','library_membership_clock_scan_observation_delete'," +
            "'library_membership_clock_guard_insert','library_membership_clock_guard_update'," +
            "'library_membership_clock_guard_delete')", listOf("name", "sql") to "name")
    }

    /** Schema 57: 56, then only the four provider owners of baseline 226, ordered by their primary keys. */
    private val golden57: Map<String, ParityQuery> = LinkedHashMap(golden56).apply {
        put("game_provider_instance", listOf("instanceId", "kind", "label", "configurationRevision") to "instanceId")
        put("game_provider_target", listOf("targetId", "gameId", "instanceId", "itemId", "observedLabel", "locator",
            "locatorDigest", "configurationRevision", "observationRevision") to "targetId")
        put("game_provider_preference", listOf("gameId", "targetId", "identityLinkRevision", "choiceRevision") to "gameId")
        put("game_provider_receipt", listOf("operationId", "kind", "gameId", "instanceId", "targetId", "resultRevision",
            "committedAtMillis") to "operationId")
    }

    /** Schema 58: 57, then only the folder-choice clock and its six trigger definitions. */
    private val golden58: Map<String, ParityQuery> = LinkedHashMap(golden57).apply {
        put(folderClock, listOf("id", "revision") to "id")
        put(folderTriggers, listOf("name", "sql") to "name")
    }

    /**
     * The shared normative reference has no raw-byte rule for the provider locator (baseline 226 added one), so parity
     * files leave game_provider_target empty; its locator is checked by behaviour in [s07] instead.
     */
    private val seedable58 = golden58.filterKeys { it != "game_provider_target" }

    private fun parity(file: java.io.File, version: Int, golden: Map<String, ParityQuery>): String {
        val actual = DatabaseGenerations.fingerprint(file, version)
        assertEquals("version $version", parityReference(file, golden), actual)
        return actual
    }

    /** A seeded 58-shaped file with one membership trigger and two selected folder-clock triggers. */
    private fun seeded(file: java.io.File) {
        parityCreate(file, golden58)
        paritySeed(file, seedable58)
        parityExecute(file, "CREATE TRIGGER library_membership_clock_library_root_insert AFTER INSERT ON " +
            "library_root BEGIN SELECT 1; END")
        // Fingerprint-shaped file: the hashed name and SQL text matter here, not which seeded table the trigger is on.
        parityExecute(file, "CREATE TRIGGER library_folder_choice_clock_library_root_include_insert AFTER INSERT ON " +
            "library_root BEGIN SELECT 1; END")
        parityExecute(file, "CREATE TRIGGER library_folder_choice_clock_guard_delete BEFORE DELETE ON " +
            "$folderClock BEGIN SELECT RAISE(ABORT,'folder_choice clock cannot be deleted'); END")
    }

    /** Every version 1 to 57 fingerprint of [file], or null where that historical inventory cannot read it. */
    private fun history(file: java.io.File): Map<Int, String?> =
        (1..57).associateWith { runCatching { DatabaseGenerations.fingerprint(file, it) }.getOrNull() }

    private fun assertHistoryUnchanged(change: String, before: Map<Int, String?>, after: Map<Int, String?>) {
        for (version in 55..57) assertNotNull("version $version reads a 58-shaped file", before[version])
        assertEquals(change, before, after)
    }

    @Test fun s01EveryHistoricalInventoryIsUnchangedAnd58OnlyAppendsTheFolderClock() {
        assertEquals((1..55).toList(), (1..55).filter { PARITY_GOLDEN.containsKey(it) })
        for (version in 1..55) {
            assertEquals("schema $version keeps its frozen inventory", parityGolden(version).toList(),
                GenerationFingerprintQueries.forVersion(version).toList())
        }
        assertEquals("56", golden56.toList(), GenerationFingerprintQueries.forVersion(56).toList())
        assertEquals("57", golden57.toList(), GenerationFingerprintQueries.forVersion(57).toList())
        assertEquals("58", golden58.toList(), GenerationFingerprintQueries.forVersion(58).toList())
        val at57 = GenerationFingerprintQueries.forVersion(57).toList()
        val at58 = GenerationFingerprintQueries.forVersion(58).toList()
        assertEquals("58 begins with 57 unchanged, in order", at57, at58.take(at57.size))
        assertEquals("58 appends exactly the folder clock and its triggers",
            listOf(folderClock, folderTriggers), at58.drop(at57.size).map { it.first })
    }

    @Test fun s02Seeded56And57FilesMatchTheirIndependentReferences() {
        for ((version, golden) in listOf(56 to golden56, 57 to golden57)) withParityFile { file ->
            parityCreate(file, golden)
            paritySeed(file, golden.filterKeys { it != "game_provider_target" })
            parityExecute(file, "CREATE TRIGGER library_membership_clock_library_root_insert AFTER INSERT ON " +
                "library_root BEGIN SELECT 1; END")
            val before = paritySha(file)
            parity(file, version, golden)
            assertEquals("version $version: reading changes nothing", before, paritySha(file))
        }
    }

    @Test fun s03ASeededSchema58FileMatchesTheIndependentReferenceAndIsNotChanged() = withParityFile { file ->
        seeded(file)
        val before = paritySha(file)
        parity(file, 58, golden58)
        parity(file, 57, golden57)
        assertEquals("reading changes nothing", before, paritySha(file))
    }

    @Test fun s04TheFolderRevisionAndEachSelectedTriggerChangeOnly58() {
        withParityFile { file ->
            seeded(file)
            val before58 = parity(file, 58, golden58); val history = history(file)
            parityExecute(file, "UPDATE $folderClock SET revision='7' WHERE id=(SELECT min(id) FROM $folderClock)")
            assertNotEquals("the folder-choice revision is kept in the 58 fingerprint", before58, parity(file, 58, golden58))
            assertHistoryUnchanged("schemas 1 to 57 never read the folder clock", history, history(file))
        }
        for ((name, table) in listOf("library_folder_choice_clock_guard_delete" to folderClock,
            "library_folder_choice_clock_library_root_include_insert" to "library_root")) withParityFile { file ->
            seeded(file)
            val before58 = parity(file, 58, golden58); val history = history(file)
            parityExecute(file, "DROP TRIGGER $name")
            parityExecute(file, "CREATE TRIGGER $name BEFORE DELETE ON $table BEGIN SELECT 2; END")
            assertNotEquals("$name: its definition is kept in the 58 fingerprint", before58, parity(file, 58, golden58))
            assertHistoryUnchanged("$name: schemas 1 to 57 never read it", history, history(file))
        }
        withParityFile { file ->
            seeded(file)
            val before58 = parity(file, 58, golden58); val history = history(file)
            parityExecute(file, "CREATE TRIGGER library_folder_choice_clock_guard_update BEFORE UPDATE ON " +
                "$folderClock BEGIN SELECT 3; END")
            assertNotEquals("a newly present selected guard is kept in the 58 fingerprint", before58, parity(file, 58, golden58))
            assertHistoryUnchanged("schemas 1 to 57 never read it", history, history(file))
        }
    }

    @Test fun s05AnUnselectedTriggerIsNotHashedBy58() = withParityFile { file ->
        // The 58 selection is bounded to the six exact names; an extra trigger is refused by the clock reader instead.
        seeded(file)
        val before58 = parity(file, 58, golden58)
        parityExecute(file, "CREATE TRIGGER library_folder_choice_clock_extra AFTER INSERT ON library_root BEGIN SELECT 1; END")
        assertEquals(before58, parity(file, 58, golden58))
    }

    @Test fun s06AProviderRowChanges57And58ButNot56() = withParityFile { file ->
        seeded(file)
        val before58 = parity(file, 58, golden58); val before57 = parity(file, 57, golden57)
        val before56 = parity(file, 56, golden56)
        parityExecute(file, "UPDATE game_provider_instance SET label='changed'")
        assertNotEquals(before58, parity(file, 58, golden58))
        assertNotEquals(before57, parity(file, 57, golden57))
        assertEquals("schema 56 never read provider owners", before56, parity(file, 56, golden56))
    }

    @Test fun s07TwoLocatorsWithTheSameLeadingNulDifferAndTheLocatorBoundHolds() {
        val target = paritySeedRow("game_provider_target", golden58.getValue("game_provider_target"), 1)
        fun hash(locator: ByteArray, version: Int) = withParityFile { file ->
            parityCreate(file, golden58)
            parityInsert(file, "game_provider_target", target + ("locator" to locator))
            DatabaseGenerations.fingerprint(file, version)
        }
        for (version in listOf(57, 58)) {
            val first = hash(byteArrayOf(0, 1, 2), version); val second = hash(byteArrayOf(0, 1, 3), version)
            assertNotEquals("version $version: bytes after the leading NUL are kept", first, second)
            hash(ByteArray(4096) { 1 }, version)
            val refused = runCatching { hash(ByteArray(4097) { 1 }, version) }.exceptionOrNull()
            assertTrue("version $version: one byte past 4096 refuses ($refused)", refused is DatabaseRecoveryRequired)
        }
    }

    @Test fun s08ASchema57FileFailsAt58InsteadOfHashingEmpty() = withParityFile { file ->
        parityCreate(file, golden57)
        paritySeed(file, golden57.filterKeys { it != "game_provider_target" })
        parity(file, 57, golden57)
        val actual = runCatching { DatabaseGenerations.fingerprint(file, 58) }.exceptionOrNull()
        val reference = runCatching { parityReference(file, golden58) }.exceptionOrNull()
        assertTrue("a missing folder clock refuses rather than hashing empty ($actual)", actual is SQLiteException)
        assertTrue("$reference", reference is SQLiteException)
    }

    @Test fun s09EmptySchema56To58FilesHashDifferently() {
        val hashes = listOf(56 to golden56, 57 to golden57, 58 to golden58).map { (version, golden) ->
            withParityFile { file -> parityCreate(file, golden); parity(file, version, golden) }
        }
        assertEquals("each version's table markers differ", 3, hashes.toSet().size)
    }
}
