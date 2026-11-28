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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual field's reveal node owns each bring-into-view request whole (baseline 186 C1; INV-20/21/91/96/129/332):
 * its wait for the older request, its page reveal and its suspended forwarding to the parent. On MainActivity's real
 * window: a real ancestor holding forwarded requests (a public [BringIntoViewModifierNode]) above a real Manual
 * reading page, inside it a box wearing [manualOwnReveal] around a child asking through a public
 * [BringIntoViewRequester]. A newer request, another page's reading, or a detach each retire the whole older request
 * even while its forward is suspended in the ancestor; a request waiting for an older one to end, when its owner is
 * replaced meanwhile, never reveals on either owner and never reaches the ancestor. The older requester is told it was
 * retired; the newer one wins. 186 C3: while the forward is held, the ancestor's own callback answers the original
 * child's live position and size, not a rectangle captured once; when the original child is removed while the
 * wrapper stays, the read that finds it gone retires the forward and answers the child's last measured geometry,
 * never the whole wrapper.
 */
@RunWith(AndroidJUnit4::class)
class ManualRevealRequestTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val first = ManualReading(0)
    private val second = ManualReading(0)
    private var owner by mutableStateOf(first)
    private var shown by mutableStateOf(true)
    private var childShown by mutableStateOf(true)
    private var childOffset by mutableStateOf(0)
    private var childHeight by mutableStateOf(CHILD_DP)
    private val ancestor = HeldAncestor()
    private val requester = BringIntoViewRequester()
    @Volatile private var scope: CoroutineScope? = null

    @After fun release() {
        ancestor.gate.complete(Unit)
    }

    /** One request's end as its requester sees it. */
    private class Request {
        @Volatile var ended = false
        @Volatile var retired = false
    }

    private fun page() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                scope = rememberCoroutineScope()
                Box(Modifier.then(HeldAncestorElement(ancestor))) {
                    Column(Modifier.fillMaxWidth().height(PAGE_DP.dp).manualReading(first)) {
                        if (shown) {
                            Box(Modifier.manualOwnReveal(owner).fillMaxWidth().height(FIELD_DP.dp)) {
                                if (childShown) {
                                    Box(Modifier.offset(y = childOffset.dp).fillMaxWidth().height(childHeight.dp)
                                        .bringIntoViewRequester(requester))
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(CONTENT_DP.dp))
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    private fun ask(): Request {
        val request = Request()
        ui.runOnUiThread {
            checkNotNull(scope) { "prerequisite: the page's scope" }.launch {
                request.retired = runCatching { requester.bringIntoView() }.isFailure
                request.ended = true
            }
        }
        return request
    }

    private fun within(condition: () -> Boolean): Boolean = try {
        ui.waitUntil(WAIT_MS) { condition() }
        true
    } catch (_: ComposeTimeoutException) {
        false
    }

    /** The first request's forward, held in the ancestor. */
    private fun forwardHeld(): Request {
        page()
        val older = ask()
        assertTrue("prerequisite: the first request's forward reaches and is held in the ancestor",
            within { ancestor.calls.get() == 1 })
        return older
    }

    // 01
    @Test fun aNewerRequestRetiresTheWholeOlderRequestWhileItsForwardIsSuspended() {
        val older = forwardHeld()
        val newer = ask()
        assertTrue("the older forward is retired at once by the newer request, before any release",
            within { ancestor.cancelled.get() == 1 })
        assertTrue("the older requester is told it was retired", within { older.ended } && older.retired)
        assertTrue("the newer request reaches the ancestor", within { ancestor.calls.get() == 2 })
        ancestor.gate.complete(Unit)
        assertTrue("the newer request wins and ends normally", within { newer.ended } && !newer.retired)
    }

    // 02
    @Test fun anotherReadingRetiresTheWholeRequestWhileItsForwardIsSuspended() {
        val older = forwardHeld()
        ui.runOnUiThread { owner = second }
        assertTrue("another page's reading retires the suspended forward", within { ancestor.cancelled.get() == 1 })
        assertTrue("the requester is told it was retired", within { older.ended } && older.retired)
        assertEquals("nothing reveals on the new reading for the old request", 0, second.ownReveals)
    }

    // 03
    @Test fun aDetachRetiresTheWholeRequestWhileItsForwardIsSuspended() {
        forwardHeld()
        ui.runOnUiThread { shown = false }
        assertTrue("detaching the field retires its suspended forward", within { ancestor.cancelled.get() == 1 })
    }

    // 04
    @Test fun anotherReadingRetiresARequestStillWaitingForTheOlderOne() {
        ancestor.holdThroughCancellation = true
        forwardHeld()
        val revealsBefore = first.ownReveals
        val waiting = ask()
        ui.waitForIdle()
        assertEquals("prerequisite: the older forward cannot end before release, so the newer request waits", 0,
            ancestor.finished.get())
        ui.runOnUiThread { owner = second }
        // 188: the owner switch is a state write, applied to the node at the next recomposition; the replacement is
        // let apply, and the waiting request seen retired, before the release, or it could still resume and forward.
        ui.waitForIdle()
        assertTrue("prerequisite: the replacement was applied while the newer request still waited (lifecycle " +
            "${ancestor.lifecycle})", within { waiting.ended })
        ancestor.gate.complete(Unit)
        assertTrue("prerequisite: the older forward's hold was released by the gate (lifecycle ${ancestor.lifecycle})",
            within { ancestor.released.get() == 1 })
        assertTrue("prerequisite: the older forward ended once released", within { ancestor.finished.get() == 1 })
        assertTrue("the waiting request is retired", within { waiting.ended } && waiting.retired)
        assertEquals("the waiting request never revealed on the replacement reading", 0, second.ownReveals)
        assertEquals("the waiting request never revealed on its original reading either", revealsBefore,
            first.ownReveals)
        assertEquals("the waiting request never reached the ancestor", 1, ancestor.calls.get())
    }

    /** The held forward's own callback, read once on the main thread, as the ancestor itself would read it. */
    private fun read(): Rect? = ui.runOnUiThread { ancestor.callback?.invoke() }

    private fun px(dp: Int): Float = dp * ui.density.density

    // 05 (186 C3)
    @Test fun theHeldForwardReadsTheOriginalChildsLivePositionAfterItMoves() {
        forwardHeld()
        val before = read()
        assertTrue("prerequisite: the held callback answers the child before it moves", before != null)
        ui.runOnUiThread { childOffset = MOVE_DP }
        ui.waitForIdle()
        val after = read()
        assertTrue("prerequisite: the held callback still answers after the move", after != null)
        assertEquals("the held callback follows the original child's live position, not a rectangle captured once",
            checkNotNull(before).top + px(MOVE_DP), checkNotNull(after).top, PIXEL)
    }

    // 06 (186 C3)
    @Test fun theHeldForwardReadsTheOriginalChildsLiveSizeAfterItResizes() {
        forwardHeld()
        val before = read()
        assertTrue("prerequisite: the held callback answers the child before it resizes", before != null)
        ui.runOnUiThread { childHeight = GROWN_DP }
        ui.waitForIdle()
        val after = read()
        assertTrue("prerequisite: the held callback still answers after the resize", after != null)
        assertEquals("the held callback follows the original child's live size, not a rectangle captured once",
            px(GROWN_DP), checkNotNull(after).height, PIXEL)
        assertEquals("prerequisite: the child's first size was its own", px(CHILD_DP), checkNotNull(before).height,
            PIXEL)
    }

    // 07 (186 C3)
    @Test fun removingTheOriginalChildRetiresTheHeldForwardAndNeverAnswersTheWholeWrapper() {
        val older = forwardHeld()
        val before = checkNotNull(read()) { "prerequisite: the held callback answers the child" }
        ui.runOnUiThread { childShown = false }
        ui.waitForIdle()
        val removed = read()
        assertTrue("the read that finds the original child gone retires the held forward",
            within { ancestor.cancelled.get() == 1 })
        assertTrue("the requester is told it was retired", within { older.ended } && older.retired)
        assertTrue("prerequisite: the whole wrapper is taller than the child it held", FIELD_DP > CHILD_DP)
        assertEquals("that read answers the child's last measured geometry, never the whole wrapper's", before,
            removed)
    }

    /** A real ancestor holding each forwarded request until [gate]; it counts calls, cancellations and ends. */
    private class HeldAncestor {
        val gate = CompletableDeferred<Unit>()
        @Volatile var holdThroughCancellation = false
        val calls = AtomicInteger()
        val cancelled = AtomicInteger()
        val finished = AtomicInteger()

        /** Holds the gate released, counted inside the hold itself, cancelled or not (baseline 188). */
        val released = AtomicInteger()

        /** Each held forward's lifetime, in order: entered, released, returned or cancelled (baseline 188). */
        val lifecycle = ConcurrentLinkedQueue<String>()

        /** The last held forward's own callback, as the ancestor received it (baseline 186 C3). */
        @Volatile var callback: (() -> Rect?)? = null
    }

    private data class HeldAncestorElement(val ancestor: HeldAncestor) : ModifierNodeElement<HeldAncestorNode>() {
        override fun create() = HeldAncestorNode(ancestor)

        override fun update(node: HeldAncestorNode) {
            node.ancestor = ancestor
        }
    }

    private class HeldAncestorNode(var ancestor: HeldAncestor) : Modifier.Node(), BringIntoViewModifierNode {
        override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
            val call = ancestor.calls.incrementAndGet()
            ancestor.callback = boundsProvider
            ancestor.lifecycle += "$call entered"
            try {
                if (ancestor.holdThroughCancellation) {
                    withContext(NonCancellable) {
                        ancestor.gate.await()
                        ancestor.released.incrementAndGet()
                        ancestor.lifecycle += "$call released"
                    }
                } else {
                    ancestor.gate.await()
                    ancestor.released.incrementAndGet()
                    ancestor.lifecycle += "$call released"
                }
            } catch (cancelled: CancellationException) {
                ancestor.cancelled.incrementAndGet()
                ancestor.lifecycle += "$call cancelled (${cancelled.javaClass.simpleName})"
                throw cancelled
            }
            ancestor.finished.incrementAndGet()
            ancestor.lifecycle += "$call returned"
            // Propagated up, as the interface requires (there is no further responder here).
            bringIntoView()
        }
    }

    private companion object {
        const val WAIT_MS = 5_000L
        const val PAGE_DP = 300
        const val FIELD_DP = 48
        const val CONTENT_DP = 900
        const val CHILD_DP = 24
        const val MOVE_DP = 40
        const val GROWN_DP = 40
        const val PIXEL = 1f
    }
}
