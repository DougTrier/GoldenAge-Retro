/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchHarness.Companion.workspace
import com.goldenageretro.persistence.ManualAnchor
import com.goldenageretro.persistence.ManualPlace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * The Manual diagnosis's own honesty (baseline 186): a boundary observation is the state at the failure, taken
 * before the method's own cleanup; it binds the case's real keeper and its own store slot, read through the real
 * facade; an unread part is named missing, never invented; and the diagnosis never replaces the failure it reports,
 * even when its report and its fallback both fail. On MainActivity's real window and the actual shell's Manual.
 */
@RunWith(AndroidJUnit4::class)
class ManualDiagnosticSelfCheckTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)

    @After fun dispose() = manual.dispose()

    /** A failing method, as the rule sees it: [body] runs, then [failure] is thrown. */
    private fun failing(rule: TestRule, failure: Throwable, body: () -> Unit): Throwable? = runCatching {
        rule.apply(object : Statement() {
            override fun evaluate() {
                body()
                throw failure
            }
        }, Description.createTestDescription(javaClass, "selfCheck")).evaluate()
    }.exceptionOrNull()

    // 01
    @Test fun aBoundaryObservationBindsTheCasesKeeperAndItsOwnStoreSlot() {
        val slot = workspace("diagnosis186.01")
        val keeper = manual.keeper(slot)
        val place = ManualPlace(reading = ManualAnchor("manual.scanning", 0))
        manual.show(place = place, keeper = keeper, workspace = slot)
        ui.waitForIdle()
        val seen = ManualFailureBoundary.capture(manual.reading, keeper, slot, manual)
        val stored = manual.stored(slot).toString()
        assertTrue("the keeper's own status is bound ($seen)", "keeper: status ${keeper.keep.value.status}" in seen)
        assertTrue("the case's own slot is read through the real facade ($seen; stored $stored)",
            "store: $stored" in seen)
        assertTrue("the page owner was read ($seen)", "page owner: scroll " in seen)
    }

    // 02
    @Test fun anUnreadPartIsNamedMissingNeverInvented() {
        val seen = ManualFailureBoundary.capture(null, null, null, manual)
        assertTrue("no page owner is named missing ($seen)", "page owner: not observed" in seen)
        assertTrue("no case keeper is named missing ($seen)", "keeper: not observed" in seen)
        assertTrue("the Manual's own place is never read ($seen)", "store: not read" in seen)
    }

    // 03
    @Test fun theBoundaryMomentIsTheFailuresOwnNotTheStateAfterCleanup() {
        var state = "before"
        var hook: (() -> Unit)? = null
        val printed = mutableListOf<String>()
        val rule = ManualDiagnosticRule({ hook = it }, { state }, { printed += it })
        val failure = AssertionError("186 self-check failure")
        val caught = failing(rule, failure) {
            state = "at the failure"
            hook?.invoke()
            state = "after the method's own cleanup"
        }
        assertSame("the same failure is thrown after its report", failure, caught)
        assertTrue("the report carries the failure's own moment ($printed)",
            printed.any { it.endsWith("before cleanup: at the failure") })
        assertTrue("nothing read after cleanup is reported ($printed)",
            printed.none { "after the method's own cleanup" in it })
        assertEquals("the hook is withdrawn after the method", null, hook)
    }

    // 04
    @Test fun theDiagnosisNeverReplacesTheFailureEvenWhenItsReportAndFallbackFail() {
        val rule = ManualDiagnosticRule({}, { "unused" }, { throw IllegalStateException("186 unprintable") })
        val failure = AssertionError("186 self-check failure")
        assertSame("the same failure is thrown although the report and its fallback failed", failure,
            failing(rule, failure) {})
        val missing = mutableListOf<String>()
        assertSame("the same failure is thrown when no boundary was observed", failure,
            failing(ManualDiagnosticRule({}, { "unused" }, { missing += it }), failure) {})
        assertTrue("a missing boundary observation is named, never invented ($missing)",
            missing.any { "no boundary observation" in it })
    }
}
