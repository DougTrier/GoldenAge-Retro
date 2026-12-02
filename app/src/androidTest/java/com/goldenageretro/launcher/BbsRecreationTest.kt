/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import com.goldenageretro.bbs.android.R as BbsR

/** INV-368: actual activity recreation, real services/relay/caller, and untouched personal data. */
@RunWith(AndroidJUnit4::class)
class BbsRecreationTest {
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

    private fun manifest(): Map<String, String> = listOf("bbs", "bbs-calls")
        .flatMap { name -> File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList() }
        .associate { file -> file.relativeTo(context.noBackupFilesDir).invariantSeparatorsPath to
            MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } }

    private fun text(id: Int) = context.getString(id)
    private fun present(label: String) =
        ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.assertIsDisplayed().performClick()
    }
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { what }
            Thread.sleep(25)
        }
    }
    private fun home() {
        FrontWindow.require(ui.activity, "opening the BBS recreation fixture")
        // Activity launch can finish while the real shell is still preparing (baseline949).
        ui.waitUntil(15_000) {
            runCatching {
                ui.onAllNodesWithText(text(R.string.bbs_tab)).filter(hasClickAction()).onFirst().assertIsDisplayed()
            }.isSuccess
        }
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_off)) }
    }

    @Test fun manageRestoresItsSectionAndPersistedNameAfterActivityRecreation() {
        home()
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Recreation fixture")
        ui.waitUntil(15_000) {
            AndroidBbs.state(context).name == "Recreation fixture"
        }
        val state = AndroidBbs.state(context)
        ui.activityRule.scenario.recreate()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasSetTextAction() and hasText("Recreation fixture")).fetchSemanticsNodes().size == 1
        }
        assertSame(state, AndroidBbs.state(context))
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
    }

    @Test fun connectRestoresTheSameCallAndHangUpStaysEndedAfterAnotherRecreation() {
        home()
        TestRelay().use { relay ->
            val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000,
                stableMs = 1_000, connectTimeoutMs = 1_000, idleTimeoutMs = 5_000, pingEveryMs = 1_000)
            BbsService.factory = {
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(File(storage.directory, "host"), syncFolder = AndroidBbs::syncFolder),
                        System::currentTimeMillis), listOf(relay.uri), "Recreation host", "Recreation welcome",
                    System::currentTimeMillis, candidates = { socket ->
                        listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort))
                    }, allowLoopback = true, poolSettings = fast)
            }
            val identity = SoftwareIdentity()
            AndroidBbs.callFactory = { c ->
                BbsDialer(identity, listOf(relay.uri), "Recreation caller", AndroidBbs.book(c),
                    System::currentTimeMillis, candidates = { socket ->
                        listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort))
                    }, allowLoopback = true, poolSettings = fast)
            }
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            val host = checkNotNull(BbsService.current)
            AndroidBbs.setSounds(context, false)
            press(text(BbsR.string.bbs_connect))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(host.number.replace("-", ""))
            press(text(BbsR.string.bbs_dial))
            ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_waiting)) }
            ui.waitUntil(15_000) { host.sysop { desk, _ -> desk.waiting().isNotEmpty() } }
            host.approve(PeerIdentity.fingerprintOf(identity.publicKey), TrustStore.Length.HOUR)
            ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_incoming)) }
            ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_connected)) }
            val caller = checkNotNull(AndroidBbs.call)
            assertTrue(BbsCallService.running)
            ui.activityRule.scenario.recreate()
            assertSame(caller, AndroidBbs.call)
            assertSame(host, BbsService.current)
            assertEquals(1, host.sysop { _, server -> server.connected().size })
            ui.waitUntil(10_000) {
                present(text(BbsR.string.bbs_call_connected)) &&
                    ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("same call after recreation")
            ui.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
            waitUntil("chat crossed the original connection") {
                host.sysop { _, server -> server.chatLog().any { it.text == "same call after recreation" } }
            }
            press(text(BbsR.string.bbs_hang_up))
            waitUntil("caller ended") { AndroidBbs.call == null && !BbsCallService.running }
            ui.activityRule.scenario.recreate()
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
            assertNull(AndroidBbs.call)
            assertSame(host, BbsService.current)
            assertEquals(0, host.sysop { _, server -> server.connected().size })
            BbsService.turnOff(context)
            waitUntil("host ended before relay disposal") { BbsService.current == null }
        }
    }
}
