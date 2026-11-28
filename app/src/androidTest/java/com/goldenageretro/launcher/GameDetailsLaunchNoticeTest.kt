/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import android.view.View
import android.view.inspector.WindowInspector
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ActivityNotFoundException
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.EmulatorInstallHelp
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Library398: the actual foreground details window must show a refusal after an admitted Play. The unclassified
 * fixture exercises LibraryBrowser's genuine preflight (pointer and Android controller key). The missing-emulator
 * case exercises the real outcome translator and GameView component, not physical installation/dispatch proof.
 */
@RunWith(AndroidJUnit4::class)
class GameDetailsLaunchNoticeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null
    private val play get() = hasText(ui.activity.getString(R.string.view_play)) and hasAnyAncestor(isDialog())

    @After fun detach() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
    }

    private fun details() {
        val owned = GenreEditorFixture()
        fixture = owned
        owned.publishUnified()
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context, LocalActivityResultRegistryOwner provides ui.activity) {
                LibraryBrowser(theme, onOpenFolders = {})
            }
        } }
        ui.waitUntil(30_000) { ui.onAllNodes(hasContentDescription("Open ", substring = true)).fetchSemanticsNodes().size >= 1 }
        ui.onAllNodes(hasContentDescription("Open ", substring = true))[0].performClick()
        ui.waitUntil(30_000) { ui.onAllNodes(play).fetchSemanticsNodes().size == 1 }
    }

    private fun assertInForeground(text: String) {
        val notice = hasText(text) and hasAnyAncestor(isDialog())
        ui.waitUntil(30_000) { ui.onAllNodes(notice).fetchSemanticsNodes().size == 1 }
        val node = ui.onNode(notice).fetchSemanticsNode().boundsInRoot
        val window = ui.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        assertTrue("the full refusal is in the foreground details window", node.width > 0f && node.height > 0f &&
            node.left >= window.left && node.right <= window.right && node.top >= window.top && node.bottom <= window.bottom)
        assertEquals("one details window remains, no external or substitute app", 1, ui.onAllNodes(isDialog()).fetchSemanticsNodes().size)
    }

    @Test fun pointerPlayShowsTheActualLibraryPreflightRefusalInsideDetails() {
        details()
        val before = pointerWindows()
        ui.waitUntil(10_000) {
            ui.runOnIdle {
                WindowInspector.getGlobalWindowViews().count {
                    it.isAttachedToWindow && it.isShown && it.hasWindowFocus() &&
                        it.context.packageName == ui.activity.packageName && containsDialog(it)
                } == 1
            }
        }
        ui.onNode(play).performClick()
        try {
            assertInForeground(ui.activity.getString(R.string.launch_needs_system))
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            val nodes = ui.onAllNodes(hasAnyAncestor(isDialog()), useUnmergedTree = true)
                .fetchSemanticsNodes().take(80).joinToString { "${it.id}:${it.config}" }
            throw AssertionError("Pointer preflight timeout; before=$before; after=${pointerWindows()}; nodes=$nodes",
                timeout)
        }
    }

    /** Read only own process/window readiness; do not delay or repair the action being diagnosed. */
    private fun pointerWindows(): List<String> = WindowInspector.getGlobalWindowViews()
        .filter { it.context.packageName == ui.activity.packageName }.take(12).map {
            "display=${it.display?.displayId},attached=${it.isAttachedToWindow},shown=${it.isShown}," +
                "windowFocus=${it.hasWindowFocus()},viewFocus=${it.hasFocus()},touch=${it.isInTouchMode}"
        }

    @Test fun controllerAOnPlayShowsTheActualLibraryPreflightRefusalInsideDetails() {
        details()
        ui.onNode(play).performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        ui.waitForIdle()
        // The actual Dialog may be on another screen. Unaddressed keys can wait on unfocused Main (Android11).
        // The public input route keeps one DOWN/UP pair with the same downTime, as OwnedPress requires.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var display: Int? = null
        ui.waitUntil(10_000) {
            display = ui.runOnIdle {
                WindowInspector.getGlobalWindowViews().filter {
                    it.isAttachedToWindow && it.isShown && it.hasWindowFocus() &&
                        it.context.packageName == ui.activity.packageName && containsDialog(it)
                }.singleOrNull()?.display?.displayId
            }
            display != null
        }
        val targetDisplay = checkNotNull(display)
        check(targetDisplay >= 0)
        instrumentation.uiAutomation.executeShellCommand(
            "input -d $targetDisplay keyevent ${KeyEvent.KEYCODE_BUTTON_A}").use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { reader ->
                assertTrue("owned display input is accepted", reader.readText().isBlank())
            }
        }
        assertInForeground(ui.activity.getString(R.string.launch_needs_system))
    }

    private fun containsDialog(view: View): Boolean = view.javaClass.simpleName == "DialogLayout" ||
        view is android.view.ViewGroup && (0 until view.childCount).any { containsDialog(view.getChildAt(it)) }

    /**
     * Play stays wide in the details window at the width this device runs (INV-566): at least two action heights, so its
     * name is read and pressed whole (October 15, 2026: at 411 dp portrait it was squeezed beside Favorite and Close).
     */
    @Test fun playKeepsItsWidthInTheDetailsWindow() {
        details()
        val width = ui.onNode(play).fetchSemanticsNode().size.width
        val least = theme.metric(MetricRole.ACTION) * 2 * ui.density.density
        assertTrue("Play is $width px wide; at least $least px", width >= least - 1f)
    }

    @Test fun missingEmulatorOutcomeIsVisibleInTheDetailsComponent() {
        val owned = GenreEditorFixture()
        fixture = owned
        val text = launchMessage(ui.activity.resources, LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator), "Nintendo Switch")!!
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context, LocalActivityResultRegistryOwner provides ui.activity) {
                var status by remember { mutableStateOf<String?>(null) }
                GameView(theme, owned.games[0], com.goldenageretro.launcher.art.GameArt(owned.context),
                    onPlay = {}, onFavorite = {}, onClose = {}, onLaunch = { status = text }, launchStatus = status)
            }
        } }
        ui.waitUntil(30_000) { ui.onAllNodes(play).fetchSemanticsNodes().size == 1 }
        ui.onNode(play).performClick()
        assertInForeground(text)
    }

    @Test fun officialDownloadsAreAnExplicitSeparateActionAndRefusalIsVisible() {
        val owned = GenreEditorFixture()
        fixture = owned
        val browser = RefusingBrowser(owned.context)
        val help = requireNotNull(EmulatorInstallHelp.forPlatform("switch"))
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides browser, LocalActivityResultRegistryOwner provides ui.activity) {
                GameView(theme, owned.games[0], com.goldenageretro.launcher.art.GameArt(owned.context),
                    onPlay = {}, onFavorite = {}, onClose = {}, installHelp = help)
            }
        } }
        val label = ui.activity.getString(help.label)
        ui.waitUntil(30_000) { ui.onAllNodes(hasText(label)).fetchSemanticsNodes().size == 1 }
        assertEquals("nothing is opened automatically", 0, browser.requests.size)
        // The help sits in the details' scrolling controls, above the actions held whole below them (INV-567); it is
        // scrolled to, as a person reaches it, before the press.
        ui.onNode(hasText(label)).performScrollTo().performClick()
        assertEquals("only the explicit official page request", 1, browser.requests.size)
        assertEquals(Intent.ACTION_VIEW, browser.requests.single().action)
        assertEquals("https://eden-emu.dev/downloads/", browser.requests.single().dataString)
        assertInForeground(ui.activity.getString(R.string.launch398_browser_refused))
    }

    /** Owned recorder: no browser, download, emulator, store, network or installation is actually contacted. */
    private class RefusingBrowser(base: Context) : ContextWrapper(base) {
        val requests = mutableListOf<Intent>()
        override fun startActivity(intent: Intent) {
            requests += Intent(intent)
            throw ActivityNotFoundException("owned browser-absence fixture")
        }
    }
}
