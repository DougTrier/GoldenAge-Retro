/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies packaged Java resources and Android asset IDs survive an actual APK install. No receiver is opened. */
@RunWith(AndroidJUnit4::class)
class TransferWebAssetsTest {
    @Test fun installedApkContainsPortablePcWorkRecovery() {
        val page = ThemeColorPage.HTML
        assertTrue("PC recovery download control missing", page.contains("id=\"recoveryDownload\""))
        assertTrue("PC recovery open control missing", page.contains("id=\"recoveryOpen\""))
        assertTrue("PC recovery file chooser missing", page.contains("id=\"recoveryFile\""))
        assertTrue("PC recovery status missing", page.contains("id=\"recoveryStatus\""))
        assertTrue("PC recovery styling missing", ThemeColorPage.CSS.contains("#pcWork"))
        val script = ThemeColorPage.SCRIPT
        assertTrue("PC recovery codec missing", script.contains("const ThemeWorkspaceFile"))
        assertTrue("PC recovery format missing", script.contains("goldenage-retro-pc-work"))
        assertTrue("Existing script budget exceeded", script.toByteArray(Charsets.UTF_8).size <= 128 * 1024)
    }

    @Test fun installedApkContainsTheOfflineWebPresentation() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        assertTrue(TransferPage.HTML.contains("id=\"chooseFiles\""))
        assertTrue(TransferPage.CSS.contains("--body-family"))
        assertTrue(TransferPage.SCRIPT.contains("/state"))
        // Both offline tools retain the same striped initials, not a plain-text substitute.
        for (page in listOf(TransferPage.HTML, ThemeColorPage.HTML)) {
            for (initial in listOf("G", "A", "R")) {
                assertTrue(initial, page.contains("<span class=\"initial\">$initial</span>"))
            }
        }
        val paths = listOf("/assets/selawik-regular.ttf", "/assets/selawik-semibold.ttf",
            "/assets/selawik-bold.ttf", "/assets/monoton.ttf", "/assets/vt323.ttf", "/assets/arcade.webp")
        for (path in paths) {
            val asset = TransferWebTheme.asset(resources, path)
            assertNotNull(path, asset)
            val packaged = checkNotNull(asset)
            assertTrue(path, packaged.second.isNotEmpty())
            assertTrue(path, packaged.second.size <= 1024 * 1024)
            assertTrue(path, packaged.first == "font/ttf" || packaged.first == "image/webp")
        }
        assertNull(TransferWebTheme.asset(resources, "/assets/../private-picture.png"))
        assertFalse(TransferWebTheme.bundledAsset("/assets/arcade.webp?path=private"))
    }
}
