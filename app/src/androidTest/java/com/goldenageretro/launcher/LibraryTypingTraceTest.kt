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
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The typing trace's own honesty and bounds (baseline 185): it keeps at most its limit and counts what it refused; a
 * page with no search field is reported with no field and no words, never invented ones; a report that runs while a
 * case fails never replaces that failure, even when the failure's own message cannot be read. On MainActivity's
 * real window; nothing touches focus, keyboard or store. 185 R1 adds: a setup that changes touch mode and fails still
 * puts the prior mode back; a field query refused for want of any Compose hierarchy is reported unreadable, never as
 * an absence; and a report whose own fallback fails still never replaces the failure. 187: every identity check runs
 * first as a Boolean, so a mismatch never renders an unreadable failure (JUnit's assertSame would), with the original
 * assertSame kept after it; touch mode is changed genuinely, by real input, and its actual prior state is restored
 * and observed on success, on a failing setup and on a failing report; a failing restoration never replaces the
 * block's failure, and fails a block that succeeded.
 */
@RunWith(AndroidJUnit4::class)
class LibraryTypingTraceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mode = LibraryTouchMode(ui)

    private fun empty() {
        ui.activityRule.scenario.onActivity { it.setContent { Box(Modifier.size(SIDE.dp)) } }
        ui.waitForIdle()
    }

    /** The page's root: an empty page, so a touch on its middle lands on nothing that acts. */
    private fun root(): SemanticsNode = ui.onMainRoot().fetchSemanticsNode()

    /** The window's own touch mode changed by real input (187): a touch enters it, a D-pad key leaves it. */
    private fun changeGenuinely(prior: Boolean) {
        if (prior) mode.key(KeyEvent.KEYCODE_DPAD_RIGHT, "the setup") else mode.touch(root(), "the setup")
    }

    // 01
    @Test fun observationsBeyondTheLimitAreCountedAsDropped() {
        empty()
        val trace = LibraryTypingTrace(ui, limit = 2)
        repeat(MOMENTS) { trace.observe("moment $it") }
        assertEquals("the trace keeps at most its limit", 2, trace.all().size)
        assertEquals("every refused observation is counted", MOMENTS - 2, trace.dropped)
    }

    // 02
    @Test fun aPageWithoutTheFieldIsReportedWithoutOne() {
        empty()
        val seen = checkNotNull(LibraryTypingTrace(ui).observe("no field")) { "prerequisite: an observation" }
        assertEquals("no search field is counted", 0, seen.fields)
        assertNull("no field id is invented", seen.field)
        assertNull("no words are invented", seen.words)
        assertTrue("prerequisite: the window state was read", seen.touchMode != null)
        assertEquals("the field query itself was read", "read", seen.fieldQuery)
    }

    // 03
    @Test fun aReportNeverReplacesTheFailureItReports() {
        empty()
        val trace = LibraryTypingTrace(ui)
        val failure = Unreadable()
        val caught = runCatching {
            try {
                raise(failure)
            } catch (seen: Throwable) {
                trace.report("self-check", "aReportNeverReplacesTheFailureItReports", "any", seen)
                throw seen
            }
        }.exceptionOrNull()
        // 187: identity first as a Boolean, so a mismatch never renders the unreadable failure (JUnit's failNotSame
        // would); the original assertSame stays, verbatim.
        assertTrue("the same failure is thrown after its report", caught === failure)
        assertSame("the same failure is thrown after its report", failure, caught)
        assertTrue("the report observed the failing moment", trace.all().any { it.label == "at failure" })
    }

    // 04 (185 R1)
    @Test fun aFailingSetupStillPutsThePriorTouchModeBack() {
        empty()
        val read = { ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode } }
        val prior = read()
        val failure = AssertionError("185 setup refused")
        var changed = false
        val caught = runCatching {
            mode.withPrior<Unit>(::root) {
                // 187: a genuine change of the window's own mode, by real input (the setter alone did not, natively).
                changeGenuinely(prior)
                changed = read() != prior
                raise(failure)
            }
        }.exceptionOrNull()
        assertTrue("prerequisite: the setup really changed touch mode", changed)
        assertSame("the setup's own failure is thrown", failure, caught)
        assertEquals("the prior touch mode is put back after a failing setup", prior, read())
    }

    // 05 (185 R1)
    @Test fun aRefusedFieldQueryIsUnreadableNotAnAbsence() {
        ui.activityRule.scenario.onActivity { it.setContentView(FrameLayout(it)) }
        instrumentation.waitForIdleSync()
        val seen = checkNotNull(LibraryTypingTrace(ui).observe("no Compose hierarchy")) {
            "prerequisite: an observation"
        }
        assertTrue("an unreadable field query is named so (${seen.fieldQuery})",
            seen.fieldQuery.startsWith("unreadable"))
        assertNull("an unreadable field query is not reported as no field", seen.fields)
        assertTrue("prerequisite: the window state was still read", seen.touchMode != null)
    }

    // 06 (185 R1)
    @Test fun aReportWhoseOwnFallbackFailsStillNeverReplacesTheFailure() {
        empty()
        val trace = LibraryTypingTrace(ui)
        val failure = DoublyUnreadable()
        val refusal = runCatching { failure.message }.exceptionOrNull()
        assertTrue("prerequisite: the failure's message and its refusal's message are both unreadable",
            refusal != null && runCatching { refusal.message }.isFailure)
        val caught = runCatching {
            try {
                raise(failure)
            } catch (seen: Throwable) {
                trace.report("self-check", "aReportWhoseOwnFallbackFailsStillNeverReplacesTheFailure", "any", seen)
                throw seen
            }
        }.exceptionOrNull()
        assertTrue("the same failure is thrown after a report whose fallback also failed", caught === failure)
        assertSame("the same failure is thrown after a report whose fallback also failed", failure, caught)
    }

    // 07 (187)
    @Test fun aSuccessfulBlockPutsTheActualPriorTouchModeBackAfterAGenuineChange() {
        empty()
        val prior = mode.touchMode()
        var changed = false
        mode.withPrior(::root) {
            changeGenuinely(prior)
            changed = mode.touchMode() != prior
        }
        assertTrue("prerequisite: the block really changed the window's own touch mode", changed)
        assertEquals("the window's actual prior touch mode is back after a successful block", prior, mode.touchMode())
    }

    // 08 (187)
    @Test fun aFailingReportInsideStillKeepsTheSameFailureAndPutsTheModeBack() {
        empty()
        val prior = mode.touchMode()
        val trace = LibraryTypingTrace(ui)
        val failure = DoublyUnreadable()
        var changed = false
        val caught = runCatching {
            mode.withPrior<Unit>(::root) {
                changeGenuinely(prior)
                changed = mode.touchMode() != prior
                try {
                    raise(failure)
                } catch (seen: Throwable) {
                    trace.report("self-check", "aFailingReportInsideStillKeepsTheSameFailureAndPutsTheModeBack",
                        "any", seen)
                    throw seen
                }
            }
        }.exceptionOrNull()
        assertTrue("prerequisite: the block really changed the window's own touch mode", changed)
        assertTrue("the same failure is thrown after a failing report and the restoration", caught === failure)
        assertEquals("the window's actual prior touch mode is back after a failing report", prior, mode.touchMode())
    }

    // 09 (187)
    @Test fun aRestorationFailureNeverReplacesTheBlocksFailure() {
        empty()
        val restoreFault = IllegalStateException("187 restoration fault")
        val faulty = LibraryTouchMode(ui) { throw restoreFault }
        val failure = AssertionError("187 block failure")
        val caught = runCatching { faulty.withPrior<Unit>(::root) { raise(failure) } }.exceptionOrNull()
        assertTrue("the block's own failure is thrown, never the restoration's", caught === failure)
        assertTrue("the restoration failure is kept, suppressed on the block's failure",
            failure.suppressed.any { it === restoreFault })
    }

    // 10 (187)
    @Test fun aRestorationFailureFailsASuccessfulBlock() {
        empty()
        val restoreFault = IllegalStateException("187 restoration fault")
        val faulty = LibraryTouchMode(ui) { throw restoreFault }
        val caught = runCatching { faulty.withPrior(::root) { Unit } }.exceptionOrNull()
        assertTrue("with no failure of the block's own, the restoration failure is the failure",
            caught === restoreFault)
    }

    private fun raise(failure: Throwable): Nothing = throw failure

    /** A failure whose own message cannot be read: the report's printing of it fails, never the case. */
    private class Unreadable : AssertionError() {
        override val message: String get() = throw IllegalStateException("an unreadable message")
    }

    /** A failure whose message throws a failure whose own message throws: the report and its fallback both fail. */
    private class DoublyUnreadable : AssertionError() {
        override val message: String get() = throw Unreadable()
    }

    private companion object {
        const val MOMENTS = 5
        const val SIDE = 40
    }
}
