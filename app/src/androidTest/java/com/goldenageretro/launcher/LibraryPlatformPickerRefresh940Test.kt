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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.launcher.storage.ContentHashWork
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** Explicit815 proof setup only: real Library refresh and retired native/semantic input, no normal-app data. */
@RunWith(AndroidJUnit4::class)
class LibraryPlatformPickerRefresh940Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val shelf by lazy { LibraryShelf.open(context) }
    private val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var proof: FilterVerificationProbe.Lease
    private val observation = object : ExternalResource() {
        override fun before() {
            assertEquals("com.goldenageretro.launcher.proof", context.packageName)
            assertEquals("operator", InstrumentationRegistry.getArguments().getString("picker940-mode"))
            proof = FilterVerificationProbe.open()
        }
        override fun after() { proof.close() }
    }
    @get:Rule val rules: RuleChain = RuleChain.outerRule(observation).around(ui)

    private fun text(id: Int) = context.getString(id)
    private fun row(label: String) = hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())
    private val dropdown = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
    private fun games(): List<LibraryGamePreview> = runBlocking {
        LibraryShelf.every(context, LibraryBrowseScope.SOURCE_ALL, null)
    }

    private fun acknowledged() {
        val read = runBlocking { shelf.changeStamp() }
        assertTrue("actual fixture stamp readable", read is LibraryChangeRead.Current)
        val stamp = (read as LibraryChangeRead.Current).stamp
        ui.waitUntil(20_000) { proof.checkpoint?.stamp == stamp && proof.checkpoint?.pendingWrite == null }
        ui.waitForIdle()
    }

    private fun openPicker() {
        assertEquals("portrait regression has one real picker", 1, ui.onAllNodes(dropdown).fetchSemanticsNodes().size)
        ui.onNode(dropdown).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(row(text(R.string.browser_all_platforms))).fetchSemanticsNodes().size == 1
        }
    }

    private fun assertPicker() {
        assertEquals("refresh keeps the platform chooser open", 1,
            ui.onAllNodes(row(text(R.string.browser_all_platforms))).fetchSemanticsNodes().size)
        assertEquals("no activity launch", Lifecycle.State.RESUMED, ui.activityRule.scenario.state)
    }

    private fun favorite(id: java.util.UUID, value: Boolean) {
        val current = games().single { it.gameId == id }
        assertEquals(ShelfWrite.Saved, runBlocking { shelf.favorite(current, value) })
        acknowledged()
    }

    private fun invokeRetired(action: () -> Boolean) {
        try { ui.runOnUiThread { action() } } catch (failure: IllegalStateException) {
            val detached = failure.message ==
                "Cannot read CompositionLocal because the Modifier node is not currently attached." &&
                failure.stackTrace.any { it.className == "androidx.compose.foundation.AbstractClickableNode" &&
                    it.methodName == "playClickSound" }
            if (!detached) throw failure
        }
    }

    private fun freshSelectionAndDismiss(nes: SemanticsMatcher, id: java.util.UUID, before: List<LibraryGamePreview>) {
        ui.onNode(nes).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertEquals("fresh platform identity", 1, ui.onAllNodes(
            dropdown and hasText("▾  " + SearchLibrary.systemName("nes"))).fetchSemanticsNodes().size)
        val count = java.text.NumberFormat.getIntegerInstance().format(before.count { it.platformId == "nes" })
        val shown = context.getString(R.string.browser_shown, count, count)
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(shown)).fetchSemanticsNodes().isNotEmpty() }
        openPicker()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(10_000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        favorite(id, false)
        assertTrue("dismissed picker never reopens", ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        assertEquals(before.map { it.gameId to it.platformId }.toSet(),
            games().map { it.gameId to it.platformId }.toSet())
    }

    @Test fun aRefreshKeepsFreshChoicesAndRetiresOldInputWithoutReopeningAfterDismiss() {
        val before = games()
        assertEquals(mapOf("nes" to 2, "mega-drive" to 1), before.groupingBy { it.platformId }.eachCount())
        assertTrue("only public815 fixture population", before.all { it.title?.startsWith("Synthetic815") == true })
        assertTrue("fixture starts without favorites", before.none { it.favorite == true })
        val target = before.first { it.platformId == "nes" }
        val touchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        var held = false
        try {
            LibraryPickerDiagnostics.around("picker940-refresh") {
                ui.waitUntil(20_000) { ui.onAllNodes(dropdown).fetchSemanticsNodes().size == 1 }
                FrontWindow.require(ui.activity, "platform refresh regression", 15_000)
                runBlocking { withTimeout(120_000) { ContentHashWork.awaitCurrentPass() } }
                acknowledged()
                openPicker()
                val nes = row(SearchLibrary.systemName("nes"))
                val oldNode = ui.onNode(nes).fetchSemanticsNode()
                val oldAction = checkNotNull(oldNode.config[SemanticsActions.OnClick].action)
                instrumentation.setInTouchMode(false)
                instrumentation.waitForIdleSync()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                instrumentation.waitForIdleSync()
                ui.waitForIdle()
                assertPicker() // Native focus navigation never activates a row.
                ui.onNode(nes).performSemanticsAction(SemanticsActions.RequestFocus) {
                    assertTrue("prerequisite: native keyboard focus on the real platform row", it())
                }
                ui.onNode(nes).assertIsFocused()
                instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_SELECT))
                held = true
                favorite(target.gameId, true)
                assertPicker()
                instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT))
                held = false
                ui.waitForIdle()
                assertPicker()
                invokeRetired(oldAction)
                ui.waitForIdle()
                assertPicker()
                freshSelectionAndDismiss(nes, target.gameId, before)
            }
        } finally {
            if (held) instrumentation.sendKeySync(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT))
            val current = games().single { it.gameId == target.gameId }
            if (current.favorite == true) assertEquals(ShelfWrite.Saved, runBlocking { shelf.favorite(current, false) })
            instrumentation.setInTouchMode(touchMode)
            instrumentation.waitForIdleSync()
        }
    }
}
