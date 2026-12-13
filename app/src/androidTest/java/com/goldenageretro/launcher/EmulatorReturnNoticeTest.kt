/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Dialog
import android.content.Intent
import android.content.ComponentName
import android.graphics.Rect
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.startWithPath
import com.goldenageretro.launcher.setup.PendingPreLaunchPrompt
import com.goldenageretro.launcher.setup.PreLaunchGateDecision
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.persistence.ControllerLayouts
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** An external return keeps the selected game ready for the next controller press. */
class EmulatorReturnNoticeTest {
    private val fixture = CompanionGameDetailsTest()
    @get:Rule val ui = fixture.ui
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var owned: GenreEditorFixture? = null
    private val physical: Boolean get() = InstrumentationRegistry.getArguments()
        .getString("goldenagePhysicalCompanion413") == "true"

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun focusedDisplay(): Int? = Regex("FocusedDisplayId: ([0-9]+)")
        .find(shell("dumpsys input"))?.groupValues?.get(1)?.toIntOrNull()

    @Before fun awaitPreparedNativeShell() {
        // Replacing Main's content during cold startup races its legitimate initial display placement.
        val library = hasText(ui.activity.getString(R.string.library)) and hasClickAction()
        ui.waitUntil(30_000) { ui.onAllNodes(library).fetchSemanticsNodes().isNotEmpty() }
        shell("input -d ${ui.activity.display!!.displayId} keyevent KEYCODE_DPAD_DOWN")
        ui.waitUntil(15_000) { ui.activity.hasWindowFocus() && focusedDisplay() == ui.activity.display!!.displayId }
    }

    /** Semantics can be drawn before Android gives the actual dialog input; inspect that exact native window. */
    private fun dialogHasInput(display: Int, window: AtomicReference<View?>): Boolean = ui.runOnUiThread {
        window.get()?.let { it.isAttachedToWindow && it.display?.displayId == display && it.hasWindowFocus() } == true
    }

    @After fun closeOwnedWindows() {
        if (!physical) fixture.releaseOwnedWindows() else {
            ui.runOnUiThread { ui.activity.setContent { } }
            ui.waitForIdle()
            owned?.close()
        }
    }

    private fun otherDisplay(main: MainActivity): Int {
        val primary = main.display!!.displayId
        return if (physical) {
            check(main.packageName == "com.goldenageretro.launcher.proof")
            check(android.os.Process.myUid() / 100_000 != 0)
            assertEquals("No native panel may be replaced by test scratch", "null",
                shell("settings get global overlay_display_devices").trim())
            val displays = main.getSystemService(DisplayManager::class.java).displays.filter { it.isValid }
            assertEquals(2, displays.size)
            displays.single { it.displayId != primary }.displayId
        } else fixture.otherDisplay("1240x1080/369")
    }

    private fun liveDeck(display: Int, owner: CompanionOccupation): CompanionActivity? = ui.runOnUiThread {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<CompanionActivity>().singleOrNull {
            val entry = owner.restingEntry
            it.display?.displayId == display && !it.isFinishing && entry?.touchable == true &&
                entry.returnActivity() === it && CompanionEntries.find(entry.token) === entry &&
                entry.restingReturnRequested
        }
    }

    /** The Android guest can report a resumed overlay that has no shell input channel. */
    private fun touchOwnedOverlay(host: View, x: Int, y: Int) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(host.dispatchTouchEvent(event)) {
                    "Deck rejected action=$action display=${host.display?.displayId} x=$x y=$y shown=${host.isShown}"
                }
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_UP)
    }

    /** Physical panels use Android input. Both paths exercise the actual Details chip and its callback. */
    private fun tapDeckDetails(other: Int, owner: CompanionOccupation) {
        val button = hasText(ui.activity.getString(R.string.deck_details)) and hasClickAction()
        ui.waitUntil(15_000) { ui.onAllNodes(button).fetchSemanticsNodes().size == 1 }
        val node = ui.onNode(button).fetchSemanticsNode()
        val deck = checkNotNull(liveDeck(other, owner))
        val (x, y) = ui.runOnUiThread {
            val host = (node.root as ViewRootForTest).view
            val decor = deck.window.decorView
            check(host.isShown && host.isAttachedToWindow && host.windowVisibility == View.VISIBLE &&
                host.display?.displayId == other && host.windowToken == decor.windowToken &&
                owner.restingEntry?.returnActivity() === deck && deck.lifecycle.currentState == Lifecycle.State.RESUMED
            ) { "Unowned deck display=$other attached=${host.isAttachedToWindow} shown=${host.isShown}" }
            val bounds = node.boundsInRoot
            val cx = bounds.center.x.toInt()
            val cy = bounds.center.y.toInt()
            val visible = Rect()
            check(!bounds.isEmpty && host.getLocalVisibleRect(visible) && visible.contains(cx, cy)) {
                "Details outside deck display=$other button=$bounds visible=$visible"
            }
            val origin = IntArray(2).also(host::getLocationOnScreen)
            if (!physical) touchOwnedOverlay(host, cx, cy)
            (origin[0] + cx) to (origin[1] + cy)
        }
        if (!physical) return
        val automation = instrumentation.uiAutomation
        val savedFlags = automation.serviceInfo.flags
        var windows = 0
        var covered = false
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = savedFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            // Refuse a covered window, even when its Activity is still RESUMED on a multi-display system.
            ui.waitUntil(15_000) {
                val candidates = automation.windowsOnAllDisplays.get(other).orEmpty()
                windows = candidates.size
                val top = candidates.filter {
                    Region().also(it::getRegionInScreen).contains(x, y)
                }.maxByOrNull { it.layer }
                covered = top?.root?.packageName?.toString() != deck.packageName
                !covered && liveDeck(other, owner) === deck
            }
            check(shell("input -d $other tap $x $y").isBlank())
        } catch (failure: ComposeTimeoutException) {
            throw AssertionError(
                "No owned Details window display=$other x=$x y=$y windows=$windows covered=$covered " +
                    "live=${liveDeck(other, owner) === deck} input=${focusedDisplay()}", failure,
            )
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = savedFlags }
        }
    }

    @Test fun preLaunchUsesTheDetailsWindowAndReturnsInputWithoutAnotherDisplayHandoff() {
        val main = ui.activity
        ui.runOnUiThread { main.setContent { } }
        ui.waitForIdle()
        val other = otherDisplay(main)
        val display = checkNotNull(main.getSystemService(DisplayManager::class.java).getDisplay(other))
        val surface = CompanionSurface(display)
        val slot = LibraryPlayWithSlot<String>(mutableStateOf(null))
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val spec = checkNotNull(EmulatorMappingProfiles.specForPackage("com.retroarch.aarch64"))
        val offer = PreLaunchGateDecision.OfferFirstLaunchMapping(spec, EmulatorAutomationRecord(spec.packageName))
        val lease = AtomicReference<CompanionEntry?>()
        val details = AtomicReference<View?>()
        val blocked = AtomicReference(false)
        val starts = AtomicInteger()
        val play = main.getString(R.string.view_play)
        ui.runOnUiThread { main.setContent {
            CompositionLocalProvider(LocalCompanionSurface provides surface) {
                val prompt = slot.prompt
                val overlay: (@Composable () -> Unit)? = if (prompt == null) null else {
                    { LibraryPreLaunchDialog(theme, slot, prompt) }
                }
                GameDetailsLease(false, overlay) { inputBlocked ->
                    val entry = LocalCompanionEntry.current
                    SideEffect { lease.set(entry); blocked.set(inputBlocked) }
                    CompanionDialog(onDismissRequest = { error("The original details must stay open") }) {
                        val window = LocalView.current
                        SideEffect { details.set(window) }
                        DeckChip(theme, play) {
                            check(!inputBlocked)
                            val token = checkNotNull(slot.beginPlay())
                            slot.offer(token, PendingPreLaunchPrompt(offer, true, { entry?.active == true }) {
                                starts.incrementAndGet()
                            })
                        }
                    }
                }
            }
        } }
        ui.waitUntil(15_000) { dialogHasInput(other, details) && focusedDisplay() == other }
        val original = checkNotNull(lease.get())
        val window = checkNotNull(details.get())
        ui.onNode(hasText(play) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(15_000) {
            blocked.get() && ui.runOnUiThread {
                original.inputViews.size == 2 && original.inputViews.any {
                    it !== window && it.display?.displayId == other && it.hasWindowFocus()
                }
            }
        }
        assertEquals(0, starts.get())
        assertEquals(1, surface.occupation.details)
        val skip = main.getString(R.string.controller_prompt_skip)
        ui.onNode(hasText(skip) and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        ui.waitUntil(15_000) { !blocked.get() && dialogHasInput(other, details) && focusedDisplay() == other }
        assertTrue(lease.get() === original && details.get() === window)
        assertEquals(1, starts.get())
        ui.runOnIdle { assertTrue(slot.prompt == null && original.inputViews.single() === window) }
    }

    /** Address the owned deck directly, as when Android keeps its input display. No real layout is changed. */
    @Test fun restingDeckHonorsOnlyTheCurrentMainControllerQuestion() {
        val main = ui.activity
        ui.runOnUiThread { main.setContent { } }
        ui.waitForIdle()
        val other = otherDisplay(main)
        val display = checkNotNull(main.getSystemService(DisplayManager::class.java).getDisplay(other))
        val surface = CompanionSurface(display)
        val bus = ThorDeckBus()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
        val learned = AtomicReference<Pair<String, Int>?>()
        val drawn = AtomicReference<Any?>()
        val access = object : ControllerLearningAccess {
            override suspend fun all() = emptyMap<String, Int>()
            override suspend fun learn(digest: String, yKeyCode: Int) {
                check(learned.compareAndSet(null, digest to yKeyCode))
            }
        }
        val owner = ui.runOnUiThread {
            ControllerLearning.forTesting(scope, access, {
                ControllerLearningDevice(it.deviceId, ControllerLayouts.digest("deck-${it.deviceId}"))
            }, { it.deviceId })
        }
        val field = MainActivity::class.java.getDeclaredField("controllers").apply { isAccessible = true }
        val original = ui.runOnUiThread { field.get(main) as ControllerLearning }
        val dialog = ui.runOnUiThread { Dialog(main) }
        fun key(id: Int, time: Long, code: Int, action: Int) =
            KeyEvent(time, time, action, code, 0, 0, id, 0, 0, InputDevice.SOURCE_GAMEPAD)
        try {
            ui.runOnUiThread {
                field.set(main, owner)
                main.setContent {
                    ControllerQuestionLayer(
                        theme, owner.questionToken, questionScroll = owner.questionScroll,
                        onShown = { owner.shown(it); drawn.set(it) },
                        onNotNow = { error("A forwarded controller event reached the touch action") },
                        foreground = { main.hasWindowFocus() },
                    ) {
                        CompositionLocalProvider(
                            LocalCompanionSurface provides surface, LocalThorDeckBus provides bus,
                        ) {
                            CompanionRestingScreen(theme, surface)
                        }
                    }
                }
            }
            val occupation = surface.occupation
            ui.waitUntil(15_000) { liveDeck(other, occupation) != null && main.hasWindowFocus() }
            val deck = checkNotNull(liveDeck(other, occupation))
            val x = KeyEvent.KEYCODE_BUTTON_X
            val down = KeyEvent.ACTION_DOWN
            val up = KeyEvent.ACTION_UP
            ui.runOnUiThread { dialog.show() }
            ui.waitUntil(10_000) { !main.hasWindowFocus() && dialog.window?.decorView?.hasWindowFocus() == true }
            ui.runOnIdle {
                // The upper window is covered. A forwarded unknown key must not create an invisible prompt.
                assertTrue(deck.dispatchKeyEvent(key(31, 10, x, down)))
                assertTrue(!main.hasControllerQuestion())
                assertTrue(deck.dispatchKeyEvent(key(31, 10, x, up)))
                // A previously admitted question whose owner was lost also retires on the forwarded release.
                owner.translate(key(31, 20, x, down))
                assertTrue(main.hasControllerQuestion())
                assertTrue(deck.dispatchKeyEvent(key(31, 20, x, up)))
                assertTrue(!main.hasControllerQuestion())
                dialog.dismiss()
            }
            ui.waitUntil(10_000) { main.hasWindowFocus() && liveDeck(other, occupation) === deck }
            fun ask(device: Int, time: Long) {
                val question = ui.runOnIdle {
                    assertTrue(deck.dispatchKeyEvent(key(device, time, x, down)))
                    assertTrue(deck.dispatchKeyEvent(key(device, time, x, up)))
                    checkNotNull(owner.questionToken)
                }
                ui.waitUntil(10_000) { drawn.get() === question }
            }
            ask(31, 30)
            ui.runOnIdle {
                assertTrue(deck.dispatchKeyEvent(key(31, 40, x, down)))
                assertTrue(main.hasControllerQuestion())
                assertTrue(deck.dispatchKeyEvent(key(31, 40, x, up)))
                assertTrue(!main.hasControllerQuestion())
            }
            ui.waitUntil(10_000) { learned.get() != null }
            assertEquals(ControllerLayouts.digest("deck-31") to x, learned.get())
            ask(32, 50)
            ui.runOnIdle {
                assertTrue(deck.dispatchKeyEvent(key(32, 60, KeyEvent.KEYCODE_DPAD_CENTER, down)))
                assertTrue(main.hasControllerQuestion())
                assertTrue(deck.dispatchKeyEvent(key(32, 60, KeyEvent.KEYCODE_DPAD_CENTER, up)))
                assertTrue(!main.hasControllerQuestion())
            }
        } finally {
            ui.runOnUiThread {
                dialog.dismiss()
                owner.retireQuestion()
                field.set(main, original)
            }
            scope.cancel()
        }
    }

    @Test fun touchedDeckHandsOffToDetailsAndBackWithoutATapOnMain() {
        val main = ui.activity
        ui.runOnUiThread { main.setContent { } }
        ui.waitForIdle()
        val other = otherDisplay(main)
        val display = checkNotNull(main.getSystemService(DisplayManager::class.java).getDisplay(other))
        val surface = CompanionSurface(display)
        val bus = ThorDeckBus()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val showing = mutableStateOf(false)
        val details = AtomicReference<View?>()
        val taps = AtomicInteger()
        val primary = main.display!!.displayId
        val label = main.getString(R.string.library)
        val close = main.getString(R.string.view_close)
        bus.libraryDialog = { showing.value }
        bus.library = ThorLibraryDeckState(
            viewName = label, selectedView = DeckLibraryView.OTHER, libraryCount = null, searchWords = label,
            shownCount = 1, totalCount = 1, favoritesCount = null, lettersMode = false, platforms = emptyList(),
            highlight = ThorDeckHighlight("handoff", label, label, null, false, onOpen = {
                taps.incrementAndGet()
                showing.value = true
            }, onPlay = { error("Unexpected Play") }),
            onSelectAll = {}, onSelectFavorites = {}, onSelectPlatform = {}, onClearSearch = {}, onToggleLetters = {},
            onOpenRandom = null, onOpenCollections = null, onOpenDiscover = null, onOpenAndroidGames = null,
            onOpenNativePorts = {}, onOpenShortcuts = null,
        )
        ui.runOnUiThread { main.setContent {
            CompositionLocalProvider(LocalCompanionSurface provides surface, LocalThorDeckBus provides bus) {
                CompanionRestingScreen(theme, surface)
                if (showing.value) CompanionGameDetails {
                    CompanionDialog(onDismissRequest = { showing.value = false }) {
                        val view = androidx.compose.ui.platform.LocalView.current
                        androidx.compose.runtime.DisposableEffect(view) {
                            details.set(view)
                            onDispose { details.compareAndSet(view, null) }
                        }
                        DeckChip(theme, close) { showing.value = false }
                    }
                }
            }
        } }
        val owner = surface.occupation
        fun ready() = details.get() == null && main.hasWindowFocus() && liveDeck(other, owner) != null &&
            focusedDisplay() == primary
        ui.waitUntil(15_000) { ready() }
        repeat(2) { turn ->
            tapDeckDetails(other, owner)
            try {
                ui.waitUntil(15_000) { taps.get() == turn + 1 }
                ui.waitUntil(15_000) { dialogHasInput(other, details) && focusedDisplay() == other }
            } catch (failure: ComposeTimeoutException) {
                val state = ui.runOnUiThread {
                    "mainFocus=${main.hasWindowFocus()} resting=${owner.restingShown} details=${owner.details} " +
                        "display=${details.get()?.display?.displayId} focus=${details.get()?.hasWindowFocus()}"
                }
                throw AssertionError(
                    "Deck Details physical=$physical taps=${taps.get()} turn=$turn $state " +
                        "input=${focusedDisplay()} expected=$other", failure,
                )
            }
            assertEquals(1, owner.details)
            ui.onNode(hasText(close) and hasAnyAncestor(isDialog())).performClick()
            ui.waitUntil(15_000) { ready() }
            assertEquals(0, owner.details)
        }
    }

    @Test fun quickPlayKeepsTheSameNativeDeckAndReturnsInputToTheLibrary() = quickPlayReturn(false)

    @Test fun lostDeckRecoversOnClaimAfterLibraryFocus() = quickPlayReturn(true)

    private fun quickPlayReturn(loseDeck: Boolean) {
        val main = ui.activity
        val primary = main.display!!.displayId
        // Creating the overlay can launch the normal shell's deck. It must never substitute for this fixture.
        ui.runOnUiThread { main.setContent { } }
        ui.waitForIdle()
        val other = otherDisplay(main)
        val display = checkNotNull(main.getSystemService(DisplayManager::class.java).getDisplay(other))
        val surface = CompanionSurface(display)
        val bus = ThorDeckBus()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.runOnUiThread { main.setContent {
            CompositionLocalProvider(LocalCompanionSurface provides surface, LocalThorDeckBus provides bus) {
                CompanionRestingScreen(theme, surface)
            }
        } }
        val owner = surface.occupation
        fun diagnostics(): String = ui.runOnUiThread {
            val entry = owner.restingEntry
            val deck = entry?.activity?.get()
            "lost=$loseDeck main=${main.lifecycle.currentState} mainFocus=${main.hasWindowFocus()} " +
                "deck=${deck?.lifecycle?.currentState} deckFocus=${deck?.hasWindowFocus()} " +
                "rendered=${entry?.rendered} pending=${entry?.deckLostWhileStopped} " +
                "localDialogs=${main.localDialogCount}"
        } + " input=${focusedDisplay()} expected=$primary"
        fun await(stage: String, check: () -> Boolean) {
            try {
                ui.waitUntil(15_000) { check() }
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError("$stage ${diagnostics()}", failure)
            }
        }
        await("Initial deck") { liveDeck(other, owner) != null && main.hasWindowFocus() }
        val original = checkNotNull(liveDeck(other, owner))
        if (loseDeck) {
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            ui.runOnUiThread { original.finish() }
            await("Deck destruction") { original.isDestroyed }
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            await("Library resume") { main.hasWindowFocus() }
            assertTrue("Resuming alone must never raise the deck", liveDeck(other, owner) == null)
        } else {
            shell("input -d $other tap 100 100")
        }
        ui.runOnUiThread { checkNotNull(owner.onGameReturned).invoke() }
        await("Library input without dismissal") {
            main.localDialogCount == 0 && main.hasWindowFocus() && liveDeck(other, owner) != null &&
                focusedDisplay() == primary
        }
        assertEquals(0, owner.details)
        assertEquals(diagnostics(), loseDeck, liveDeck(other, owner) !== original)
    }

    @Test fun aReturnKeepsTheOriginalGameControllerTarget() {
        val main = ui.activity
        val primary = main.display!!.displayId
        val other = otherDisplay(main)
        val data = GenreEditorFixture().also { owned = it }
        val launches = AtomicInteger()
        val component = InstrumentationRegistry.getArguments().getString("goldenageReturnFixtureComponent")?.let {
            requireNotNull(ComponentName.unflattenFromString(it))
        }
        val externalPackage = component?.packageName ?: "com.android.settings"
        component?.let {
            val info = main.packageManager.getActivityInfo(it, 0)
            assertTrue("The external fixture must be public and enabled", info.exported && info.enabled &&
                info.applicationInfo.enabled)
            assertTrue("A same-UID activity cannot prove an external return",
                info.applicationInfo.uid != android.os.Process.myUid())
        }
        fixture.show(data, onLaunch = {
            launches.incrementAndGet()
            val request = component?.let { Intent(Intent.ACTION_MAIN).setComponent(it) }
                ?: Intent(Settings.ACTION_SETTINGS)
            // Own this external proxy's Back boundary rather than borrowing its earlier task history.
            startWithPath(main, request
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        })
        val play = hasText(main.getString(R.string.view_play)) and hasAnyAncestor(isDialog())
        ui.onNode(play).performClick()
        fun externalInFront() = ActivityDump.resumed(
            ActivityDump.section(shell("dumpsys activity activities"), primary), Regex.escape(externalPackage) + "/") &&
            focusedDisplay() == primary &&
            instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == externalPackage
        ui.waitUntil(15_000) { externalInFront() && focusedDisplay() == primary }
        shell("input keyevent KEYCODE_BACK")
        ui.waitUntil(15_000) { !externalInFront() && focusedDisplay() == other }
        assertEquals("A return must never start another game by itself", 1, launches.get())
        shell("input gamepad keyevent KEYCODE_BUTTON_A")
        ui.waitUntil(15_000) { externalInFront() && focusedDisplay() == primary }
        // Observe the counter without synchronizing Compose while the external app owns the native window.
        assertEquals("A activates the same selected game's Play exactly once", 2, launches.get())
        shell("input keyevent KEYCODE_BACK")
        ui.waitUntil(15_000) { !externalInFront() }
        assertTrue("The original selected game remains present", ui.onAllNodes(hasText(data.games[0].title!!)
            and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty())
    }
}
