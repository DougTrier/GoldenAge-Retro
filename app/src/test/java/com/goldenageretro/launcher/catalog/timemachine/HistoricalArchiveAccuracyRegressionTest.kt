/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.launcher.isCompanionDeckInteractiveReady
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic host-JVM archive asset & licensing integrity check (`INV-938`).
 * Paired with Gradle task `:app:verifyHistoricalArchive` (`scripts/verify_historical_archive_accuracy.py`),
 * which runs 59 positive assertions across Games, Hardware, Print, Music, Movies, and TV plus
 * 12 negative controls and 69 population/launch-floor invariants directly on the live SQLite DB.
 */
class HistoricalArchiveAccuracyRegressionTest {

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65_536)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test fun bundledArchiveChecksumMatchesManifestAndSourcePolicyWithZeroShareAlike_INV938() {
        val assetDir = SourceRule.directory(
            "src/main/assets/time-machine",
            rule = "Bundled historical archive SHA-256 and zero-ShareAlike provenance check (INV-938)",
        )
        val dbFile = File(assetDir, "historical_archive.db")
        assertTrue("Bundled historical_archive.db must exist", dbFile.isFile)
        val manifestText = SourceRule.structural(
            "src/main/assets/time-machine/historical_archive_manifest.json",
            rule = "Archive manifest checksum and SQLite integrity provenance check (INV-938)",
        )
        val policyText = SourceRule.structural(
            "../config/source-policy.json",
            rule = "Source policy must pin identical historical_archive.db SHA-256 (INV-938)",
        )

        val actualSha = sha256Hex(dbFile)
        val manifestSha = Regex(""""database_sha256"\s*:\s*"([a-f0-9]{64})"""")
            .find(manifestText)?.groupValues?.get(1)
        assertNotNull("Manifest must pin 64-hex database_sha256", manifestSha)
        assertEquals("Disk historical_archive.db SHA-256 must match manifest", manifestSha, actualSha)
        assertTrue(
            "config/source-policy.json must pin identical historical_archive.db SHA-256",
            policyText.contains(""""app/src/main/assets/time-machine/historical_archive.db": "$actualSha""""),
        )
        assertTrue(
            "Archive manifest must verify integrity_check=ok",
            manifestText.contains(""""integrity_check": "ok""""),
        )
        assertTrue(
            "Archive manifest must verify quick_check=ok",
            manifestText.contains(""""quick_check": "ok""""),
        )
        assertTrue(
            "Archive manifest must verify foreign_key_check=ok",
            manifestText.contains(""""foreign_key_check": "ok""""),
        )
        assertFalse("Bundled archive must never admit CC-BY-SA providers", manifestText.contains("CC-BY-SA", true))
        assertFalse("Bundled archive must never admit NonCommercial providers", manifestText.contains("BY-NC", true))
    }

    @Test fun companionDeckInteractiveReadinessExhaustive64StateTruthTable_ASTRA_FINAL_004() {
        var trueCount = 0
        for (hasDisplay in listOf(false, true)) {
            for (reservedForGames in listOf(false, true)) {
                for (coverWallOn in listOf(false, true)) {
                    for (details in listOf(0, 1)) {
                        for (restingShown in listOf(false, true)) {
                            for (restingRefused in listOf(false, true)) {
                                val actual = isCompanionDeckInteractiveReady(
                                    hasDisplay = hasDisplay,
                                    reservedForGames = reservedForGames,
                                    coverWallOn = coverWallOn,
                                    detailsCount = details,
                                    restingShown = restingShown,
                                    restingRefused = restingRefused,
                                )
                                val expected = hasDisplay &&
                                    !reservedForGames &&
                                    !coverWallOn &&
                                    details == 0 &&
                                    restingShown &&
                                    !restingRefused
                                assertEquals(
                                    "Truth-table mismatch for ($hasDisplay,$reservedForGames," +
                                        "$coverWallOn,$details,$restingShown,$restingRefused)",
                                    expected,
                                    actual,
                                )
                                if (actual) trueCount++
                            }
                        }
                    }
                }
            }
        }
        assertEquals("Exactly 1 of 64 states may relocate primary controls to companion deck", 1, trueCount)
    }

    @Test fun allDualScreenDeckConsumersRouteThroughSingleReadinessGate_ASTRA_FINAL_004() {
        val consumers = listOf(
            "src/main/java/com/goldenageretro/launcher/catalog/timemachine/TimeMachineCockpit.kt",
            "src/main/java/com/goldenageretro/launcher/BbsEntryPoints.kt",
            "src/main/java/com/goldenageretro/launcher/FoundationShell.kt",
        )
        for (path in consumers) {
            val text = SourceRule.structural(
                path,
                rule = "Dual-screen deck consumer must route through isCompanionDeckInteractiveReady (ASTRA-FINAL-004)",
            )
            assertTrue(
                "$path must call isCompanionDeckInteractiveReady",
                text.contains("isCompanionDeckInteractiveReady("),
            )
            assertTrue("$path must pass restingShown presence", text.contains("restingShown ="))
            assertTrue("$path must pass restingRefused guard", text.contains("restingRefused ="))
        }
        // CFC-004: CompanionActivity.onStop() must clear rendered presence when covered by another app.
        val compActivity = SourceRule.structural(
            "src/main/java/com/goldenageretro/launcher/CompanionActivity.kt",
            rule = "CompanionActivity must clear bound.rendered onStop when covered by another app (CFC-004)",
        )
        val onStopBlock = compActivity.substringAfter("override fun onStop()").substringBefore("super.onStop()")
        assertTrue("onStop() must clear rendered state on covered deck", onStopBlock.contains(".rendered = false"))
    }
}
