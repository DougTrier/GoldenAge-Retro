/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** [value] as a [T], or an assertion failure naming what it was: a wrong shape is a red, never a cast error. */
private inline fun <reified T> shaped(value: Any?): T =
    value as? T ?: throw AssertionError("expected ${T::class.simpleName}, got $value")

/**
 * The current-request fence for local navigation search (IMP-28.08, baseline 127; INV-11/12/48/128/161/163/177): only
 * the visible owner's one active request, on the same catalog generation and catalog object it began with, delivers a
 * navigation result, once, through baseline 126's unchanged policy. Old, cancelled, hidden, replaced, duplicate and
 * foreign completions do nothing and never disturb a newer request; nothing keeps the words. Finite fixtures only.
 */
class NavigationRequestsTest {
    private fun catalog(vararg targets: NavigationTarget) =
        shaped<NavigationCatalogFreeze.Frozen>(NavigationCatalog.freeze(targets.toList())).catalog
    private fun page(key: String, label: String, vararg aliases: String, exposed: Boolean = true) =
        NavigationTarget(NavigationKind.PAGE, "page.$key", label, aliases.toList(), exposed)
    private fun setting(key: String, label: String, vararg aliases: String) =
        NavigationTarget(NavigationKind.SETTING, "setting.$key", label, aliases.toList())

    private val shipped = catalog(page("library", "Library"), setting("display", "Display"),
        page("art", "Art", "Pictures"), setting("art", "Game art", "Pictures"), page("voice", "Voice search"))

    private fun typed(state: NavigationRequestState, generation: Long = 1, from: NavigationCatalog = shipped) =
        NavigationRequests.beginTyped(state, generation, from)
    private fun heard(state: NavigationRequestState, session: Long, generation: Long = 1,
        from: NavigationCatalog = shipped) = NavigationRequests.beginHeard(state, generation, from, session)
    private fun issued(issuance: NavigationIssuance) = shaped<NavigationIssuance.Issued>(issuance)
    private fun refused(issuance: NavigationIssuance) = shaped<NavigationIssuance.Refused>(issuance)
    private fun complete(state: NavigationRequestState, ticket: NavigationTicket, text: String, generation: Long = 1,
        from: NavigationCatalog = shipped, strong: Boolean = false) =
        NavigationRequests.complete(state, ticket, generation, from, text, strong)
    private fun delivered(completion: NavigationCompletion) = shaped<NavigationCompletion.Delivered>(completion)
    private fun ignored(completion: NavigationCompletion) = shaped<NavigationCompletion.Ignored>(completion)
    private fun goTo(kind: NavigationKind, key: String) = NavigationResult.GoTo(NavigationRoute(kind, key))

    /** Counters, visibility and whether a ticket is active: what a state is, and all it is. */
    private fun shape(state: NavigationRequestState) =
        listOf(state.issuedThrough, state.voiceThrough, state.visible, state.active != null)

    // Initial state and seeds.

    @Test fun `a new owner starts visible with nothing issued`() {
        val state = NavigationRequests.initial()
        assertEquals(listOf(0L, 0L, true, false), shape(state))
        assertNull(state.active)
    }

    @Test fun `trusted seed counters are kept`() {
        assertEquals(listOf(41L, 7L, true, false), shape(NavigationRequests.initial(41, 7)))
    }

    @Test fun `negative seed counters are refused`() {
        for ((issued, voice) in listOf(-1L to 0L, 0L to -1L, Long.MIN_VALUE to Long.MIN_VALUE)) {
            assertTrue("$issued/$voice", runCatching { NavigationRequests.initial(issued, voice) }.exceptionOrNull()
                is IllegalArgumentException)
        }
    }

    // Issuance.

    @Test fun `a first typed request is ticket one`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        assertEquals(1L, issuance.ticket.requestId)
        assertEquals(NavigationOrigin.TYPED, issuance.ticket.origin)
        assertNull(issuance.ticket.heardSession)
        assertEquals(1L, issuance.ticket.generation)
        assertSame(issuance.ticket, issuance.state.active)
        assertEquals(listOf(1L, 0L, true, true), shape(issuance.state))
    }

    @Test fun `each new request replaces the last with the next number`() {
        val first = issued(typed(NavigationRequests.initial()))
        val second = issued(typed(first.state))
        assertEquals(2L, second.ticket.requestId)
        assertSame(second.ticket, second.state.active)
        assertNotSame(first.ticket, second.state.active)
    }

    @Test fun `a heard request takes its session as the voice mark`() {
        val issuance = issued(heard(NavigationRequests.initial(), session = 5))
        assertEquals(NavigationOrigin.HEARD, issuance.ticket.origin)
        assertEquals(5L, issuance.ticket.heardSession)
        assertEquals(listOf(1L, 5L, true, true), shape(issuance.state))
    }

    @Test fun `a typed request after a heard one keeps the voice mark`() {
        val afterHeard = issued(heard(NavigationRequests.initial(), session = 3)).state
        assertEquals(listOf(2L, 3L, true, true), shape(issued(typed(afterHeard)).state))
    }

    @Test fun `a heard request after a typed one advances the voice mark`() {
        val afterTyped = issued(typed(NavigationRequests.initial())).state
        assertEquals(listOf(2L, 9L, true, true), shape(issued(heard(afterTyped, session = 9)).state))
    }

    // Delivery through the shared policy.

    @Test fun `the current request reaches a page once`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val result = delivered(complete(issuance.state, issuance.ticket, "go to library"))
        assertEquals(goTo(NavigationKind.PAGE, "page.library"), result.result)
        assertNull(result.state.active)
        assertEquals(listOf(1L, 0L, true, false), shape(result.state))
    }

    @Test fun `the current request reaches a setting once`() {
        val issuance = issued(heard(NavigationRequests.initial(), session = 2))
        assertEquals(goTo(NavigationKind.SETTING, "setting.display"),
            delivered(complete(issuance.state, issuance.ticket, "goto display")).result)
    }

    @Test fun `an ordinary search is delivered as found`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val result = delivered(complete(issuance.state, issuance.ticket, "voice")).result
        assertEquals(NavigationSearch.find(shipped, "voice"), result)
        assertEquals(listOf("page.voice"), shaped<NavigationResult.Search>(result).hits.map { it.route.key })
    }

    @Test fun `a missing target is delivered and consumes the request`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val result = delivered(complete(issuance.state, issuance.ticket, "go to weather"))
        assertEquals(NavigationResult.Missing, result.result)
        assertNull(result.state.active)
    }

    @Test fun `an ambiguous target is delivered and consumes the request`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val result = delivered(complete(issuance.state, issuance.ticket, "go to pictures"))
        assertEquals(listOf("page.art", "setting.art"),
            shaped<NavigationResult.Ambiguous>(result.result).hits.map { it.route.key })
        assertNull(result.state.active)
    }

    @Test fun `an unavailable query is delivered and consumes the request`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val result = delivered(complete(issuance.state, issuance.ticket, "a".repeat(NavigationSearch.MAX_QUERY + 1)))
        assertEquals(NavigationResult.Unavailable(NavigationRefusal.QUERY_TOO_LONG), result.result)
        assertNull(result.state.active)
    }

    // The fence.

    @Test fun `a second completion of one request is ignored`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val first = delivered(complete(issuance.state, issuance.ticket, "go to library"))
        val again = complete(first.state, issuance.ticket, "go to library")
        assertEquals(NavigationCompletion.Ignored(first.state), again)
        assertSame(first.state, ignored(again).state)
    }

    @Test fun `an old request's completion never disturbs the newer one`() {
        val old = issued(typed(NavigationRequests.initial()))
        val newer = issued(typed(old.state))
        val late = complete(newer.state, old.ticket, "go to library")
        assertSame(newer.state, ignored(late).state)
        assertSame(newer.ticket, late.state.active)
        assertEquals(goTo(NavigationKind.SETTING, "setting.display"),
            delivered(complete(late.state, newer.ticket, "go to display")).result)
    }

    @Test fun `another owner's ticket with the same number completes nothing here`() {
        val mine = issued(typed(NavigationRequests.initial()))
        val theirs = issued(typed(NavigationRequests.initial()))
        assertEquals(mine.ticket.requestId, theirs.ticket.requestId)
        val result = complete(mine.state, theirs.ticket, "go to library")
        assertSame(mine.state, ignored(result).state)
        assertSame(mine.ticket, result.state.active)
    }

    @Test fun `a ticket of another origin with the same number completes nothing`() {
        val typedTicket = issued(typed(NavigationRequests.initial())).ticket
        val heardIssuance = issued(heard(NavigationRequests.initial(), session = 1))
        assertEquals(typedTicket.requestId, heardIssuance.ticket.requestId)
        val result = complete(heardIssuance.state, typedTicket, "go to library")
        assertSame(heardIssuance.state, ignored(result).state)
    }

    @Test fun `cancelling clears the request and keeps the counters`() {
        val issuance = issued(heard(NavigationRequests.initial(), session = 4))
        val cancelled = NavigationRequests.cancel(issuance.state)
        assertEquals(listOf(1L, 4L, true, false), shape(cancelled))
        assertEquals(NavigationCompletion.Ignored(cancelled), complete(cancelled, issuance.ticket, "go to library"))
    }

    @Test fun `hiding clears the request and ignores completion`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val hidden = NavigationRequests.hide(issuance.state)
        assertEquals(listOf(1L, 0L, false, false), shape(hidden))
        assertEquals(NavigationCompletion.Ignored(hidden), complete(hidden, issuance.ticket, "go to library"))
        assertEquals(NavigationIssuance.Refused(hidden, NavigationRequestRefusal.HIDDEN), typed(hidden))
    }

    @Test fun `showing again never brings a request back`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val shown = NavigationRequests.show(NavigationRequests.hide(issuance.state))
        assertEquals(listOf(1L, 0L, true, false), shape(shown))
        assertEquals(NavigationCompletion.Ignored(shown), complete(shown, issuance.ticket, "go to library"))
        val pending = issued(typed(shown))
        val shownAgain = NavigationRequests.show(pending.state)
        assertSame("showing a shown owner changes nothing", pending.state, shownAgain)
        assertSame(pending.ticket, shownAgain.active)
        assertEquals(goTo(NavigationKind.PAGE, "page.library"),
            delivered(complete(shownAgain, pending.ticket, "go to library")).result)
        assertEquals(NavigationCompletion.Ignored(shown), complete(shown, issuance.ticket, "go to library"))
    }

    @Test fun `a fresh request after showing continues the numbering`() {
        val first = issued(heard(NavigationRequests.initial(), session = 2))
        val shown = NavigationRequests.show(NavigationRequests.hide(first.state))
        val next = issued(typed(shown))
        assertEquals(2L, next.ticket.requestId)
        assertEquals(listOf(2L, 2L, true, true), shape(next.state))
        assertTrue(complete(next.state, next.ticket, "go to library") is NavigationCompletion.Delivered)
    }

    // Generation and catalog identity.

    @Test fun `a higher current generation clears the request without delivering`() {
        val issuance = issued(typed(NavigationRequests.initial(), generation = 3))
        val result = complete(issuance.state, issuance.ticket, "go to library", generation = 4)
        assertEquals(listOf(1L, 0L, true, false), shape(ignored(result).state))
    }

    @Test fun `a lower current generation clears the request without delivering`() {
        val issuance = issued(typed(NavigationRequests.initial(), generation = 3))
        val result = complete(issuance.state, issuance.ticket, "go to library", generation = 2)
        assertEquals(listOf(1L, 0L, true, false), shape(ignored(result).state))
    }

    @Test fun `a nonpositive current generation clears the request without delivering`() {
        for (generation in listOf(0L, -1L, Long.MIN_VALUE)) {
            val issuance = issued(typed(NavigationRequests.initial()))
            val result = complete(issuance.state, issuance.ticket, "go to library", generation = generation)
            assertNull("$generation", ignored(result).state.active)
        }
    }

    @Test fun `an equal but replaced catalog object clears the request`() {
        val issuance = issued(typed(NavigationRequests.initial()))
        val twin = catalog(page("library", "Library"), setting("display", "Display"),
            page("art", "Art", "Pictures"), setting("art", "Game art", "Pictures"), page("voice", "Voice search"))
        assertEquals(NavigationSearch.find(shipped, "go to library"), NavigationSearch.find(twin, "go to library"))
        val result = complete(issuance.state, issuance.ticket, "go to library", from = twin)
        val cleared = ignored(result).state
        assertNull(cleared.active)
        assertEquals("going back to the old catalog cannot resurrect it", NavigationCompletion.Ignored(cleared),
            complete(cleared, issuance.ticket, "go to library", from = shipped))
    }

    @Test fun `a catalog whose exposure changed is a different catalog`() {
        val issuance = issued(typed(NavigationRequests.initial(), from = catalog(page("library", "Library"))))
        val result = complete(issuance.state, issuance.ticket, "go to library",
            from = catalog(page("library", "Library", exposed = false)))
        assertTrue(result is NavigationCompletion.Ignored)
    }

    @Test fun `a catalog whose route was removed is a different catalog`() {
        val issuance = issued(typed(NavigationRequests.initial(), from = catalog(page("library", "Library"))))
        assertTrue(complete(issuance.state, issuance.ticket, "go to library", from = catalog()) is
            NavigationCompletion.Ignored)
    }

    @Test fun `a catalog whose label changed is a different catalog`() {
        val issuance = issued(typed(NavigationRequests.initial(), from = catalog(page("library", "Library"))))
        assertTrue(complete(issuance.state, issuance.ticket, "go to games",
            from = catalog(page("library", "Games"))) is NavigationCompletion.Ignored)
    }

    @Test fun `an invalid issuance generation leaves the pending request`() {
        val pending = issued(typed(NavigationRequests.initial()))
        for (generation in listOf(0L, -5L)) {
            val refused = typed(pending.state, generation = generation)
            val expected = NavigationIssuance.Refused(pending.state, NavigationRequestRefusal.INVALID_GENERATION)
            assertEquals(expected, refused)
        }
        assertSame(pending.ticket, pending.state.active)
    }

    // Heard sessions.

    @Test fun `a zero heard session is refused`() {
        val state = NavigationRequests.initial()
        assertEquals(NavigationIssuance.Refused(state, NavigationRequestRefusal.INVALID_SESSION),
            heard(state, session = 0))
    }

    @Test fun `a negative heard session is refused`() {
        val state = NavigationRequests.initial()
        assertEquals(NavigationIssuance.Refused(state, NavigationRequestRefusal.INVALID_SESSION),
            heard(state, session = -3))
    }

    @Test fun `a repeated heard session is refused`() {
        val first = issued(heard(NavigationRequests.initial(), session = 6))
        assertEquals(NavigationIssuance.Refused(first.state, NavigationRequestRefusal.STALE_SESSION),
            heard(first.state, session = 6))
        assertSame(first.ticket, first.state.active)
    }

    @Test fun `an older heard session is refused`() {
        val first = issued(heard(NavigationRequests.initial(), session = 6))
        assertEquals(NavigationIssuance.Refused(first.state, NavigationRequestRefusal.STALE_SESSION),
            heard(first.state, session = 5))
    }

    @Test fun `a newer heard session after cancelling is accepted`() {
        val first = issued(heard(NavigationRequests.initial(), session = 6))
        val cancelled = NavigationRequests.cancel(first.state)
        assertEquals(NavigationIssuance.Refused(cancelled, NavigationRequestRefusal.STALE_SESSION),
            heard(cancelled, session = 6))
        assertEquals(listOf(2L, 7L, true, true), shape(issued(heard(cancelled, session = 7)).state))
    }

    // Limits.

    @Test fun `an exhausted request counter refuses without changing anything`() {
        val state = NavigationRequests.initial(Long.MAX_VALUE, 0)
        assertEquals(NavigationIssuance.Refused(state, NavigationRequestRefusal.EXHAUSTED), typed(state))
        assertEquals(NavigationIssuance.Refused(state, NavigationRequestRefusal.EXHAUSTED), heard(state, session = 1))
    }

    @Test fun `the last representable request is issued, then the counter refuses`() {
        val last = issued(typed(NavigationRequests.initial(Long.MAX_VALUE - 1, 0)))
        assertEquals(Long.MAX_VALUE, last.ticket.requestId)
        assertEquals(NavigationIssuance.Refused(last.state, NavigationRequestRefusal.EXHAUSTED), typed(last.state))
        assertSame(last.ticket, last.state.active)
    }

    @Test fun `the largest voice session is used once and never wraps`() {
        val top = issued(heard(NavigationRequests.initial(0, Long.MAX_VALUE - 1), session = Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, top.state.voiceThrough)
        assertEquals(NavigationIssuance.Refused(top.state, NavigationRequestRefusal.STALE_SESSION),
            heard(top.state, session = Long.MAX_VALUE))
        assertEquals(NavigationIssuance.Refused(top.state, NavigationRequestRefusal.INVALID_SESSION),
            heard(top.state, session = Long.MIN_VALUE))
    }

    // The shared policy, unchanged.

    @Test fun `a strong game title keeps go-to words an ordinary search`() {
        val issuance = issued(heard(NavigationRequests.initial(), session = 1))
        val result = delivered(complete(issuance.state, issuance.ticket, "go to library", strong = true)).result
        assertEquals(NavigationSearch.find(shipped, "go to library", strongGameTitle = true), result)
        assertTrue(result is NavigationResult.Search)
    }

    @Test fun `typed and heard forms of one request deliver one result`() {
        val typedResult = issued(typed(NavigationRequests.initial())).let {
            delivered(complete(it.state, it.ticket, "Go to Display")).result
        }
        val heardResult = issued(heard(NavigationRequests.initial(), session = 1)).let {
            delivered(complete(it.state, it.ticket, "go to display.")).result
        }
        assertEquals(typedResult, heardResult)
        assertEquals(goTo(NavigationKind.SETTING, "setting.display"), heardResult)
    }

    @Test fun `stale oversized text is ignored before any matching`() {
        val old = issued(typed(NavigationRequests.initial()))
        val newer = issued(typed(old.state))
        val late = complete(newer.state, old.ticket, "x".repeat(10_000))
        assertEquals("ignored, not refused as too long", NavigationCompletion.Ignored(newer.state), late)
    }

    @Test fun `a refused issuance keeps a valid pending request`() {
        val pending = issued(heard(NavigationRequests.initial(), session = 8))
        val refusals = listOf(typed(pending.state, generation = 0), heard(pending.state, session = 8),
            heard(pending.state, session = 0))
        for (refusal in refusals) assertSame(pending.state, refused(refusal).state)
        assertEquals(goTo(NavigationKind.PAGE, "page.library"),
            delivered(complete(pending.state, pending.ticket, "go to library")).result)
    }

    /** What a run of transitions ends with: the final shape, what was issued and every delivered result. */
    private data class Trace(val shape: List<Any>, val issued: Long, val lastSession: Long,
        val delivered: List<NavigationResult>)

    /** One owner driven through a fixed mix of transitions, including stale and foreign completions. */
    private inner class Mixed {
        var state = NavigationRequests.initial()
        val tickets = mutableListOf<NavigationTicket>()
        val delivered = mutableListOf<NavigationResult>()
        var session = 0L
        var lastSession = 0L

        fun take(issuance: NavigationIssuance) {
            state = issuance.state
            if (issuance !is NavigationIssuance.Issued) return
            tickets += issuance.ticket
            issuance.ticket.heardSession?.let { lastSession = it }
        }

        fun finish(ticket: NavigationTicket?, text: String) {
            val completion = ticket?.let { complete(state, it, text) } ?: return
            state = completion.state
            if (completion is NavigationCompletion.Delivered) delivered += completion.result
        }

        fun step(step: Int) {
            when (step % 7) {
                0 -> take(typed(state))
                1 -> take(heard(state, session = ++session))
                2 -> finish(tickets.getOrNull(tickets.size - 2), "go to library")
                3 -> finish(tickets.lastOrNull(), if (step % 2 == 0) "go to display" else "voice")
                4 -> if (step % 3 == 0) state = NavigationRequests.hide(state)
                5 -> state = NavigationRequests.show(state)
                else -> state = NavigationRequests.cancel(state)
            }
        }
    }

    /** One fixed sequence of a thousand mixed transitions. */
    private fun run(): Trace {
        val mixed = Mixed()
        repeat(1_000) { mixed.step(it) }
        return Trace(shape(mixed.state), mixed.tickets.size.toLong(), mixed.lastSession, mixed.delivered)
    }

    @Test fun `a thousand mixed transitions are deterministic and keep a constant state`() {
        val first = run()
        assertEquals(first, run())
        assertEquals("one count per issued ticket, the last heard session as the voice mark",
            listOf(first.issued, first.lastSession), first.shape.take(2))
        assertTrue("some results were delivered", first.delivered.isNotEmpty())
        assertTrue("each delivery is one current request", first.delivered.size <= first.issued)
        assertEquals("the state is still only counters, visibility and one ticket", 4,
            NavigationRequestState::class.java.declaredFields.count { !it.isSynthetic })
        // Worked out by hand: each seven-step cycle issues one typed then one heard request (session = cycle + 1),
        // ignores the replaced typed ticket, delivers the heard one at step 7k+3 ("voice" on odd steps, "go to
        // display" on even ones), then sometimes hides, shows and cancels. A thousand steps are 142 whole cycles
        // and steps 0 to 5 of one more, so 143 cycles issue and deliver, and the run ends shown with nothing active.
        val cycles = 143
        val voice = NavigationResult.Search(
            listOf(NavigationHit(NavigationRoute(NavigationKind.PAGE, "page.voice"), "Voice search")))
        val display = goTo(NavigationKind.SETTING, "setting.display")
        assertEquals(List(cycles) { if (it % 2 == 0) voice else display }, first.delivered)
        assertEquals(listOf(2L * cycles, cycles.toLong(), true, false), first.shape)
        assertEquals(listOf(2L * cycles, cycles.toLong()), listOf(first.issued, first.lastSession))
    }

    @Test fun `neither state nor ticket keeps words, values or actions, and delivery is the shared policy`() {
        val canary = "go to zq-canary-value-5e1"
        val issuance = issued(heard(NavigationRequests.initial(), session = 1))
        val delivered = delivered(complete(issuance.state, issuance.ticket, canary))
        assertEquals(NavigationSearch.find(shipped, canary), delivered.result)
        for (owner in listOf(issuance.state, issuance.ticket, delivered.state)) {
            val fields = owner.javaClass.declaredFields.filter { !it.isSynthetic }
            assertTrue("$fields", fields.none { it.type == String::class.java || it.type == CharSequence::class.java })
            for (field in fields) {
                field.isAccessible = true
                assertFalse("${field.name} keeps the words", "${field.get(owner)}".contains("canary"))
            }
        }
        assertEquals(listOf("active", "issuedThrough", "visible", "voiceThrough"),
            NavigationRequestState::class.java.declaredFields.filter { !it.isSynthetic }.map { it.name }.sorted())
        assertEquals(listOf("catalog", "generation", "heardSession", "origin", "requestId"),
            NavigationTicket::class.java.declaredFields.filter { !it.isSynthetic }.map { it.name }.sorted())
    }
}
