/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// T-case coverage (baseline 649): IA-11.
/**
 * The Library's alphabet order and jump owner (IMPLEMENTATION-BASELINE-255 C2/C3, 507, 515; INV-117, INV-124, INV-129):
 * a late, cancelled or replaced order never answers a newer search, and a jump lands only while it is the held request,
 * its own search's order is ready and the page admits it, before and after its scroll. The owner runs on an unconfined
 * scope, so each step runs at once and the test decides when an order arrives.
 */
class JumpOrderOwnerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val scrolled = mutableListOf<Int>()
    private var live = JumpLive(started = true, capture = 1L, capturing = false, modal = false)

    private fun owner() = JumpOrderOwner(scope).apply {
        configure({ live }, awaitRendered = {}, scrollTo = { scrolled += it }, lead = { LEAD })
    }

    private fun game(title: String, n: Long) = LibraryGamePreview(UUID(0x1000L, n), "gbc", title,
        LibraryTitleSource.SOURCE_LABEL, false, false, false, 0L, 0L, 0L, true)

    private val games = listOf(game("Asteroids", 1), game("Battletoads", 2), game("Bomberman", 3), game("Contra", 4))

    private fun occurrence(words: String = "a") =
        OrderOccurrence(QueryOccurrence(LibraryQueryContext(words, null, 0)), games, "en-US")

    private fun ready(occurrence: OrderOccurrence): MatchOrder.Ready =
        MatchOrder.Ready(occurrence, runBlocking { LibraryMatchOrder.title(occurrence.matches, "en-US") })

    /** INV-117: an order still computing for a replaced search never publishes, whenever it finishes. */
    @Test fun aReplacedSearchsLateOrderNeverAnswersTheNewOne() {
        val jumps = owner()
        val first = occurrence("a"); val second = occurrence("b")
        val late = CompletableDeferred<MatchOrder>()
        jumps.bind(first, true) { late.await() }
        assertEquals(MatchOrder.Loading(first), jumps.order)
        jumps.bind(second, true) { ready(it) }
        late.complete(ready(first))
        assertSame("only the new search's order is held", second, jumps.order?.owner)
        assertTrue(jumps.order is MatchOrder.Ready)
    }

    /** INV-129: a stop cancels the order and drops a pending jump, and coming back never replays that jump. */
    @Test fun aStopDropsThePendingJumpAndAResumeNeverReplaysIt() {
        val jumps = owner()
        val search = occurrence()
        val pending = CompletableDeferred<MatchOrder>()
        jumps.bind(search, true) { pending.await() }
        jumps.jump("B", search.query)
        jumps.stop()
        assertNull(jumps.order); assertNull(jumps.request)
        pending.complete(ready(search))
        assertNull("a stopped order never publishes", jumps.order)
        jumps.bind(search, true) { ready(it) }
        assertTrue(jumps.order is MatchOrder.Ready)
        assertEquals("resuming never replays a jump", emptyList<Int>(), scrolled)
    }

    /** INV-124: a jump made while its order is computing waits, then lands once on the group's first game. */
    @Test fun aJumpWaitsForItsOrderAndLandsOnceOnTheGroupsFirstGame() {
        val jumps = owner()
        val search = occurrence()
        val pending = CompletableDeferred<MatchOrder>()
        jumps.bind(search, true) { pending.await() }
        jumps.jump("B", search.query)
        assertEquals("nothing moves before the order is ready", emptyList<Int>(), scrolled)
        val order = ready(search)
        pending.complete(order)
        assertEquals(listOf(LEAD + checkNotNull(order.matches.first("B"))), scrolled)
        assertNull("the landed jump is cleared", jumps.request)
    }

    /** INV-117: a jump made for one search never moves the list of another. */
    @Test fun aJumpForAnotherSearchNeverMoves() {
        val jumps = owner()
        val search = occurrence("a")
        jumps.bind(search, true) { ready(it) }
        jumps.jump("B", QueryOccurrence(LibraryQueryContext("a", null, 0)))
        assertEquals(emptyList<Int>(), scrolled)
    }

    /** INV-129: a jump issued before a voice capture began never lands after it, and none is taken while one is open. */
    @Test fun aJumpNeverLandsAcrossACaptureOrUnderAModal() {
        val jumps = owner()
        val search = occurrence()
        val pending = CompletableDeferred<MatchOrder>()
        jumps.bind(search, true) { pending.await() }
        jumps.jump("B", search.query)
        live = JumpLive(started = true, capture = 2L, capturing = false, modal = false)
        pending.complete(ready(search))
        assertEquals("issued before the capture, it never lands", emptyList<Int>(), scrolled)
        assertNull(jumps.request)
        live = JumpLive(started = true, capture = 2L, capturing = false, modal = true)
        jumps.jump("C", search.query)
        assertNull("under a modal no jump is taken", jumps.request)
        assertEquals(emptyList<Int>(), scrolled)
    }

    /** INV-129: a newer jump replaces the older one, so only the last press lands, once. */
    @Test fun aNewerJumpReplacesTheOlderAndOnlyItLands() {
        val jumps = owner()
        val search = occurrence()
        val pending = CompletableDeferred<MatchOrder>()
        jumps.bind(search, true) { pending.await() }
        jumps.jump("A", search.query)
        jumps.jump("C", search.query)
        val order = ready(search)
        pending.complete(order)
        assertEquals(listOf(LEAD + checkNotNull(order.matches.first("C"))), scrolled)
    }

    /** INV-124: an unavailable order or a group with no games moves nothing and clears the jump. */
    @Test fun anUnavailableOrderOrAnEmptyGroupMovesNothing() {
        val jumps = owner()
        val search = occurrence()
        jumps.bind(search, true) { MatchOrder.Unavailable(it) }
        jumps.jump("B", search.query)
        assertNull(jumps.request)
        val other = occurrence("b")
        jumps.bind(other, true) { ready(it) }
        jumps.jump("Q", other.query)
        assertNull(jumps.request)
        assertEquals(emptyList<Int>(), scrolled)
    }

    private companion object {
        const val LEAD = 3
    }
}
