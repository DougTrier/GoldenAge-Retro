/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.localNetworkAllowed
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-667 (baseline 1065): on Android 17, Start receiving asks for local network access before receiving opens, since
 * accepting a connection needs it. Found October 30 on the API 37 emulator: receiving opened without asking. The
 * profile's access is revoked before the run (revoking from inside would end this process).
 */
@RunWith(AndroidJUnit4::class)
class TransferLocalNetwork1065Test {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            String(it.readBytes())
        }

    private fun promptShown(): Boolean =
        shell("dumpsys activity activities").lineSequence().filter { "topResumedActivity" in it || "ResumedActivity" in it }
            .any { "permissioncontroller" in it && "GrantPermissionsActivity" in it }

    @Before fun prerequisites() {
        assertTrue("prerequisite: Android 17 or later", Build.VERSION.SDK_INT >= 37)
        assertFalse("prerequisite: local network access revoked on this profile before the run", localNetworkAllowed(context))
        // A refusal remembered by Android would end the prompt before it shows; the disposable profile's history is reset.
        shell("pm clear-permission-flags ${context.packageName} android.permission.ACCESS_LOCAL_NETWORK user-set user-fixed")
        Transfer.stop(context)
    }

    @After fun stop() { Transfer.stop(context) }

    @Test fun startAsksForLocalNetworkAccessBeforeReceivingOpens() {
        ui.setContent { TransferScreen(theme) }
        val start = ui.onAllNodesWithText(context.getString(R.string.transfer_start)).fetchSemanticsNodes()
        assertTrue("the Start receiving button is shown", start.isNotEmpty())
        ui.onAllNodesWithText(context.getString(R.string.transfer_start)).onFirst().apply { runCatching { performScrollTo() } }
            .performClick()
        ui.waitUntil(10_000) { promptShown() }
        assertFalse("receiving must not open before Android's answer", Transfer.now.value is Receiving.Open)
        // Refused (Android 17's prompt ignores Back): nothing starts, and the page says why.
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        var refuse: android.view.accessibility.AccessibilityNodeInfo? = null
        ui.waitUntil(10_000) {
            refuse = automation.windows.mapNotNull { it.root }.flatMap { it.findAccessibilityNodeInfosByText("allow") }
                .firstOrNull { it.text?.toString()?.startsWith("Don") == true }
            refuse != null
        }
        var target = refuse
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("prerequisite: Android's Don't allow button", target != null)
        target!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        ui.waitUntil(10_000) { !promptShown() }
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(context.getString(R.string.transfer1065_network_refused)).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse("nothing starts after a refusal", Transfer.now.value is Receiving.Open)
        assertFalse(localNetworkAllowed(context))
    }
}
