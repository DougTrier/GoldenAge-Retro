/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fingerprint query inventory keeps every historical version exactly (baseline 136; INV-36–41/89/90/166): each
 * version's tables, ordered columns and ORDER BY text, in insertion order, equal the inventories captured from the
 * original DatabaseGenerations.fingerprint before its query construction was moved, read from the fixed first-party
 * androidTest asset. Historical versions keep their answers; later schema additions are tested separately.
 * No caller can change a later answer. The latest-version sentinel includes every current addition.
 */
class GenerationFingerprintQueriesTest {
    /** Every captured version's rows, in their recorded order, from the golden asset. */
    private val golden: Map<Int, List<String>> by lazy {
        File("src/androidTest/assets/fingerprint-inventory-v1.txt").readLines(Charsets.UTF_8)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .groupBy { it.substringBefore("|").toInt() }
    }

    /** The helper's inventory for [version] in the golden row format. */
    private fun rows(version: Int): List<String> =
        GenerationFingerprintQueries.forVersion(version).map { (table, query) ->
            "$version|$table|${query.first.joinToString(",")}|${query.second}"
        }

    /** [rows] without their version prefix, to compare inventories across versions. */
    private fun bodies(rows: List<String>): List<String> = rows.map { it.substringAfter("|") }

    @Test fun `every version from 1 to 55 keeps its original ordered inventory`() {
        assertEquals((1..55).toSet() + setOf(Int.MIN_VALUE, -1, 0, 56, Int.MAX_VALUE), golden.keys)
        for (version in 1..55) assertEquals("version $version", golden.getValue(version), rows(version))
        val v29 = bodies(golden.getValue(29)).map { it.substringBefore("|") }
        assertTrue("the schema 29 provenance stays before the schema 21 outcome",
            v29.indexOf("descriptor_reconciliation_provenance") < v29.indexOf("reconciliation_outcome"))
    }

    @Test fun `versions at or below zero keep the original base inventory`() {
        for (version in listOf(0, -1, Int.MIN_VALUE)) {
            assertEquals("version $version", golden.getValue(version), rows(version))
            assertEquals(bodies(golden.getValue(1)), bodies(rows(version)))
        }
    }

    /** Independent normative additions; historical1–55 assets and their original assertions stay unchanged. */
    private fun laterRows(version: Int): List<String> {
        val clock = listOf(
            "library_membership_epoch|id,revision|id",
            "sqlite_master WHERE type='trigger' AND name IN (" +
                "'library_membership_clock_library_root_insert','library_membership_clock_library_root_update'," +
                "'library_membership_clock_library_root_delete'," +
                "'library_membership_clock_library_root_include_insert'," +
                "'library_membership_clock_library_root_include_update'," +
                "'library_membership_clock_library_root_include_delete'," +
                "'library_membership_clock_scan_generation_insert','library_membership_clock_scan_generation_update'," +
                "'library_membership_clock_scan_generation_delete'," +
                "'library_membership_clock_scan_observation_insert'," +
                "'library_membership_clock_scan_observation_update'," +
                "'library_membership_clock_scan_observation_delete'," +
                "'library_membership_clock_guard_insert','library_membership_clock_guard_update'," +
                "'library_membership_clock_guard_delete')|name,sql|name",
        )
        val providers = listOf(
            "game_provider_instance|instanceId,kind,label,configurationRevision|instanceId",
            "game_provider_target|targetId,gameId,instanceId,itemId,observedLabel,locator,locatorDigest," +
                "configurationRevision,observationRevision|targetId",
            "game_provider_preference|gameId,targetId,identityLinkRevision,choiceRevision|gameId",
            "game_provider_receipt|operationId,kind,gameId,instanceId,targetId,resultRevision," +
                "committedAtMillis|operationId",
        )
        val additions = clock + if (version >= 57) providers else emptyList()
        return (bodies(golden.getValue(55)) + additions).map { "$version|$it" }
    }

    @Test fun `schema56 adds only the clock and schema57 adds only provider owners`() {
        for (version in listOf(56, 57)) {
            assertEquals("version $version retains every historical entry and its exact additions",
                laterRows(version), rows(version))
        }
    }

    @Test fun `schema66 appends exactly four source owners and the latest sentinel includes them`() {
        val old = GenerationFingerprintQueries.forVersion(65).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(66).entries.toList()
        assertEquals(old, current.take(old.size))
        val expected = linkedMapOf(
            "source_genre_meta" to (listOf("id", "revision") to "id"),
            "source_genre_authority" to (listOf("providerId", "sourceId", "enabled", "epoch",
                "changedRevision", "everConfigured") to "providerId"),
            "source_game_genre" to (listOf("providerId", "gameId", "sourceEpoch", "genreRevision",
                "identityLinkRevision", "catalogVersion", "mappingVersion", "observedAtMillis") to "providerId,gameId"),
            "source_game_genre_member" to (listOf("providerId", "gameId", "sourceGenreId", "genreId") to
                "providerId,gameId,sourceGenreId"),
        )
        assertEquals(expected.entries.toList(), current.drop(old.size))
        assertEquals(GenerationFingerprintQueries.forVersion(DatabaseGenerations.VERSION),
            GenerationFingerprintQueries.forVersion(Int.MAX_VALUE))
    }

    /** Baseline 497: play history is user state, so migration and recovery fingerprint it from schema 67 on. */
    @Test fun `schema67 appends exactly three history owners after every schema66 entry`() {
        val old = GenerationFingerprintQueries.forVersion(66).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(67).entries.toList()
        assertEquals(old, current.take(old.size))
        val expected = linkedMapOf(
            "history_session" to (listOf("sessionId", "gameId", "platformId", "title", "emulatorPackage", "state",
                "sequence", "startWallMillis", "startBoot", "startElapsedMillis", "startUptimeMillis", "startProcess",
                "startInteractive", "endWallMillis", "endBoot", "endElapsedMillis", "endUptimeMillis", "endProcess",
                "endInteractive", "ending", "quality", "activeMillis", "uncertainMillis", "marksLost") to "sessionId"),
            "history_mark" to (listOf("sessionId", "ordinal", "kind", "boot", "elapsedMillis", "uptimeMillis",
                "wallMillis", "process", "interactive") to "sessionId,ordinal"),
            "history_meta" to (listOf("id", "recording", "revision") to "id"),
        )
        assertEquals(expected.entries.toList(), current.drop(old.size))
        assertTrue(DatabaseGenerations.VERSION >= 68)
    }

    /** Baseline 558: a game's screen order and its bounded receipts are user state from schema 68 on. */
    @Test fun `schema68 appends exactly the screen order and its receipts after every schema67 entry`() {
        val old = GenerationFingerprintQueries.forVersion(67).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(68).entries.toList()
        assertEquals(old, current.take(old.size))
        val expected = linkedMapOf(
            "game_screen_order" to (listOf("gameId", "swapped", "revision") to "gameId"),
            "game_screen_order_receipt" to (listOf("operationId", "digest", "revision", "sequence") to "operationId"),
        )
        assertEquals(expected.entries.toList(), current.drop(old.size))
        assertEquals(GenerationFingerprintQueries.forVersion(DatabaseGenerations.VERSION),
            GenerationFingerprintQueries.forVersion(Int.MAX_VALUE))
    }

    /** Baselines 620/621: content hashes and copies shown once are kept from schema 69 on, after every schema 68 entry. */
    @Test fun `schema69 appends exactly the content hashes and aliases after every schema68 entry`() {
        val old = GenerationFingerprintQueries.forVersion(68).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(69).entries.toList()
        assertEquals(old, current.take(old.size))
        val expected = linkedMapOf("game_content_hash" to
            (listOf("rootId", "documentId", "sizeBytes", "lastModifiedMillis", "sha256") to "rootId,documentId"),
            "game_alias" to (listOf("copyGameId", "keptGameId", "split") to "copyGameId"))
        assertEquals(expected.entries.toList(), current.drop(old.size))
        assertEquals(69, GameContentHashMigration.TO)
        assertTrue(DatabaseGenerations.VERSION >= GameContentHashMigration.TO)
        assertEquals(GenerationFingerprintQueries.forVersion(DatabaseGenerations.VERSION),
            GenerationFingerprintQueries.forVersion(Int.MAX_VALUE))
    }

    @Test fun schema72AppendsOnlyTheScrapeJobAfterEverySchema71Entry969() {
        val old = GenerationFingerprintQueries.forVersion(71).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(72).entries.toList()
        assertEquals(old, current.take(old.size))
        assertEquals(listOf("library_scrape_job" to
            (listOf("jobId", "captureId", "payload", "reservedBytes") to "jobId")),
            current.drop(old.size).map { it.key to it.value })
        assertEquals(GenerationFingerprintQueries.forVersion(DatabaseGenerations.VERSION),
            GenerationFingerprintQueries.forVersion(Int.MAX_VALUE))
    }

    @Test fun schema73AppendsOnlyScrapeItemsAfterEverySchema72Entry970() {
        val old = GenerationFingerprintQueries.forVersion(72).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(73).entries.toList()
        assertEquals(old, current.take(old.size))
        assertEquals(listOf("library_scrape_item" to (listOf("jobId", "gameId", "attemptId", "ordinal",
            "identityLinkRevision", "claimRevision", "disposition", "requests",
            "finishOperationId") to "jobId,gameId")),
            current.drop(old.size).map { it.key to it.value })
        assertEquals(GenerationFingerprintQueries.forVersion(DatabaseGenerations.VERSION),
            GenerationFingerprintQueries.forVersion(Int.MAX_VALUE))
    }

    @Test fun schema74AppendsOnlyPartitionedScanTablesAfterEverySchema73Entry() {
        val old = GenerationFingerprintQueries.forVersion(73).entries.toList()
        val current = GenerationFingerprintQueries.forVersion(74).entries.toList()
        assertEquals(old, current.take(old.size))
        val expected = linkedMapOf(
            "scan_platform_partition" to (listOf(
                "rootId", "partitionKey", "folderDocumentId", "folderDisplayName", "detectedPlatformId",
                "folderMtimeMillis", "fileCount", "fingerprint", "descriptorCount", "rulesVersion",
                "status", "lastScannedMillis",
            ) to "rootId,partitionKey"),
            "scan_partition_game" to (listOf(
                "rootId", "partitionKey", "documentId", "parentDocumentId", "gameId", "displayName",
                "mimeType", "sizeBytes", "lastModifiedMillis", "flags", "platformId", "classification",
                "disposition", "reason", "mappingId", "mappingRevision", "suppressedByDocumentId",
                "headerState", "headerPlatformId", "headerTitle",
            ) to "rootId,partitionKey,documentId"),
            "scan_partition_descriptor_edge" to (listOf(
                "rootId", "partitionKey", "parentDocumentId", "ordinal", "targetDocumentId", "role", "qualified",
            ) to "rootId,partitionKey,parentDocumentId,ordinal"),
        )
        assertEquals(expected.entries.toList(), current.drop(old.size))
        assertEquals(74, PARTITION_SCAN_TO)
        assertEquals(GenerationFingerprintQueries.forVersion(DatabaseGenerations.VERSION),
            GenerationFingerprintQueries.forVersion(Int.MAX_VALUE))
    }

    @Test fun `a returned inventory cannot be changed and never reaches a later answer`() {
        val first = GenerationFingerprintQueries.forVersion(55)
        val changes = listOf<() -> Unit>(
            { (first as MutableMap<String, Pair<List<String>, String>>)["extra"] = listOf("x") to "x" },
            { (first as MutableMap<String, Pair<List<String>, String>>).remove("store_meta") },
            { (first.getValue("user_game_genre").first as MutableList<String>).add("extra") },
            { (first.getValue("user_game_genre").first as MutableList<String>).clear() },
        )
        for (change in changes) assertTrue(runCatching(change).exceptionOrNull() is UnsupportedOperationException)
        val second = GenerationFingerprintQueries.forVersion(55)
        assertNotSame(first, second)
        assertNotSame(first.getValue("store_meta").first, second.getValue("store_meta").first)
        assertEquals(golden.getValue(55), rows(55))
        assertEquals(golden.getValue(54), rows(54))
    }
}
