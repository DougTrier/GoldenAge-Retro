/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.ui.FRAME_TAG

import com.goldenageretro.bbs.android.R as BbsR

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.goldenageretro.bbs.BbsCall
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.RelayedCaller
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import com.goldenageretro.bbs.ConnectPacing
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performImeAction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TestWatcher
import org.junit.rules.ExternalResource
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import org.junit.runner.Description
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performScrollToNode

/**
 * The BBS page on a device (IMPLEMENTATION-BASELINE-77; INV-140, INV-276, INV-283, INV-286, INV-287): the real app, a BBS
 * engine on a relay inside the test (never a public one), and a real caller dialling it.
 */
@RunWith(AndroidJUnit4::class)
class BbsPageTest {
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private var storageLease: AndroidBbsTestStorage.Lease? = null
    /** Owns real cache storage before the activity starts; even a killed process leaves personal files in place. */
    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            storageLease = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                waitUntil(10_000, "BBS fixture quiescent after activity disposal") {
                    !AndroidBbs.inFront && BbsService.current == null && AndroidBbs.call == null
                }
                storageLease?.close()
            } catch (failure: IllegalStateException) {
                throw AssertionError("BBS fixture disposal: foreground=${AndroidBbs.inFront}, " +
                    "host=${BbsService.current != null}, caller=${AndroidBbs.call != null}", failure)
            }
        }
    }
    /** Captures the failed screen before the outer activity rule closes it; never replaces the original failure. */
    @get:Rule(order = 2) val failureState = object : TestWatcher() {
        override fun failed(error: Throwable, description: Description) {
            runCatching {
                val name = description.methodName.orEmpty().replace(Regex("[^A-Za-z0-9_]"), "_")
                val dir = File(context.cacheDir, "bbs-ui-failure-${System.currentTimeMillis()}-$name")
                check(dir.mkdirs())
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                automation.takeScreenshot()?.let { bitmap ->
                    File(dir, "screen.png").outputStream().use { stream ->
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
                    }
                }
                for (service in listOf("activity activities", "window", "power", "input_method")) {
                    automation.executeShellCommand("dumpsys $service").use { fd ->
                        val input = android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)
                        input.use { File(dir, service.replace(' ', '-') + ".txt").writeBytes(it.readBytes()) }
                    }
                }
                File(dir, "failure.txt").writeText(error.stackTraceToString())
            }
        }
    }
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun count(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().size
    /** Presses the first control with [label], scrolled into view first as a person would (lists scroll on short screens). */
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        // A control a person cannot see cannot be pressed: pressing one off screen fails here, not later as a lost tap.
        // The screen at that moment is kept in the app's own files for the diagnosis ("not-displayed.png").
        runCatching { node.assertIsDisplayed() }.onFailure {
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bmp ->
                File(context.getExternalFilesDir(null), "not-displayed.png").outputStream()
                    .use { o -> bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o) }
            }
            // Which window holds the keyboard, if one is up (a keyboard over the tabs was found this way on the Odin).
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys input_method").use { fd ->
                File(context.getExternalFilesDir(null), "not-displayed-ime.txt").writeBytes(
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).readBytes())
            }
            throw it
        }
        node.performClick()
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }

    private fun allowNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Android's own permission prompt is the active window (its package, never a view of Goldenage). */
    private fun androidPromptInFront(): Boolean = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
        ?.packageName?.toString()?.contains("permissioncontroller") == true

    private fun useRelay(relay: TestRelay) {
        val dir = File(context.cacheDir, "bbs-page-test").apply { deleteRecursively() }
        BbsService.factory = { _ ->
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder),
                System::currentTimeMillis), listOf(relay.uri), "GoldenAge Retro BBS", "Welcome to my BBS.", System::currentTimeMillis,
                candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true,
                poolSettings = fast)
        }
    }

    private fun openBbs() {
        FrontWindow.require(ui.activity, "opening the BBS page")
        // The resumed shell can still be preparing; require its real tab, never reset startup (baseline923).
        ui.waitUntil(15_000) {
            runCatching {
                ui.onAllNodesWithText(text(R.string.bbs_tab)).filter(hasClickAction()).onFirst().assertIsDisplayed()
            }.isSuccess
        }
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_off)) || present(text(BbsR.string.bbs_state_on)) }
    }

    /**
     * Each test starts with no keyboard up. Android 11 (the Odin) carries an earlier test's explicit keyboard request over to
     * the next test's new screen, where it panned the tabs off the top (found 2026-09-29 from `dumpsys input_method`;
     * INV-307). Put away once this test's screen has focus, and waited for.
     */
    /**
     * INV-313: the person's own remembered BBSes on this device are exactly as they were after every test (found
     * 2026-09-29: the paced-call test emptied the Odin's list). Taken before each test and checked after it.
     */
    private var dataBefore: Map<String, String> = emptyMap()
    private fun personalData(): Map<String, String> = listOf("bbs", "bbs-calls")
        .flatMap { name -> File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList() }
        .associate { it.relativeTo(context.noBackupFilesDir).path to com.goldenageretro.peer.relay.NostrEvent.hex(
            java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }
    @Before fun rememberThePersonsData() { dataBefore = personalData() }
    @After fun thePersonsDataIsUntouched() {
        assertEquals("the device's own BBS data changed", dataBefore, personalData())
    }

    /**
     * The screen stays on while a test runs: a handheld that dozes stops Goldenage, which (rightly) ends the call's sounds and
     * its pacing (found on the Flip 2, 2026-09-29: Connected came early while its screen was dark). Goldenage's own window
     * flag only; no device setting is changed.
     */
    @Before fun keepTheScreenOnWhileTesting() {
        ui.activityRule.scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    @Before fun noKeyboardFromAnEarlierTest() {
        fun up(): Boolean {
            var shown = false
            ui.activityRule.scenario.onActivity { a ->
                shown = androidx.core.view.ViewCompat.getRootWindowInsets(a.window.decorView)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            }
            return shown
        }
        ui.waitForIdle()
        Thread.sleep(500)
        if (!up()) return
        ui.activityRule.scenario.onActivity { a ->
            a.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(a.window.decorView.windowToken, 0)
        }
        waitUntil(5_000, "the earlier test's keyboard put away") { !up() }
    }

    @After fun off() {
        AndroidBbs.hangUp()
        BbsService.turnOff(context)
        waitUntil(10_000, "the BBS off after the test") { BbsService.current == null }
        BbsService.factory = null
    }

    /** INV-140, INV-276: off when Goldenage starts; turned on and off from the page. */
    @Test fun theBbsIsOffAtStartAndTurnsOnAndOffFromThePage() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            openBbs()
            // Opening the page never turns it on: still off a few seconds later (INV-140).
            Thread.sleep(3_000)
            ui.waitForIdle()
            assertEquals("nothing turned it on", null, BbsService.current)
            assertTrue("off at start", present(text(BbsR.string.bbs_state_off)))
            assertTrue(present(text(BbsR.string.bbs_off_note)))
            // Readable, not squeezed away on a short screen (found on the Flip 2).
            ui.onAllNodesWithText(text(BbsR.string.bbs_off_note)).onFirst().assertIsDisplayed()
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            assertTrue(BbsService.current?.isOn == true)
            press(text(BbsR.string.bbs_turn_off))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_off)) }
            assertEquals(null, BbsService.current)
        }
    }

    /** INV-286, INV-287: a caller who rings twice is shown once, the first press lets nobody in, 1 hour lets them in. */
    @OptIn(ExperimentalTestApi::class)
    @Test fun anIncomingCallerIsShownOnceAndOnlyAChoiceLetsThemIn() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            openBbs()
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            val number = checkNotNull(BbsService.current).number
            val mike = SoftwareIdentity()
            RelayedCaller(listOf(relay.uri), mike, "Mike", fast).use { caller ->
                caller.lookUp(number)
                waitUntil(15_000, "the announcement") { caller.announcements.isNotEmpty() }
                caller.dial(number)
                ui.waitUntil(20_000) { present(text(BbsR.string.bbs_incoming)) }
                // He rings again: still one entry.
                caller.dial(number)
                Thread.sleep(3_000)
                ui.waitForIdle()
                assertEquals("one waiting entry for Mike", 1, checkNotNull(BbsService.current).sysop { desk, _ -> desk.waiting().size })
                assertEquals("his name heads the call once", 1, ui.onAllNodesWithText("Mike").fetchSemanticsNodes().size)
                assertTrue("nobody else is listed as waiting", !present(text(BbsR.string.bbs_also_waiting, 1)))
                val his = com.goldenageretro.bbs.BbsNumber.of(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey))
                assertTrue("his number is beside the choices, labelled as his", present(text(BbsR.string.bbs_caller_number, his)))
                // A controller user: focus lands on the caller, not on a choice, and pressing A there lets nobody in.
                InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
                // The first actual key enters controller/keyboard mode through MainActivity's input guard.
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
                ui.waitForIdle()
                ui.waitUntil(5_000) {
                    ui.onAllNodes(isFocused() and hasContentDescription("Mike", substring = true))
                        .fetchSemanticsNodes().isNotEmpty()
                }
                val focused = ui.onNode(isFocused())
                focused.assertContentDescriptionContains("Mike", substring = true)
                assertTrue("the native first press only restored focus", caller.call?.state == BbsCall.State.WAITING)
                focused.performKeyInput { pressKey(Key.Enter); pressKey(Key.DirectionCenter); pressKey(Key.ButtonA) }
                Thread.sleep(2_000)
                assertTrue("still waiting after the first press", caller.call?.state == BbsCall.State.WAITING)
                press(text(BbsR.string.bbs_one_hour))
                waitUntil(15_000, "Mike let in") { caller.call?.state == BbsCall.State.APPROVED }
                ui.waitUntil(15_000) { !present(text(BbsR.string.bbs_incoming)) }
            }
        }
    }

    /**
     * INV-316: an incoming call is answered from any page of Goldenage (Doug, 2026-09-29): over the Library, focus on the
     * caller and a first press letting nobody in, then 1 hour; over a BBS screen, Not now hides it while the caller keeps
     * waiting, and the BBS home then shows its own panel without a second prompt.
     */
    @Test fun aCallIsAnsweredFromAnyPage() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            fun prompt() = ui.onAllNodes(androidx.compose.ui.test.hasTestTag(com.goldenageretro.bbs.android.ui.PROMPT_TAG)).fetchSemanticsNodes().isNotEmpty()
            press(text(R.string.library))
            val (sarah, _) = dialling(relay, "Sarah")
            sarah.use {
                ui.waitUntil(10_000) { prompt() }
                assertTrue(present(text(BbsR.string.bbs_incoming)) && present("Sarah"))
                InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
                ui.waitForIdle()
                ui.waitUntil(5_000) { ui.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
                val focused = ui.onNode(isFocused())
                focused.assertContentDescriptionContains("Sarah", substring = true)
                focused.performKeyInput { pressKey(Key.Enter); pressKey(Key.DirectionCenter); pressKey(Key.ButtonA) }
                Thread.sleep(2_000)
                assertTrue("still waiting after the first press", sarah.call?.state == BbsCall.State.WAITING)
                // Two calls at once: Tom rings while Sarah waits; the prompt says so, and Tom comes next.
                val (tom, _) = dialling(relay, "Tom")
                tom.use {
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_also_waiting, 1)) }
                    press(text(BbsR.string.bbs_one_hour))
                    waitUntil(15_000, "Sarah let in from the Library") { sarah.call?.state == BbsCall.State.APPROVED }
                    ui.waitUntil(10_000) { prompt() && present("Tom") && !present("Sarah") }
                    press(text(BbsR.string.bbs_decline))
                    ui.waitUntil(10_000) { !prompt() }
                }
            }
            press(text(R.string.bbs_tab))
            // The initial BBS projection loads on IO; the tab click does not establish its readiness.
            ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_reading)) && present(text(BbsR.string.bbs_files)) }
            press(text(BbsR.string.bbs_files))
            val (mike, _) = dialling(relay, "Mike")
            mike.use {
                ui.waitUntil(10_000) { prompt() && present("Mike") }
                press(text(BbsR.string.bbs_not_now))
                ui.waitUntil(5_000) { !prompt() }
                assertTrue("Mike still waiting", checkNotNull(BbsService.current).sysop { desk, _ -> desk.waiting().any { it.name == "Mike" } })
                press(text(BbsR.string.bbs_back))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_incoming)) }
                assertFalse("shown once: the page's own panel, no prompt over it", prompt())
                press(text(BbsR.string.bbs_decline))
                waitUntil(15_000, "Mike declined") { checkNotNull(BbsService.current).sysop { desk, _ -> desk.waiting().isEmpty() } }
            }
            // A new caller while the BBS home is open: its own panel, never a second prompt over it.
            val (ann, _) = dialling(relay, "Ann")
            ann.use {
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_incoming)) && present("Ann") }
                ui.mainClock.advanceTimeBy(2_500)
                Thread.sleep(2_500)
                ui.waitForIdle()
                assertFalse("shown once for a caller not yet put off", prompt())
                press(text(BbsR.string.bbs_decline))
            }
        }
    }

    /**
     * These tests dial the device's own test BBS, so its incoming prompt (INV-316) also comes up over the caller's screen
     * until the BBS lets the caller in; after letting in from the test, wait for it to clear before touching the call.
     */
    private fun promptCleared() = ui.waitUntil(10_000) {
        ui.onAllNodes(androidx.compose.ui.test.hasTestTag(com.goldenageretro.bbs.android.ui.PROMPT_TAG)).fetchSemanticsNodes().isEmpty()
    }

    private fun turnedOn() {
        openBbs()
        press(text(BbsR.string.bbs_turn_on))
        ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
        // These tests are about the call, not its sounds: no pacing (the paced call has its own test). Written to the
        // test's own BBS state, never the device's.
        AndroidBbs.setSounds(context, false)
    }

    /** Dials the BBS as [name] and waits until the BBS lists the call. */
    private fun dialling(relay: TestRelay, name: String): Pair<RelayedCaller, SoftwareIdentity> {
        val who = SoftwareIdentity()
        val caller = RelayedCaller(listOf(relay.uri), who, name, fast)
        val number = checkNotNull(BbsService.current).number
        caller.lookUp(number)
        waitUntil(15_000, "the announcement") { caller.announcements.isNotEmpty() }
        caller.dial(number)
        waitUntil(20_000, "$name waiting") { checkNotNull(BbsService.current).sysop { desk, _ -> desk.waiting().any { it.name == name } } }
        return caller to who
    }

    /**
     * Trusted Devices (baseline 78; INV-289): the limit kept across off and on, a friend let in shown by name with time
     * left, Pause and Resume, Block and Unblock (unblocking never lets anyone in), and a missed caller let in later.
     */
    @Test fun trustedDevicesKeepTheLimitNamesAndEveryDecision() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            val (mike, mikeKey) = dialling(relay, "Mike")
            mike.use {
                ui.waitUntil(15_000) { present(text(BbsR.string.bbs_incoming)) }
                press(text(BbsR.string.bbs_one_hour))
                waitUntil(15_000, "Mike let in") { mike.call?.state == BbsCall.State.APPROVED }
            }
            val mikeHex = com.goldenageretro.peer.relay.NostrEvent.hex(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mikeKey.publicKey))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_devices)) && !present(text(BbsR.string.bbs_incoming)) }
            press(text(BbsR.string.bbs_devices))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_friends_at_once)) }
            ui.waitUntil(10_000) { present("Mike") && present("min left") }
            // The limit: raised on the page, kept when the BBS is turned off and on again.
            press(text(BbsR.string.bbs_more_friends))
            waitUntil(10_000, "limit 2") { BbsService.current?.host?.limit == 2 }
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_turn_off))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_off)) }
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            assertEquals("the limit is kept", 2, BbsService.current?.host?.limit)
            press(text(BbsR.string.bbs_devices))
            ui.waitUntil(10_000) { present("Mike") }
            // Open only this device’s controls, then Pause and Resume.
            press(text(BbsR.string.bbs_device_actions))
            press(text(BbsR.string.bbs_pause))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_allowed_paused)) }
            assertTrue(checkNotNull(BbsService.current).sysop { _, host -> host.trust.refusesRedial(ByteArray(32) { mikeHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) })
            press(text(BbsR.string.bbs_resume))
            ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_allowed_paused)) }
            // Block, then Unblock: he may ask again but is not let in, so he leaves the list.
            ui.onAllNodesWithText(text(BbsR.string.bbs_block)).filter(hasClickAction()).onFirst().performClick()
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_allowed_blocked)) }
            press(text(BbsR.string.bbs_unblock))
            ui.waitUntil(10_000) { !present("Mike") }
            // A missed caller let in later, from the list, by name; while she waits this screen names her call.
            val (sarah, _) = dialling(relay, "Sarah")
            sarah.use {
                ui.waitUntil(15_000) { present("Sarah") && present(text(BbsR.string.bbs_missed, 1)) }
                // Her call comes up over this screen (INV-316); put off here, she is let in from the list instead.
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_not_now)) }
                press(text(BbsR.string.bbs_not_now))
                press(text(BbsR.string.bbs_one_day))
                waitUntil(15_000, "Sarah let in") { sarah.call?.state == BbsCall.State.APPROVED }
                ui.waitUntil(10_000) { present("Sarah") && present(" min left") }
            }
        }
    }

    /**
     * The paced call (IMPLEMENTATION-BASELINE-87; INV-213, INV-302, INV-303): dial tone and keypad first, the far phone
     * ringing while the SYSOP decides, the dial-up connection once the real call is connected, and only then Connected;
     * a touch or any button skips to the real state; leaving the app stops the sound at once.
     */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun aCallIsPacedDialToneModemThenConnectedAndAnyButtonOrTouchSkips() {
        allowNotifications()
        // The outer rule supplies isolated storage; the device's own list stays in place (INV-313).
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                val mike = SoftwareIdentity()
                AndroidBbs.callFactory = { c ->
                    com.goldenageretro.bbs.BbsDialer(mike, listOf(relay.uri), "Mike", AndroidBbs.book(c), System::currentTimeMillis,
                        { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast)
                }
                turnedOn()
                AndroidBbs.setSounds(context, true)
                val bbs = checkNotNull(BbsService.current)
                fun dial() {
                    press(text(BbsR.string.bbs_connect))
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                    ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(bbs.number.replace("-", ""))
                    press(text(BbsR.string.bbs_dial))
                }
                fun hangUpAndBack() {
                    press(text(BbsR.string.bbs_hang_up))
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                    press(text(BbsR.string.bbs_back))
                }
                val playing = { com.goldenageretro.bbs.android.CallSounds.nowPlaying }

                // 1. Dial tone and keypad, then ringing while the SYSOP decides; a touch skips the sound.
                dial()
                ui.waitUntil(5_000) { present(text(BbsR.string.bbs_call_dialing)) }
                ui.waitUntil(5_000) { playing() == ConnectPacing.Phase.DIALING }
                runCatching { ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_waiting)) } }.onFailure {
                    val shown = ui.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
                        .flatMap { n -> n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { t -> t.text }
                    throw AssertionError("no waiting: screen $shown; playing ${playing()}; call ${AndroidBbs.call?.view}", it)
                }
                ui.waitUntil(5_000) { playing() == ConnectPacing.Phase.RINGING }
                // This device is also the BBS being called: its prompt comes up over the call (INV-316); put off first.
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_not_now)) }
                press(text(BbsR.string.bbs_not_now))
                ui.onAllNodesWithText(text(BbsR.string.bbs_call_waiting)).onFirst().performClick()
                ui.waitUntil(3_000) { playing() == null }
                bbs.approve(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey), com.goldenageretro.bbs.TrustStore.Length.HOUR); promptCleared()
                ui.waitUntil(15_000) { present(text(BbsR.string.bbs_call_connected)) }
                hangUpAndBack()

                // 2. The full sequence, untouched: let in at once (an hour's approval), yet Connected only after the dial
                // tone, keypad and the whole dial-up connection have played.
                val started = System.currentTimeMillis()
                dial()
                ui.waitUntil(20_000) { playing() == ConnectPacing.Phase.HANDSHAKE }
                ui.waitUntil(3_000) { present(text(BbsR.string.bbs_call_connecting)) }
                assertFalse("never Connected while the connection sound plays", present(text(BbsR.string.bbs_call_connected)))
                assertEquals("the real call is connected underneath", com.goldenageretro.bbs.BbsDialer.Status.CONNECTED, AndroidBbs.call?.view?.status)
                ui.waitUntil(60_000) { present(text(BbsR.string.bbs_call_connected)) }
                val took = System.currentTimeMillis() - started
                assertTrue("the whole sequence played before Connected: $took ms", took >= 22_000)
                ui.waitUntil(3_000) { playing() == null }
                hangUpAndBack()

                // 3. Any button skips the connection sound straight to Connected, and is used up by the skip.
                dial()
                ui.waitUntil(20_000) { playing() == ConnectPacing.Phase.HANDSHAKE }
                // A real key through the activity, as a controller's A arrives (not a key sent into Compose).
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BUTTON_A)
                ui.waitUntil(3_000) { present(text(BbsR.string.bbs_call_connected)) }
                assertTrue("the button that skipped did not hang up", AndroidBbs.call?.view?.status == com.goldenageretro.bbs.BbsDialer.Status.CONNECTED)
                ui.waitUntil(3_000) { playing() == null }
                hangUpAndBack()

                // 4. A paused activity is still STARTED: sounds stop while the same real call survives.
                dial()
                ui.waitUntil(5_000) { playing() == ConnectPacing.Phase.DIALING }
                val sameCall = checkNotNull(AndroidBbs.call)
                ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                ui.waitUntil(3_000) { playing() == null }
                assertTrue("pausing keeps the same caller", AndroidBbs.call === sameCall)
                ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                ui.waitUntil(3_000) { present(text(BbsR.string.bbs_call_connected)) }
                assertTrue("resuming never redials", AndroidBbs.call === sameCall)
                assertEquals("the skipped sound does not replay on resume", null, playing())
                hangUpAndBack()

                // 5. Never over a game: leaving the app mid-call stops the sound at once.
                dial()
                ui.waitUntil(5_000) { playing() == ConnectPacing.Phase.DIALING }
                InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                ui.waitUntil(5_000) { playing() == null }
                ui.mainClock.advanceTimeBy(4_000)
                Thread.sleep(4_000)
                assertEquals("nothing starts again in the background", null, playing())
            } finally {
                AndroidBbs.hangUp()
                AndroidBbs.callFactory = null
                AndroidBbs.book(context).all().forEach { AndroidBbs.book(context).forget(it.number) }
            }
        }
    }

    /**
     * Shared files on the page (IMPLEMENTATION-BASELINE-88; INV-211, INV-304, INV-305): an area made, a file shared by
     * reference and shown with its size, shown as not offered once it changes, and removed. The BBS stays on throughout, so
     * only the test's own BBS state is written. Android's picker is not driven here: the file goes through the same share
     * call the picker's answer does.
     */
    @Test fun filesAreSharedByReferenceShownAndLetGo() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            val bbs = checkNotNull(BbsService.current)
            press(text(BbsR.string.bbs_files))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_no_areas)) }
            assertTrue("Browsing areas has no creation field taking space",
                ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
            captureFilesFrame("area-list-empty")
            press(text(BbsR.string.bbs_area_create_title))
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Homebrew")
            captureFilesFrame("create-area")
            press(text(BbsR.string.bbs_new_area))
            ui.waitUntil(10_000) { present("Homebrew") }
            press("Homebrew")
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_no_files)) }
            assertFalse("Area settings stay out of everyday file browsing", present(text(BbsR.string.bbs_uploads_off)))
            val area = bbs.sysop { _, host -> host.files.all().single() }
            val file = File(context.cacheDir, "Pong.nes").apply { writeBytes(ByteArray(40_000) { (it % 251).toByte() }) }
            try {
                val results = AndroidBbs.share(context, area.id, listOf(android.net.Uri.fromFile(file)))
                assertEquals(listOf(AndroidBbs.ShareResult.Shared("Pong.nes")), results)
                // The page shows it with its size once it looks again (leaving and coming back).
                press(text(BbsR.string.bbs_back))
                press(text(BbsR.string.bbs_back))
                press(text(BbsR.string.bbs_files))
                ui.waitUntil(10_000) { present("Homebrew") }
                press("Homebrew")
                ui.waitUntil(10_000) { present("Pong.nes · ") }
                captureFilesFrame("area-files")
                val entry = bbs.sysop { _, host -> host.files.entries(area.id).single() }
                assertEquals("kept by reference, never copied", android.net.Uri.fromFile(file).toString(), entry.ref)
                assertEquals(40_000L, entry.size)
                assertTrue(bbs.sysop { _, host -> host.files.offered(area.id).size } == 1)
                // Sharing the same file again in the same area is refused.
                assertEquals(listOf(AndroidBbs.ShareResult.NotShared("Pong.nes", AndroidBbs.Reason.ALREADY_SHARED)),
                    AndroidBbs.share(context, area.id, listOf(android.net.Uri.fromFile(file))))
                // Changed on the device: shown as not offered, and friends are not offered it.
                file.appendBytes(byteArrayOf(1))
                Thread.sleep(1_200)
                press(text(BbsR.string.bbs_back))
                press(text(BbsR.string.bbs_back))
                press(text(BbsR.string.bbs_files))
                ui.waitUntil(10_000) { present("Homebrew") }
                press("Homebrew")
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_file_missing)) }
                assertEquals(0, bbs.sysop { _, host -> host.files.offered(area.id).size })
                // Removed from the page.
                ui.onAllNodesWithText(text(BbsR.string.bbs_remove_board)).filter(hasClickAction()).onLast()
                    .apply { runCatching { performScrollTo() } }.assertIsDisplayed().performClick()
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_no_files)) }
                assertTrue(bbs.sysop { _, host -> host.files.entries(area.id).isEmpty() })
            } finally {
                file.delete()
            }
        }
    }

    private fun captureFilesFrame(phase: String) {
        if (InstrumentationRegistry.getArguments().getString("nativeCapture") != "true") return
        val directory = File(context.cacheDir, "bbs-files-layout-${System.nanoTime()}").apply { check(mkdirs()) }
        ui.waitForIdle()
        val image = ui.onNodeWithTag(FRAME_TAG).captureToImage().asAndroidBitmap()
        try {
            File(directory, "$phase.png").outputStream().use { out ->
                assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally { image.recycle() }
    }

    /** Navigation must keep the active task composed; merely opening Menu cannot discard an unsent message. */
    @Test fun compactMenuKeepsTheChatDraftAndCanBeUsedWithKeys() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            press(text(BbsR.string.bbs_chat))
            val draft = "Keep this unsent draft"
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(draft)
            val menu = text(BbsR.string.bbs_nav_menu)
            if (present(menu)) {
                press(menu)
                ui.waitUntil(5_000) { present(text(BbsR.string.bbs_nav_close)) }
                // Android Back dismisses only navigation. The field beneath remains the same unsent draft.
                InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                ui.waitUntil(5_000) { !present(text(BbsR.string.bbs_nav_close)) }
                assertEquals(1, ui.onAllNodes(hasSetTextAction() and hasText(draft)).fetchSemanticsNodes().size)
                press(menu)
                ui.waitUntil(5_000) { ui.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithTag("bbs-nav-home").performKeyInput {
                    pressKey(Key.DirectionDown)
                    pressKey(Key.Enter)
                }
                ui.waitUntil(5_000) { !present(text(BbsR.string.bbs_nav_close)) }
                assertEquals(1, ui.onAllNodes(hasSetTextAction() and hasText(draft)).fetchSemanticsNodes().size)
            } else {
                // A wide rail selects the same task without replacing its draft.
                press(text(BbsR.string.bbs_nav_chat))
                assertEquals(1, ui.onAllNodes(hasSetTextAction() and hasText(draft)).fetchSemanticsNodes().size)
            }
            assertTrue("navigation has not sent the draft", AndroidBbs.view(context).chat.none { it.text == draft })
            captureFilesFrame("chat-menu-draft-kept")
        }
    }

    /** Drawn glyphs, rather than merely computed color roles, verify the green-screen treatment. */
    @Test fun greenScreenColorsTaskHeadingsAndFileNames() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            press(text(BbsR.string.bbs_manage))
            press(text(BbsR.string.bbs_settings_appearance))
            press(text(BbsR.string.bbs_look_green))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_look_now_green)) }
            fun greenGlyphs(label: String) {
                val target = ui.onAllNodesWithText(label).onFirst()
                runCatching { target.performScrollTo() }
                target.assertIsDisplayed()
                val shot = target.captureToImage().asAndroidBitmap()
                var glyphs = 0
                for (y in 0 until shot.height) for (x in 0 until shot.width) {
                    val pixel = shot.getPixel(x, y)
                    if (android.graphics.Color.green(pixel) > 150) {
                        glyphs++
                        assertTrue("$label has green glyphs rather than white",
                            android.graphics.Color.red(pixel) < 150 &&
                            android.graphics.Color.blue(pixel) < 170)
                    }
                }
                assertTrue("$label has rendered glyphs", glyphs > 0)
            }
            greenGlyphs(text(BbsR.string.bbs_look_now_green))
            captureFilesFrame("green-appearance")
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_files))
            greenGlyphs(text(BbsR.string.bbs_files))
            press(text(BbsR.string.bbs_area_create_title))
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Green area")
            press(text(BbsR.string.bbs_new_area))
            ui.waitUntil(10_000) { present("Green area") }
            press("Green area")
            greenGlyphs("Green area")
            val area = checkNotNull(BbsService.current).sysop { _, host -> host.files.all().single() }
            val file = File(context.cacheDir, "Green-file.txt").apply { writeText("owned layout fixture") }
            try {
                assertTrue(AndroidBbs.share(context, area.id,
                    listOf(android.net.Uri.fromFile(file))).single() is AndroidBbs.ShareResult.Shared)
                ui.waitUntil(10_000) { present("Green-file.txt · ") }
                greenGlyphs(ui.onAllNodesWithText("Green-file.txt · ", substring = true).onFirst()
                    .fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text)
                captureFilesFrame("green-area-files")
            } finally { file.delete() }
        }
    }

    private fun captureHomeFrame925(phase: String) {
        if (InstrumentationRegistry.getArguments().getString("nativeCapture") != "true") return
        val directory = File(context.cacheDir, "bbs-home-925-${System.nanoTime()}").apply { check(mkdirs()) }
        captureScreen(directory, "$phase.png")
    }

    /**
     * INV-309: the BBS home fits inside its frame on this screen, off and on, with nothing cut at the bottom (Doug, on the
     * Flip 2's 1080-line screen: "it is clipped and does not fit on the screen"). Measured by position and size, not the
     * clipped bounds (a clipped node reports only its visible part).
     */
    @Test fun theBbsHomeFitsInsideItsFrame() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            fun fits(state: String) {
                val choices = listOf(BbsR.string.bbs_chat, BbsR.string.bbs_voice, BbsR.string.bbs_boards,
                    BbsR.string.bbs_files, BbsR.string.bbs_connect, BbsR.string.bbs_devices, BbsR.string.bbs_manage)
                choices.forEach { id ->
                    val node = ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst()
                    node.performScrollTo().assertIsDisplayed()
                    val bounds = node.fetchSemanticsNode()
                    assertTrue("$state: complete ${text(id)} target is visible: " +
                            "${bounds.boundsInRoot.height} / ${bounds.size.height}",
                        bounds.boundsInRoot.height >= bounds.size.height - 1)
                }
                // Return the status controls to the viewport before measuring or using them.
                ui.onAllNodesWithText(text(if (state == "on") BbsR.string.bbs_turn_off else BbsR.string.bbs_turn_on))
                    .filter(hasClickAction()).onFirst().assertIsDisplayed()
            }
            // Android 17 without local network access (INV-328 with INV-309, baseline 535): the reason is never on the off Home,
            // where on the 2026-10-11 nightly it pushed Manage my BBS past the bottom of a phone held upright, and it is said
            // once the BBS is on, so the "on" measurement includes it.
            val localOff = !com.goldenageretro.bbs.android.LocalNetworkAccess.allowed(context)
            val reason = text(BbsR.string.bbs_local_network_off)
            openBbs()
            if (localOff) assertFalse("the off Home says nothing of local network access", present(reason))
            fits("off")
            captureHomeFrame925("off")
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) || androidPromptInFront() }
            assertFalse("prerequisite: local network access is settled on this profile (granted, or denied and fixed); " +
                "Android asked instead", androidPromptInFront())
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            if (localOff) ui.waitUntil(5_000) { present(reason) }
            fits("on")
            captureHomeFrame925("on")
            press(text(BbsR.string.bbs_manage))
            press(text(BbsR.string.bbs_settings_storage))
            ui.onAllNodesWithText(text(BbsR.string.bbs_folder_choose)).filter(hasClickAction()).onFirst()
                .performScrollTo().assertIsDisplayed()
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_settings_appearance))
            ui.onAllNodesWithText(text(BbsR.string.bbs_sounds_off)).filter(hasClickAction()).onFirst()
                .performScrollTo().assertIsDisplayed()

        }
    }

    private fun firstTouch926(field: androidx.compose.ui.test.SemanticsNodeInteraction,
        keyboardUp: () -> Boolean, raw: Boolean = false) {
        val timeline = ImeTimeline()
        val input = RealInput(ui, timeline)
        java.io.Closeable { input.retire() }.use {
            input.attach()
            timeline.diagnosed("BBS first touch raw=$raw", {
                val node = field.fetchSemanticsNode()
                "field=${node.config}, parent=${node.parent?.config}; " +
                    "window=${node.boundsInWindow}, root=${node.boundsInRoot}; " +
                    "focused=${ui.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.id }}"
            }) {
                if (raw) input.touch(field.fetchSemanticsNode(), "the actual BBS name field")
                else field.performTouchInput { down(center); advanceEventTime(120); up() }
                ui.waitUntil(5_000) { keyboardUp() }
            }
        }
    }

    /** Experimental same-field raw-input comparison; no production keyboard/focus changes (baseline926). */
    @Test fun zRawTouchOnTheBbsNameFieldDiagnostic926() {
        fun keyboardUp() = ui.runOnUiThread { ImeTimeline.imeVisible(ui.activity.window.decorView) }
        openBbs()
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        val field = ui.onAllNodes(hasSetTextAction()).onFirst()
        repeat(6) { Thread.sleep(250); ui.waitForIdle(); assertFalse(keyboardUp()) }
        firstTouch926(field, ::keyboardUp, raw = true)
        assertTrue("the actual BBS text field takes focus", field.fetchSemanticsNode()
            .config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false })
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !keyboardUp() }
    }

    /**
     * INV-307: a text field opens the keyboard only when asked — A or a touch — never because focus landed on it (found on
     * the Odin and the Flip 2, 2026-09-29: the Library's search took focus at start and the keyboard covered the page).
     */
    @Test fun aTextFieldOpensTheKeyboardOnlyWhenAsked() {
        fun keyboardUp(): Boolean {
            var up = false
            ui.activityRule.scenario.onActivity { a ->
                up = androidx.core.view.ViewCompat.getRootWindowInsets(a.window.decorView)
                    ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            }
            return up
        }
        fun stillDown(what: String) { repeat(6) { Thread.sleep(250); ui.waitForIdle(); assertFalse(what, keyboardUp()) } }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // The box around a text field: where the D-pad's focus lands (the text itself takes focus only once typing starts).
        fun boxFocused(field: androidx.compose.ui.test.SemanticsNodeInteraction) = field.fetchSemanticsNode().parent
            ?.config?.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false } == true
        fun dpadTo(field: androidx.compose.ui.test.SemanticsNodeInteraction, vararg keys: Int) {
            for (i in 0 until 12) {
                if (boxFocused(field)) return
                instrumentation.sendKeyDownUpSync(keys[minOf(i / 4, keys.size - 1)])
                ui.waitForIdle()
                assertFalse("the D-pad passing by opened the keyboard", keyboardUp())
            }
            val focusedNow = ui.onAllNodes(isFocused()).fetchSemanticsNodes().map { n -> "${n.id} ${n.config}" }
            val parent = field.fetchSemanticsNode().parent?.let { "${it.id} ${it.config}" }
            assertTrue("the D-pad reached the field; focused now $focusedNow; the field's parent $parent", boxFocused(field))
        }
        openBbs()
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        val field = ui.onAllNodes(hasSetTextAction()).onFirst()
        stillDown("the keyboard was already up before anything was focused")
        // A touch on the field opens it; Back puts it away. The touch goes through Android's own input, as a finger's
        // does, so the window enters touch mode first (INV-877): Compose's synthetic touch left it in key mode, and
        // the shell's first-focus rule then moved focus to the page's primary action and ended the typing.
        firstTouch926(field, ::keyboardUp, raw = true)
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !keyboardUp() }
        dpadTo(field, android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        stillDown("focus alone opened the keyboard on a BBS field")
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BUTTON_A)
        ui.waitUntil(5_000) { keyboardUp() }
        // Back closes it and the D-pad moves on through the page, the next field included, with no keyboard.
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !keyboardUp() }
        repeat(3) {
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            stillDown("moving on with the D-pad opened the keyboard")
        }
        press(text(BbsR.string.bbs_back))
        ui.waitUntil(5_000) { !keyboardUp() }
        // The Library's search: reached by the D-pad (no keyboard), then a touch opens it.
        press(text(R.string.library))
        ui.waitUntil(10_000) { ui.onAllNodes(androidx.compose.ui.test.hasContentDescription("search")).fetchSemanticsNodes().isNotEmpty() }
        val search = ui.onAllNodes(androidx.compose.ui.test.hasContentDescription("search")).onFirst()
        // Focus put on the search's box directly, as focus can land there when Goldenage opens.
        val box = checkNotNull(search.fetchSemanticsNode().parent).id
        ui.onNode(androidx.compose.ui.test.SemanticsMatcher("the search's box") { it.id == box })
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        ui.waitUntil(5_000) { boxFocused(search) }
        stillDown("focus alone opened the keyboard on the Library's search")
        // Moving on one step (Tab / next), which can walk into the text itself: still no keyboard.
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB)
        stillDown("stepping on from the search opened the keyboard")
    }

    /**
     * Calling a BBS from the page (baseline 79; INV-290, INV-291): typed number, waiting, let in, the welcome, chat sent,
     * Hang up, the BBS remembered by name, and Forget. The call book uses the test's real isolated storage.
     *
     * From the owner's three-device test (IMPLEMENTATION-BASELINE-92): the call is held by its foreground service while it
     * lasts and not a moment after (INV-317); a caller ringing a full BBS is warned about before the SYSOP chooses, on the
     * prompt and on the BBS home (INV-318); and the keyboard's own action key sends a line (INV-319).
     */
    @Test fun aBbsIsCalledFromThePageRememberedAndForgotten() {
        allowNotifications()
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                val mike = SoftwareIdentity()
                AndroidBbs.callFactory = { c ->
                    com.goldenageretro.bbs.BbsDialer(mike, listOf(relay.uri), "Mike", AndroidBbs.book(c), System::currentTimeMillis,
                        { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast)
                }
                turnedOn()
                AndroidBbs.setLimit(context, 1)
                val bbs = checkNotNull(BbsService.current)
                press(text(BbsR.string.bbs_connect))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(bbs.number.replace("-", ""))
                press(text(BbsR.string.bbs_dial))
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_waiting)) }
                bbs.approve(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey), com.goldenageretro.bbs.TrustStore.Length.HOUR); promptCleared()
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_connected)) }
                // The welcome may draw one poll after Connected on a slow device (seen once on the Odin, 2026-09-29).
                ui.waitUntil(5_000) { present("Welcome to my BBS.") }
                assertTrue("the call is held in the foreground while it lasts", com.goldenageretro.bbs.android.BbsCallService.running)
                // Ann rings while Mike fills the one place: the warning comes before the choice, on the prompt and the home.
                val (ann, _) = dialling(relay, "Ann")
                ann.use {
                    ui.waitUntil(15_000) { present("Ann") && present(text(BbsR.string.bbs_incoming_full, 1)) }
                    press(text(BbsR.string.bbs_not_now))
                    press(text(R.string.library)); press(text(R.string.bbs_tab))
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_incoming)) && present("Ann") && present(text(BbsR.string.bbs_incoming_full, 1)) }
                    press(text(BbsR.string.bbs_decline))
                    waitUntil(15_000, "Ann declined") { bbs.sysop { desk, _ -> desk.waiting().isEmpty() } }
                }
                press(text(BbsR.string.bbs_connect))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_call_connected)) }
                // The keyboard's own action key sends, as a full-screen landscape keyboard hides the Send button (INV-319).
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("hello from the page")
                ui.onAllNodes(hasSetTextAction()).onFirst().performImeAction()
                ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).onFirst().fetchSemanticsNode().config
                    .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { androidx.compose.ui.text.AnnotatedString("") }.text.isEmpty() }
                waitUntil(30_000, "the keyboard's line at the BBS") { bbs.sysop { _, host -> host.chatLog().any { it.text == "hello from the page" } } }
                // The BBS takes one line a second from each friend (BbsHost.RATE_MS): the next line waits past it.
                Thread.sleep(com.goldenageretro.bbs.BbsHost.RATE_MS + 200)
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("and from the button")
                press(text(BbsR.string.bbs_send))
                try {
                    waitUntil(30_000, "the lines at the BBS") {
                        bbs.sysop { _, host -> host.chatLog().map { it.text }.containsAll(listOf("hello from the page", "and from the button")) }
                    }
                } catch (e: IllegalStateException) {
                    throw AssertionError("the line did not reach the BBS; the call now: ${AndroidBbs.call?.view}", e)
                }
                press(text(BbsR.string.bbs_hang_up))
                try {
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
                    val shown = ui.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
                        .flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { it.text }
                    throw AssertionError("after Hang up: call=${AndroidBbs.call?.view} screen=$shown", e)
                }
                waitUntil(5_000, "the call's foreground service ended with the call") { !com.goldenageretro.bbs.android.BbsCallService.running }
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_recent, 1)) && present("GoldenAge Retro BBS") }
                press(text(BbsR.string.bbs_forget))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_recent, 0)) }
            } finally {
                AndroidBbs.hangUp()
                AndroidBbs.callFactory = null
                // The list is one per process: emptied so the next test starts from none, then the real one put back.
                AndroidBbs.book(context).all().forEach { AndroidBbs.book(context).forget(it.number) }
            }
        }
    }

    /** Baseline 80: the SYSOP's chat both ways with a connected friend, and the Green screen look kept across off and on. */
    @Test fun theSysopChatsBothWaysAndTheGreenScreenLookIsKept() {
        allowNotifications()
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            val bbs = checkNotNull(BbsService.current)
            val mike = SoftwareIdentity()
            val book = com.goldenageretro.bbs.PhoneBook.open(com.goldenageretro.bbs.BbsStateStore(File(context.cacheDir, "bbs-chat-test-book")
                .apply { deleteRecursively() }, syncFolder = {}), System::currentTimeMillis)
            com.goldenageretro.bbs.BbsDialer(mike, listOf(relay.uri), "Mike", book, System::currentTimeMillis,
                { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast).use { call ->
                call.dial(bbs.number)
                waitUntil(30_000, "Mike waiting") { call.view.status == com.goldenageretro.bbs.BbsDialer.Status.WAITING }
                bbs.approve(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey), com.goldenageretro.bbs.TrustStore.Length.HOUR); promptCleared()
                waitUntil(30_000, "Mike connected") { call.view.status == com.goldenageretro.bbs.BbsDialer.Status.CONNECTED }
                ui.waitUntil(15_000) { !present(text(BbsR.string.bbs_incoming)) }
                press(text(BbsR.string.bbs_chat))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_send)) }
                call.chat("hi SYSOP")
                ui.waitUntil(15_000) { present("Mike: hi SYSOP") }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("hello Mike")
                press(text(BbsR.string.bbs_send))
                waitUntil(15_000, "the SYSOP's line at Mike") { call.view.chat.any { it.text == "hello Mike" } }
            }
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_manage))
            press(text(BbsR.string.bbs_settings_appearance))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_look)) }
            press(text(BbsR.string.bbs_look_green))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_look_now_green)) }
            // The page is drawn in the theme's green: the text's brightest pixels are green, not white.
            ui.waitForIdle()
            val shot = ui.onAllNodesWithText(text(BbsR.string.bbs_look_now_green)).onFirst().captureToImage().asAndroidBitmap()
            val bright = (0 until shot.width).flatMap { x -> (0 until shot.height).map { y -> shot.getPixel(x, y) } }
                .filter { android.graphics.Color.green(it) > 150 }
            assertTrue("drawn green: text pixels found", bright.isNotEmpty())
            assertTrue("drawn green, not white", bright.all { android.graphics.Color.red(it) < 150 && android.graphics.Color.blue(it) < 170 })
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_back))
            press(text(BbsR.string.bbs_turn_off))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_off)) }
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            assertTrue("kept across off and on", AndroidBbs.view(context).green)
            press(text(BbsR.string.bbs_manage))
            press(text(BbsR.string.bbs_settings_appearance))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_look_now_green)) }
            press(text(BbsR.string.bbs_look_1990s))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_look_now_1990s)) }
        }
    }

    /** A 440 Hz tone standing in for the microphone: no test ever opens a real microphone. */
    private class Tone(private val ms: Int) : com.goldenageretro.bbs.android.PcmSource {
        @Volatile var closed = false
        private var sent = 0
        override fun read(into: ShortArray): Int {
            val total = com.goldenageretro.bbs.android.RATE * ms / 1000
            if (closed || sent >= total) return -1
            val n = minOf(into.size, total - sent)
            for (i in 0 until n) into[i] = (kotlin.math.sin(2 * Math.PI * 440 * (sent + i) / com.goldenageretro.bbs.android.RATE) * 8_000).toInt().toShort()
            sent += n
            Thread.sleep(n * 1000L / com.goldenageretro.bbs.android.RATE)
            return n
        }
        override fun close() { closed = true }
    }

    /** INV-295 at the recorder: Stop ends a recording at once and closes its source. */
    @Test fun stopEndsARecordingAtOnce() {
        val long = Tone(30_000)
        val recorder = com.goldenageretro.bbs.android.VoiceRecorder(context.cacheDir)
        var result: com.goldenageretro.bbs.android.VoiceRecorder.Result? = null
        val worker = Thread { result = recorder.record(long) }.apply { start() }
        Thread.sleep(1_500)
        val stopped = System.currentTimeMillis()
        recorder.stop()
        worker.join(10_000)
        assertFalse("the recording ended", worker.isAlive)
        assertTrue("its source closed", long.closed)
        assertTrue("at once: ${System.currentTimeMillis() - stopped} ms", System.currentTimeMillis() - stopped < 3_000)
        assertTrue("what was recorded is kept: $result", result is com.goldenageretro.bbs.android.VoiceRecorder.Result.Recorded)
    }

    /**
     * Voice mail on the page (baseline 81; INV-212, INV-294, INV-295): a greeting recorded (from a tone), voice mail turned
     * on only with it, the greeting played, a caller's message listed, played and deleted; leaving the page mid-recording
     * stops it; audio the check refuses is never played. Saved BBS state uses the test's real isolated storage.
     */
    @Test fun voiceMailRecordsAGreetingTurnsOnAndPlaysAndDeletesAMessage() {
        allowNotifications()
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                AndroidBbs.pcmForTesting = { Tone(2_000) }
                turnedOn()
                press(text(BbsR.string.bbs_voice))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_no_greeting)) }
                assertTrue("no Turn on without a greeting", present(text(BbsR.string.bbs_voice_needs_greeting)))
                assertEquals("no Turn on button on the page without a greeting", 0,
                    ui.onAllNodesWithText(text(BbsR.string.bbs_turn_on)).filter(hasClickAction()).fetchSemanticsNodes().size)
                press(text(BbsR.string.bbs_record))
                ui.waitUntil(20_000) { present(text(BbsR.string.bbs_greeting_saved)) }
                // The save note precedes the parent's asynchronous read of its next greeting snapshot.
                ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_no_greeting)) }
                assertTrue("about two seconds", present(text(BbsR.string.bbs_greeting_length, 0, 2)) || present(text(BbsR.string.bbs_greeting_length, 0, 1)))
                press(text(BbsR.string.bbs_turn_on))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_voice_on)) }
                press(text(BbsR.string.bbs_play))
                ui.waitForIdle()
                assertTrue("the greeting plays", !present(text(BbsR.string.bbs_cannot_play)))
                // A caller's message, as the desk keeps one (the caller's own recording screen comes next).
                val audio = (com.goldenageretro.bbs.android.VoiceRecorder(context.cacheDir).record(Tone(1_500))
                    as com.goldenageretro.bbs.android.VoiceRecorder.Result.Recorded).audio
                val bbs = checkNotNull(BbsService.current)
                bbs.sysop { _, _ -> bbs.state.voice.leave(ByteArray(32) { 3 }, "Sarah", "555-010-2020", audio) }
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_messages, 1)) && present("Sarah") }
                ui.onAllNodesWithText(text(BbsR.string.bbs_play)).filter(hasClickAction()).fetchSemanticsNodes().size.let { assertEquals(2, it) }
                ui.onAllNodesWithText(text(BbsR.string.bbs_delete)).filter(hasClickAction()).fetchSemanticsNodes().size.let { assertEquals(2, it) }
                // The message's Delete is the second.
                ui.onAllNodesWithText(text(BbsR.string.bbs_delete)).filter(hasClickAction())[1].apply { runCatching { performScrollTo() } }.performClick()
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_messages, 0)) }
                // Leaving the page mid-recording stops it and closes the source (INV-295).
                val long = Tone(30_000)
                AndroidBbs.pcmForTesting = { long }
                press(text(BbsR.string.bbs_record))
                ui.waitUntil(5_000) { present("seconds left") }
                press(text(BbsR.string.bbs_back))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_voice)) && !present(text(BbsR.string.bbs_record)) && !present("seconds left") }
                waitUntil(5_000, "the recording stopped when the page was left") { long.closed }
                // Audio the check refuses never reaches the platform player (INV-294): a real message with bytes after its
                // end, which the platform would still play, is refused by Goldenage's check first.
                val player = com.goldenageretro.bbs.android.VoicePlayer(context.cacheDir)
                assertTrue("the message itself plays", player.play(audio))
                player.stop()
                assertFalse("with bytes after its end it is refused", player.play(audio + ByteArray(16) { 1 }))
                assertEquals("handed to the platform only once", 1, player.started)
                assertFalse("nothing left in the cache", File(context.cacheDir, "voice-play.ogg").exists())
            } finally {
                AndroidBbs.pcmForTesting = null
                BbsService.turnOff(context)
                waitUntil(10_000, "off") { BbsService.current == null }
            }
        }
    }

    /**
     * Baseline 548 (INV-161, INV-212, INV-295): a greeting being recorded when Goldenage leaves the screen stops at once,
     * its source closed, and nothing of it is kept: the greeting already kept stays exactly as it was, no recording file is
     * left, and on return the page says what happened. Before, the recorder ran on unseen to its 30 seconds (Android hands a
     * hidden app silence) and the result replaced the greeting.
     */
    @Test fun aGreetingBeingRecordedStopsAndKeepsNothingWhenGoldenageLeavesTheScreen() {
        allowNotifications()
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                turnedOn()
                val bbs = checkNotNull(BbsService.current)
                val kept = (com.goldenageretro.bbs.android.VoiceRecorder(context.cacheDir).record(Tone(1_000))
                    as com.goldenageretro.bbs.android.VoiceRecorder.Result.Recorded).audio
                bbs.sysop { _, _ -> bbs.state.voice.setGreeting(kept) }
                press(text(BbsR.string.bbs_voice))
                ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_no_greeting)) && present(text(BbsR.string.bbs_record)) }
                val long = Tone(30_000)
                AndroidBbs.pcmForTesting = { long }
                press(text(BbsR.string.bbs_record))
                ui.waitUntil(5_000) { present("seconds left") }
                // Goldenage leaves the screen (Home, another app, the screen off): the activity is stopped.
                ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                waitUntil(5_000, "the recording stopped when Goldenage left the screen") { long.closed }
                waitUntil(5_000, "no recording file left") {
                    !File(context.cacheDir, com.goldenageretro.bbs.android.VoiceLeftovers.RECORDING).exists()
                }
                ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_recording_hidden)) }
                assertFalse("not recording on return", present("seconds left"))
                assertTrue("the greeting already kept is unchanged",
                    kept.contentEquals(bbs.sysop { _, _ -> bbs.state.voice.greeting }))
            } finally {
                AndroidBbs.pcmForTesting = null
                if (ui.activityRule.scenario.state != Lifecycle.State.RESUMED) ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            }
        }
    }

    /**
     * Baseline 548 (BBS-CONNECTION-CONTRACT.md §6; INV-144): a friend the SYSOP kicks is told so on the page, in the words for
     * that reason, not the plain "The call has ended."; and the time-up words begin with the contract's own.
     */
    @Test fun aKickedCallerIsToldWhyOnThePage() {
        allowNotifications()
        assertTrue("the contract's wording", text(BbsR.string.bbs_call_time_up).startsWith("Your time on this BBS is up"))
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                val mike = SoftwareIdentity()
                AndroidBbs.callFactory = { c ->
                    com.goldenageretro.bbs.BbsDialer(mike, listOf(relay.uri), "Mike", AndroidBbs.book(c), System::currentTimeMillis,
                        { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast)
                }
                turnedOn()
                val bbs = checkNotNull(BbsService.current)
                val fingerprint = com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey)
                press(text(BbsR.string.bbs_connect))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(bbs.number.replace("-", ""))
                press(text(BbsR.string.bbs_dial))
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_waiting)) }
                bbs.approve(fingerprint, com.goldenageretro.bbs.TrustStore.Length.HOUR); promptCleared()
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_connected)) }
                bbs.kick(fingerprint)
                ui.waitUntil(15_000) { present(text(BbsR.string.bbs_call_kicked)) }
                assertFalse("not the plain ended line", present(text(BbsR.string.bbs_call_ended)))
                assertEquals(com.goldenageretro.bbs.BbsDialer.Ending.KICKED, AndroidBbs.call?.view?.ending)
            } finally {
                AndroidBbs.hangUp()
                AndroidBbs.callFactory = null
                // The list is one per process: emptied so the next test starts from none, then the real one put back.
                AndroidBbs.book(context).all().forEach { AndroidBbs.book(context).forget(it.number) }
            }
        }
    }

    /** Baseline 82 (INV-212, INV-294, INV-295): a waiting caller plays the SYSOP's greeting and leaves a message from the page. */
    @Test fun aWaitingCallerHearsTheGreetingAndLeavesAMessage() {
        allowNotifications()
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                val mike = SoftwareIdentity()
                AndroidBbs.callFactory = { c ->
                    com.goldenageretro.bbs.BbsDialer(mike, listOf(relay.uri), "Mike", AndroidBbs.book(c), System::currentTimeMillis,
                        { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast)
                }
                turnedOn()
                val bbs = checkNotNull(BbsService.current)
                val greeting = (com.goldenageretro.bbs.android.VoiceRecorder(context.cacheDir).record(Tone(1_000))
                    as com.goldenageretro.bbs.android.VoiceRecorder.Result.Recorded).audio
                bbs.sysop { _, _ -> bbs.state.voice.setGreeting(greeting); bbs.state.voice.turnOn() }
                press(text(BbsR.string.bbs_connect))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(bbs.number.replace("-", ""))
                press(text(BbsR.string.bbs_dial))
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_waiting)) }
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_greeting_waiting)) }
                // This device is also the BBS being called: its prompt comes up over the call (INV-316); put off first.
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_not_now)) }
                press(text(BbsR.string.bbs_not_now))
                press(text(BbsR.string.bbs_play))
                ui.waitForIdle()
                assertFalse("the greeting plays", present(text(BbsR.string.bbs_cannot_play)))
                AndroidBbs.pcmForTesting = { Tone(1_500) }
                press(text(BbsR.string.bbs_leave_message))
                ui.waitUntil(40_000) { present(text(BbsR.string.bbs_message_kept)) }
                assertEquals("Mike", bbs.sysop { _, _ -> bbs.state.voice.messages().single().name })
            } finally {
                AndroidBbs.pcmForTesting = null
                AndroidBbs.hangUp()
                AndroidBbs.callFactory = null
                // The list is one per process: emptied so the next test starts from none, then the real one put back.
                AndroidBbs.book(context).all().forEach { AndroidBbs.book(context).forget(it.number) }
            }
        }
    }

    /**
     * The in-game notice (baseline 83; INV-146, INV-286, INV-296, both amended in baseline 653): while a game is in front, one
     * silent call notice per caller per five minutes, with Let in for 1 hour and Decline, gone after six seconds, tap to open
     * the BBS page; nothing while Goldenage is in front.
     */
    @Test fun aCallerWhileAGameIsInFrontGetsOneSilentNoticeThatOpensTheBbs() {
        allowNotifications()
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun notices() = manager.activeNotifications.filter { it.notification.channelId == com.goldenageretro.bbs.android.BbsNotices.CHANNEL }
        // Created fresh, so its sound settings are this build's (Android never changes an existing channel's sound).
        manager.deleteNotificationChannel(com.goldenageretro.bbs.android.BbsNotices.CHANNEL)
        // A leftover tap intent with only the old launch flag, as an earlier build left one: the notice must not reuse it.
        android.app.PendingIntent.getActivity(context, 0, context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                turnedOn()
                val channel = manager.getNotificationChannel(com.goldenageretro.bbs.android.BbsNotices.CHANNEL)
                assertEquals("silent", null, channel.sound)
                assertFalse("no buzz", channel.shouldVibrate())
                // Goldenage in front: the page shows the caller, nothing is posted.
                val (sarah, _) = dialling(relay, "Sarah")
                sarah.use { Thread.sleep(3_000); assertTrue("nothing while Goldenage is in front", notices().isEmpty()) }
                // A game in front.
                com.goldenageretro.bbs.android.AndroidBbs.inFront = false
                val (mike, mikeKey) = dialling(relay, "Mike")
                mike.use {
                    waitUntil(10_000, "the notice") { notices().any { it.notification.extras.getString(android.app.Notification.EXTRA_TITLE) == "BBS call: Mike" } }
                    val notice = notices().single()
                    assertEquals("Let in for 1 hour and Decline, nothing longer",
                        listOf(context.getString(BbsR.string.bbs_notice_let_in), context.getString(BbsR.string.bbs_decline)),
                        notice.notification.actions.map { it.title.toString() })
                    assertEquals("kept only while he can be waiting", com.goldenageretro.bbs.CallNoticeRule.KEPT_MS, notice.notification.timeoutAfter)
                    val posted = notice.postTime
                    // He rings again: no second notice within five minutes.
                    val number = checkNotNull(BbsService.current).number
                    mike.dial(number)
                    Thread.sleep(4_000)
                    assertTrue("not posted again", notices().all { it.postTime == posted })
                    // Tap it from another page: the BBS page opens.
                    com.goldenageretro.bbs.android.AndroidBbs.inFront = true
                    press(text(R.string.library))
                    ui.waitUntil(10_000) { !present(text(BbsR.string.bbs_state_on)) }
                    notice.notification.contentIntent.send()
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_incoming)) || present(text(BbsR.string.bbs_state_on)) }
                    assertTrue("mike's key named", mikeKey.publicKey.isNotEmpty())
                }
            } finally {
                com.goldenageretro.bbs.android.AndroidBbs.inFront = true
                notices().forEach { manager.cancel(it.id) }
            }
        }
    }

    /**
     * INV-286 as amended (baseline 653): a call notice's Let in for 1 hour lets that caller in, and its Decline declines the
     * other; each notice is the caller's own. Doug: "user can accept from notification of from the BBS page".
     */
    @Test fun aCallNoticeLetsInForAnHourOrDeclines() {
        allowNotifications()
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun notice(title: String) = manager.activeNotifications.firstOrNull {
            it.notification.channelId == com.goldenageretro.bbs.android.BbsNotices.CHANNEL &&
                it.notification.extras.getString(android.app.Notification.EXTRA_TITLE) == title
        }
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                turnedOn()
                com.goldenageretro.bbs.android.AndroidBbs.inFront = false
                val (mike, _) = dialling(relay, "Mike")
                val (ann, _) = dialling(relay, "Ann")
                mike.use { ann.use {
                    waitUntil(10_000, "Mike's notice") { notice("BBS call: Mike") != null }
                    waitUntil(10_000, "Ann's notice") { notice("BBS call: Ann") != null }
                    checkNotNull(notice("BBS call: Mike")).notification.actions[0].actionIntent.send()
                    waitUntil(15_000, "Mike let in") { mike.call?.state == BbsCall.State.APPROVED }
                    checkNotNull(notice("BBS call: Ann")).notification.actions[1].actionIntent.send()
                    waitUntil(15_000, "Ann declined") { ann.call?.state == BbsCall.State.DECLINED }
                    assertTrue("Mike's notice gone once answered", notice("BBS call: Mike") == null)
                } }
            } finally {
                com.goldenageretro.bbs.android.AndroidBbs.inFront = true
                manager.activeNotifications.filter { it.notification.channelId == com.goldenageretro.bbs.android.BbsNotices.CHANNEL }
                    .forEach { manager.cancel(it.id) }
            }
        }
    }

    /** INV-146, INV-213: the notices' channel as this build defines it is silent and does not vibrate. */
    @Test fun theNoticeChannelIsSilent() {
        val channel = com.goldenageretro.bbs.android.BbsNotices.channel(context)
        assertEquals(null, channel.sound)
        assertFalse(channel.shouldVibrate())
        assertEquals(android.app.NotificationManager.IMPORTANCE_HIGH, channel.importance)
    }

    /** INV-296: a caller who leaves and comes back within five minutes gets no second notice; after five minutes, one. */
    @Test fun aNoticeIsPostedAtMostOncePerCallerPerFiveMinutes() {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        fun notices() = manager.activeNotifications.filter { it.notification.channelId == com.goldenageretro.bbs.android.BbsNotices.CHANNEL }
        allowNotifications()
        var now = 1_000_000L
        val notices = com.goldenageretro.bbs.android.BbsNotices(context) { now }
        val key = "ab".repeat(32)
        try {
            com.goldenageretro.bbs.android.AndroidBbs.inFront = false
            notices.observe(mapOf(key to "Mike"), emptyMap())
            waitUntil(5_000, "the first notice") { notices().size == 1 }
            // He stops waiting: his call notice is withdrawn (baseline 655, INV-296 as amended).
            notices.observe(emptyMap(), emptyMap())
            waitUntil(5_000, "the notice withdrawn when he stops waiting") { notices().isEmpty() }
            now += 60_000
            notices.observe(mapOf(key to "Mike"), emptyMap())
            Thread.sleep(1_500)
            assertTrue("not posted again within five minutes", notices().isEmpty())
            notices.observe(emptyMap(), emptyMap())
            now += com.goldenageretro.bbs.android.BbsNotices.QUIET_MS
            notices.observe(mapOf(key to "Mike"), emptyMap())
            waitUntil(5_000, "again after five minutes") { notices().size == 1 }
        } finally {
            com.goldenageretro.bbs.android.AndroidBbs.inFront = true
            notices().forEach { manager.cancel(it.id) }
        }
    }

    /**
     * Message boards (baseline 86; INV-145, INV-211): the SYSOP makes an open and a private board; a friend sees only the
     * open one and posts there; the SYSOP sees the post, deletes it, and lets the friend into the private board.
     */
    @Test fun boardsAreMadeReadPostedAndLookedAfterFromThePage() {
        allowNotifications()
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                val mike = SoftwareIdentity()
                AndroidBbs.callFactory = { c ->
                    com.goldenageretro.bbs.BbsDialer(mike, listOf(relay.uri), "Mike", AndroidBbs.book(c), System::currentTimeMillis,
                        { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast)
                }
                turnedOn()
                val bbs = checkNotNull(BbsService.current)
                bbs.approve(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey), com.goldenageretro.bbs.TrustStore.Length.HOUR); promptCleared()
                press(text(BbsR.string.bbs_boards))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_new_board)) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Game Talk")
                press(text(BbsR.string.bbs_new_board))
                ui.waitUntil(10_000) { present("Game Talk · ") }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Saves Club")
                press(text(BbsR.string.bbs_new_private_board))
                ui.waitUntil(10_000) { present("Saves Club · ${text(BbsR.string.bbs_board_private)}") }
                press(text(BbsR.string.bbs_back))
                // The friend calls, walks in, and sees only the open board.
                press(text(BbsR.string.bbs_connect))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement(bbs.number.replace("-", ""))
                press(text(BbsR.string.bbs_dial))
                ui.waitUntil(40_000) { present(text(BbsR.string.bbs_call_connected)) }
                ui.onAllNodesWithText(text(BbsR.string.bbs_boards)).filter(hasClickAction()).onFirst().performClick()
                ui.waitUntil(15_000) { present("Game Talk") }
                assertFalse("a private board is invisible to a friend not on it", present("Saves Club"))
                press("Game Talk")
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_no_posts)) }
                ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("first post")
                press(text(BbsR.string.bbs_post))
                runCatching { ui.waitUntil(15_000) { present("Mike: first post") } }.onFailure {
                    val shown = ui.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
                        .flatMap { n -> n.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { t -> t.text }
                    val edit = ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
                        .map { n -> n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text }
                    throw AssertionError("post not shown; screen $shown; fields $edit; call ${AndroidBbs.call?.view}", it)
                }
                press(text(BbsR.string.bbs_back))
                runCatching { ui.waitUntil(10_000) { present(text(BbsR.string.bbs_hang_up)) } }
                val shown = ui.onAllNodes(androidx.compose.ui.test.hasText("", substring = true)).fetchSemanticsNodes()
                    .flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.map { it.text }
                check(present(text(BbsR.string.bbs_hang_up))) { "after Back from a board: $shown" }
                press(text(BbsR.string.bbs_hang_up))
                ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
                press(text(BbsR.string.bbs_back))
                // The SYSOP sees the post, deletes it, and lets Mike into the private board.
                press(text(BbsR.string.bbs_boards))
                ui.waitUntil(10_000) { present("Mike: first post") }
                ui.onAllNodesWithText(text(BbsR.string.bbs_delete)).filter(hasClickAction()).onFirst().apply { runCatching { performScrollTo() } }.performClick()
                ui.waitUntil(10_000) { !present("Mike: first post") }
                // Mike was let in by the service directly, so his device is listed by its number (INV-298 names come from the page).
                ui.onAllNodes(hasText("+ ", substring = true)).filter(hasClickAction()).onFirst().apply { runCatching { performScrollTo() } }
                    .assertIsDisplayed().performClick()
                ui.waitUntil(10_000) { present("✓ ") }
                val key = com.goldenageretro.peer.relay.NostrEvent.hex(com.goldenageretro.peer.PeerIdentity.fingerprintOf(mike.publicKey))
                assertTrue("Mike is on the private board", bbs.sysop { _, host -> host.boards.all().single { it.name == "Saves Club" }.members.contains(key) })
            } finally {
                AndroidBbs.hangUp()
                AndroidBbs.callFactory = null
                AndroidBbs.book(context).all().forEach { AndroidBbs.book(context).forget(it.number) }
            }
        }
    }

    /** INV-283: the name typed on Manage my BBS is saved without a Save button and is what callers see. */
    @Test fun manageSavesTheNameAsItIsTyped() {
        try {
            openBbs()
            press(text(BbsR.string.bbs_manage))
            press(text(BbsR.string.bbs_settings_identity))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_name_label)) }
            assertEquals("unnamed, a caller is known by the device's model, never the shared default",
                android.os.Build.MODEL.trim(), AndroidBbs.callerName(context))
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Night Owl BBS")
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_saved)) }
            assertEquals("Night Owl BBS", AndroidBbs.name(context))
            assertEquals("named, by that name", "Night Owl BBS", AndroidBbs.callerName(context))
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("")
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_not_saved)) }
            assertEquals("an empty name is refused and the saved one kept", "Night Owl BBS", AndroidBbs.name(context))
        } finally {
            AndroidBbs.hangUp()
        }
    }

    /** INV-91: latest saved text outranks a parent view that has not observed its completion. */
    @Test fun manageUsesASavedReservationBeforeItsParentViewAcknowledgesIt() {
        openBbs()
        assertEquals(null, BbsService.current)
        // Position the new scrolling task list before freezing time; scrolling itself requires UI frames.
        ui.onAllNodesWithText(text(BbsR.string.bbs_manage)).filter(hasClickAction()).onFirst().performScrollTo()
        val automatic = ui.mainClock.autoAdvance
        ui.mainClock.autoAdvance = false
        fun io(block: () -> Unit) = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { block() }
        }
        val before = "Snapshot A Fixture"
        val latest = "Snapshot B Fixture"
        val welcome = "Welcome from the snapshot fixture"
        val editedWelcome = "Welcome after the name was saved"
        val nameLabel = text(BbsR.string.bbs_name_label)
        val welcomeLabel = text(BbsR.string.bbs_welcome_label)
        fun nameField(value: String) = ui.onAllNodes(
            hasSetTextAction() and hasContentDescription(nameLabel) and hasText(value))
        try {
            // Establish a newly observed parent snapshot, not an assumed timer phase.
            assertFalse("fresh fixture sentinel differs from initial title", present(before))
            io { assertTrue(AndroidBbs.rename(context, before, welcome)) }
            ui.mainClock.advanceTimeBy(1_000)
            ui.waitUntil(10_000) {
                ui.mainClock.advanceTimeByFrame()
                present(before)
            }
            ui.waitForIdle()
            // Home renders view.name directly. Observing new sentinel A means its IO
            // read has returned and the loop entered its next 1-second delay. Stop
            // advancing time while backend B is saved.
            io {
                val edit = checkNotNull(AndroidBbs.editName(latest, welcome))
                AndroidBbs.readyNameEdit(edit)
                AndroidBbs.retryPendingWrite()
                assertEquals(latest, AndroidBbs.name(context))
                assertEquals(AndroidBbs.NameEditWrite.SAVED,
                    AndroidBbs.nameEditForUi()?.write)
            }
            assertTrue("parent still shows its actual stale snapshot", present(before))
            assertFalse("backend completion did not refresh parent View", present(latest))
            val openedAt = ui.mainClock.currentTime
            ui.onAllNodesWithText(text(BbsR.string.bbs_manage)).filter(hasClickAction())
                .onFirst().assertIsDisplayed().performClick()
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.onAllNodesWithText(text(BbsR.string.bbs_settings_identity)).filter(hasClickAction())
                .onFirst().performClick()
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.waitForIdle()
            assertTrue("opening did not advance the one-second polling delay",
                ui.mainClock.currentTime - openedAt < 1_000L)
            assertEquals("saved newer name survives a stale parent snapshot", 1,
                nameField(latest).fetchSemanticsNodes().size)

            // Only welcome is touched. The paired backend write must preserve B.
            ui.onAllNodes(hasSetTextAction() and hasContentDescription(welcomeLabel))
                .onFirst().performTextReplacement(editedWelcome)
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.mainClock.advanceTimeBy(650)
            ui.waitForIdle()
            io {
                AndroidBbs.retryPendingWrite()
                val saved = AndroidBbs.view(context)
                assertEquals(latest, saved.name)
                assertEquals(editedWelcome, saved.welcome)
                assertEquals(AndroidBbs.NameEditWrite.SAVED, saved.nameEdit?.write)
            }
            // Acknowledged SAVED intent cannot override a later unrelated durable rename.
            ui.onAllNodesWithText(text(BbsR.string.bbs_back)).filter(hasClickAction())
                .onFirst().performClick()
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.onAllNodesWithText(text(BbsR.string.bbs_back)).filter(hasClickAction()).onFirst().performClick()
            ui.mainClock.advanceTimeBy(1_000)
            ui.waitUntil(10_000) { ui.mainClock.advanceTimeByFrame(); present(latest) }
            ui.mainClock.autoAdvance = automatic
            ui.onAllNodesWithText(text(BbsR.string.bbs_manage)).filter(hasClickAction()).onFirst().performScrollTo()
            ui.mainClock.autoAdvance = false
            val later = "Snapshot C Fixture"
            io { assertTrue(AndroidBbs.rename(context, later, editedWelcome)) }
            ui.mainClock.advanceTimeBy(1_000)
            ui.waitUntil(10_000) { ui.mainClock.advanceTimeByFrame(); present(later) }
            ui.onAllNodesWithText(text(BbsR.string.bbs_manage)).filter(hasClickAction())
                .onFirst().assertIsDisplayed().performClick()
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.onAllNodesWithText(text(BbsR.string.bbs_settings_identity)).filter(hasClickAction()).onFirst()
                .performClick()
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.waitForIdle()
            assertEquals("acknowledged reservation preserves a later unrelated rename", 1,
                nameField(later).fetchSemanticsNodes().size)
        } finally {
            try {
                // Never leave a test-owned failed assertion with an undrained draft.
                io {
                    AndroidBbs.nameEditForUi()?.let { AndroidBbs.readyNameEdit(it.edit) }
                    AndroidBbs.retryPendingWrite()
                }
            } finally { ui.mainClock.autoAdvance = automatic }
        }
    }

    /** INV-89/90: Back cannot discard a valid name still inside Manage's typing-pause delay. */
    @Test fun manageKeepsAPendingNameWhenBackClosesBeforeTheTypingPause() {
        openBbs()
        assertEquals("offline fixture: no running BBS", null, BbsService.current)
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_identity))
        val nameLabel = text(BbsR.string.bbs_name_label)
        ui.waitUntil(10_000) { present(nameLabel) }
        val previous = AndroidBbs.name(context)
        val requested = "Early Back Fixture"
        assertFalse("the fixture name must actually change", previous == requested)
        val automatic = ui.mainClock.autoAdvance
        ui.mainClock.autoAdvance = false
        try {
            // LaunchedEffect's delay uses this clock, so slow host input cannot accidentally wait out 600 ms.
            val editedAt = ui.mainClock.currentTime
            ui.onAllNodes(hasSetTextAction() and hasContentDescription(nameLabel)).onFirst()
                .performTextReplacement(requested)
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.waitForIdle()
            assertTrue("the edited draft reached its pending-save effect", present(text(BbsR.string.bbs_saving)))
            assertEquals("the pending name has not reached durable storage yet", previous, AndroidBbs.name(context))

            press(text(BbsR.string.bbs_back))
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            press(text(BbsR.string.bbs_back))
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.waitForIdle()
            assertTrue("Manage closed before its 600 ms typing pause", ui.mainClock.currentTime - editedAt < 600L)
            assertTrue("Back removed the actual Manage field",
                ui.onAllNodes(hasSetTextAction() and hasContentDescription(nameLabel)).fetchSemanticsNodes().isEmpty())
            assertTrue("Back returned to the offline BBS page", present(text(BbsR.string.bbs_state_off)))

            ui.mainClock.advanceTimeBy(1_200)
            ui.waitForIdle()
            // Allow the real IO writer to finish; wall time never advances the cancelled composition's clock.
            val deadline = System.nanoTime() + 10_000_000_000L
            while (AndroidBbs.name(context) != requested && System.nanoTime() < deadline) Thread.sleep(25)
            assertEquals("Back must keep the latest pending BBS name", requested, AndroidBbs.name(context))
            assertEquals("saving the name must not start the BBS", null, BbsService.current)
            // Timing promises above are complete. Re-enable frames before scrolling Home to reopen the task.
            ui.mainClock.autoAdvance = automatic
            press(text(BbsR.string.bbs_manage))
            press(text(BbsR.string.bbs_settings_identity))
            repeat(3) { ui.mainClock.advanceTimeByFrame() }
            ui.waitForIdle()
            assertEquals("reopening Manage shows the retained name", 1,
                ui.onAllNodes(hasSetTextAction() and hasContentDescription(nameLabel) and hasText(requested))
                    .fetchSemanticsNodes().size)
        } finally {
            ui.mainClock.autoAdvance = automatic
        }
    }

    /**
     * IMP-25.08, Closure316 (INV-140, INV-276, INV-296): under actual POST_NOTIFICATIONS denial on API 33+, the BBS is
     * off at start, explicit Turn on from the page succeeds and remains on with notifications still denied, and explicit Turn off
     * succeeds. Never grants/mutates permissions.
     */
    @Test fun theBbsTurnsOnAndOffFromThePageWhenNotificationPermissionIsDenied() {
        assertTrue("prerequisite: API 33+", android.os.Build.VERSION.SDK_INT >= 33)
        assertEquals("prerequisite: notification permission denied by Root",
            android.content.pm.PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
        TestRelay().use { relay ->
            useRelay(relay)
            openBbs()
            Thread.sleep(3_000)
            ui.waitForIdle()
            assertEquals("nothing turned it on", null, BbsService.current)
            assertTrue("off at start", present(text(BbsR.string.bbs_state_off)))
            assertTrue(present(text(BbsR.string.bbs_off_note)))
            press(text(BbsR.string.bbs_turn_on))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
            assertTrue(BbsService.current?.isOn == true)
            assertEquals("permission remains denied while on",
                android.content.pm.PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
            press(text(BbsR.string.bbs_turn_off))
            ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_off)) }
            assertEquals(null, BbsService.current)
            assertEquals("permission remains denied after turning off",
                android.content.pm.PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    /**
     * IMP-25.08, Closure316 (INV-146, INV-286, INV-296): under actual POST_NOTIFICATIONS denial on API 33+, a synthetic
     * notice attempt while not in front (simulated via inFront; explicitly not real gameplay) posts nothing, throws no
     * exception, causes no extra MainActivity or task or foreground takeover, and leaves permission denial unchanged.
     */
    @Test fun aNoticeAttemptUnderDeniedPermissionPostsNothingAndStealsNoForeground() {
        assertTrue("prerequisite: API 33+", android.os.Build.VERSION.SDK_INT >= 33)
        assertEquals("prerequisite: notification permission denied by Root",
            android.content.pm.PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        val activities = context.getSystemService(android.app.ActivityManager::class.java)
        assertEquals("prerequisite: MainActivity RESUMED before notice", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
        var windowFocusBefore = false
        ui.activityRule.scenario.onActivity { windowFocusBefore = it.hasWindowFocus() }
        assertTrue("prerequisite: MainActivity has window focus before notice", windowFocusBefore)
        var before: MainActivity? = null
        ui.activityRule.scenario.onActivity { before = it }
        val original = checkNotNull(before)
        val taskBefore = original.taskId
        val tasksBefore = activities.appTasks.map {
            checkNotNull(it.taskInfo) { "prerequisite: an app task disappeared or its info is unreadable before the notice" }.taskId
        }.toSet()
        assertTrue("the activity's task is one of the app's tasks", taskBefore in tasksBefore)

        val key = "316" + java.util.UUID.randomUUID().toString().replace("-", "")
        val id = com.goldenageretro.bbs.android.BbsNotices.NOTICE_BASE + (key.hashCode() and 0xFFFF)
        val wasInFront = AndroidBbs.inFront
        try {
            // Simulated not-in-front only; this is a notice/transport fixture, not real gameplay or render qualification.
            AndroidBbs.inFront = false
            val notices = com.goldenageretro.bbs.android.BbsNotices(context)
            notices.observe(mapOf(key to "Synthetic Denied Notice"), emptyMap())
            Thread.sleep(1_500)
            ui.waitForIdle()

            assertTrue("no notice posted for test fixture under denied permission", manager.activeNotifications.none {
                it.id == id && it.packageName == context.packageName
            })

            assertEquals("MainActivity remains RESUMED after notice", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
            var windowFocusAfter = false
            ui.activityRule.scenario.onActivity { windowFocusAfter = it.hasWindowFocus() }
            assertTrue("MainActivity retains window focus after notice", windowFocusAfter)

            var after: MainActivity? = null
            ui.activityRule.scenario.onActivity { after = it }
            assertTrue("the same MainActivity object", original === after)
            assertEquals("the same task", taskBefore, checkNotNull(after).taskId)
            assertEquals("no extra task created", tasksBefore, activities.appTasks.map {
                checkNotNull(it.taskInfo) { "an app task disappeared or its info is unreadable after the notice" }.taskId
            }.toSet())

            var mains = emptyList<android.app.Activity>()
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val registry = ActivityLifecycleMonitorRegistry.getInstance()
                mains = Stage.values().filter { it != Stage.DESTROYED }.flatMap { registry.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct()
            }
            assertEquals("exactly the single original MainActivity remains", listOf<android.app.Activity>(original), mains)

            assertEquals("denial unchanged",
                android.content.pm.PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
        } finally {
            AndroidBbs.inFront = wasInFront
            manager.cancel(id)
        }
    }

    /**
     * Closure334 (IMPLEMENTATION-BASELINE-334, 303; INV-146, INV-286, INV-296): what Root explicitly authorized for one
     * real-game method on one device. Every value comes from instrumentation arguments; any missing or different value
     * refuses before the BBS, a caller or a game is touched. Nothing here names a game, file, title, profile or route.
     */
    private class RealGameAuthority(val gameId: String, val platform: String, val routeId: String, val version: String,
        val words: String)

    private fun realGameAuthority(method: String): RealGameAuthority {
        val args = InstrumentationRegistry.getArguments()
        fun arg(name: String): String? = args.getString(name)
        fun required(name: String): String = checkNotNull(arg(name)?.takeIf { it.isNotBlank() }) {
            "prerequisite refused: Root argument $name is missing (default refusal)"
        }
        assertEquals("prerequisite refused: no explicit Root real-game authority (default refusal)",
            "authorized", arg("closure334RealGame"))
        assertEquals("prerequisite refused: Root did not select this method", method, arg("closure334Method"))
        assertEquals("prerequisite refused: Root authorized a different device", android.os.Build.FINGERPRINT,
            arg("closure334DeviceFingerprint"))
        val gameId = required("closure334GameId")
        assertEquals("prerequisite refused: the game id is not a canonical UUID", gameId,
            runCatching { java.util.UUID.fromString(gameId).toString() }.getOrNull())
        val platform = required("closure334Platform")
        assertEquals("prerequisite refused: the platform is not canonical", platform,
            com.goldenageretro.persistence.SearchLibrary.canonicalSystem(platform))
        return RealGameAuthority(gameId, platform, required("closure334Route"), required("closure334Version"),
            required("closure334Words"))
    }

    /** One real game sent by the normal Play press, in front of a naturally stopped Goldenage. */
    private class RealGame(val packageName: String, val launchId: Any, val resumed: ResumedRecord, val pids: String,
        val original: MainActivity, val task: Int, val appTasks: Set<Int>, val dir: File, val record: String)

    /** One resumed activity record as `dumpsys activity activities` lists it: package, activity and task. */
    private data class ResumedRecord(val packageName: String, val activity: String, val task: Int)

    /**
     * C3: the resumed-report keys this parser accepts (API 30 `mResumedActivity: `, API 33 `ResumedActivity: ` and
     * `topResumedActivity=`), and one whole record in either supported layout: task inside the braces (API 30,
     * `ActivityRecord{h u0 pkg/act t45}`) or after the component's closing brace (actual Flip 2 API 33,
     * `ActivityRecord{h u0 pkg/act} t2647}`). Anything else on a resumed line is refused, never skipped.
     */
    private val resumedKey = Regex("""(?:mResumedActivity: |ResumedActivity: |topResumedActivity=)(.*)""")
    private val resumedRecord = Regex("""ActivityRecord\{[0-9a-f]+ u\d+ ([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)/""" +
        """(\.?[A-Za-z_][A-Za-z0-9_$]*(?:\.[A-Za-z_][A-Za-z0-9_$]*)*)(?: t([1-9][0-9]{0,9})\}|\} t([1-9][0-9]{0,9})\})""")
    private val packageShape = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+""")

    /** A bounded read of a platform shell report, kept as text; never a device setting change. */
    private fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use {
        it.readBytes().toString(Charsets.UTF_8)
    }

    /**
     * Every resumed record the activity manager reports now (one per resumed display on a dual-screen device), with
     * duplicates (top and per-display lines naming the same record) merged. An explicit `null` value names none. Any
     * line mentioning ResumedActivity whose key, record, component or task is not exactly a supported form fails closed
     * with IllegalStateException, even when another line is valid, so a malformed record never hides behind a clean one.
     */
    private fun resumedRecords(dump: String): Set<ResumedRecord> = dump.lineSequence()
        .map { it.trim() }
        .filter { "ResumedActivity" in it }
        .mapNotNull { line ->
            val value = checkNotNull(resumedKey.matchEntire(line)) { "unknown resumed-activity report line: $line" }.groupValues[1].trim()
            if (value == "null") null else {
                val match = checkNotNull(resumedRecord.matchEntire(value)) { "malformed resumed-activity record: $line" }
                val task = match.groupValues[3].ifEmpty { match.groupValues[4] }.toIntOrNull()
                ResumedRecord(match.groupValues[1], match.groupValues[2], checkNotNull(task) { "unreadable resumed task: $line" })
            }
        }
        .toSet()

    /** Exact Android process-table identities, including an emulator's package-qualified game process. */
    private fun pidsOf(packageName: String): String {
        check(packageShape.matches(packageName)) { "not a package name: $packageName" }
        val lines = shell("ps -A -o PID,NAME").lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        check(lines.firstOrNull()?.split(Regex("\\s+")) == listOf("PID", "NAME")) { "unknown process-table header" }
        // Kernel process names can legitimately contain spaces; only our exact package-qualified names match below.
        val process = Regex("""(\d+)\s+(.+)""")
        val qualified = Regex("""${Regex.escape(packageName)}(?::[A-Za-z0-9_.]+)?""")
        val pids = lines.drop(1).map { checkNotNull(process.matchEntire(it)) { "malformed process-table row" } }
            .filter { qualified.matches(it.groupValues[2]) }.map { it.groupValues[1].toInt() }.sorted()
        assertTrue("prerequisite: $packageName has a readable package-qualified running process", pids.isNotEmpty())
        return pids.joinToString(" ")
    }

    private fun mainState(): Lifecycle.State? {
        var state: Lifecycle.State? = null
        ui.activityRule.scenario.onActivity { state = it.lifecycle.currentState }
        return state
    }

    private fun foregroundPackage(): String? = try {
        InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow?.packageName?.toString()
    } catch (_: IllegalStateException) { null }

    private fun appTaskIds(): Set<Int> = context.getSystemService(android.app.ActivityManager::class.java).appTasks.map {
        checkNotNull(it.taskInfo) { "an app task disappeared or its info is unreadable" }.taskId
    }.toSet()

    private fun liveMainActivities(): List<android.app.Activity> {
        var mains = emptyList<android.app.Activity>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val registry = ActivityLifecycleMonitorRegistry.getInstance()
            mains = Stage.values().filter { it != Stage.DESTROYED }.flatMap { registry.getActivitiesInStage(it) }
                .filterIsInstance<MainActivity>().distinct()
        }
        return mains
    }

    private fun captureScreen(dir: File, name: String) {
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()) { "takeScreenshot returned null" }
        try {
            File(dir, name).outputStream().use { out ->
                assertTrue("PNG compression/write success", bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The notice prerequisites Root owns: notifications already allowed and a silent BBS notice channel if one exists.
     * Nothing is granted, and the device's channel is never deleted or recreated here.
     */
    private fun noticePrerequisites(manager: android.app.NotificationManager) {
        if (android.os.Build.VERSION.SDK_INT >= 33) assertEquals("prerequisite: Root has already allowed notifications",
            android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
        assertTrue("prerequisite: notifications are enabled for Goldenage", manager.areNotificationsEnabled())
        manager.getNotificationChannel(com.goldenageretro.bbs.android.BbsNotices.CHANNEL)?.let { existing ->
            assertEquals("prerequisite: the existing notice channel is silent (never deleted here)", null, existing.sound)
            assertFalse("prerequisite: the existing notice channel does not vibrate (never deleted here)", existing.shouldVibrate())
        }
        assertTrue("prerequisite: no BBS notice is already showing", bbsNotices(manager).isEmpty())
    }

    private fun bbsNotices(manager: android.app.NotificationManager) = manager.activeNotifications.filter {
        it.packageName == context.packageName && it.notification.channelId == com.goldenageretro.bbs.android.BbsNotices.CHANNEL
    }

    private fun titled(manager: android.app.NotificationManager, title: String) = bbsNotices(manager).filter {
        it.notification.extras.getString(android.app.Notification.EXTRA_TITLE) == title
    }

    /**
     * C2: bounded, read-only evidence around the Play press, kept in the owned [dir] even on failure, so Root can tell a
     * no-op press, a truthful refusal (its on-screen message), a Play with sheet, a transport failure or an emulator
     * prompt apart. Lifecycle, window focus, touch mode, the foreground package, the latest launch record's fields, the
     * Play control's identity, at most 120 visible labels, resumed-activity and focus lines, and one screenshot. Never
     * a database, ROM bytes, intents' data or unrelated system state. Each part fails alone; none replaces a failure.
     */
    private fun playEvidence(dir: File, moment: String, launches: com.goldenageretro.persistence.GameLaunches,
        play: androidx.compose.ui.test.SemanticsMatcher) {
        val lines = mutableListOf("moment=$moment uptime=${android.os.SystemClock.uptimeMillis()} wall=${System.currentTimeMillis()}")
        fun part(name: String, read: () -> Any?) {
            lines += "$name=" + runCatching { read().toString() }.getOrElse { "UNREADABLE ${it.javaClass.simpleName}" }.take(400)
        }
        part("lifecycle") { mainState() }
        part("windowFocus") { var focus = false; ui.activityRule.scenario.onActivity { focus = it.hasWindowFocus() }; focus }
        part("touchMode") { var touch = false; ui.activityRule.scenario.onActivity { touch = it.window.decorView.isInTouchMode }; touch }
        part("inFront") { AndroidBbs.inFront }
        part("windowOrigins") {
            val screen = IntArray(2); val window = IntArray(2)
            ui.runOnUiThread {
                ui.activity.window.decorView.getLocationOnScreen(screen)
                ui.activity.window.decorView.getLocationInWindow(window)
            }
            "screen=${screen.toList()} window=${window.toList()}"
        }
        part("foreground") { foregroundPackage() }
        part("mainActivities") { liveMainActivities().size }
        part("latestLaunch") {
            kotlinx.coroutines.runBlocking { launches.latest() }?.let {
                "launchId=${it.launchId} state=${it.state} game=${it.gameId} platform=${it.platformId} route=${it.route} " +
                    "package=${it.emulatorPackage} version=${it.emulatorVersion}"
            }
        }
        part("playControls") {
            ui.onAllNodes(play).fetchSemanticsNodes().joinToString(" | ") {
                "id=${it.id} bounds=${it.boundsInWindow} click=${it.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)} " +
                    "description=${it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }}"
            }
        }
        part("visibleLabels") {
            ui.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any node") { true }).fetchSemanticsNodes().asSequence()
                .flatMap { node ->
                    node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } +
                        node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() }
                }
                .filter { it.isNotBlank() }.distinct().take(120).joinToString(" | ") { it.take(120) }
        }
        lines += runCatching {
            shell("dumpsys activity activities").lineSequence().filter { "ResumedActivity" in it }.take(8).map { "activity: ${it.trim()}" }.toList()
        }.getOrElse { listOf("activity: UNREADABLE ${it.javaClass.simpleName}") }
        lines += runCatching {
            shell("dumpsys window").lineSequence().filter { "mCurrentFocus" in it || "mFocusedApp" in it }.take(8).map { "window: ${it.trim()}" }.toList()
        }.getOrElse { listOf("window: UNREADABLE ${it.javaClass.simpleName}") }
        runCatching { File(dir, "$moment.txt").writeText(lines.joinToString("\n") + "\n") }
        runCatching { captureScreen(dir, "$moment.png") }.onFailure { runCatching { File(dir, "$moment-screen.txt").writeText("screenshot: ${it.javaClass.simpleName}\n") } }
    }

    /**
     * Sends the authorized game through the normal Library Play press, every readiness gate first (the same path as
     * LibraryFilterGameReturnTest): the exact single result, its current or only route, its readable source. Then proves
     * the emulator's own activity is resumed and focused and Goldenage stopped by Android, not by the test. Dispatch, a
     * PID or a screenshot is transport evidence only; Root reviews the captured pixels, and frame pacing is not measured.
     */
    private fun realGameInFront(authority: RealGameAuthority): RealGame {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val chrome = LibraryChromeHarness(ui)
        val route = checkNotNull(com.goldenageretro.launcher.launch.EmulatorRoutes.forSystem(authority.platform)
            .firstOrNull { it.id == authority.routeId }) { "prerequisite: route ${authority.routeId} is current for ${authority.platform}" }
        assertTrue("prerequisite: the route names a plain package", packageShape.matches(route.packageName))
        assertEquals("prerequisite: the installed emulator is the authorized version", authority.version,
            context.packageManager.getPackageInfo(route.packageName, 0).versionName)
        assertTrue("prerequisite: the route's entry point is enabled/exported for this user",
            com.goldenageretro.launcher.launch.EmulatorAvailability(context).entryPoint(route))

        val read = kotlinx.coroutines.runBlocking { com.goldenageretro.persistence.SearchLibrary.read(context) }
        assertTrue("prerequisite: current library read is Ready", read is com.goldenageretro.persistence.SearchLibraryRead.Ready)
        val matching = (read as com.goldenageretro.persistence.SearchLibraryRead.Ready).games.filter {
            it.title.contains(authority.words, ignoreCase = true) && !it.hidden &&
                com.goldenageretro.persistence.SearchLibrary.canonicalSystem(it.platformId) == authority.platform
        }
        assertEquals("prerequisite: the authorized words find exactly one visible game", 1, matching.size)
        val game = matching.single()
        assertEquals("prerequisite: that one game is the authorized game", authority.gameId, game.gameId)

        val launches = kotlinx.coroutines.runBlocking { com.goldenageretro.persistence.GameLaunches.open(context) }
        val beforeLatest = kotlinx.coroutines.runBlocking { launches.latest() }
        val beforePreferences = kotlinx.coroutines.runBlocking { launches.preferences().read(game.gameId, authority.platform) }
        val offered = kotlinx.coroutines.runBlocking { com.goldenageretro.launcher.launch.GameLauncher.open(context)
            .readOptions(com.goldenageretro.launcher.launch.LaunchTarget(game.gameId, authority.platform)) }
        assertTrue("prerequisite: exact current launch options are readable",
            offered is com.goldenageretro.launcher.launch.OptionsOutcome.Ready)
        val choices = (offered as com.goldenageretro.launcher.launch.OptionsOutcome.Ready).choices
        val automatic = when (choices.reason) {
            com.goldenageretro.launcher.launch.RouteChoiceReason.Current -> choices.options.single { it.current }
            com.goldenageretro.launcher.launch.RouteChoiceReason.SingleEmulator -> checkNotNull(choices.automaticDefault)
            else -> error("prerequisite: this test cannot change a durable emulator choice or bypass a chooser")
        }
        assertEquals("prerequisite: normal Play selects the authorized route", authority.routeId, automatic.routeId)
        val source = kotlinx.coroutines.runBlocking { launches.source(game.gameId) }
        val ready = source as? com.goldenageretro.persistence.LaunchSource.Ready
        assertTrue("prerequisite: launch source is Ready", ready != null)
        val readySource = checkNotNull(ready)
        val document = android.provider.DocumentsContract.buildDocumentUriUsingTree(
            android.net.Uri.parse(readySource.treeUri), readySource.documentId)
        assertTrue("prerequisite: the game's document is readable",
            context.contentResolver.openFileDescriptor(document, "r")?.use { true } == true)

        var original: MainActivity? = null
        ui.activityRule.scenario.onActivity { original = it }
        val before = checkNotNull(original)
        val task = before.taskId
        val tasks = appTaskIds()
        assertTrue("the activity's task is one of the app's tasks", task in tasks)

        // The Library's own controls, as a person uses them: the platform, the words, then the game's Play.
        val libraryTab = hasText(context.getString(R.string.library)) and hasClickAction()
        chrome.await("actual Library navigation is ready") { ui.onAllNodes(libraryTab).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(libraryTab).onFirst().performClick()
        chrome.await("actual Library search field is ready") {
            ui.onAllNodes(hasContentDescription(LibraryChromeHarness.FIELD), useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        val platformName = com.goldenageretro.persistence.SearchLibrary.systemName(authority.platform)
        val platformRow = hasText(platformName) and hasClickAction()
        val all = hasText(context.getString(R.string.browser_all_platforms)) and hasClickAction()
        if (ui.onAllNodes(all).fetchSemanticsNodes().isEmpty()) {
            // A wide sidebar can retain its scroll position, with All above the viewport.
            // Only an actual pull-down identifies the compact layout; missing lazy content does not.
            if (chrome.dropdowns() == 1) chrome.pressPlatform()
            else {
                val grid = androidx.compose.ui.test.hasTestTag(BROWSER_GRID)
                val sidebar = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
                    androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex) and
                    grid.not() and hasAnyAncestor(grid).not()
                assertEquals("one actual wide platform list", 1, ui.onAllNodes(sidebar).fetchSemanticsNodes().size)
                ui.onNode(sidebar).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex) { it(0) }
                chrome.await("wide sidebar's All row is now composed") { ui.onAllNodes(all).fetchSemanticsNodes().size == 1 }
            }
        }
        val holder = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex) and
            hasAnyDescendant(all)
        chrome.await("platform list holds the All row") {
            try { ui.onAllNodes(holder).fetchSemanticsNodes().isNotEmpty() } catch (e: IllegalStateException) { false }
        }
        val list = chrome.byId(ui.onAllNodes(holder).fetchSemanticsNodes().first().id)
        val listedPlatform = platformRow and hasAnyAncestor(list)
        ui.onNode(list).performScrollToNode(listedPlatform)
        ui.waitForIdle()
        chrome.await("selectable platform row") {
            try { ui.onAllNodes(listedPlatform).fetchSemanticsNodes().size == 1 } catch (e: IllegalStateException) { false }
        }
        val platformNode = ui.onAllNodes(listedPlatform).fetchSemanticsNodes().single()
        chrome.press({ platformNode }, "the authorized platform row")
        chrome.typeWords(authority.words)

        val art = kotlinx.coroutines.runBlocking { com.goldenageretro.launcher.art.GameArt.shared(context).cardOrEmpty(game.gameId, 1) }
        val label = com.goldenageretro.launcher.GameTitles.release(game.title, art.media?.title)
        val description = when {
            !label.qualifiers.isNullOrBlank() && label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_full, label.title, label.qualifiers, label.sourceLabel)
            !label.qualifiers.isNullOrBlank() ->
                context.getString(R.string.release282_selection_qualifiers, label.title, label.qualifiers)
            label.sourceLabel.isNotBlank() && label.sourceLabel != label.title ->
                context.getString(R.string.release282_selection_source, label.title, label.sourceLabel)
            else -> label.title
        }
        val gameRow = hasContentDescription(context.getString(R.string.card_play_game,
            context.getString(R.string.release282_selection_numbered, 1L, description)))
        if (chrome.keyboardUp()) {
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            chrome.await("keyboard has closed without leaving Library") { !chrome.keyboardUp() && chrome.resumed() }
        }
        val one = java.text.NumberFormat.getIntegerInstance(context.resources.configuration.locales[0]).format(1)
        val readyGames = hasText(context.resources.getQuantityString(R.plurals.browser_found, 1, one))
        chrome.await("actual displayed game query has completed with one result") {
            ui.onAllNodes(readyGames).fetchSemanticsNodes().size == 1 &&
                ui.onAllNodes(hasText(context.getString(R.string.browser_searching))).fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithTag(BROWSER_GRID).performScrollToNode(gameRow)
        chrome.await("the authorized game's Play is shown") {
            try { ui.onAllNodes(gameRow).fetchSemanticsNodes().size == 1 } catch (e: IllegalStateException) { false }
        }
        val playNode = ui.onAllNodes(gameRow).fetchSemanticsNodes().single()
        // C2: the owned evidence folder exists before Play is attempted, and is kept on failure too (never a fixed path).
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "closure334-").toFile()
        android.util.Log.i("GoldenageQualification", "Private closure334 capture: ${dir.name}")
        // The actual visible current Play control: on screen, clickable, and pressed by one real finger touch through
        // Android's input pipeline. LibraryBrowser.play()
        // returns silently when its window lacks focus or its rendered authority is no longer live; a semantic click
        // reaches the handler without waiting for either, so a no-op press left no trace (C2, Flip 2).
        val visiblePlay = ui.onNode(chrome.byId(playNode.id))
        visiblePlay.assertIsDisplayed()
        assertTrue("prerequisite: the Play control has a click action",
            playNode.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick))
        playEvidence(dir, "pre_play", launches, gameRow)
        try {
            visiblePlay.performTouchInput { down(center); advanceEventTime(120); up() }
            // Android dispatch is not gameplay: the emulator's own window must hold focus and Goldenage must be stopped.
            // Pump the Compose clock while waiting: the real Play coroutine belongs to that dispatcher.
            // Sleeping the instrumentation thread alone can strand its continuation after journal preparation.
            chrome.await("the emulator owns the focused window and Goldenage is stopped by Android", 30_000) {
                foregroundPackage() == route.packageName && mainState() == Lifecycle.State.CREATED
            }
        } catch (failure: Throwable) {
            runCatching { playEvidence(dir, "post_play_failure", launches, gameRow) }.onFailure { failure.addSuppressed(it) }
            throw failure
        }
        playEvidence(dir, "post_play", launches, gameRow)
        assertFalse("Goldenage's own onStop marked it not in front", AndroidBbs.inFront)
        chrome.await("the launch recorded as dispatched", 10_000) {
            val now = kotlinx.coroutines.runBlocking { launches.latest() }
            now != null && now.launchId != beforeLatest?.launchId && now.state == com.goldenageretro.persistence.LaunchState.Dispatched
        }
        val launched = checkNotNull(kotlinx.coroutines.runBlocking { launches.latest() })
        assertEquals("launch record game", game.gameId, launched.gameId)
        assertEquals("launch record emulator package", route.packageName, launched.emulatorPackage)
        assertEquals("launch record emulator version", authority.version, launched.emulatorVersion)
        assertEquals("launch record route", authority.routeId, launched.route)
        assertEquals("no durable emulator preference mutation", beforePreferences,
            kotlinx.coroutines.runBlocking { launches.preferences().read(game.gameId, authority.platform) })

        val dump = shell("dumpsys activity activities")
        // C2: only the resumed-record lines are kept, never other apps' intents, data paths or unrelated system state.
        File(dir, "activities_in_game.txt").writeText(dump.lineSequence().filter { "ResumedActivity" in it }.joinToString("\n"))
        val resumed = resumedRecords(dump)
        val emulator = resumed.filter { it.packageName == route.packageName }
        assertEquals("exactly one resumed emulator activity record: $resumed", 1, emulator.size)
        assertTrue("no Goldenage activity is resumed: $resumed", resumed.none { it.packageName == context.packageName })
        val pids = pidsOf(route.packageName)
        // Capture actual loaded content, not just an accepted intent or startup window. Root reviews
        // the sequence before giving game qualification credit; elapsed time is never a render oracle.
        repeat(30) { second ->
            android.os.SystemClock.sleep(1_000)
            assertEquals("authorized emulator keeps foreground while content loads", route.packageName, foregroundPackage())
            assertEquals("Goldenage stays stopped while content loads", Lifecycle.State.CREATED, mainState())
            assertEquals("same emulator process while content loads", pids, pidsOf(route.packageName))
            if ((second + 1) % 5 == 0) captureScreen(dir, "game_${second + 1}s.png")
        }
        captureScreen(dir, "game_before_caller.png")
        val record = "${android.os.Build.MANUFACTURER}/${android.os.Build.MODEL}/${android.os.Build.HARDWARE}; " +
            "Android ${android.os.Build.VERSION.RELEASE}/API ${android.os.Build.VERSION.SDK_INT}; ${android.os.Build.FINGERPRINT}\n" +
            "source=$readySource\nlaunch=$launched\nresumed=${emulator.single()}\npids=$pids\n"
        return RealGame(route.packageName, launched.launchId, emulator.single(), pids, before, task, tasks, dir, record)
    }

    /** The game still holds the focused window, its same resumed record and process; Goldenage stays stopped. */
    private fun gameStillInFront(game: RealGame, moment: String) {
        assertEquals("the emulator keeps the focused window $moment", game.packageName, foregroundPackage())
        assertEquals("Goldenage stays stopped $moment", Lifecycle.State.CREATED, mainState())
        assertFalse("Goldenage is not in front $moment", AndroidBbs.inFront)
        val dump = shell("dumpsys activity activities")
        val resumed = resumedRecords(dump)
        assertTrue("the same emulator activity and task stay resumed $moment: $resumed", game.resumed in resumed)
        assertTrue("no Goldenage activity is resumed $moment: $resumed", resumed.none { it.packageName == context.packageName })
        assertEquals("the same emulator process $moment", game.pids, pidsOf(game.packageName))
    }

    /**
     * The one notice titled [title] over the game: silent channel, no buttons, a tap intent, and no foreground taken
     * over a few seconds of observation. Returns it for the tap.
     */
    private fun silentNoticeOverTheGame(manager: android.app.NotificationManager, game: RealGame, title: String):
        android.service.notification.StatusBarNotification {
        waitUntil(15_000, "the notice '$title'") { titled(manager, title).isNotEmpty() }
        val notice = titled(manager, title).single()
        val channel = checkNotNull(manager.getNotificationChannel(com.goldenageretro.bbs.android.BbsNotices.CHANNEL))
        assertEquals("silent", null, channel.sound)
        assertFalse("no buzz", channel.shouldVibrate())
        assertTrue("no buttons: nobody is let in from a notice", notice.notification.actions.isNullOrEmpty())
        assertTrue("a tap opens Goldenage", notice.notification.contentIntent != null)
        assertEquals("one BBS notice", 1, bbsNotices(manager).size)
        repeat(5) { second ->
            Thread.sleep(1_000)
            gameStillInFront(game, "${second + 1} s after the notice")
        }
        captureScreen(game.dir, "game_with_notice.png")
        return notice
    }

    /**
     * Taps the notice in Android's own shade, as a person does; Goldenage comes back as the same activity in the same
     * task, on its BBS page, and the game's process and task are still there behind it.
     */
    private fun tapNoticeBackToTheBbs(game: RealGame, title: String) {
        val chrome = LibraryChromeHarness(ui)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val priorInfo = automation.serviceInfo
        val priorFlags = priorInfo.flags
        priorInfo.flags = priorFlags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        automation.serviceInfo = priorInfo
        try {
        val notificationDescription = context.packageManager.getApplicationLabel(context.applicationInfo).toString() +
            " notification: " + title
        fun shown(): android.view.accessibility.AccessibilityNodeInfo? {
            val pending = java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            (listOfNotNull(automation.rootInActiveWindow) + automation.windows.mapNotNull { it.root })
                .filter { it.packageName?.toString() == "com.android.systemui" && it.refresh() }.forEach { pending.add(it) }
            var visited = 0
            while (pending.isNotEmpty()) {
                check(++visited <= 1_000) { "notification accessibility tree exceeds the reviewed bound" }
                val node = pending.removeFirst()
                // Search the refreshed hierarchy itself; grouped notifications need not expose searchable TextViews.
                // Match the complete expected title or app-label/notification/title description, never a substring.
                if (node.isVisibleToUser && (node.text?.toString() == title ||
                        node.contentDescription?.toString() == notificationDescription)) return node
                repeat(node.childCount) { index -> node.getChild(index)?.let { pending.add(it) } }
            }
            return null
        }
        assertTrue("the shade opens", automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
        try {
            chrome.await("the notice in the shade", 10_000) { shown() != null }
        } catch (failure: Throwable) {
            File(game.dir, "shade_failure.txt").writeText("flags=${automation.serviceInfo.flags}\n" +
                "active=${automation.rootInActiveWindow?.packageName}\n" +
                automation.windows.joinToString("\n") { "window=${it.id} type=${it.type} active=${it.isActive} focused=${it.isFocused} root=${it.root?.packageName}" } +
                "\nmatching=" + (listOfNotNull(automation.rootInActiveWindow) + automation.windows.mapNotNull { it.root })
                    .flatMap { it.findAccessibilityNodeInfosByText(title) }.take(12).joinToString("\n") {
                        "text=${it.text} description=${it.contentDescription} id=${it.viewIdResourceName} clickable=${it.isClickable} visible=${it.isVisibleToUser}"
                    })
            throw failure
        }
        var priorBounds: android.graphics.Rect? = null
        var stableSince = 0L
        chrome.await("the exact notice stops moving in the shade", 10_000) {
            val current = shown()
            val currentBounds = android.graphics.Rect()
            current?.getBoundsInScreen(currentBounds)
            val now = android.os.SystemClock.uptimeMillis()
            if (current == null || currentBounds.isEmpty || priorBounds != currentBounds) {
                priorBounds = if (current == null) null else android.graphics.Rect(currentBounds)
                stableSince = now
                false
            } else now - stableSince >= 500
        }
        val target = checkNotNull(shown()) { "the exact notice disappeared before its touch" }
        val bounds = android.graphics.Rect()
        target.getBoundsInScreen(bounds)
        assertEquals("the refreshed exact notice still has its settled bounds", priorBounds, bounds)
        captureScreen(game.dir, "shade_before_touch.png")
        val ancestry = mutableListOf<String>()
        var ancestor: android.view.accessibility.AccessibilityNodeInfo? = target
        repeat(12) {
            ancestor?.let { node ->
                val rect = android.graphics.Rect()
                node.getBoundsInScreen(rect)
                ancestry.add("class=${node.className} text=${node.text} description=${node.contentDescription} " +
                    "id=${node.viewIdResourceName} clickable=${node.isClickable} bounds=$rect")
                ancestor = node.parent
            }
        }
        File(game.dir, "notice_ancestry.txt").writeText(ancestry.joinToString("\n"))
        val screen = checkNotNull(automation.takeScreenshot()) { "the shade's dimensions are unreadable" }
        val width = screen.width; val height = screen.height
        screen.recycle()
        assertTrue("the exact notice has a nonempty wholly on-screen touch target", !bounds.isEmpty &&
            bounds.left >= 0 && bounds.top >= 0 && bounds.right <= width && bounds.bottom <= height)
        assertEquals("the notification shade still owns foreground before the touch", "com.android.systemui", foregroundPackage())
        File(game.dir, "notice_touch.txt").writeText("title=$title\ndescription=${target.contentDescription}\nbounds=$bounds\nscreen=${width}x$height\n")
        val downAt = android.os.SystemClock.uptimeMillis()
        fun touch(action: Int, at: Long) {
            val event = android.view.MotionEvent.obtain(downAt, at, action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue("Android accepted the real notice touch", automation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        touch(android.view.MotionEvent.ACTION_DOWN, downAt)
        android.os.SystemClock.sleep(100)
        touch(android.view.MotionEvent.ACTION_UP, android.os.SystemClock.uptimeMillis())
        chrome.await("Goldenage back in front from the tap", 15_000) {
            mainState() == Lifecycle.State.RESUMED && foregroundPackage() == context.packageName
        }
        ui.waitForIdle()
        var after: MainActivity? = null
        ui.activityRule.scenario.onActivity { after = it }
        assertTrue("the same MainActivity object", game.original === after)
        assertEquals("the same task", game.task, checkNotNull(after).taskId)
        assertEquals("no extra Goldenage task", game.appTasks, appTaskIds())
        assertEquals("exactly the single original MainActivity remains", listOf<android.app.Activity>(game.original), liveMainActivities())
        assertTrue("Goldenage's own onStart marked it in front", AndroidBbs.inFront)
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_on)) || present(text(BbsR.string.bbs_incoming)) }
        assertEquals("the emulator's process was not restarted", game.pids, pidsOf(game.packageName))
        val dump = shell("dumpsys activity activities")
        File(game.dir, "activities_after_tap.txt").writeText(dump)
        val task = Regex("""ActivityRecord\{[0-9a-f]+ u\d+ ${Regex.escape(game.packageName)}/\S+ t${game.task}\b""")
        val emulatorTask = Regex("""ActivityRecord\{[0-9a-f]+ u\d+ ${Regex.escape(game.packageName)}/\S+ t${game.resumed.task}\b""")
        assertFalse("the emulator never ran in Goldenage's task", task.containsMatchIn(dump))
        assertTrue("the emulator's own task is still there", emulatorTask.containsMatchIn(dump))
        captureScreen(game.dir, "bbs_after_tap.png")
        } finally {
            val restore = automation.serviceInfo
            restore.flags = priorFlags
            automation.serviceInfo = restore
        }
    }

    private fun closeNotices(manager: android.app.NotificationManager) {
        bbsNotices(manager).forEach { manager.cancel(it.id) }
        if (android.os.Build.VERSION.SDK_INT >= 31) InstrumentationRegistry.getInstrumentation().uiAutomation
            .performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
    }

    private fun writeEvidence(game: RealGame, notice: android.service.notification.StatusBarNotification, kind: String) {
        File(game.dir, "notice_record.txt").writeText(game.record +
            "notice=$kind id=${notice.id} postTime=${notice.postTime} channel=${notice.notification.channelId}\n" +
            "Qualification=game foreground/notice/tap transport only; selected-game pixel review and frame pacing NOT_RUN\n")
        android.util.Log.i("GoldenageQualification", "Private closure334 capture: ${game.dir.name}")
    }

    /**
     * Closure334 (IMP-25.08; INV-146, INV-286, INV-296): with a Root-authorized real game in front, a loopback caller who
     * is missed gets one silent notice with no buttons, ringing again posts nothing new, the game keeps the foreground,
     * and tapping the notice in Android's shade brings back the same Goldenage activity and task on its BBS page while
     * the game's process and task remain. Never toggles AndroidBbs.inFront, grants a permission or deletes a channel.
     */
    @Test fun aMissedCallerOverARealGameGetsOneSilentNoticeAndItsTapReturnsToTheBbs() {
        val authority = realGameAuthority("missed")
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        noticePrerequisites(manager)
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                turnedOn()
                val bbs = checkNotNull(BbsService.current)
                val game = realGameInFront(authority)
                gameStillInFront(game, "before the caller")
                val (sarah, _) = dialling(relay, "Sarah")
                sarah.use {
                    val title = text(BbsR.string.bbs_notice_call, "Sarah")
                    val notice = silentNoticeOverTheGame(manager, game, title)
                    // She rings again: no second notice within five minutes.
                    sarah.dial(bbs.number)
                    Thread.sleep(4_000)
                    assertEquals("one notice", 1, bbsNotices(manager).size)
                    assertEquals("not posted again", notice.postTime, titled(manager, title).single().postTime)
                    gameStillInFront(game, "after she rang again")
                    tapNoticeBackToTheBbs(game, title)
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_incoming)) && present("Sarah") }
                    assertTrue("she is still waiting: a notice lets nobody in",
                        bbs.sysop { desk, _ -> desk.waiting().any { it.name == "Sarah" } })
                    writeEvidence(game, notice, "missed")
                }
            } finally {
                closeNotices(manager)
            }
        }
    }

    /**
     * Closure334 (IMP-25.08; INV-146, INV-286, INV-296): a friend let in for an hour before the Root-authorized real game
     * is sent joins while it is in front: one silent "joined" notice with no buttons and no missed-call notice, the game
     * keeps the foreground, and the shade tap brings back the same Goldenage activity and task on its BBS page.
     */
    @Test fun aFriendWhoJoinsOverARealGameGetsOneSilentNoticeAndItsTapReturnsToTheBbs() {
        val authority = realGameAuthority("joined")
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        noticePrerequisites(manager)
        val bookDir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "bbs-closure334-friend-book-").toFile()
        TestRelay().use { relay ->
            try {
                useRelay(relay)
                turnedOn()
                val bbs = checkNotNull(BbsService.current)
                val ann = SoftwareIdentity()
                bbs.approve(com.goldenageretro.peer.PeerIdentity.fingerprintOf(ann.publicKey), com.goldenageretro.bbs.TrustStore.Length.HOUR); promptCleared()
                val game = realGameInFront(authority)
                gameStillInFront(game, "before the friend")
                val book = com.goldenageretro.bbs.PhoneBook.open(com.goldenageretro.bbs.BbsStateStore(bookDir, syncFolder = {}), System::currentTimeMillis)
                com.goldenageretro.bbs.BbsDialer(ann, listOf(relay.uri), "Ann", book, System::currentTimeMillis,
                    { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true, poolSettings = fast).use { call ->
                    call.dial(bbs.number)
                    waitUntil(40_000, "Ann connected") { call.view.status == com.goldenageretro.bbs.BbsDialer.Status.CONNECTED }
                    val title = text(BbsR.string.bbs_notice_joined, "Ann")
                    val notice = silentNoticeOverTheGame(manager, game, title)
                    assertTrue("no missed-call notice for a friend let in beforehand",
                        titled(manager, text(BbsR.string.bbs_notice_call, "Ann")).isEmpty())
                    tapNoticeBackToTheBbs(game, title)
                    ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_on)) }
                    assertTrue("Ann is still connected", bbs.sysop { _, host -> host.connected().any { it.name == "Ann" } })
                    writeEvidence(game, notice, "joined")
                }
            } finally {
                closeNotices(manager)
                bookDir.deleteRecursively()
            }
        }
    }

    /**
     * Closure334 C3: the real-game helper's resumed-record parser itself, on fixed report text only (no emulator, BBS
     * call or game). Both supported layouts give exact package, component and task; duplicates merge; separate displays
     * stay separate; non-resumed lines are ignored; explicit null names none; and a missing or invalid task, a malformed
     * component or an unknown resumed key is refused, including beside a valid PPSSPP record.
     */
    @Test fun resumedActivityRecordsAreParsedExactlyOrRefused() {
        fun refused(what: String, dump: String) {
            val thrown = runCatching { resumedRecords(dump) }.exceptionOrNull()
            assertTrue("$what is refused, not skipped: ${thrown ?: "parsed"}", thrown is IllegalStateException)
        }
        val ppsspp = ResumedRecord("org.ppsspp.ppsspp", ".PpssppActivity", 2647)
        val main = ResumedRecord("com.goldenageretro.launcher.debug", "com.goldenageretro.launcher.MainActivity", 2646)

        // API 30 layout: the task inside the record's braces.
        assertEquals("inside-brace layout", setOf(ResumedRecord("org.ppsspp.ppsspp", ".PpssppActivity", 45)),
            resumedRecords("    mResumedActivity: ActivityRecord{1a2b3c u0 org.ppsspp.ppsspp/.PpssppActivity t45}\n"))
        // The actual Flip 2 (API 33) layout: the component's brace closes before the task; top and display lines merge.
        assertEquals("outside-brace PPSSPP, duplicates merged", setOf(ppsspp), resumedRecords(
            "  topResumedActivity=ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t2647}\n" +
                "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t2647}\n"))
        assertEquals("outside-brace Goldenage, duplicates merged", setOf(main), resumedRecords(
            "  topResumedActivity=ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug/com.goldenageretro.launcher.MainActivity} t2646}\n" +
                "    ResumedActivity: ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug/com.goldenageretro.launcher.MainActivity} t2646}\n"))
        // Two displays, each with its own resumed record: both kept.
        assertEquals("separate displays retained", setOf(ppsspp, main), resumedRecords(
            "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t2647}\n" +
                "    ResumedActivity: ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug/com.goldenageretro.launcher.MainActivity} t2646}\n"))
        // Non-resumed lines are ignored, even when they name a record.
        assertEquals("non-resumed records ignored", setOf(ppsspp), resumedRecords(
            "      * Hist  #0: ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug/com.goldenageretro.launcher.MainActivity} t2646}\n" +
                "    mLastPausedActivity: ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug/com.goldenageretro.launcher.MainActivity} t2646}\n" +
                "  mFocusedApp=ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug/com.goldenageretro.launcher.MainActivity} t2646}\n" +
                "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t2647}\n"))
        // An explicit null, or no resumed line at all, names no record.
        assertEquals("explicit null", emptySet<ResumedRecord>(),
            resumedRecords("    mResumedActivity: null\n  topResumedActivity=null\n"))
        assertEquals("no resumed line", emptySet<ResumedRecord>(), resumedRecords("  mFocusedApp=null\n"))

        refused("a missing task (inside layout)", "    mResumedActivity: ActivityRecord{1a2b3c u0 org.ppsspp.ppsspp/.PpssppActivity}\n")
        refused("a missing task (outside layout)", "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} }\n")
        refused("a zero task", "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t0}\n")
        refused("a non-numeric task", "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} tx}\n")
        refused("a task beyond Int", "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t9999999999}\n")
        refused("a component without a slash", "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp .PpssppActivity} t2647}\n")
        refused("a component without a package", "    ResumedActivity: ActivityRecord{914191b u0 /.PpssppActivity} t2647}\n")
        refused("a component without an activity", "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/} t2647}\n")
        refused("an unknown resumed key", "    mLastResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t2647}\n")
        // A clean PPSSPP line never hides a malformed second resumed line: no false clean foreground.
        refused("a valid PPSSPP record beside a malformed one",
            "    ResumedActivity: ActivityRecord{914191b u0 org.ppsspp.ppsspp/.PpssppActivity} t2647}\n" +
                "    ResumedActivity: ActivityRecord{17ea5ae u0 com.goldenageretro.launcher.debug com.goldenageretro.launcher.MainActivity} t2646}\n")
    }

    /**
     * Closure423 C11 (INV-146): a separately Root-authorized, matched native-reset performance trial.
     * Records actual present timestamps and exact phases; capture success alone is NOT performance acceptance.
     * Root compares three off controls with two missed/one joined trials per device under423's reviewed criteria.
     * No emulator configuration/save slot is edited, and none of the original transport/return helpers is changed.
     */
    @Test fun matchedNativeResetGamePresentationIsRecorded() {
        val authority = realGameAuthority("performance")
        assertEquals("only the reviewed native Mupen route has a reset procedure", "mupen64plusae.view", authority.routeId)
        val phase = InstrumentationRegistry.getArguments().getString("closure423Phase")
        assertTrue("Root selects exactly control/missed/joined", phase in listOf("control", "missed", "joined"))
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        noticePrerequisites(manager)
        val bookDir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "bbs-423-performance-book-").toFile()
        val frameScript = File.createTempFile("bbs423-frame-", ".sh", checkNotNull(context.getExternalFilesDir(null)))
        assertFalse("safe script filename", frameScript.path.any { it.isWhitespace() || it == '\'' })
        TestRelay().use { relay ->
            var missed: RelayedCaller? = null
            var joined: com.goldenageretro.bbs.BbsDialer? = null
            try {
                useRelay(relay)
                if (phase != "control") {
                    turnedOn()
                    val bbs = checkNotNull(BbsService.current)
                    if (phase == "missed") {
                        missed = RelayedCaller(listOf(relay.uri), SoftwareIdentity(), "Sarah", fast)
                        missed.lookUp(bbs.number)
                        waitUntil(15_000, "the matched trial's announcement") { missed.announcements.isNotEmpty() }
                    } else {
                        val ann = SoftwareIdentity()
                        bbs.approve(com.goldenageretro.peer.PeerIdentity.fingerprintOf(ann.publicKey),
                            com.goldenageretro.bbs.TrustStore.Length.HOUR)
                        promptCleared()
                        val book = com.goldenageretro.bbs.PhoneBook.open(
                            com.goldenageretro.bbs.BbsStateStore(bookDir, syncFolder = {}), System::currentTimeMillis)
                        joined = com.goldenageretro.bbs.BbsDialer(ann, listOf(relay.uri), "Ann", book, System::currentTimeMillis,
                            { socket -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort)) },
                            allowLoopback = true, poolSettings = fast)
                    }
                } else assertEquals("off control has no BBS service", null, BbsService.current)
                val game = realGameInFront(authority)
                val prepared = InstrumentationRegistry.getArguments().getString("closure423Scene")
                assertTrue("only the reviewed scene option is accepted", prepared == null || prepared == "prepared-player-select")
                // Root reviews the actual native game scene separately. Capture PASS never implies
                // scene/performance qualification; the original reset sequence remains available.
                val reset = if (prepared == null) resetOnlyTheRootAttractSession(game)
                    else System.nanoTime().let { it to it }
                val origin = reset.second
                val record = org.json.JSONObject().put("phase", phase).put("reset_touch_before_ns", reset.first)
                    .put("reset_touch_after_ns", origin).put("device", android.os.Build.FINGERPRINT)
                    .put("game", authority.gameId).put("route", authority.routeId).put("version", authority.version)
                    .put("boot_id", shell("cat /proc/sys/kernel/random/boot_id").trim()).put("game_record", game.record)
                    .put("status", "CAPTURED_NOT_QUALIFIED").put("scene", prepared ?: "native-reset-attract")
                var dialled = false
                var notice: android.service.notification.StatusBarNotification? = null
                var sample = 0
                var beforeCaptured = false
                var duringCaptured = false
                var afterCaptured = false
                val wanted = if (phase == "joined") text(BbsR.string.bbs_notice_joined, "Ann")
                    else text(BbsR.string.bbs_notice_call, "Sarah")
                fun observeCaller() {
                    val now = System.nanoTime()
                    val currentNotices = bbsNotices(manager)
                    if (phase == "control") {
                        assertEquals("BBS stays off in the control", null, BbsService.current)
                        assertTrue("no BBS notice in the control", currentNotices.isEmpty())
                    } else {
                        assertTrue("the measured BBS service stays on", BbsService.current?.isOn == true)
                        if (!dialled && now - origin >= 20_000_000_000L) {
                            record.put("dial_before_ns", System.nanoTime())
                            val number = checkNotNull(BbsService.current).number
                            missed?.dial(number)
                            joined?.dial(number)
                            record.put("dial_after_ns", System.nanoTime())
                            dialled = true
                        }
                        val matches = if (dialled && notice == null) currentNotices.filter {
                            it.notification.extras.getString(android.app.Notification.EXTRA_TITLE) == wanted
                        } else emptyList()
                        if (matches.isNotEmpty()) {
                            notice = matches.single()
                            val observed = System.nanoTime()
                            assertTrue("exact actual notice observed by25s", observed - origin <= 25_000_000_000L)
                            record.put("notice_observed_ns", observed)
                            record.put("notice_post_time_ms", notice.postTime).put("notice_title", wanted)
                            val channel = checkNotNull(manager.getNotificationChannel(com.goldenageretro.bbs.android.BbsNotices.CHANNEL))
                            assertEquals("silent matched notice", null, channel.sound)
                            assertFalse("no vibration", channel.shouldVibrate())
                            assertTrue("no admission actions", notice!!.notification.actions.isNullOrEmpty())
                        }
                        if (System.nanoTime() - origin >= 25_000_000_000L) assertTrue("notice present by25s", notice != null)
                    }
                }
                while (System.nanoTime() - origin < 51_000_000_000L) {
                    observeCaller()
                    val elapsed = System.nanoTime() - origin
                    gameStillInFront(game, "matched trial sample $sample")
                    val layers = shell("dumpsys SurfaceFlinger --list").lineSequence().filter { layer ->
                        (layer.startsWith("SurfaceView[${game.packageName}/") && "GameActivity](BLAST)#" in layer) ||
                            layer == "SurfaceView - ${game.packageName}/paulscode.android.mupen64plusae.game.GameActivity#0"
                    }.toList()
                    assertEquals("one exact actual game presentation layer", 1, layers.size)
                    val layer = layers.single()
                    assertFalse("safe shell argument", layer.contains("'"))
                    // UiAutomation tokenizes its command, it does not interpret shell quotes. The
                    // exact layer contains spaces on API30: use one owned script argument to sh.
                    frameScript.writeText("dumpsys SurfaceFlinger --latency '$layer'\n")
                    val a = System.nanoTime()
                    val raw = shell("sh ${frameScript.path}")
                    val b = System.nanoTime()
                    File(game.dir, "performance_${sample}.txt").writeText(raw)
                    File(game.dir, "performance_${sample}.json").writeText(org.json.JSONObject()
                        .put("layer", layer).put("before_ns", a).put("after_ns", b).toString(2))
                    if (!beforeCaptured && elapsed >= 10_000_000_000L) {
                        captureScreen(game.dir, "performance_before.png"); beforeCaptured = true
                    }
                    if (!duringCaptured && elapsed >= 23_000_000_000L && (phase == "control" || notice != null)) {
                        captureScreen(game.dir, "performance_during.png"); duringCaptured = true
                    }
                    if (!afterCaptured && elapsed >= 40_000_000_000L) {
                        captureScreen(game.dir, "performance_after.png"); afterCaptured = true
                    }
                    sample++
                    repeat(8) {
                        Thread.sleep(100)
                        observeCaller()
                    }
                }
                assertTrue("all three scene captures exist", beforeCaptured && duringCaptured && afterCaptured)
                gameStillInFront(game, "after all matched windows")
                record.put("end_ns", System.nanoTime()).put("samples", sample)
                File(game.dir, "performance_trial.json").writeText(record.toString(2))
            } finally {
                missed?.close()
                joined?.close()
                closeNotices(manager)
                bookDir.deleteRecursively()
                assertTrue("only this trial's external command file is removed", frameScript.delete())
            }
        }
    }

    /** Native Reset on Root's attract-only session, with exact installed-dialog identity and real touch. */
    private fun resetOnlyTheRootAttractSession(game: RealGame): Pair<Long, Long> {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun node(label: String): android.view.accessibility.AccessibilityNodeInfo? {
            val pending = java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let { pending.add(it) }
            var visited = 0
            while (pending.isNotEmpty()) {
                check(++visited <= 1_000) { "native reset tree exceeds reviewed bound" }
                val current = pending.removeFirst()
                if (current.packageName?.toString() == game.packageName && current.refresh() &&
                    current.isVisibleToUser && current.text?.toString() == label) return current
                repeat(current.childCount) { i -> current.getChild(i)?.let { pending.add(it) } }
            }
            return null
        }
        fun touch(current: android.view.accessibility.AccessibilityNodeInfo): Pair<Long, Long> {
            val bounds = android.graphics.Rect(); current.getBoundsInScreen(bounds)
            val picture = checkNotNull(automation.takeScreenshot())
            assertTrue("native control is fully on the actual screen", !bounds.isEmpty && bounds.left >= 0 &&
                bounds.top >= 0 && bounds.right <= picture.width && bounds.bottom <= picture.height)
            picture.recycle()
            assertEquals("only the authorized emulator owns this native control", game.packageName, foregroundPackage())
            val start = System.nanoTime()
            val down = android.os.SystemClock.uptimeMillis()
            for ((action, at) in listOf(android.view.MotionEvent.ACTION_DOWN to down, android.view.MotionEvent.ACTION_UP to down + 80)) {
                val event = android.view.MotionEvent.obtain(down, at, action, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue("native reset touch accepted", automation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            return start to System.nanoTime()
        }
        gameStillInFront(game, "before deliberate native reset")
        shell("input keyevent KEYCODE_BACK")
        var reset: android.view.accessibility.AccessibilityNodeInfo? = null
        repeat(7) {
            if (reset == null) {
                Thread.sleep(300)
                reset = node("Reset")
                if (reset == null) {
                    val picture = checkNotNull(automation.takeScreenshot())
                    val width = picture.width; val height = picture.height; picture.recycle()
                    shell("input swipe ${width / 6} ${height * 8 / 10} ${width / 6} ${height * 3 / 10} 350")
                }
            }
        }
        touch(checkNotNull(reset) { "installed native Reset unavailable; no substitute or settings change" })
        waitUntil(5_000, "exact installed Reset confirmation") {
            node("Reset game? All progress since your last save will be lost.") != null && node("OK") != null
        }
        captureScreen(game.dir, "performance_reset_confirmation.png")
        val origin = touch(checkNotNull(node("OK")))
        waitUntil(5_000, "native reset dialog dismissed") { node("OK") == null && node("Reset") == null }
        waitUntil(5_000, "native game window refocused after Reset") { foregroundPackage() == game.packageName }
        gameStillInFront(game, "after native reset")
        return origin
    }

    /**
     * INV-755: with call sounds off the hotline shows its message and says why. Found on the Thor, 2026-11-03: it said
     * "This device has no speech voice" although the device had one.
     */
    @Test fun theHotlineWithCallSoundsOffSaysSoNotThatTheDeviceHasNoVoice() {
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            press(text(BbsR.string.bbs_connect))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("800-555-0199")
            press(text(BbsR.string.bbs_dial))
            ui.waitUntil(10_000) { present(text(BbsR.string.hotline_title)) }
            ui.waitUntil(10_000) { present(text(BbsR.string.hotline_sounds_off)) }
            assertFalse("the hotline blamed the device's voice", present(text(BbsR.string.hotline_no_voice)))
            press(text(BbsR.string.bbs_call_done))
        }
    }

    /**
     * INV-757: the hotline's dial sound plays out. Found on the Thor, 2026-11-03: the Connect page's own sound loop, still
     * running under the hotline with no real call, stopped it every half second.
     */
    @Test fun theHotlinesDialSoundIsNotStoppedByTheCallPage() {
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            AndroidBbs.setSounds(context, true)
            press(text(BbsR.string.bbs_connect))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
            ui.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("800-555-0199")
            press(text(BbsR.string.bbs_dial))
            val playing = { com.goldenageretro.bbs.android.CallSounds.nowPlaying }
            ui.waitUntil(10_000) { playing() == ConnectPacing.Phase.DIALING }
            val started = System.currentTimeMillis()
            // The call page polls every 500 ms; 1.5 s of a 3.15 s dial covers three of its polls.
            ui.waitUntil(5_000) { playing() != ConnectPacing.Phase.DIALING || System.currentTimeMillis() - started > 1_500 }
            assertEquals("the dial sound was stopped", ConnectPacing.Phase.DIALING, playing())
            press(text(BbsR.string.bbs_hang_up))
        }
    }

    /**
     * INV-758: one press of Abuse Hotline on the BBS's first screen, at the title's right edge, dials it (Doug,
     * 2026-11-03: "you should not have to click on connect to a friend"; "to the right edge of that screen"). On a
     * screen too narrow for both on one line it is the last of the choices below the title (INV-876; Doug, 2026-11-07:
     * "Join the choices"), and there is only ever one.
     */
    @Test fun theAbuseHotlineButtonOnTheFirstScreenDialsItInOnePress() {
        TestRelay().use { relay ->
            useRelay(relay)
            turnedOn()
            val title = ui.onAllNodesWithText(checkNotNull(AndroidBbs.view(context).name)).onFirst().fetchSemanticsNode().boundsInRoot
            val buttons = ui.onAllNodesWithText(text(BbsR.string.hotline_quick_dial)).filter(hasClickAction())
                .fetchSemanticsNodes()
            assertEquals("one hotline button on the first screen", 1, buttons.size)
            val button = buttons.single()
            val beside = button.positionInRoot.x >= title.right
            val amongTheChoices = button.positionInRoot.y >= title.bottom
            assertTrue("the hotline is neither right of the title nor among the choices", beside || amongTheChoices)
            press(text(BbsR.string.hotline_quick_dial))
            ui.waitUntil(10_000) { present(text(BbsR.string.hotline_title)) }
            ui.waitUntil(10_000) { present(text(BbsR.string.hotline_sounds_off)) }
            press(text(BbsR.string.bbs_call_done))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_on)) }
        }
    }
}
