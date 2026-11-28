/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.scrape.LoginPayload
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real page/theme with exact synthetic storage, never the device's actual login. */
@RunWith(AndroidJUnit4::class)
class ScraperPageTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private fun show(f: ScraperLoginFixture) {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides f.context) { ScraperPage(theme, f.login) }
        } }
    }
    private fun close(f: ScraperLoginFixture) {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        runBlocking { f.observe(); f.finish() }
    }

    @Test fun missingKeyIsVisibleAndExplicitSignOutRecoversWithoutShowingAStoredPassword() {
        val f = ScraperLoginFixture()
        try {
            f.legacy(checkNotNull(LoginPayload.encode("synthetic-ui", "test-ui-password")))
            f.keys().deleteEntry(f.alias)
            show(f)
            val error = f.context.getString(R.string.scraper_credentials_unavailable)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(error).assertIsDisplayed()
            ui.onAllNodesWithText("test-ui-password", substring = true).assertCountEquals(0)
            // With Reset sign-in offered as well, Sign out can sit past the edge of the scrolling action row.
            ui.onNodeWithText(f.context.getString(R.string.scraper_sign_out)).performScrollTo().performClick()
            val empty = f.context.getString(R.string.scraper_details_empty)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
            assertFalse(f.file.exists()); assertFalse(f.keys().containsAlias(f.alias))
            runBlocking { assertFalse(f.observe().signedIn) }
        } finally { close(f) }
    }

    /** Retry after a refused synthetic parent never contacts the provider or treats refusal as signed out. */
    @Test fun signInAfterAnUnavailableReadRetriesTheProtectedStoreWithoutDiscardingTheDraft() {
        val f = ScraperLoginFixture()
        val originalMode = android.system.Os.stat(f.root.path).st_mode and 511
        try {
            android.system.Os.chmod(f.root.path, 504) // 0770: intentionally invalid, disposable fixture only.
            show(f)
            val error = f.context.getString(R.string.scraper_credentials_unavailable)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodes(hasSetTextAction())[0].performTextInput("synthetic-retry-user")
            // Restore only this fixture. A Sign in press must inspect again, never silently return at observed=null.
            android.system.Os.chmod(f.root.path, originalMode)
            ui.onNodeWithText(f.context.getString(R.string.scraper_sign_in)).performClick()
            val empty = f.context.getString(R.string.scraper_details_empty)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodes(hasSetTextAction())[0].assertTextEquals("synthetic-retry-user")
            runBlocking { assertFalse(f.observe().signedIn) }
        } finally {
            android.system.Os.chmod(f.root.path, originalMode)
            close(f)
        }
    }

    /**
     * IMP-17.01 finding: an unopenable store used to offer only Try again while the message said to sign
     * out, which was hidden. Reset sign-in is now the visible way out, and the page returns to sign-in.
     */
    @Test fun anUnopenableStoreOffersResetSignInAndReturnsToSignIn() {
        val f = ScraperLoginFixture()
        try {
            val v1 = java.io.File(f.root, "credential-vault/v1")
            android.system.Os.mkdir(v1.parentFile!!.path, 448); android.system.Os.mkdir(v1.path, 448)
            show(f)
            val error = f.context.getString(R.string.scraper_credentials_unavailable)
            val reset = f.context.getString(R.string.scraper_reset)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodesWithText(f.context.getString(R.string.scraper_sign_out)).assertCountEquals(0)
            ui.onNodeWithText(f.context.getString(R.string.try_again)).assertIsDisplayed()
            ui.onNodeWithText(reset).assertIsDisplayed().performClick()
            val empty = f.context.getString(R.string.scraper_details_empty)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(empty).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodesWithText(error).assertCountEquals(0)
            ui.onAllNodesWithText(reset).assertCountEquals(0)
            ui.onNodeWithText(f.context.getString(R.string.scraper_sign_in)).assertIsDisplayed()
            assertTrue("the retained root is kept", v1.isDirectory)
            runBlocking { val state = f.observe(); assertNull(state.problem); assertFalse(state.signedIn) }
        } finally { close(f) }
    }

    @Test fun migratedAccountShowsItsNameButNeverPrefillsItsStoredPassword() {
        val f = ScraperLoginFixture()
        try {
            f.legacy(checkNotNull(LoginPayload.encode("synthetic-ui", "test-ui-password")))
            show(f)
            ui.waitUntil(15_000) {
                ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size == 2 &&
                    ui.onAllNodesWithText("synthetic-ui").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onAllNodes(hasSetTextAction())[1].assertTextEquals("")
            ui.onAllNodesWithText("test-ui-password", substring = true).assertCountEquals(0)
            ui.onNodeWithText(f.context.getString(R.string.scraper_sign_out)).assertIsDisplayed()
            assertFalse(f.file.exists())
        } finally { close(f) }
    }
}
