/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.security.CredentialResult
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Library395/397: actual Activity recreation, with one synthetic heard return seeded only on the first composition.
 * The new Activity receives no query argument. An owned suspended scrape input exercises real process-job ownership
 * after the local credential read and before any network work; no recognizer, personal library or provider download is
 * used.
 *
 * Since 47355436 (October 23) a batch run's first input step is [BatchScrapeInput.seal], which fixes its targets
 * before any request; `prepare` is no longer called. The input therefore holds in `seal` (INV-660, baseline 1061): a
 * hold in `prepare` waited for a step that never comes, and the case failed on every target.
 */
@RunWith(AndroidJUnit4::class)
class HeardQueryRecreationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val field = hasContentDescription("search")
    private var fixture: GenreEditorFixture? = null
    private var application: Application? = null
    private var callbacks: Application.ActivityLifecycleCallbacks? = null
    private var scrape: SuspendedInput? = null
    private var vault: ScraperLoginFixture? = null
    private var attached: Activity? = null
    private val attachments = AtomicInteger()

    @After fun detach() {
        callbacks?.let { application?.unregisterActivityLifecycleCallbacks(it) }
        scrape?.let { input ->
            BatchScrape.stop()
            input.release()
            ui.waitUntil(30_000) { input.closed.get() }
            BatchScrape.dismiss()
        }
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
        vault?.let { kotlinx.coroutines.runBlocking { it.finish() } }
        attached = null
    }

    private fun attach(activity: MainActivity, origin: LocalReturn? = null) {
        if (attached === activity) return
        attached = activity
        attachments.incrementAndGet()
        val owned = checkNotNull(fixture)
        activity.setContent {
            CompositionLocalProvider(LocalContext provides owned.context, LocalActivityResultRegistryOwner provides activity) {
                LibraryBrowser(theme, restore = origin, onOpenFolders = {})
            }
        }
    }

    private fun text() = ui.onNode(field, useUnmergedTree = true).fetchSemanticsNode().config
        .getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun seedOnce() {
        val owned = GenreEditorFixture()
        fixture = owned
        // The existing matcher permits one spelling slip: "00" matches this fixture's "0", while its other
        // one-digit titles need two slips. Prove that prerequisite through the real pure matcher before using UI.
        val pool = com.goldenageretro.persistence.SearchPool(owned.games.map {
            com.goldenageretro.persistence.SearchGame(it.gameId.toString(), checkNotNull(it.title), "")
        })
        val query = com.goldenageretro.persistence.SearchInterpreter.parse("Harbor 00", pool)
        assertEquals(listOf(owned.games[0].gameId.toString()),
            com.goldenageretro.persistence.SearchMatcher.all(query, pool).map { it.game.gameId })
        application = ui.activity.application
        val observer = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity) attach(activity)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        callbacks = observer
        application?.registerActivityLifecycleCallbacks(observer)
        ui.runOnUiThread { attach(ui.activity,
            LocalReturn("LIBRARY", "", "Harbor 00", heard = true, scope = LocalSearchScope.GAMES)) }
        ui.waitUntil(30_000) { text() == "Harbor 00" }
        try {
            ui.waitUntil(30_000) { ui.onAllNodes(hasText("1 game found")).fetchSemanticsNodes().size == 1 }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val labels = ui.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            throw AssertionError("owned fictional prerequisite labels: $labels", failure)
        }
    }

    @Test fun recreationKeepsHeardFilterAndTheSameActiveScrapeInput() {
        seedOnce()
        assertNull("prerequisite: no earlier scrape on this disposable target", BatchScrape.progress.value)
        val input = SuspendedInput()
        val context = checkNotNull(fixture).context
        // The run reads the vault first (a local read, no request). This case owns a synthetic vault
        // (ScraperLoginFixture), whose keys it removes afterwards: GenreEditorFixture's context does not give the vault
        // the private folders it requires (RecoveryRequired on emulator-5554, October 30). Asserted, so a refusal is
        // named rather than waited on.
        val owned = ScraperLoginFixture().also { vault = it }
        val login = owned.login
        val read = kotlinx.coroutines.runBlocking { login.observe() }
        val problem = (read as? CredentialResult.Failure)?.reason ?: (read as? CredentialResult.Success)?.value?.problem
        assertTrue("owned vault precondition failed: $problem", read is CredentialResult.Success && problem == null)
        // A run must choose something (ScrapeRunOptions: a role or details); details only, as ScrapeCheckpoint973Test.
        // The input holds the run at seal(), before any request, so nothing is asked of ScreenScraper.
        assertTrue(BatchScrape.start(context, "fictional artwork job", input,
            ScrapeChoice.Choice(emptySet(), details = true), login))
        scrape = input
        try {
            ui.waitUntil(30_000) { input.seals.get() == 1 }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("the run did not reach its first input step: ${BatchScrape.progress.value}", failure)
        }
        val before = BatchScrape.progress.value
        ui.activityRule.scenario.recreate()
        ui.waitUntil(30_000) { attachments.get() == 2 }
        ui.waitForIdle()
        assertEquals("heard presentation survives actual Activity recreation without reseeding", "Harbor 00", text())
        try {
            // An active scrape legitimately replaces the normal count footer with its progress strip. Assert the
            // actual filtered card instead: one of nine games matches; broad browse would expose more cards.
            ui.waitUntil(30_000) { ui.onAllNodes(hasContentDescription("Open ", substring = true))
                .fetchSemanticsNodes().size == 1 }
            assertEquals("the remaining card is the exact filtered game", 1,
                ui.onAllNodes(hasText(checkNotNull(fixture).games[0].title!!)).fetchSemanticsNodes().size)
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val labels = ui.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
                .fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            throw AssertionError("owned fictional post-recreation labels: $labels", failure)
        }
        assertSame("rotation does not replace or restart the scrape", before, BatchScrape.progress.value)
        assertEquals("rotation does not seal the targets again", 1, input.seals.get())
        assertFalse("rotation does not close the active input", input.closed.get())
        assertEquals("no game view or automatic launch", 0, ui.onAllNodes(hasText("Close")).fetchSemanticsNodes().size)
    }

    @Test fun clearingHeardWordsRemainsClearedAfterRecreation() {
        seedOnce()
        ui.onNode(hasText("Clear")).performClick()
        ui.waitUntil(30_000) { text().isEmpty() }
        ui.activityRule.scenario.recreate()
        ui.waitUntil(30_000) { attachments.get() == 2 }
        ui.waitForIdle()
        assertEquals("rotation cannot revive explicitly cleared heard words", "", text())
    }

    @Test fun destroyingTheMemoryOwnerDropsHeardWordsAndANewOwnerStartsEmpty() {
        val first = HeardQueryMemory()
        val owner = ViewModelStore()
        ui.runOnUiThread {
            owner.put("heard", first)
            first.words.value = "Harbor"
            owner.clear()
        }
        assertNull("permanent owner destruction clears the retained words", first.words.value)
        assertNull("independent owner has no process-restored query", HeardQueryMemory().words.value)
    }

    private class SuspendedInput : BatchScrapeInput {
        override val total = 9
        val seals = AtomicInteger()
        val closed = AtomicBoolean()
        private val hold = CompletableDeferred<Unit>()
        /** Holds the run at its first input step, before any request; released at the end, it seals nothing. */
        override suspend fun seal(context: android.content.Context, provider: ScrapeRunProvider): LibraryCapturedSnapshot? {
            seals.incrementAndGet(); hold.await(); return null
        }
        fun release() { hold.complete(Unit) }
        override suspend fun next(): BatchScrapeInput.Item? = error("network/input consumption is not authorized")
        override fun close() { closed.set(true) }
    }
}
