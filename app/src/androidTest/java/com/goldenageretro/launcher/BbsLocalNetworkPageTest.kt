/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.R as BbsR

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android permission dialog and BBS page. Planned prerequisite: API 37 emulator, permission denied/reset. */
@RunWith(AndroidJUnit4::class)
class BbsLocalNetworkPageTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Before fun resetOnlyTheDisposableEmulatorsPromptHistory() {
        assertTrue("prerequisite: a disposable emulator", Build.MODEL.contains("sdk_gphone"))
        // Below Android 17 there is no such permission to ask for (LocalNetworkAccess.allowed is always true there).
        assertTrue("prerequisite: Android 17 or later", Build.VERSION.SDK_INT >= 37)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertFalse("prerequisite: local network access not granted on this profile",
            LocalNetworkAccess.allowed(instrumentation.targetContext))
        instrumentation.uiAutomation.executeShellCommand("pm clear-permission-flags " +
            instrumentation.targetContext.packageName + " android.permission.ACCESS_LOCAL_NETWORK user-set user-fixed").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }

    @Test fun leavingTheActualAndroidPromptNeverTurnsTheBbsOnLater() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val priorFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val dir = File(context.cacheDir, "bbs-permission-departure-test")
        val page = PageLifecycle()
        TestRelay().use { relay ->
            BbsService.factory = {
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Departure BBS", "", System::currentTimeMillis, candidates = { emptyList() })
            }
            try {
                fun press(id: Int) {
                    val node = ui.onAllNodesWithText(context.getString(id)).filter(hasClickAction()).onFirst()
                    runCatching { node.performScrollTo() }; node.performClick()
                }
                fun denyButton() = automation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button")?.firstOrNull()
                press(R.string.bbs_tab)
                ui.waitUntil(10_000) { ui.onAllNodesWithText(context.getString(BbsR.string.bbs_state_off)).fetchSemanticsNodes().isNotEmpty() }
                ui.activityRule.scenario.onActivity { it.lifecycle.addObserver(page) }
                press(BbsR.string.bbs_turn_on)
                assertTrue("the real permission prompt opened", until(5_000) { denyButton() != null })
                assertTrue(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
                // Leaving is what Android reports, never a fixed pause: on the 2026-10-11 nightly (API 37) the page came back
                // before Android had stopped it (baseline 535).
                assertTrue("prerequisite: Android stopped the page after Home", until(10_000) { page.stops.get() > 0 })
                assertTrue("Home cancels the pending action", BbsService.current == null)
                context.startActivity(android.content.Intent(context, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
                assertTrue("prerequisite: the page came back", until(10_000) { page.started })
                android.os.SystemClock.sleep(500)
                denyButton()?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                android.os.SystemClock.sleep(1_000)
                assertTrue("a late answer cannot start the BBS on return", BbsService.current == null)
                assertTrue("no relay was joined", relay.connections.get() == 0)
            } finally {
                BbsService.turnOff(context)
                ui.waitUntil(10_000) { BbsService.current == null }
                BbsService.factory = null
                automation.serviceInfo = automation.serviceInfo.apply { flags = priorFlags }
                runCatching { ui.activityRule.scenario.onActivity { it.lifecycle.removeObserver(page) } }
                dir.deleteRecursively()
            }
        }
    }

    /**
     * Baseline 535: Goldenage opened again over its own prompt, which is what the Home button does while Goldenage is the Home
     * app (and what its icon or a BBS notice does). Android takes the prompt away unanswered and the page never stops, so
     * only the interrupted reply tells the page; it is no answer and never turns the BBS on. The next press asks again.
     */
    @Test fun reopeningGoldenageOverItsOwnPromptNeverTurnsTheBbsOn() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val priorFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val dir = File(context.cacheDir, "bbs-permission-reopen-test")
        val page = PageLifecycle()
        TestRelay().use { relay ->
            BbsService.factory = {
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Reopened BBS", "", System::currentTimeMillis, candidates = { emptyList() })
            }
            try {
                fun press(id: Int) {
                    val node = ui.onAllNodesWithText(context.getString(id)).filter(hasClickAction()).onFirst()
                    runCatching { node.performScrollTo() }; node.performClick()
                }
                fun denyButton() = automation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button")?.firstOrNull()
                press(R.string.bbs_tab)
                ui.waitUntil(10_000) { ui.onAllNodesWithText(context.getString(BbsR.string.bbs_state_off)).fetchSemanticsNodes().isNotEmpty() }
                ui.activityRule.scenario.onActivity { it.lifecycle.addObserver(page) }
                press(BbsR.string.bbs_turn_on)
                assertTrue("the real permission prompt opened", until(5_000) { denyButton() != null })
                context.startActivity(android.content.Intent(context, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                assertTrue("Android took its prompt away and the page is in front",
                    until(10_000) { denyButton() == null && page.resumed })
                assertEquals("prerequisite: the page never stopped (the interrupted reply, not leaving, is under test)",
                    0, page.stops.get())
                android.os.SystemClock.sleep(1_500)
                assertTrue("an interrupted request never turns the BBS on", BbsService.current == null)
                assertTrue("no relay was joined", relay.connections.get() == 0)
                // The request ended: a fresh explicit press asks again, and a real refusal still continues (baseline 96).
                press(BbsR.string.bbs_turn_on)
                assertTrue("a fresh press asks Android again", until(5_000) { denyButton() != null })
                assertTrue(requireNotNull(denyButton()).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                ui.waitUntil(10_000) { BbsService.current != null }
                assertFalse(LocalNetworkAccess.allowed(context))
            } finally {
                BbsService.turnOff(context)
                ui.waitUntil(10_000) { BbsService.current == null }
                BbsService.factory = null
                automation.serviceInfo = automation.serviceInfo.apply { flags = priorFlags }
                runCatching { ui.activityRule.scenario.onActivity { it.lifecycle.removeObserver(page) } }
                dir.deleteRecursively()
            }
        }
    }

    /** The page's lifecycle as Android delivers it: how often it stopped, and whether it is started or resumed now. */
    private class PageLifecycle : androidx.lifecycle.LifecycleEventObserver {
        val stops = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var started = false
        @Volatile var resumed = false
        override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: androidx.lifecycle.Lifecycle.Event) {
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) stops.incrementAndGet()
            started = source.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            resumed = source.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
    }

    private fun until(ms: Long, condition: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.elapsedRealtime() + ms
        while (!condition() && android.os.SystemClock.elapsedRealtime() < deadline) android.os.SystemClock.sleep(50)
        return condition()
    }

    @Test fun turnOnAsksAtUseAndDenialKeepsTheBbsAvailableWithAnExplanation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertTrue(Build.VERSION.SDK_INT >= 37)
        assertFalse("run this case with local access denied", LocalNetworkAccess.allowed(context))
        val automation = instrumentation.uiAutomation
        val priorFlags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val dir = File(context.cacheDir, "bbs-local-permission-test")
        TestRelay().use { relay ->
            BbsService.factory = {
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Permission test BBS", "", System::currentTimeMillis,
                    candidates = { emptyList() })
            }
            try {
                fun press(id: Int) {
                    val node = ui.onAllNodesWithText(context.getString(id)).filter(hasClickAction()).onFirst()
                    runCatching { node.performScrollTo() }
                    node.performClick()
                }
                fun denyButton(): AccessibilityNodeInfo? = automation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByViewId("com.android.permissioncontroller:id/permission_deny_button")
                    ?.firstOrNull()
                assertTrue("no permission prompt on startup", denyButton() == null)
                press(R.string.bbs_tab)
                ui.waitUntil(10_000) {
                    ui.onAllNodesWithText(context.getString(BbsR.string.bbs_state_off)).fetchSemanticsNodes().isNotEmpty()
                }
                assertTrue("no permission prompt merely opening BBS", denyButton() == null)
                press(BbsR.string.bbs_turn_on)
                val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
                var deny = denyButton()
                while (deny == null && android.os.SystemClock.elapsedRealtime() < deadline) {
                    android.os.SystemClock.sleep(50)
                    deny = denyButton()
                }
                assertTrue("Turn on must ask Android for local access", deny != null)
                assertTrue(deny!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                ui.waitUntil(10_000) { BbsService.current != null }
                assertFalse(LocalNetworkAccess.allowed(context))
                ui.waitUntil(5_000) {
                    ui.onAllNodesWithText(context.getString(BbsR.string.bbs_local_network_off)).fetchSemanticsNodes().isNotEmpty()
                }
                assertTrue("polling must not repeat the prompt", denyButton() == null)
                // No direct candidates: exercise the shipped encrypted relay slow lane after actual Android denial.
                val host = requireNotNull(BbsService.current)
                val identity = SoftwareIdentity()
                val key = com.goldenageretro.peer.PeerIdentity.fingerprintOf(identity.publicKey)
                host.approve(key, com.goldenageretro.bbs.TrustStore.Length.HOUR)
                val book = com.goldenageretro.bbs.PhoneBook.open(
                    BbsStateStore(File(dir, "caller-book"), syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
                com.goldenageretro.bbs.BbsDialer(identity, listOf(relay.uri), "Denied caller", book,
                    System::currentTimeMillis, candidates = { emptyList() }).use { call ->
                    call.dial(host.number)
                    ui.waitUntil(35_000) { call.view.status == com.goldenageretro.bbs.BbsDialer.Status.CONNECTED }
                    call.chat("denied access relay chat")
                    ui.waitUntil(10_000) { host.sysop { _, desk -> desk.chatLog().any { it.text == "denied access relay chat" } } }
                    val board = host.sysop { _, desk -> desk.createBoard("Permission board", false) }
                    ui.waitUntil(10_000) { call.view.boards.any { it.id == board.id } }
                    // Chat and posts share the contract's one-message-per-second budget. Do not treat a refused burst as broken boards.
                    val chatAt = host.sysop { _, desk -> desk.chatLog().last().at }
                    ui.waitUntil(2_000) { System.currentTimeMillis() - chatAt >= 1_100 }
                    call.post(board.id, "relay post")
                    ui.waitUntil(10_000) { host.sysop { _, desk -> desk.boards.posts(board.id).any { it.text == "relay post" } } }
                    val bytes = byteArrayOf(1, 2, 3)
                    val source = File(dir, "permission-fixture.bin").apply { writeBytes(bytes) }
                    val file = host.sysop { _, desk ->
                        val area = desk.createArea("Permission files", false)
                        desk.share(area.id, source.name, com.goldenageretro.bbs.FileAreas.LocalFile(source),
                            java.security.MessageDigest.getInstance("SHA-256").digest(bytes), source.path)
                    }
                    call.download(file.id)
                    ui.waitUntil(10_000) { "needs-direct" in call.view.refusals }
                    assertTrue("files never fall back to the relay", call.view.saved.isEmpty())
                    assertFalse(LocalNetworkAccess.allowed(context))
                }
            } finally {
                BbsService.turnOff(context)
                ui.waitUntil(10_000) { BbsService.current == null }
                BbsService.factory = null
                automation.serviceInfo = automation.serviceInfo.apply { flags = priorFlags }
                dir.deleteRecursively()
            }
        }
    }
}
