/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Fixed reviewed addresses and truthful browser outcomes; no external app/network/download is used (398). */
@RunWith(AndroidJUnit4::class)
class EmulatorInstallHelpTest {
    private val help = requireNotNull(EmulatorInstallHelp.forPlatform("switch"))
    private class Browser(private val failure: RuntimeException? = null) :
        ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        var request: Intent? = null
        override fun startActivity(intent: Intent) { request = Intent(intent); failure?.let { throw it } }
    }

    @Test fun onlyReviewedPlatformHasGuidanceAndNoDynamicAddressIsAccepted() {
        assertNull(EmulatorInstallHelp.forPlatform(null))
        assertNull(EmulatorInstallHelp.forPlatform("https://untrusted.invalid/"))
        assertNull(EmulatorInstallHelp.forPlatform("not-a-platform"))
        assertEquals("https://eden-emu.dev/downloads/", help.address)
    }

    @Test fun explicitWebsiteRequestContainsNoGameGrantFileOrInstallRequest() {
        val browser = Browser()
        assertTrue(help.open(browser))
        val intent = requireNotNull(browser.request)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(help.address, intent.dataString)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertNull(intent.clipData)
        assertNull(intent.component)
        assertNull(intent.extras)
    }

    @Test fun missingBrowserAndPlatformRefusalNeverReportAccepted() {
        for (failure in listOf(ActivityNotFoundException(), SecurityException(), IllegalArgumentException())) {
            assertFalse(help.open(Browser(failure)))
        }
    }

    @Test fun unexpectedErrorsAreNotConvertedIntoBrowserRefusal() {
        val failure = IllegalStateException("owned unexpected failure")
        try { help.open(Browser(failure)); throw AssertionError("unexpected failure must propagate") }
        catch (seen: IllegalStateException) { assertTrue(seen === failure) }
    }
}
