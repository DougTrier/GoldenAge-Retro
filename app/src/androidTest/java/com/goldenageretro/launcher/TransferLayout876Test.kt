/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.backup.BackupPage
import com.goldenageretro.launcher.transfer.Receiving
import com.goldenageretro.launcher.transfer.Transfer
import com.goldenageretro.launcher.transfer.TransferScreen
import com.goldenageretro.launcher.transfer.TransferDiscardState
import com.goldenageretro.launcher.transfer.TransferRemembered876
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Actual pages, no action dispatch; Open is test-only presentation state, never a live receiver. */
@RunWith(AndroidJUnit4::class)
class TransferLayout876Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val release = CountDownLatch(1)

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("transfer876-mode"))
        assertNull(Transfer.server)
        Transfer.set(Receiving.Off)
    }

    @After fun detach() {
        release.countDown()
        ui.waitUntil(5_000) { Transfer.discardWork.state.value !is TransferDiscardState.Working }
        ui.activityRule.scenario.onActivity { it.setContent { } }
        Transfer.set(Receiving.Off)
        assertNull(Transfer.server)
    }

    @Test fun backupOrdinaryActionsAreWholeWithoutPageScrolling() {
        mount { BackupPage(theme) }
        action(R.string.backup_now)
        action(R.string.backup_restore)
    }

    @Test fun stoppedReceiverActionsAreWholeWithoutPageScrolling() {
        mount { TransferScreen(theme) }
        action(R.string.transfer_start)
        action(R.string.transfer_bluetooth_open)
    }

    @Test fun openReceiverStopIsWholeWithoutPageScrolling() {
        Transfer.set(Receiving.Open("https://test.invalid:1234", "TEST ONLY", "public-test-fingerprint"))
        mount { TransferScreen(theme) }
        action(R.string.transfer_stop)
    }

    @Test fun selectingViewsKeepsStopAndTheSingleRunningDiscardOwner() {
        val attempts = AtomicInteger()
        val open = Receiving.Open("https://test.invalid:1234", "TEST ONLY", "public-test-fingerprint")
        Transfer.set(open)
        assertTrue(Transfer.discardWork.start { attempts.incrementAndGet(); release.await(30, TimeUnit.SECONDS); 0 })
        val request = Transfer.discardWork.state.value
        mount { TransferScreen(theme) }
        pick("Receiving ▾", ui.activity.getString(R.string.transfer876_unfinished))
        action(R.string.transfer_stop)
        ui.onNodeWithText(ui.activity.getString(R.string.transfer_discard_pending)).assertIsDisplayed()
        pick("Unfinished files ▾", ui.activity.getString(R.string.transfer_remembered))
        action(R.string.transfer_stop)
        pick(ui.activity.getString(R.string.transfer_remembered) + " ▾", "Receiving")
        action(R.string.transfer_stop)
        assertSame(request, Transfer.discardWork.state.value)
        assertSame(open, Transfer.now.value)
        assertEquals(1, attempts.get())
        assertNull(Transfer.server)
    }

    @Test fun choosingAComputerDoesNotForgetAndExplicitForgetUsesTheCurrentLabel() {
        val labels = mutableStateOf(listOf("Alpha", "Beta"))
        val forgotten = mutableListOf<String>()
        mount { TransferRemembered876(theme, labels.value) { forgotten += it } }
        pick("Alpha ▾", "Beta")
        assertTrue(forgotten.isEmpty())
        action(R.string.transfer_forget)
        ui.onNodeWithText(ui.activity.getString(R.string.transfer_forget)).performClick()
        assertEquals(listOf("Beta"), forgotten)
        ui.runOnIdle { labels.value = listOf("Alpha") }
        ui.onNodeWithText("Alpha ▾").assertIsDisplayed()
        assertEquals(listOf("Beta"), forgotten)
    }

    @Test fun enlargedTextKeepsStopReachableThroughTheBoundedReader() {
        Transfer.set(Receiving.Open("https://test.invalid:1234", "TEST ONLY", "public-test-fingerprint"))
        mount(2f) { TransferScreen(theme) }
        val node = ui.onNodeWithText(ui.activity.getString(R.string.transfer_stop)).performScrollTo()
            .assertIsDisplayed().fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
    }

    private fun action(label: Int) {
        val node = ui.onNodeWithText(ui.activity.getString(label)).assertIsDisplayed().fetchSemanticsNode()
        assertEquals("Full action: ${ui.activity.getString(label)}",
            theme.metric(MetricRole.ACTION), node.boundsInRoot.height, 0.5f)
        assertEquals("Full action width", node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
    }

    private fun pick(button: String, choice: String) {
        ui.onNodeWithText(button).performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
        ui.onNodeWithText(choice).assertIsDisplayed().performClick()
    }

    private fun mount(fontScale: Float = 1f, content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) { content() }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
        ui.waitForIdle()
    }
}
