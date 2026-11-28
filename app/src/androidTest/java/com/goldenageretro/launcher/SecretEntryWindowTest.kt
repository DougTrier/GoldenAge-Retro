/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import com.goldenageretro.launcher.scrape.SignInField
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.launcher.scrape.ScreenScraperCredentials
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Secret entry (SECURITY-DESIGN.md "Sensitive UI"; IMP-17.03, baseline 493; INV-113/199): the window a secret field is
 * drawn in is FLAG_SECURE exactly while the field is shown, and ordinary again when it leaves, so normal launcher screens
 * keep their screenshots. The flag is read from the real activity window; nothing is captured, typed or signed in.
 * Window flags prove what Android was asked for, not that every vendor capture path honours it.
 */
@RunWith(AndroidJUnit4::class)
class SecretEntryWindowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun secure(): Boolean = ui.runOnUiThread {
        (ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    }

    private fun settle() { ui.waitForIdle() }

    private fun clearContent() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
        settle()
    }

    /** Whether this system keeps FLAG_SECURE when asked; the window is left as it was. */
    private fun securable(): Boolean = ui.runOnUiThread {
        val window = ui.activity.window
        val had = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val kept = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (!had) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        kept
    }

    /**
     * The window cases need a system that keeps FLAG_SECURE (INV-570): some refuse it outright (October 15, 2026: on the
     * AYN Thor addFlags left it clear), and there the password field's notice is what is checked instead.
     */
    private fun assumeSecurable() =
        assertTrue("prerequisite: this system keeps FLAG_SECURE when asked; it refused it", securable())

    private val refused get() = ui.activity.getString(R.string.secret_window_refused)

    private fun noticeShown() = ui.onAllNodesWithText(refused).fetchSemanticsNodes().isNotEmpty()

    @Test fun aSecretFieldSecuresItsWindowOnlyWhileShown() {
        clearContent()
        assumeSecurable()
        assertFalse("an ordinary launcher screen is not secure", secure())
        var shown by mutableStateOf(true)
        ui.activityRule.scenario.onActivity { it.setContent { if (shown) secretWindowWhileShown() } }
        settle()
        assertTrue("the window is secure while the secret field is shown", secure())
        ui.runOnUiThread { shown = false }
        settle()
        assertFalse("the window is ordinary again once the secret field leaves", secure())
    }

    @Test fun theLastOfTwoSecretFieldsReleasesTheWindow() {
        clearContent()
        assumeSecurable()
        var first by mutableStateOf(true)
        var second by mutableStateOf(true)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                if (first) secretWindowWhileShown()
                if (second) secretWindowWhileShown()
            }
        }
        settle()
        assertTrue(secure())
        ui.runOnUiThread { first = false }
        settle()
        assertTrue("one secret field still shown keeps the window secure", secure())
        ui.runOnUiThread { second = false }
        settle()
        assertFalse(secure())
    }

    @Test fun aWindowThatWasAlreadySecureStaysSecure() {
        clearContent()
        assumeSecurable()
        ui.runOnUiThread { ui.activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        try {
            var shown by mutableStateOf(true)
            ui.activityRule.scenario.onActivity { it.setContent { if (shown) secretWindowWhileShown() } }
            settle()
            ui.runOnUiThread { shown = false }
            settle()
            assertTrue("only a flag the secret field added is ever cleared", secure())
        } finally {
            ui.runOnUiThread { ui.activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
    }

    /**
     * The real ScreenScraper page on the existing never-signed-in fixture context: its password field secures the
     * window, and leaving the page releases it. A build without ScreenScraper credentials has no password field, which
     * is returned as a missing capability rather than a pass.
     */
    /**
     * The closed page's own read can still hold the store on a slower device (the Odin, 2026-10-10). Busy is a
     * temporary refusal that changes nothing, so the check waits it out, within a bound, instead of reading it as a
     * failure; any other answer is judged as before.
     */
    private suspend fun observeOutlastingBusy(owned: ScraperGenreSignOutFixture): ScraperLogin.Observed {
        val deadline = android.os.SystemClock.elapsedRealtime() + 15_000
        while (true) {
            val result = owned.login.observe()
            val busy = (result as? CredentialResult.Failure)?.reason == CredentialFailure.Busy
            if (!busy || android.os.SystemClock.elapsedRealtime() >= deadline) {
                return ScraperLoginFixture.ok(result).also { owned.retainRecovered(it) }
            }
            kotlinx.coroutines.delay(100)
        }
    }

    @Test fun theScreenScraperPasswordPageSecuresItsWindowUntilItCloses() {
        val owned = ScraperGenreSignOutFixture()
        var primary: Throwable? = null
        try {
            clearContent()
            assertFalse(secure())
            ui.activityRule.scenario.onActivity {
                it.setContent { CompositionLocalProvider(LocalContext provides owned.context) { ScraperPage(theme) } }
            }
            settle()
            if (!ScreenScraperCredentials.available) {
                assertFalse("no password field, so nothing to secure", secure())
                throw AssertionError("MISSING_CAPABILITY: this build has no ScreenScraper credentials, so the " +
                    "password field does not exist and its secure window cannot be qualified on it")
            }
            if (securable()) {
                assertTrue("the ScreenScraper page with its password field is secure", secure())
                assertFalse("a secure page shows no refusal notice", noticeShown())
            } else {
                // INV-570: a system that refuses the flag is said so on the password field, never passed off as secure.
                assertTrue("the password field says this system does not hide the page", noticeShown())
            }
            clearContent()
            assertFalse("closing the page releases the window", secure())
        } catch (failure: Throwable) {
            primary = failure; throw failure
        } finally {
            try {
                clearContent()
                runBlocking {
                    val after = observeOutlastingBusy(owned)
                    try {
                        assertFalse("still unsigned in", after.signedIn)
                        assertEquals("still never configured", 0L, after.snapshot.revision)
                    } finally { owned.finish() }
                }
            } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    /**
     * INV-570, on every system: where the system refuses FLAG_SECURE (simulated here by asking for nothing, as the Thor
     * answers), the password field says the page is not hidden from captures, and the window is not presented as
     * secure. With the flag kept, no notice is shown.
     */
    @Test fun aSystemThatRefusesTheFlagIsToldOnThePasswordField() {
        clearContent()
        val asked = SecretWindows.add
        try {
            SecretWindows.add = { }
            ui.activityRule.scenario.onActivity {
                it.setContent { com.goldenageretro.launcher.scrape.SignInField(theme, "Password", "", true) { } }
            }
            settle()
            assertTrue("the refusal is said on the password field", noticeShown())
            assertFalse("and the window is not presented as secure", secure())
        } finally {
            SecretWindows.add = asked
            clearContent()
        }
        if (securable()) {
            ui.activityRule.scenario.onActivity {
                it.setContent { com.goldenageretro.launcher.scrape.SignInField(theme, "Password", "", true) { } }
            }
            settle()
            assertFalse("a kept flag shows no notice", noticeShown())
            assertTrue("and the window is secure", secure())
            clearContent()
        }
    }

    /**
     * INV-760: a hidden entry is shown only on request and hidden again. Found on the Thor, 2026-11-03: Doug typed a stream
     * key and could not tell what he had typed. The typed text here is a made-up test value, never a real key.
     */
    @Test fun aHiddenEntryIsShownOnlyOnRequest() {
        clearContent()
        val typed = "test-value-0000"
        ui.activityRule.scenario.onActivity { it.setContent { SignInField(theme, "Stream key", typed, secret = true) { } } }
        settle()
        // What is drawn is compared, since the text is in the accessibility tree either way and Compose keeps the field's
        // password mark after its display changes: Show draws something else, Hide draws the hidden entry again.
        fun drawn() = ui.onAllNodes(hasSetTextAction())[0].captureToImage().asAndroidBitmap()
        val hidden = drawn()
        ui.onAllNodesWithText(ui.activity.getString(R.string.secret_show))[0].performClick()
        settle()
        assertFalse("Show draws what was typed, not the hidden entry", drawn().sameAs(hidden))
        ui.onAllNodesWithText(ui.activity.getString(R.string.secret_hide))[0].performClick()
        settle()
        assertTrue("Hide draws the hidden entry again", drawn().sameAs(hidden))
        clearContent()
    }
}
