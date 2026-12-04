/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.content.ComponentName
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.StillOpenNotice
import com.goldenageretro.launcher.launch.startWithPath
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real external Back and a late notice must not divert unassociated controller input from the selected game. */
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
    private fun noticeHasInput(display: Int, window: AtomicReference<View?>): Boolean = ui.runOnUiThread {
        window.get()?.let { it.isAttachedToWindow && it.display?.displayId == display && it.hasWindowFocus() } == true
    }

    @After fun closeOwnedWindows() {
        if (!physical) fixture.releaseOwnedWindows() else {
            ui.runOnUiThread { ui.activity.setContent { } }
            ui.waitForIdle()
            owned?.close()
        }
    }

    @Test fun aSingleScreenNoticeStillAcceptsControllerDismissalLocally() {
        val main = ui.activity
        val closed = mutableStateOf(false)
        val window = AtomicReference<View?>()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val shown = StillOpenNotice.Shown("local-notice-fixture", "com.android.settings", "Fictional game", "Settings")
        ui.runOnUiThread { main.setContent {
            CompositionLocalProvider(LocalCompanionSurface provides CompanionSurface(null)) {
                if (!closed.value) EmulatorReturnNotice(theme, shown, observeWindow = { window.set(it) }) {
                    closed.value = true
                }
            }
        } }
        val leave = hasText(main.getString(R.string.still_open_leave))
        ui.waitUntil(15_000) { ui.onAllNodes(leave).fetchSemanticsNodes().size == 1 }
        ui.waitUntil(15_000) { noticeHasInput(main.display!!.displayId, window) }
        assertEquals("The single-screen fallback stays on its actual source", main.display!!.displayId,
            focusedDisplay())
        shell("input gamepad keyevent KEYCODE_BUTTON_B")
        ui.waitUntil(15_000) { ui.onAllNodes(leave).fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle {
            assertTrue(closed.value)
            assertTrue("Dismissal must leave the original app open", !main.isFinishing && !main.isDestroyed)
        }
    }

    @Test fun aLateReturnNoticeKeepsTheOriginalGameControllerTarget() {
        val main = ui.activity
        val primary = main.display!!.displayId
        val other = if (physical) {
            check(main.packageName == "com.goldenageretro.launcher.proof")
            check(android.os.Process.myUid() / 100_000 != 0)
            assertEquals("No native panel may be replaced by test scratch", "null",
                shell("settings get global overlay_display_devices").trim())
            val displays = main.getSystemService(DisplayManager::class.java).displays.filter { it.isValid }
            assertEquals(2, displays.size)
            displays.single { it.displayId != primary }.displayId
        } else fixture.otherDisplay("1240x1080/369")
        val data = GenreEditorFixture().also { owned = it }
        val notice = mutableStateOf<StillOpenNotice.Shown?>(null)
        val window = AtomicReference<View?>()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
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
        }, rootOverlay = {
            notice.value?.let { shown ->
                EmulatorReturnNotice(theme, shown, observeWindow = { window.set(it) }) { notice.value = null }
            }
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
        // A real return claim may finish its IO after the first native focus restoration. Exercise that late order.
        ui.runOnUiThread { notice.value = StillOpenNotice.Shown("notice-fixture", externalPackage,
            data.games[0].title, "External return fixture") }
        val leave = hasText(main.getString(R.string.still_open_leave))
        ui.waitUntil(15_000) { ui.onAllNodes(leave).fetchSemanticsNodes().size == 1 }
        ui.waitUntil(15_000) { noticeHasInput(other, window) }
        assertEquals("The notice must share the selected game's controller screen", other, focusedDisplay())
        shell("input gamepad keyevent KEYCODE_BUTTON_B")
        ui.waitUntil(15_000) { ui.onAllNodes(leave).fetchSemanticsNodes().isEmpty() }
        assertEquals("Dismissing a notice must retain the same native controller screen", other, focusedDisplay())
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
