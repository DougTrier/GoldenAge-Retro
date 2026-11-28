/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.system.Os
import android.view.ViewTreeObserver
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperPage
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Three finite private roots; exact proof-app teardown is owned by the external operator. */
@RunWith(AndroidJUnit4::class)
class ScraperRecovery764Test {
    @get:Rule val ui764 = createEmptyComposeRule()
    private val real764 = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var scenario764: ActivityScenario<MainActivity>
    private val lostFocus764 = AtomicBoolean(false)
    private val focusObserver764 = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus764 ->
        if (!hasFocus764) lostFocus764.set(true)
    }

    @Before fun admit764BeforeAnyActivityOrFixture() {
        assertEquals("com.goldenageretro.launcher.proof", real764.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("scraper764-mode"))
        scenario764 = ActivityScenario.launch(Intent(real764, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN; addCategory(Intent.CATEGORY_LAUNCHER)
        })
        val counter764 = File(real764.noBackupFilesDir, "startup-failures")
        val marker764 = File(real764.noBackupFilesDir, "known-good-generation")
        val library764 = real764.getString(R.string.browser_search)
        ui764.waitUntil(20000) {
            ui764.onAllNodesWithText(library764).fetchSemanticsNodes().isNotEmpty() &&
                counter764.isFile && counter764.readText() == "0" && marker764.isFile
        }
        ui764.waitUntil(15000) {
            var present764 = false
            scenario764.onActivity { present764 = it.hasWindowFocus() }
            present764
        }
        scenario764.onActivity {
            assertTrue("Main must be focused at admission", it.hasWindowFocus())
            it.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(focusObserver764)
        }
    }

    @After fun unmount764BeforeOperatorTeardown() {
        if (this::scenario764.isInitialized) {
            scenario764.onActivity {
                it.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focusObserver764)
                it.setContent {}
            }
            ui764.waitForIdle()
            scenario764.close()
        }
    }

    private class Fixture764(real764: Context) {
        val directory764 = File(real764.noBackupFilesDir,
            "scraper-recovery-proof764-" + UUID.randomUUID().toString()).apply { check(mkdir()) }
        val context764 = object : ContextWrapper(real764) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory764
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(directory764, name)
                val candidate764 = File(name).canonicalFile
                require(File(name).isAbsolute && candidate764.toPath().startsWith(directory764.canonicalFile.toPath()))
                require(candidate764.name in setOf("database.db", "journal.db"))
                return candidate764
            }
        }
        val login764 = ScraperLogin(context764, "goldenage.scraper.proof764." + UUID.randomUUID().toString())
    }

    private fun retained764(fixture764: Fixture764): File {
        val parent764 = File(fixture764.directory764, "credential-vault")
        Os.mkdir(parent764.path, 448)
        return File(parent764, "v1").also { Os.mkdir(it.path, 448) }
    }

    private fun <T> required764(result764: CredentialResult<T>): T {
        return when (result764) {
            is CredentialResult.Success -> result764.value
            else -> throw AssertionError("Protected credential operation must succeed")
        }
    }

    private fun focused764() {
        var present764 = false
        scenario764.onActivity { present764 = it.hasWindowFocus() }
        assertFalse("Main lost window focus after admission", lostFocus764.get())
        assertTrue("Main must still own window focus", present764)
    }

    private fun show764(fixture764: Fixture764) {
        val theme764 = ThemeResolver.bundled().resolve(emptyMap()).theme
        scenario764.onActivity { activity764 -> activity764.setContent {
            CompositionLocalProvider(LocalContext provides fixture764.context764) {
                ScraperPage(theme764, fixture764.login764)
            }
        } }
        ui764.waitForIdle()
        focused764()
    }

    private fun shown764(words764: String) {
        ui764.waitUntil(15000) { ui764.onAllNodesWithText(words764).fetchSemanticsNodes().isNotEmpty() }
        ui764.onNodeWithText(words764).assertIsDisplayed()
    }

    @Test fun explicitResetRetainsLegacyIdentityAndPermitsFreshSyntheticLogin() = runBlocking {
        val fixture764 = Fixture764(real764)
        val old764 = retained764(fixture764)
        val before764 = Os.lstat(old764.path)
        assertTrue(fixture764.login764.observe() is CredentialResult.Failure)
        assertFalse(File(fixture764.directory764, "credential-vault/v2").exists())
        val reset764 = required764(fixture764.login764.reset())
        assertNull(reset764.problem); assertFalse(reset764.signedIn)
        assertEquals(before764.st_ino, Os.lstat(old764.path).st_ino)
        assertEquals(before764.st_mode, Os.lstat(old764.path).st_mode)
        assertTrue(requireNotNull(old764.list()).isEmpty())
        val unsigned764 = required764(fixture764.login764.observe())
        required764(fixture764.login764.save(unsigned764, "synthetic-reset764", "synthetic-password764"))
        val entered764 = required764(fixture764.login764.observe())
        assertTrue(entered764.signedIn)
        assertEquals("synthetic-password764", required764(fixture764.login764.use(entered764) { it.password }))
        focused764()
    }

    @Test fun visibleResetReturnsToSignInAndKeepsTheRetainedRoot() {
        val fixture764 = Fixture764(real764)
        val old764 = retained764(fixture764)
        val before764 = Os.lstat(old764.path)
        show764(fixture764)
        val error764 = fixture764.context764.getString(R.string.scraper_credentials_unavailable)
        shown764(error764)
        val reset764 = fixture764.context764.getString(R.string.scraper_reset)
        focused764()
        ui764.onNodeWithText(reset764).performScrollTo().assertIsDisplayed().performClick()
        shown764(fixture764.context764.getString(R.string.scraper_details_empty))
        ui764.onAllNodesWithText(error764).assertCountEquals(0)
        ui764.onAllNodesWithText(reset764).assertCountEquals(0)
        ui764.onNodeWithText(fixture764.context764.getString(R.string.scraper_sign_in)).assertIsDisplayed()
        assertEquals(before764.st_ino, Os.lstat(old764.path).st_ino)
        assertEquals(before764.st_mode, Os.lstat(old764.path).st_mode)
        runBlocking {
            val state764 = required764(fixture764.login764.observe())
            assertNull(state764.problem); assertFalse(state764.signedIn)
        }
        focused764()
    }

    @Test fun retryAfterFailedReadRetainsTypedUsernameWithoutSigningIn() {
        val fixture764 = Fixture764(real764)
        val original764 = Os.stat(fixture764.directory764.path).st_mode and 511
        try {
            Os.chmod(fixture764.directory764.path, 504)
            show764(fixture764)
            shown764(fixture764.context764.getString(R.string.scraper_credentials_unavailable))
            focused764()
            ui764.onAllNodes(hasSetTextAction())[0].performTextInput("synthetic-draft764")
            Os.chmod(fixture764.directory764.path, original764)
            focused764()
            ui764.onNodeWithText(fixture764.context764.getString(R.string.scraper_sign_in))
                .performScrollTo().performClick()
            shown764(fixture764.context764.getString(R.string.scraper_details_empty))
            ui764.onAllNodes(hasSetTextAction())[0].assertTextEquals("synthetic-draft764")
            runBlocking { assertFalse(required764(fixture764.login764.observe()).signedIn) }
            focused764()
        } finally { Os.chmod(fixture764.directory764.path, original764) }
    }
}
