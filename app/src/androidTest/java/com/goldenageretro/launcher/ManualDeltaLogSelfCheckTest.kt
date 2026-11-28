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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualReading.Reveal
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The passive Manual observer's own honesty (baselines 188 and 188 C1), on MainActivity's real window and a real page
 * wearing [manualReading]: the app's own programmatic reveal never reaches [ManualReading.observer], while a real
 * finger's drag does, each delta counted and summing exactly to the reader's own total (its movement proven first,
 * independently of the observer). An observer that throws never reaches the page: its deliberate fault never escapes
 * the drag (named there, 188 C2; any other failure escapes unchanged), the drag still moves and is counted, and the
 * refusals are counted. The diagnosis log retires exactly the observer it installed, from the owner it
 * installed it on, leaving a newer one in place; a refused attach is reported partial; and the case's own failure is
 * the one thrown even when the account and its fallback cannot be printed.
 */
@RunWith(AndroidJUnit4::class)
class ManualDeltaLogSelfCheckTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val reading = ManualReading(0)
    private val input = ManualRevealInput(ui) { reading }
    private val seen = mutableListOf<Pair<Float, Boolean>>()
    @Volatile private var target: LayoutCoordinates? = null
    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var outcome: Reveal? = null

    /** Records every delta it hears. */
    private inner class Recording : ManualReadingObserver {
        override fun delta(amount: Float, source: NestedScrollSource, counted: Boolean) {
            synchronized(seen) { seen += amount to counted }
        }
    }

    private fun page(observer: ManualReadingObserver? = Recording()) {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                scope = rememberCoroutineScope()
                Column(Modifier.testTag(PAGE).fillMaxWidth().height(PAGE_DP.dp).manualReading(reading)) {
                    Box(Modifier.fillMaxWidth().height(LEAD_DP.dp))
                    Box(Modifier.fillMaxWidth().height(TARGET_DP.dp).onGloballyPositioned { target = it })
                    Box(Modifier.fillMaxWidth().height(TAIL_DP.dp))
                }
            }
        }
        ui.waitForIdle()
        ui.runOnUiThread { reading.observer = observer }
    }

    private fun seenNow(): List<Pair<Float, Boolean>> = synchronized(seen) { seen.toList() }

    /** The page's value and the reader's counted moves, read on the main thread. */
    private fun moved(): Pair<Int, Int> = ui.runOnUiThread { reading.scroll.value to reading.moves }

    private fun drag() {
        input.drag(ui.onNode(hasTestTag(PAGE)).fetchSemanticsNode())
        ui.waitForIdle()
    }

    // 01
    @Test fun theAppsOwnRevealNeverReachesTheObserver() {
        page()
        ui.runOnUiThread {
            checkNotNull(scope).launch {
                outcome = reading.reveal { target?.let { reading.placed(it, Rect(Offset.Zero, it.size.toSize())) } }
            }
        }
        ui.waitForIdle()
        assertEquals("prerequisite: the own reveal finished", Reveal.Done, outcome)
        assertTrue("prerequisite: the own reveal moved the page", reading.ownRevealed != 0f)
        assertTrue("the app's own movement never reaches the delta observer (${seenNow()})", seenNow().isEmpty())
    }

    // 02
    @Test fun aRealDragReachesTheObserverCountedAndSumsToTheReadersTotal() {
        page()
        val before = moved()
        drag()
        val after = moved()
        // 188 C1: the drag's movement is proven first, independently of the observer.
        assertTrue("prerequisite: the real drag really moved the page and was counted ($before to $after)",
            after.first != before.first && after.second > before.second)
        val deltas = seenNow()
        assertTrue("the observer heard the real drag's deltas", deltas.isNotEmpty())
        assertTrue("prerequisite: the real drag moved the page", deltas.isNotEmpty())
        assertTrue("every delta of the reader's own drag is counted as the reader's", deltas.all { it.second })
        val total = ui.runOnUiThread { reading.readerScrolled }
        val sum = deltas.sumOf { it.first.toDouble() }
        assertTrue("the observed deltas sum to the reader's own scrolled total ($sum versus $total)",
            abs(sum - total) <= PIXEL)
    }

    // 03 (188 C1)
    @Test fun aThrowingObserverNeverReachesThePageAndIsCountedRefused() {
        val fault = IllegalStateException("188 C1 observer fault")
        page(object : ManualReadingObserver {
            override fun delta(amount: Float, source: NestedScrollSource, counted: Boolean) {
                throw fault
            }
        })
        val before = moved()
        // 188 C2: the deliberate fault is caught at the drag boundary and named; anything else escapes unchanged.
        val escaped = runCatching { drag() }.exceptionOrNull()
        if (escaped != null && !escaped.carries(fault)) throw escaped
        assertTrue("the deliberate observer failure never escapes the drag (escaped: $escaped)", escaped == null)
        val after = moved()
        assertTrue("the real drag still moves the page and is counted despite a failing observer ($before to " +
            "$after)", after.first != before.first && after.second > before.second)
        assertTrue("the reader's own total still follows the drag", ui.runOnUiThread { reading.readerScrolled } != 0f)
        assertTrue("every refused observer call is counted, so the failing observer is named",
            ui.runOnUiThread { reading.observerRefusals } > 0)
    }

    // 04 (188 C1)
    @Test fun theLogRetiresExactlyItsOwnObserverFromItsOwnOwner() {
        page(observer = null)
        val other = ManualReading(0)
        val newer = object : ManualReadingObserver {}
        val current = AtomicReference<ManualReading?>(reading) // 188 C2: read on the main thread, written here
        val printed = mutableListOf<String>()
        val log = ManualDeltaLog(ui, { current.get() }) { line -> printed += line }
        log.attach()
        assertTrue("prerequisite: the log installed its observer on the shown owner",
            ui.runOnUiThread { reading.observer != null })
        ui.runOnUiThread { other.observer = newer }
        current.set(other)
        log.mark("after the owner changed")
        val failure = AssertionError("188 C1 case failure")
        val caught = runCatching { log.diagnosed("ownership") { throw failure } }.exceptionOrNull()
        assertTrue("the case's own failure is thrown", caught === failure)
        assertTrue("the report names the changed owner ($printed)", printed.any { "current owner now" in it })
        assertTrue("the installed owner's observer is retired", ui.runOnUiThread { reading.observer == null })
        assertTrue("the other owner's newer observer is untouched", ui.runOnUiThread { other.observer === newer })
    }

    // 05 (188 C1)
    @Test fun aRefusedAttachIsReportedPartialAndTheFailureStands() {
        page(observer = null)
        val printed = mutableListOf<String>()
        val log = ManualDeltaLog(ui, { null }) { line -> printed += line }
        log.attach()
        val failure = AssertionError("188 C1 case failure")
        val caught = runCatching { log.diagnosed("refused") { throw failure } }.exceptionOrNull()
        assertTrue("the case's own failure is thrown", caught === failure)
        assertTrue("a refused attach is reported partial, never complete ($printed)",
            printed.any { "partial (attach refused" in it })
    }

    // 06 (188 C1)
    @Test fun theFailureStandsWhenTheAccountAndItsFallbackCannotBePrinted() {
        page(observer = null)
        val log = ManualDeltaLog(ui, { reading }) { throw IllegalStateException("188 C1 unprintable") }
        log.attach()
        val failure = AssertionError("188 C1 case failure")
        val caught = runCatching { log.diagnosed("unprintable") { throw failure } }.exceptionOrNull()
        assertTrue("the case's own failure is thrown although the account and its fallback failed", caught === failure)
        assertTrue("both printing failures are kept, suppressed on the case's failure (${failure.suppressed.size})",
            failure.suppressed.size >= 2)
    }

    private companion object {
        const val PAGE = "188 delta page"
        const val PAGE_DP = 300
        const val LEAD_DP = 600
        const val TARGET_DP = 80
        const val TAIL_DP = 900
        const val PIXEL = 1.0
    }
}

/** Whether this failure is [fault] itself or carries it as a cause or a suppressed failure, by identity, cycle-safe. */
private fun Throwable.carries(fault: Throwable): Boolean {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val pending = ArrayDeque(listOf(this))
    while (pending.isNotEmpty()) {
        val next = pending.removeFirst()
        if (next === fault) return true
        if (seen.add(next)) {
            next.cause?.let(pending::add)
            pending.addAll(next.suppressed)
        }
    }
    return false
}
