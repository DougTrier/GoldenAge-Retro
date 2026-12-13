/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.launcher.apps.ObtainiumStatus
import com.goldenageretro.launcher.apps.ObtainiumWebsite
import com.goldenageretro.launcher.apps.obtainiumStatusText
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmulatorCatalogTest {
    @Test fun filtersExcludeInstalledEntriesOnlyFromInstallActions() {
        val catalog = EmulatorUpdateCatalog.ENTRIES
        val example = catalog.first { it.releaseApiUrl != null && it.obtainiumSourceUrl != null }
        val installed = setOf(example.packageName)
        val groups = emulatorCatalogEntries(installed)
        val available = groups.getValue(GetMoreFilter.NOT_INSTALLED)
        assertEquals(catalog.toSet(), groups.getValue(GetMoreFilter.ALL).toSet())
        assertEquals(catalog.filterNot { it.packageName in installed }.toSet(), available.toSet())
        assertEquals(available.filter { it.releaseApiUrl != null }, groups.getValue(GetMoreFilter.DIRECT_ONLY))
        assertTrue(example in groups.getValue(GetMoreFilter.OBTAINIUM))
        val complete = emulatorCatalogEntries(catalog.map { it.packageName }.toSet())
        assertTrue(complete.getValue(GetMoreFilter.NOT_INSTALLED).isEmpty())
        assertTrue(complete.getValue(GetMoreFilter.DIRECT_ONLY).isEmpty())
        assertEquals(catalog.size, complete.getValue(GetMoreFilter.ALL).size)
    }

    @Test fun websiteFeedbackDistinguishesRefusalFromAndroidAcceptingTheRequest() {
        assertEquals(R.string.obtainium_website_opened,
            obtainiumStatusText(ObtainiumStatus.Website(ObtainiumWebsite.Opened)))
        assertEquals(R.string.obtainium_website_refused,
            obtainiumStatusText(ObtainiumStatus.Website(ObtainiumWebsite.Refused)))
    }

    @Test fun exportingThePackDoesNotLaunchAPackageAndRateLimitsDoNotPromiseANavigation() {
        val dialog = SourceRule.structural(
            "src/main/java/com/goldenageretro/launcher/setup/GetMoreEmulatorsDialog.kt",
            rule = "Obtainium handoff is explicit and status copy uses resource keys",
        )
        assertFalse(dialog.contains("getLaunchIntentForPackage"))
        assertTrue(dialog.contains("ObtainiumStatus.Website(bridge.openWebsite())"))
        assertTrue(dialog.contains("R.plurals.emulator_catalog_saved"))
        val words = SourceRule.structural(
            "src/main/res/values/resources-emulator-catalog.xml",
            rule = "a rate limit offers retry and a saved pack identifies the actual Downloads file",
        )
        val retry = words.substringAfter("name=\"emulator_catalog_rate_limited\">").substringBefore("</string>")
        assertTrue(retry.contains("try again", ignoreCase = true))
        assertFalse(retry.contains("open", ignoreCase = true))
        assertTrue(words.contains("Downloads/%2\$s"))
    }
}
