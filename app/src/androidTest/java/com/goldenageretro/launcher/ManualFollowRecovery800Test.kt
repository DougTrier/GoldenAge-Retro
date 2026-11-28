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
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** New recovery branches only; initial-read methods require independently started operator processes. */
@RunWith(AndroidJUnit4::class)
class ManualFollowRecovery800Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context800 get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val saved800 get() = File(context800.filesDir, ManualFollowStorage.SAVED)
    private val pending800 get() = File(context800.filesDir, ManualFollowStorage.PENDING)

    private fun require800() {
        assertEquals("com.goldenageretro.launcher.proof", context800.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("manual800-mode"))
    }

    private fun mount800(state800: ManualWorkspaceState = ManualWorkspaceState(true),
        save800: (Boolean) -> Boolean = ManualFollow(context800)::save) {
        require800()
        val theme800 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity800 ->
            activity800.setContent { ManualWorkspaceBar(theme800, state800, save800, {}) }
        }
        ui.waitUntil(15_000L) { ui.activity.hasWindowFocus() }
    }

    private fun shown800(text800: String) = ui.onAllNodes(hasText(text800)).fetchSemanticsNodes().isNotEmpty()
    private fun await800(text800: String) { ui.waitUntil(15_000L) { shown800(text800) } }
    private fun click800(text800: String) {
        await800(text800)
        ui.onNode(hasText(text800) and hasClickAction()).performClick()
    }

    private fun block800(name800: String): File {
        val directory800 = File(context800.filesDir, name800 + ".new")
        assertFalse(directory800.exists()); assertTrue(directory800.mkdir())
        return File(directory800, "owned800").also { it.writeText("preserve800") }
    }

    private fun unblock800(canary800: File) {
        assertEquals("preserve800", canary800.readText())
        assertTrue(canary800.delete()); assertTrue(canary800.parentFile!!.delete())
    }

    @Test fun aConfirmedSaveWithFailedRetirementKeepsItsTruthfulStatus() {
        require800(); val store800 = ManualFollow(context800); assertTrue(store800.save(true))
        val canary800 = AtomicReference<File?>(); val calls800 = AtomicInteger()
        try {
            mount800(save800 = { value800 ->
                val kept800 = store800.save(value800)
                if (calls800.incrementAndGet() == 1) {
                    check(kept800); canary800.set(block800(ManualFollowStorage.PENDING))
                }
                kept800
            })
            click800("Follow settings: On")
            await800(context800.getString(R.string.manual798_clear_failed))
            assertEquals("0", saved800.readText()); assertEquals("0", pending800.readText())
            assertTrue(shown800("Follow settings: Off"))
            assertFalse(shown800(context800.getString(R.string.manual798_not_kept)))
            unblock800(canary800.getAndSet(null)!!)
            click800("Try again")
            ui.waitUntil(15_000L) {
                !pending800.exists() && !shown800(context800.getString(R.string.manual798_clear_failed))
            }
            assertEquals(2, calls800.get()); assertEquals("0", saved800.readText())
        } finally { canary800.getAndSet(null)?.let(::unblock800) }
    }

    @Test fun bUseSavedRefusalPreservesTheMarkerUntilExplicitDisposition() {
        require800(); val store800 = ManualFollow(context800); assertTrue(store800.save(true))
        val baseCanary800 = block800(ManualFollowStorage.SAVED)
        var draftCanary800: File? = null; val calls800 = AtomicInteger()
        try {
            mount800(save800 = { calls800.incrementAndGet(); store800.save(it) })
            click800("Follow settings: On"); await800(context800.getString(R.string.manual798_not_kept))
            draftCanary800 = block800(ManualFollowStorage.PENDING)
            click800("Use saved"); await800(context800.getString(R.string.manual798_clear_failed))
            assertEquals("1", saved800.readText()); assertEquals("0", pending800.readText())
            unblock800(draftCanary800); draftCanary800 = null
            click800("Use saved"); await800("Follow settings: On")
            ui.waitUntil(15_000L) {
                !pending800.exists() && !shown800(context800.getString(R.string.manual798_clear_failed))
            }
            assertEquals(1, calls800.get()); assertEquals("1", saved800.readText())
        } finally { draftCanary800?.let(::unblock800); unblock800(baseCanary800) }
    }

    @Test fun cUnreadablePendingBlocksOrdinaryWritesAndAllowsExplicitUseSaved() {
        require800(); assertTrue(ManualFollow(context800).save(true))
        val calls800 = AtomicInteger()
        ManualFollowStorage.restoring(context800) { pending800.writeText("bad-pending800") }
        try {
            mount800(save800 = { calls800.incrementAndGet(); ManualFollow(context800).save(it) })
            await800(context800.getString(R.string.manual798_unreadable))
            assertTrue(ui.onAllNodes(hasText("Follow settings: On") and hasClickAction())
                .fetchSemanticsNodes().isEmpty())
            click800("Try again"); ui.waitForIdle()
            assertEquals("bad-pending800", pending800.readText()); assertEquals("1", saved800.readText())
            assertEquals(0, calls800.get())
            click800("Use saved"); await800("Follow settings: On")
            ui.waitUntil(15_000L) {
                !pending800.exists() && !shown800(context800.getString(R.string.manual798_unreadable))
            }
            assertEquals(0, calls800.get()); assertEquals("1", saved800.readText())
        } finally {
            if (pending800.exists()) {
                assertEquals("bad-pending800", pending800.readText()); assertTrue(pending800.delete())
            }
        }
    }

    @Test fun dUnreadableSavedChoiceDoesNotClaimAKeptValueOrAllowWrites() {
        require800(); assertTrue(ManualFollow(context800).save(true)); val calls800 = AtomicInteger()
        ManualFollowStorage.restoring(context800) { saved800.writeText("bad-saved800") }
        try {
            mount800(save800 = { calls800.incrementAndGet(); ManualFollow(context800).save(it) })
            await800(context800.getString(R.string.manual798_unreadable))
            assertFalse(shown800("Use saved"))
            assertFalse(shown800(context800.getString(R.string.manual798_saved,
                context800.getString(R.string.panels_off))))
            assertTrue(ui.onAllNodes(hasText("Follow settings: Off") and hasClickAction())
                .fetchSemanticsNodes().isEmpty())
            click800("Try again"); ui.waitForIdle()
            assertEquals("bad-saved800", saved800.readText()); assertEquals(0, calls800.get())
        } finally { ManualFollowStorage.restoring(context800) { saved800.writeText("1") } }
    }

    private fun initial800(savedOn800: Boolean, events800: Boolean, expectTopic800: String?,
        expectOpenTopic800: String = "manual.home", recreate800: Boolean = false,
        modify800: ((ManualWorkspaceState) -> ManualWorkspaceState)? = null) {
        require800()
        assertEquals("initial", InstrumentationRegistry.getArguments().getString("manual800-phase"))
        val key800 = context800.filesDir.absolutePath
        assertNull("independent fresh process is required", ManualFollowSelection.peek(key800))
        assertNull("no cached flag may substitute the delayed read", ManualFollowStorage.cached(key800))
        val entered800 = CountDownLatch(1); val release800 = CountDownLatch(1)
        val errors800 = AtomicReference<Throwable?>()
        val holder800 = Thread {
            try {
                ManualFollowStorage.restoring(context800) {
                    saved800.writeText(if (savedOn800) "1" else "0")
                    assertFalse(pending800.exists())
                    entered800.countDown(); check(release800.await(20, TimeUnit.SECONDS))
                }
            } catch (error800: Throwable) { errors800.set(error800) }
        }
        var state800 = ManualWorkspaceState(false).apply { openTopic = "manual.home" }
        try {
            holder800.start(); assertTrue(entered800.await(15, TimeUnit.SECONDS))
            mount800(state800); await800(context800.getString(R.string.manual798_reading))
            if (events800) ui.runOnIdle { state800.opened("scraper"); state800.opened("arrange") }
            assertNull("not authorized before the stored flag arrives", state800.followRequest)
            if (modify800 != null) {
                ui.runOnIdle { state800 = modify800(state800) }
                if (recreate800) ui.activityRule.scenario.recreate()
                mount800(state800)
            }
            release800.countDown(); holder800.join(15_000L)
            assertFalse(holder800.isAlive); assertNull(errors800.get())
            await800(if (savedOn800) "Follow settings: On" else "Follow settings: Off")
            ui.runOnIdle {
                assertEquals("only the latest explicit context may be delivered after the initial read",
                    expectTopic800, state800.followRequest?.topicId)
                assertEquals(expectOpenTopic800, state800.openTopic)
                state800.followRequest = null
            }
            ui.waitForIdle(); assertNull("one-shot request must not reappear", state800.followRequest)
        } finally { release800.countDown(); holder800.join(15_000L); assertFalse(holder800.isAlive) }
    }

    @Test fun eInitialReadAdmitsOnlyTheLatestExplicitContextWhenSavedOn() = initial800(true, true, "manual.arrange")
    @Test fun fInitialReadKeepsTheManualPinnedWhenSavedOff() = initial800(false, true, null)
    @Test fun gInitialReadWithoutContextDoesNotNavigateOnItsOwn() = initial800(true, false, null)

    @Test fun hInitialReadDoesNotEchoAManualOriginGoTo() = initial800(true, true, null) {
        it.apply { goTo("arrange") }
    }

    @Test fun iInitialReadDoesNotDeliverAContextRetiredByBack() = initial800(true, true, null) {
        it.apply { assertTrue(back()) }
    }

    @Test fun jInitialReadDoesNotDeliverAnOlderMappedContextAfterAnUnmappedOne() = initial800(true, true, null) {
        it.apply { opened("storage") }
    }

    @Test fun kInitialReadDoesNotReopenTheAlreadyShownTopic() =
        initial800(true, true, null, expectOpenTopic800 = "manual.arrange") {
            it.apply { openTopic = "manual.arrange" }
        }

    @Test fun lPendingArrivalSurvivesTheRealSaverAndActivityRecreation() =
        initial800(true, true, "manual.arrange", recreate800 = true) { before800 ->
            val saver800 = ManualWorkspaceState.saver(false)
            val saved800 = with(saver800) { SaverScope { true }.save(before800) }!!
            assertEquals(listOf("@manual-follow-loading-v1", "arrange", "MANUAL", "0", "scraper", "arrange"), saved800)
            saver800.restore(saved800)!!.apply { openTopic = before800.openTopic }
        }

    @Test fun mALegacySavedRouteDoesNotBecomeAnExplicitArrival() = initial800(true, false, null) {
        ManualWorkspaceState.saver(false).restore(listOf("MANUAL", "0", "arrange"))!!.apply {
            openTopic = "manual.home"
        }
    }

    @Test fun nMismatchedOrManualOriginMetadataCannotAuthorizeAnArrival() {
        val saver800 = ManualWorkspaceState.saver(false)
        assertNull(saver800.restore(listOf("@manual-follow-loading-v1", "arrange")))
        val manual800 = ManualWorkspaceSaved.read(
            listOf("@manual-follow-loading-v1", "arrange", "SETTINGS", "1", "arrange"))!!
        assertTrue(manual800.fromGoTo); assertNull(manual800.arrival)
        initial800(true, false, null) {
            saver800.restore(listOf("@manual-follow-loading-v1", "scraper", "MANUAL", "0", "arrange"))!!.apply {
                openTopic = "manual.home"
            }
        }
    }
}
