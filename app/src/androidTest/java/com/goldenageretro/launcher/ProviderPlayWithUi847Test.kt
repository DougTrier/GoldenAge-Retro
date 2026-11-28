/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GameProviders
import com.goldenageretro.persistence.ProviderPreferenceRead
import com.goldenageretro.persistence.UnifiedLibraryRefresh
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual LibraryBrowser/card/Details/owned chooser, isolated proof rows and own MainActivity target only. */
@RunWith(AndroidJUnit4::class)
class ProviderPlayWithUi847Test {
    @get:Rule val ui847 = createAndroidComposeRule<MainActivity>()
    private val instrumentation847 = InstrumentationRegistry.getInstrumentation()
    private val context847 get() = instrumentation847.targetContext
    private val theme847 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var touch847: Boolean? = null

    @After fun detach847() {
        ui847.runOnUiThread { ui847.activity.setContent { } }
        ui847.waitForIdle()
        touch847?.let { instrumentation847.setInTouchMode(it) }
    }

    private fun word847(id: Int) = context847.getString(id)
    private fun shown847(id: Int) = ui847.onAllNodes(hasText(word847(id))).fetchSemanticsNodes().isNotEmpty()
    private fun await847(id: Int) {
        try { ui847.waitUntil(20_000) { shown847(id) } }
        catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val roots = ui847.onAllNodes(isRoot(), useUnmergedTree = true)
            val trees = runCatching { roots.fetchSemanticsNodes().indices.joinToString("\n") {
                roots[it].printToString().take(8192)
            } }.getOrElse { "semantics unavailable: ${it.javaClass.simpleName}" }
            throw AssertionError("Missing ${word847(id)}\n$trees", failure)
        }
    }
    private fun button847(id: Int) = ui847.onNode(hasText(word847(id)) and hasClickAction())

    private fun details847(available: Boolean, beforeOpen: (() -> Unit)? = null): Pair<GameProviders, UUID> {
        val title = "AAA847 Provider ${UUID.randomUUID()}"
        val fixture = runBlocking { ProviderPlayWith847Test().seed(1, available = available, title = title) }
        assertEquals(UnifiedLibraryRefresh.Outcome.PUBLISHED, runBlocking { UnifiedLibraryRefresh.now(context847) })
        ui847.runOnUiThread { ui847.activity.setContent {
            val companion = rememberCompanionSurface()
            CompositionLocalProvider(LocalCompanionSurface provides companion) {
                LibraryBrowser(theme847, onOpenFolders = {})
            }
        } }
        val card = hasContentDescription(title, substring = true)
        val grid = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            hasAnyDescendant(hasContentDescription("Open ", substring = true))
        ui847.waitUntil(30_000) { ui847.onAllNodes(grid).fetchSemanticsNodes().isNotEmpty() }
        ui847.onNode(grid).performScrollToNode(card)
        beforeOpen?.invoke()
        ui847.onAllNodes(card).onFirst().assertIsDisplayed().performClick()
        await847(R.string.card_play_with)
        return fixture
    }

    private fun chooser847() {
        button847(R.string.card_play_with).performScrollTo().assertIsDisplayed().performClick()
        await847(R.string.provider847_choose)
        ui847.waitForIdle()
    }

    private fun back847() {
        val down = SystemClock.uptimeMillis()
        instrumentation847.sendKeySync(KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
        instrumentation847.sendKeySync(KeyEvent(down, down + 50, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
        ui847.waitForIdle()
    }

    @Test fun providerDetailsOpensTheRealChooserAndBackReturnsWithoutWriting() {
        val (providers, game) = details847(available = false)
        chooser847()
        await847(R.string.provider847_missing)
        ui847.onNode(hasText(word847(R.string.view_close)) and isFocused()).assertIsDisplayed()
        back847()
        ui847.waitUntil(10_000) { !shown847(R.string.provider847_choose) }
        button847(R.string.card_play_with).assertIsDisplayed()
        assertTrue(runBlocking { providers.preference(game) } is ProviderPreferenceRead.Absent)
    }

    @Test fun controllerChoiceActsOnReleaseAndCancelledReviewWritesNothing() {
        val (providers, game) = details847(available = true)
        chooser847()
        val option = runBlocking { checkNotNull(ProviderPlayWithStore(context847).read(game)).options.single() }
        assertTrue(option.available)
        touch847 = ui847.runOnIdle { ui847.activity.window.decorView.isInTouchMode }
        instrumentation847.setInTouchMode(false)
        val control = ui847.onNode(hasText(option.label) and hasClickAction())
        control.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        ui847.waitForIdle()
        val down = SystemClock.uptimeMillis()
        control.performKeyPress(androidx.compose.ui.input.key.KeyEvent(
            KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)))
        ui847.waitForIdle()
        assertFalse("down never picks an app", shown847(R.string.provider847_confirm))
        control.performKeyPress(androidx.compose.ui.input.key.KeyEvent(
            KeyEvent(down, down + 50, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)))
        await847(R.string.provider847_confirm)
        button847(R.string.provider847_ask_off).performClick()
        await847(R.string.provider847_ask_on)
        back847()
        ui847.waitUntil(10_000) { !shown847(R.string.provider847_confirm) }
        assertTrue(runBlocking { providers.preference(game) } is ProviderPreferenceRead.Absent)
    }

    @Test fun normalConfirmPersistsAskAndTheNextPlayAsksWithoutWritingAgain() {
        val (providers, game) = details847(available = true)
        chooser847()
        val option = runBlocking { checkNotNull(ProviderPlayWithStore(context847).read(game)).options.single() }
        assertTrue("target is this owned proof app, never a personal game", option.available)
        ui847.onNode(hasText(option.label) and hasClickAction()).performClick()
        await847(R.string.provider847_ask_off)
        button847(R.string.provider847_ask_off).performClick()
        button847(R.string.provider847_confirm).performClick()
        ui847.waitUntil(20_000) {
            val preference = runBlocking { providers.preference(game) }
            preference is ProviderPreferenceRead.Ready && preference.view.targetId == null &&
                preference.view.choiceRevision > 0
        }
        val saved = (runBlocking { providers.preference(game) } as ProviderPreferenceRead.Ready).view
        ui847.waitUntil(20_000) { !shown847(R.string.provider847_confirm) && shown847(R.string.card_play_with) }
        button847(R.string.view_play).assertIsDisplayed().performClick()
        await847(R.string.provider847_choose)
        assertEquals(saved.choiceRevision,
            (runBlocking { providers.preference(game) } as ProviderPreferenceRead.Ready).view.choiceRevision)
    }

    @Test fun providerCardAndDetailsShowTheirSourceInsteadOfAMissingRetroSystem() {
        fun source() {
            assertFalse("provider-only game must not request a retro system", shown847(R.string.browser_no_system))
            assertTrue("the exact Android source remains visible", shown847(R.string.unified_provider_android))
        }
        val (providers, game) = details847(available = false, beforeOpen = ::source)
        source()
        assertTrue("presentation never chooses a launch target",
            runBlocking { providers.preference(game) } is ProviderPreferenceRead.Absent)
    }

}
