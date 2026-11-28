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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ManualCatalogFacts
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRelease
import com.goldenageretro.persistence.ManualRestored
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline797: actual FoundationShell, workspace and reader; owned delayed durable Manual slot only. */
@RunWith(AndroidJUnit4::class)
class ManualFollowUi797Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private inner class Fixture797(private val query797: String) : AutoCloseable {
        private val context797 = InstrumentationRegistry.getInstrumentation().targetContext
        private val workspace797 = UUID.randomUUID()
        private val parent797 = SupervisorJob()
        private val errors797 = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val entered797 = AtomicBoolean()
        val release797 = CompletableDeferred<Unit>()
        var reading797: ManualReading? = null
        private val facts797: ManualCatalogFacts
        private val session797: ManualPlaces
        private val keeper797: ManualPlaceKeeper

        init {
            assertEquals("com.goldenageretro.launcher.proof", context797.packageName)
            assertEquals("operator", InstrumentationRegistry.getArguments().getString("manual797-mode"))
            assertTrue(ManualFollow(context797).save(true))
            val ready797 = when (val catalog797 = ManualSearchTopics.catalog(context797.resources)) {
                is ManualCatalog.Ready -> catalog797
                else -> error("bundled Manual catalog is unavailable")
            }
            facts797 = ManualCatalogFacts(MANUAL_CONTENT_REVISION, ready797.index.topics.map { it.id })
            session797 = runBlocking {
                when (val opened797 = ManualPlaces.open(context797, workspace797)) {
                    is ManualPlacesOpen.Opened -> opened797.places
                    else -> error("owned Manual slot cannot open")
                }
            }
            val handler797 = CoroutineExceptionHandler { _, error797 -> errors797 += error797 }
            keeper797 = ManualPlaceKeeper({
                entered797.set(true)
                release797.await()
                ManualPlaces.open(context797, workspace797)
            }, CoroutineScope(parent797 + Dispatchers.Main.immediate + handler797))
        }

        fun show797() {
            val theme797 = ThemeResolver.bundled().resolve(emptyMap()).theme
            ui.activityRule.scenario.onActivity { activity797 ->
                activity797.setContent {
                    CompositionLocalProvider(LocalManualPlaceKeeper provides keeper797,
                        LocalManualReadingProbe provides { value797 -> reading797 = value797 }) {
                        FoundationShell(theme797, openHomeSettings = { false })
                    }
                }
            }
            val tab797 = hasText("Manual") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            ui.onNode(tab797).assertIsDisplayed().performClick()
            ui.waitUntil(WAIT797) { entered797.get() }
            if (query797.isNotEmpty()) {
                ui.onNode(hasSetTextAction()).performTextReplacement(query797)
            }
        }

        fun awaitQuery797() {
            ui.waitUntil(WAIT797) {
                runBlocking {
                    val restored797 = session797.restore(facts797)
                    restored797 is ManualRestored.Place && restored797.place.query == query797
                }
            }
        }

        override fun close() {
            release797.complete(Unit)
            ui.activityRule.scenario.onActivity { it.setContent { } }
            runBlocking {
                assertTrue("owned keeper closes", keeper797.close(WAIT797))
                parent797.cancelAndJoin()
                withTimeout(WAIT797) { session797.drain() }
                assertEquals(ManualRelease.Released, session797.release())
            }
            assertTrue("owned keeper has no unhandled error", errors797.isEmpty())
        }
    }

    private fun click797(text797: String, reveal797: Boolean = true) {
        var match797 = hasText(text797) and hasClickAction()
        if (text797 == "Arrange your screens" || text797 == "Back to Settings") {
            val half797 = ui.runOnIdle { ui.activity.window.decorView.width / 2f }
            match797 = match797 and SemanticsMatcher("inside the right Settings pane") {
                it.boundsInRoot.left >= half797
            }
        }
        val node797 = ui.onNode(match797)
        if (reveal797) node797.performScrollTo()
        node797.assertIsDisplayed().performClick()
    }

    private fun exists797(text797: String): Boolean =
        ui.onAllNodes(hasText(text797)).fetchSemanticsNodes().isNotEmpty()

    private fun queueArrange797(fixture797: Fixture797) {
        fixture797.show797()
        click797("Arrange your screens")
        assertFalse("restore is still held when the actual setting queues help", fixture797.release797.isCompleted)
    }

    @Test fun pausingFollowCancelsHelpBeforeTheRealReaderRestores() {
        Fixture797(QUERY797).use { fixture797 ->
            queueArrange797(fixture797)
            val inverse797 = InstrumentationRegistry.getArguments().getString("manual797-inverse") == "operator"
            if (!inverse797) click797("Follow settings: On")
                fixture797.release797.complete(Unit)
            fixture797.awaitQuery797()
            ui.waitUntil(WAIT797) { exists797(QUERY797) }
            ui.waitForIdle()
            assertFalse("paused help must not open an article after the held real restore", exists797("Back to topics"))
            assertFalse("paused help must not gain a Go to action", exists797("Go to Arrange your screens"))
            assertTrue("Off is visible after restore", exists797("Follow settings: Off"))
        }
    }

    @Test fun anUnpausedQueuedRequestActuallyOpensAfterTheSameHeldRestore() {
        Fixture797(QUERY797).use { fixture797 ->
            queueArrange797(fixture797)
                fixture797.release797.complete(Unit)
            ui.waitUntil(WAIT797) { exists797(QUERY797) && exists797("Go to Arrange your screens") }
            fixture797.awaitQuery797()
            assertTrue("the delivery control opens an actual article", exists797("Back to topics"))
            assertTrue("the delivery control leaves Follow On", exists797("Follow settings: On"))
        }
    }

    @Test fun reopeningTheSameSettingKeepsTheActualNonzeroReaderPlace() {
        Fixture797("").use { fixture797 ->
            queueArrange797(fixture797)
                fixture797.release797.complete(Unit)
            ui.waitUntil(WAIT797) {
                exists797("Go to Arrange your screens") && fixture797.reading797?.anchorPending == false
            }
            val reader797 = requireNotNull(fixture797.reading797)
            runBlocking {
                withTimeout(WAIT797) {
                    withContext(Dispatchers.Main.immediate) { reader797.scroll.scrollTo(OFFSET797) }
                }
            }
            ui.waitForIdle()
            val anchors797 = ui.runOnIdle { reader797.anchorRequests }
            assertEquals("nonzero scroll prerequisite", OFFSET797, ui.runOnIdle { reader797.scroll.value })
            click797("Back to Settings", reveal797 = false)
            click797("Arrange your screens", reveal797 = false)
            ui.waitForIdle()
            assertSame("same actual reader instance", reader797, fixture797.reading797)
            assertEquals("same setting never requests a fresh article anchor", anchors797,
                ui.runOnIdle { reader797.anchorRequests })
            assertEquals("same setting retains the measured nonzero place", OFFSET797,
                ui.runOnIdle { reader797.scroll.value })
            assertTrue("the same article remains open", exists797("Back to topics"))
        }
    }

    private companion object {
        const val WAIT797 = 15_000L
        const val QUERY797 = "zxq797unmatched"
        const val OFFSET797 = 100
    }
}
