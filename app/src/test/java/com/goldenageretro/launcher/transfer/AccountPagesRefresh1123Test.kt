/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-799: every page that shows an account the computer's page can send reads it again when one arrives, and both
 * senders announce what they keep. A JVM source check, as [TransferAccountRoute1121Test]'s is.
 */
class AccountPagesRefresh1123Test {
    private val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

    private fun source(path: String) = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/$path").readText()

    @Test fun eachAccountPageReadsAgainWhenAnAccountArrives1123() {
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        for (page in listOf("keys/RetroAchievementsPage.kt", "scrape/ScraperPanel.kt", "art/ArtKeyDialog1086.kt",
            "SettingsTiles.kt", "capture/StreamingPanel.kt")) {
            val text = source(page)
            assertTrue("$page observes arrivals", "AccountArrivals.revision.collectAsState()" in text)
            assertTrue("$page reads again on them", Regex("LaunchedEffect\\([^)]*arrived\\)").containsMatchIn(text))
        }
        assertTrue("accounts announce what they keep", "AccountArrivals.arrived()" in source("transfer/TransferAccounts.kt"))
        assertTrue("stream keys announce what they keep", "AccountArrivals.arrived()" in source("transfer/TransferStreamKeys.kt"))
    }
}
