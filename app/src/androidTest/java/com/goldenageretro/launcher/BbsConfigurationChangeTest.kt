/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.TrustStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import com.goldenageretro.bbs.android.R as BbsR

/**
 * AV-13 on the BBS's live screens (QA-09.14; INV-324, INV-368; baseline 552): with a real call up through a test-owned
 * relay, and with the SYSOP's chat open, every system change ([SystemChange]) and its putting back leave the same call
 * and host running, the typed but unsent line in its field, and the call's open screen as it was. The call's line is
 * then sent over the original connection. Setup as BbsRecreationTest; the person's BBS data is fenced off and checked.
 * Needs local network access to turn the BBS on and dial; on Android 17 the class grants it, as the person would. The
 * host is watched through its read-only inspection, and every wait lets Compose advance: a sleep-only wait kept the
 * SYSOP's sent line, which goes out from the page's composition scope, from ever being sent (baseline 552 finding F2).
 */
@RunWith(AndroidJUnit4::class)
class BbsConfigurationChangeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var storage: AndroidBbsTestStorage.Lease
    private lateinit var originals: Map<String, String>

    @get:Rule(order = 0) val fixture = object : ExternalResource() {
        override fun before() {
            originals = manifest()
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            waitUntil("BBS fixture quiescent after activity disposal") {
                !AndroidBbs.inFront && BbsService.current == null && AndroidBbs.call == null
            }
            storage.close()
            assertEquals("personal BBS data changed", originals, manifest())
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Before fun keepTheOwnedScreenVisible() {
        // The person allowed the BBS's local network access, as Android 17 asks (INV-490); the check below stays.
        if (android.os.Build.VERSION.SDK_INT >= 37) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, LocalNetworkAccess.PERMISSION)
        assertTrue("prerequisite: local network access (Android 16 or earlier, or granted on this profile)",
            LocalNetworkAccess.allowed(context))
        ui.activityRule.scenario.onActivity {
            it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            it.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(it.window.decorView.windowToken, 0)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @After fun endOwnedServices() {
        AndroidBbs.hangUp()
        BbsService.turnOff(context)
        waitUntil("test-owned services ended") { BbsService.current == null && !BbsCallService.running }
        AndroidBbs.callFactory = null
        BbsService.factory = null
    }

    @Test fun aCallKeepsItsUnsentLineAndOpenScreenAndContinuesThroughEverySystemChange() {
        home()
        TestRelay().use { relay ->
            val identity = SoftwareIdentity()
            val host = turnOn(relay)
            AndroidBbs.callFactory = { c ->
                BbsDialer(identity, listOf(relay.uri), "Configuration caller", AndroidBbs.book(c),
                    System::currentTimeMillis, candidates = { socket ->
                        listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort))
                    }, allowLoopback = true, poolSettings = FAST)
            }
            AndroidBbs.setSounds(context, false)
            press(text(BbsR.string.bbs_connect))
            await("the Connect screen") { present(text(BbsR.string.bbs_dial_label)) }
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(host.number.replace("-", ""))
            press(text(BbsR.string.bbs_dial))
            await("the call waits for the SYSOP") { present(text(BbsR.string.bbs_call_waiting)) }
            waitUntil("the host sees the caller waiting") { host.inspect { desk, _ -> desk.waiting().isNotEmpty() } }
            host.approve(PeerIdentity.fingerprintOf(identity.publicKey), TrustStore.Length.HOUR)
            await("the incoming prompt is gone") { !present(text(BbsR.string.bbs_incoming)) }
            await("the call is connected with its chat field") {
                present(text(BbsR.string.bbs_call_connected)) && fields().size == 1
            }
            val caller = checkNotNull(AndroidBbs.call)
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(CALL_LINE)
            await("the chat field holds the unsent line") { fields() == listOf(CALL_LINE) }
            for (change in SystemChange.entries.filter { it.supported }) {
                SystemChangeSwitch.open(change) { ui.activityRule.scenario.recreate() }.use { switch ->
                    switch.flip()
                    sameCall(caller, host, "after the ${change.label} change") { fields() == listOf(CALL_LINE) }
                }
                sameCall(caller, host, "after the ${change.label} change was put back") { fields() == listOf(CALL_LINE) }
            }
            // The call's Message boards screen is kept as well: no chat field, Hang up still there.
            press(text(BbsR.string.bbs_boards))
            await("the call's Message boards screen") { fields().isEmpty() && present(text(BbsR.string.bbs_hang_up)) }
            fun onBoards() = fields().isEmpty() && present(text(BbsR.string.bbs_hang_up))
            SystemChangeSwitch.open(SystemChange.FONT_SIZE) { ui.activityRule.scenario.recreate() }.use { switch ->
                switch.flip()
                sameCall(caller, host, "on Message boards after the font size change", ::onBoards)
            }
            sameCall(caller, host, "on Message boards after the font size change was put back", ::onBoards)
            // Back to the chat: the line typed before every change is still there and goes over the same connection.
            press(text(BbsR.string.bbs_chat))
            await("the chat field still holds the unsent line") { fields() == listOf(CALL_LINE) }
            ui.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
            waitUntil("the line crossed the original connection") {
                host.inspect { _, server -> server.chatLog().any { it.text == CALL_LINE } }
            }
            assertSame(caller, AndroidBbs.call)
            press(text(BbsR.string.bbs_hang_up))
            waitUntil("caller ended") { AndroidBbs.call == null && !BbsCallService.running }
            BbsService.turnOff(context)
            waitUntil("host ended before relay disposal") { BbsService.current == null }
        }
    }

    @Test fun theSysopsUnsentChatLineIsKeptThroughEverySystemChange() {
        home()
        TestRelay().use { relay ->
            val host = turnOn(relay)
            press(text(BbsR.string.bbs_chat))
            await("the SYSOP's chat with its field") { fields().size == 1 }
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(SYSOP_LINE)
            await("the chat field holds the unsent line") { fields() == listOf(SYSOP_LINE) }
            for (change in SystemChange.entries.filter { it.supported }) {
                SystemChangeSwitch.open(change) { ui.activityRule.scenario.recreate() }.use { switch ->
                    switch.flip()
                    sameHost(host, "after the ${change.label} change")
                }
                sameHost(host, "after the ${change.label} change was put back")
            }
            ui.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
            waitUntil("the SYSOP's line reached the BBS chat") {
                host.inspect { _, server -> server.chatLog().any { it.text == SYSOP_LINE } }
            }
            BbsService.turnOff(context)
            waitUntil("host ended before relay disposal") { BbsService.current == null }
        }
    }

    /** The test-owned host, on through the page's own Turn on, on the loopback relay. */
    private fun turnOn(relay: TestRelay): BbsEngine {
        BbsService.factory = {
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                BbsState.open(BbsStateStore(File(storage.directory, "host"), syncFolder = AndroidBbs::syncFolder),
                    System::currentTimeMillis), listOf(relay.uri), "Configuration host", "Configuration welcome",
                System::currentTimeMillis, candidates = { socket ->
                    listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort))
                }, allowLoopback = true, poolSettings = FAST)
        }
        press(text(BbsR.string.bbs_turn_on))
        await("the BBS is on") { present(text(BbsR.string.bbs_state_on)) }
        return checkNotNull(BbsService.current)
    }

    /** The same call object, host and one connection, the call view drawn again and [shown] holding. */
    private fun sameCall(caller: BbsDialer, host: BbsEngine, after: String, shown: () -> Boolean) {
        await("the call view $after") { present(text(BbsR.string.bbs_call_connected)) && shown() }
        assertSame("the same call $after", caller, AndroidBbs.call)
        assertSame("the same host $after", host, BbsService.current)
        assertEquals("one connected caller $after", 1, host.inspect { _, server -> server.connected().size })
        assertTrue("the call service still runs $after", BbsCallService.running)
    }

    private fun sameHost(host: BbsEngine, after: String) {
        await("the SYSOP's chat still holds the unsent line $after") {
            present(text(BbsR.string.bbs_chat)) && fields() == listOf(SYSOP_LINE)
        }
        assertSame("the same host $after", host, BbsService.current)
    }

    private fun home() {
        await("the shell") { present(text(R.string.bbs_tab)) }
        press(text(R.string.bbs_tab))
        await("the BBS Home, off") { present(text(BbsR.string.bbs_state_off)) }
    }

    private fun text(id: Int) = context.getString(id)
    private fun present(label: String) =
        ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun fields(): List<String> = ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
        .map { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun await(what: String, condition: () -> Boolean) {
        try {
            ui.waitUntil(WAIT_MS) { runCatching(condition).getOrDefault(false) }
        } catch (timeout: ComposeTimeoutException) {
            val shown = runCatching {
                ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                    .map { it.text }.take(SHOWN_LABELS)
            }.getOrDefault(emptyList())
            throw AssertionError("$what (shown: $shown)", timeout)
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { what }
            // A sent line goes out from the page's composition scope: let Compose advance, never only sleep.
            ui.waitForIdle()
            Thread.sleep(25)
        }
    }

    private fun manifest(): Map<String, String> = listOf("bbs", "bbs-calls")
        .flatMap { name -> File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList() }
        .associate { file -> file.relativeTo(context.noBackupFilesDir).invariantSeparatorsPath to
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } }

    private companion object {
        const val WAIT_MS = 30_000L
        const val SHOWN_LABELS = 60
        const val CALL_LINE = "unsent line kept 552"
        const val SYSOP_LINE = "sysop line kept 552"
        val FAST = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000,
            stableMs = 1_000, connectTimeoutMs = 1_000, idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    }
}
