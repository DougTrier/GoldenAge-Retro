/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Permanent regression checks for notice sync, Manual routes, and dual-screen BBS deck deduplication. */
class ManualAndNoticeSyncTest {
    private val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private val strings = ManualLibraryHelpCurrentTest.bundledStrings()

    @Test fun rootNoticeAssetNoticeAndManualNoticeStayIdentical() {
        val rootNotice = File(root, "NOTICE").readText().replace("\r\n", "\n").trim()
        val assetNotice = File(root, "app/src/main/assets/licenses/NOTICE.txt").readText()
            .replace("\r\n", "\n").trim()
        val manualNotice = strings.getValue("manual1204_notice_body").replace("\r\n", "\n").trim()
        assertEquals("assets/licenses/NOTICE.txt must match root NOTICE", rootNotice, assetNotice)
        assertEquals("manual1204_notice_body must match root NOTICE", rootNotice, manualNotice)
    }

    @Test fun historicalDataAndThirdPartyNoticesMatchInAppManualAndShipRequiredTexts() {
        val historicalAsset = File(root, "app/src/main/assets/licenses/HISTORICAL-DATA-NOTICES.txt").readText()
            .replace("\r\n", "\n").trim()
        val historicalManual = strings.getValue("manual1204_historical_data_body").replace("\r\n", "\n").trim()
        assertEquals("manual1204_historical_data_body must match HISTORICAL-DATA-NOTICES.txt",
            historicalAsset, historicalManual)
        assertTrue("ManualFeatureTopics must expose manual.historical_data",
            ManualFeatureTopics.ALL.any { it.id == "manual.historical_data" })
        val thirdPartyAsset = File(root, "app/src/main/assets/licenses/THIRD-PARTY-NOTICES.txt").readText()
            .replace("\r\n", "\n").trim()
        val thirdPartyManual = strings.getValue("manual1204_third_party_body").replace("\r\n", "\n").trim()
        assertEquals("manual1204_third_party_body must match THIRD-PARTY-NOTICES.txt",
            thirdPartyAsset, thirdPartyManual)
        assertTrue(File(root, "app/src/main/assets/licenses/MIT-RetroArch-Autoconfig.txt").isFile)
        assertTrue(File(root, "app/src/main/assets/licenses/ZLIB-SDL-GameControllerDB.txt").isFile)
        assertTrue(File(root, "app/src/main/assets/platform-buttons/LICENSING.md").isFile)
    }

    @Test fun manualDiscoverTopicNamesActualRouteAndAllEnrichedTrips() {
        val discoverBody = strings.getValue("manual617_discover_body")
        assertFalse("Discover manual must not cite nonexistent Settings route",
            "Settings, Discover & Time Machine" in discoverBody)
        assertTrue("Discover manual must name actual Discover -> Settings route",
            "Discover → Settings" in discoverBody)
        assertTrue("Discover manual must disclose year and decade enrichment",
            "year, decade, month, and day" in discoverBody)
    }

    @Test fun thorBbsDeckStateDetectsIncomingRingAndDeviceChanges() {
        val base = ThorBbsDeckState(
            online = true, boardName = "Test BBS", number = "555-0100", friendsOn = 0, limit = 4,
            missed = 0, activeSection = "HOME", onTogglePower = {}, onOpenSection = {},
            modemPanel = {}, waitingCount = 0, devicesCount = 0,
        )
        assertTrue(base.sameData(base.copy(onTogglePower = {}, onOpenSection = {}, modemPanel = {})))
        assertFalse("Incoming ring change (waitingCount 0 -> 1) must invalidate lower deck",
            base.sameData(base.copy(waitingCount = 1)))
        assertFalse("Connected device change (devicesCount 0 -> 1) must invalidate lower deck",
            base.sameData(base.copy(devicesCount = 1)))
    }
}
