/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.UserGenreProjection.Ready
import com.goldenageretro.persistence.UserGenreProjection.Unavailable
import com.goldenageretro.persistence.UserGenreStatus.Failed
import com.goldenageretro.persistence.UserGenreStatus.Kept
import com.goldenageretro.persistence.UserGenreStatus.Pending
import java.lang.reflect.Modifier
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** [value] as a [T], or an assertion failure naming what it was: a wrong shape is a red, never a cast error. */
private inline fun <reified T> shaped(value: Any?): T =
    value as? T ?: throw AssertionError("expected ${T::class.simpleName}, got $value")

/**
 * A finite collection that reports [reported] items but offers every one of [items], counting each one handed out:
 * how far a presentation reads a genre collection whose size is wrong.
 */
private class CountedGenres(private val items: List<String>, private val reported: Int) :
    AbstractCollection<String>() {
    var visits = 0
        private set
    override val size: Int get() = reported
    override fun iterator(): Iterator<String> {
        val inner = items.iterator()
        return object : Iterator<String> {
            override fun hasNext() = inner.hasNext()
            override fun next(): String {
                if (!inner.hasNext()) throw NoSuchElementException()
                visits++
                return inner.next()
            }
        }
    }
}

/**
 * The user's genre choice as an ordinary automatic editor would show it (baseline 131; INV-89/90/91/92/96/166/332):
 * the latest desired choice, the last durable one and whether the latest is Kept, Pending or Failed, kept apart. Only
 * the exact current command's acknowledgment, or its retained receipt, makes it Kept; late, altered, foreign and lost
 * replies never erase newer intent, and explicit empty differs from reset. Expected states are written out here.
 * Fixed values only; nothing is read, written or scheduled.
 */
class UserGenrePresentationTest {
    private val generation = UUID.fromString("0b6f2d4e-8a1c-4e3b-9f5d-2c7a1e6b8d40")
    private val game = UUID.fromString("3f2b8c1e-6a4d-4e2f-9b7a-0c5d1e8f2a64")
    private val other = UUID.fromString("7c1d9e2a-4b3f-4a6e-8d2c-1f0e9b8a7c65")
    private val editor = UUID.fromString("5a9e3c1b-2d4f-4b6a-8e0c-9f1d3b5a7c21")
    private val op1 = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val op2 = UUID.fromString("22222222-2222-4222-8222-222222222222")
    private val op3 = UUID.fromString("33333333-3333-4333-8333-333333333333")

    private fun scope(epoch: Long = 4, link: Long = 7) = UserGenreScope(generation, epoch, game, link, editor)
    private fun choice(genres: List<String>?, revision: Long = 5, at: Long = 1_000, link: Long = 7,
        catalog: Int = GenreWords.VERSION) = UserGenreRead.Choice(genres, catalog, link, revision, at)
    private fun open(read: UserGenreRead = UserGenreRead.Absent, scope: UserGenreScope = scope()) =
        UserGenrePresentation.open(scope, read)
    private fun opened(read: UserGenreRead = UserGenreRead.Absent) = shaped<Ready>(open(read)).state
    private fun request(op: UUID, genres: Collection<String>?, expected: Long, at: Long = 2_000,
        generation: UUID = this.generation, epoch: Long = 4, gameId: UUID = game, link: Long = 7,
        catalog: Int = GenreWords.VERSION) =
        UserGenreRequest(generation, epoch, op, gameId, link, expected, catalog, genres, at)
    private fun ready(result: UserGenreProjection) = shaped<Ready>(result).state
    private fun refused(result: UserGenreProjection) = shaped<Unavailable>(result)

    /** Desired, durable and status: what an editor shows. */
    private fun view(state: UserGenrePresentation) = listOf(state.desired, state.durable, state.status)

    /** [state] with [request] pending. */
    private fun pend(state: UserGenrePresentation, request: UserGenreRequest) = ready(state.pending(request))

    // Opening.

    @Test fun `an absent choice opens as reset at revision zero`() {
        val state = opened()
        assertEquals(listOf(null, null, Kept), view(state))
        assertEquals(0L, state.durableRevision)
        assertEquals(scope(), state.scope)
    }

    @Test fun `a stored choice opens as its canonical sorted genres`() {
        val state = opened(choice(listOf("racing", "action")))
        assertEquals(listOf("action", "racing"), state.desired)
        assertEquals(choice(listOf("action", "racing")), state.durable)
        assertEquals(Kept, state.status)
        assertEquals(5L, state.durableRevision)
    }

    @Test fun `an explicit empty choice opens as empty, not reset`() {
        val state = opened(choice(emptyList()))
        assertEquals(emptyList<String>(), state.desired)
        assertEquals(choice(emptyList()), state.durable)
    }

    @Test fun `a reset tombstone opens as reset with its revision kept`() {
        val state = opened(choice(null, revision = 9))
        assertEquals(listOf(null, choice(null, revision = 9), Kept), view(state))
        assertEquals(9L, state.durableRevision)
    }

    @Test fun `a scope epoch below one is refused`() {
        for (epoch in listOf(0L, -1L)) {
            assertEquals(Unavailable(null, UserGenreRefusal.InvalidScope), open(scope = scope(epoch = epoch)))
        }
    }

    @Test fun `a scope link below one is refused`() {
        for (link in listOf(0L, -1L)) {
            assertEquals(Unavailable(null, UserGenreRefusal.InvalidScope), open(scope = scope(link = link)))
        }
    }

    @Test fun `a choice made for another identity link is refused`() {
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(listOf("racing"), link = 6)))
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(listOf("racing"), link = 8)))
    }

    @Test fun `a choice in another catalog version is refused`() {
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice),
            open(choice(listOf("racing"), catalog = GenreWords.VERSION + 1)))
    }

    @Test fun `a choice at revision zero is refused`() {
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(listOf("racing"), revision = 0)))
    }

    @Test fun `a choice at time zero is refused`() {
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(listOf("racing"), at = 0)))
    }

    @Test fun `a choice with an unknown genre is refused`() {
        for (bad in listOf("Racing", "racing-games", "")) {
            assertEquals(bad, Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(listOf("racing", bad))))
        }
    }

    @Test fun `a choice with a repeated genre is refused`() {
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(listOf("racing", "racing"))))
    }

    @Test fun `a choice with more genres than the catalog is refused`() {
        val all = GenreWords.IDS.sorted()
        assertEquals(Unavailable(null, UserGenreRefusal.InvalidChoice), open(choice(all + all.first())))
        assertEquals(all, opened(choice(all)).desired)
    }

    @Test fun `an understated genre collection is read no further than one past the catalog`() {
        val all = GenreWords.IDS.sorted()
        val genres = CountedGenres(all + all + all, reported = 1)
        val result = opened().pending(request(op1, genres, expected = 0))
        assertEquals(UserGenreRefusal.InvalidRequest, refused(result).reason)
        assertTrue("${genres.visits}", genres.visits <= GenreWords.IDS.size + 1)
    }

    @Test fun `changing the inputs afterwards changes nothing shown`() {
        val stored = mutableListOf("racing", "action")
        val state = opened(choice(stored))
        val asked = mutableListOf("puzzle")
        val pending = pend(state, request(op1, asked, expected = 5))
        stored += "puzzle"
        asked += "sports"
        assertEquals(listOf("action", "racing"), state.desired)
        assertEquals(listOf("action", "racing"), pending.durable?.genreIds)
        assertEquals(listOf("puzzle"), pending.desired)
    }

    @Test fun `shown lists cannot be changed`() {
        val state = pend(opened(choice(listOf("racing"))), request(op1, listOf("action", "puzzle"), expected = 5))
        for (change in listOf<() -> Unit>({ (state.desired as MutableList<String>).add("sports") },
            { (state.durable?.genreIds as MutableList<String>).clear() })) {
            assertTrue(runCatching(change).exceptionOrNull() is UnsupportedOperationException)
        }
        assertEquals(listOf("action", "puzzle"), state.desired)
        assertEquals(listOf("racing"), state.durable?.genreIds)
    }

    // Edits.

    @Test fun `an accepted edit is pending at once with the latest desired choice`() {
        val state = pend(opened(choice(listOf("racing"))), request(op1, listOf("puzzle", "action"), expected = 5))
        assertEquals(listOf(listOf("action", "puzzle"), choice(listOf("racing")), Pending(op1)), view(state))
        assertEquals(5L, state.durableRevision)
    }

    @Test fun `a reset is pending as reset`() {
        val state = pend(opened(choice(listOf("racing"))), request(op1, null, expected = 5))
        assertEquals(listOf(null, choice(listOf("racing")), Pending(op1)), view(state))
    }

    @Test fun `an explicit empty edit is pending as empty, not reset`() {
        val state = pend(opened(choice(listOf("racing"))), request(op1, emptyList(), expected = 5))
        assertEquals(listOf(emptyList<String>(), choice(listOf("racing")), Pending(op1)), view(state))
        assertNotEquals(view(pend(opened(choice(listOf("racing"))), request(op1, null, expected = 5))), view(state))
    }

    @Test fun `an edit for another generation is refused`() {
        val state = opened()
        val result = refused(state.pending(request(op1, listOf("racing"), 0,
            generation = UUID.fromString("9d8c7b6a-5f4e-4d3c-8b2a-1f0e9d8c7b6a"))))
        assertEquals(Unavailable(state, UserGenreRefusal.WrongScope), result)
        assertSame(state, result.state)
    }

    @Test fun `an edit for another epoch is refused`() {
        val state = opened()
        assertEquals(Unavailable(state, UserGenreRefusal.WrongScope),
            state.pending(request(op1, listOf("racing"), 0, epoch = 5)))
    }

    @Test fun `an edit for another game is refused`() {
        val state = opened()
        assertEquals(Unavailable(state, UserGenreRefusal.WrongScope),
            state.pending(request(op1, listOf("racing"), 0, gameId = other)))
    }

    @Test fun `an edit for another identity link is refused`() {
        val state = opened()
        assertEquals(Unavailable(state, UserGenreRefusal.WrongScope),
            state.pending(request(op1, listOf("racing"), 0, link = 8)))
    }

    @Test fun `an edit expecting a stale revision is refused`() {
        val state = opened(choice(listOf("racing")))
        for (expected in listOf(0L, 4L, 6L)) {
            assertEquals("$expected", Unavailable(state, UserGenreRefusal.StaleRevision),
                state.pending(request(op1, listOf("action"), expected)))
        }
    }

    @Test fun `an edit at time zero is refused`() {
        val state = opened()
        assertEquals(Unavailable(state, UserGenreRefusal.InvalidRequest),
            state.pending(request(op1, listOf("racing"), 0, at = 0)))
    }

    @Test fun `an edit with bad genres is refused`() {
        val state = opened()
        for (genres in listOf(listOf("Racing"), listOf("racing", "racing"), listOf("racing", "tabletop"))) {
            assertEquals("$genres", Unavailable(state, UserGenreRefusal.InvalidRequest),
                state.pending(request(op1, genres, 0)))
        }
        assertEquals(Unavailable(state, UserGenreRefusal.InvalidRequest),
            state.pending(request(op1, listOf("racing"), 0, catalog = 2)))
    }

    @Test fun `an edit collection over the catalog is refused`() {
        val state = opened()
        val all = GenreWords.IDS.sorted()
        assertEquals(Unavailable(state, UserGenreRefusal.InvalidRequest),
            state.pending(request(op1, all + "racing", 0)))
        assertEquals(all, pend(state, request(op1, all, 0)).desired)
    }

    @Test fun `a newer edit replaces the pending one and keeps the durable choice`() {
        val first = pend(opened(choice(listOf("racing"))), request(op1, listOf("action"), expected = 5))
        val second = pend(first, request(op2, listOf("puzzle"), expected = 5))
        assertEquals(listOf(listOf("puzzle"), choice(listOf("racing")), Pending(op2)), view(second))
    }

    // Completion is bound to the exact current command.

    @Test fun `a replaced command's completion is ignored`() {
        val old = request(op1, listOf("action"), expected = 5)
        val newer = pend(pend(opened(choice(listOf("racing"))), old), request(op2, listOf("puzzle"), expected = 5))
        assertSame(newer, newer.complete(old, UserGenreWrite.Durable(6)))
        assertSame(newer, newer.complete(old, null))
        assertSame(newer, newer.complete(old, UserGenreWrite.Conflict(8)))
    }

    @Test fun `the same operation with different content is ignored`() {
        val state = pend(opened(choice(listOf("racing"))), request(op1, listOf("action"), expected = 5))
        assertSame(state, state.complete(request(op1, listOf("puzzle"), expected = 5), UserGenreWrite.Durable(6)))
        assertSame(state, state.complete(request(op1, listOf("action"), expected = 5, at = 2_001),
            UserGenreWrite.Durable(6)))
        assertSame(state, state.complete(request(op1, emptyList(), expected = 5), UserGenreWrite.Durable(6)))
    }

    @Test fun `a completion for another scope is ignored`() {
        val state = pend(opened(), request(op1, listOf("action"), expected = 0))
        assertSame(state, state.complete(request(op1, listOf("action"), 0, gameId = other), UserGenreWrite.Durable(1)))
        assertSame(state, state.complete(request(op1, listOf("action"), 0, epoch = 5), UserGenreWrite.Durable(1)))
        assertSame(state, state.complete(request(op1, listOf("action"), 0, link = 8), UserGenreWrite.Durable(1)))
        val kept = opened()
        assertSame(kept, kept.complete(request(op1, listOf("action"), 0), UserGenreWrite.Durable(1)))
    }

    @Test fun `the exact durable reply keeps the choice with the command's fields`() {
        val asked = request(op1, listOf("puzzle", "action"), expected = 5, at = 2_500)
        val kept = pend(opened(choice(listOf("racing"))), asked).complete(asked, UserGenreWrite.Durable(12))
        assertEquals(listOf(listOf("action", "puzzle"), choice(listOf("action", "puzzle"), revision = 12, at = 2_500),
            Kept), view(kept))
        assertEquals(12L, kept.durableRevision)
    }

    @Test fun `a durable reply at revision zero fails as an invalid acknowledgment`() {
        val asked = request(op1, listOf("action"), expected = 0)
        val failed = pend(opened(), asked).complete(asked, UserGenreWrite.Durable(0))
        assertEquals(listOf(listOf("action"), null, Failed(op1, UserGenreFailure.InvalidAcknowledgment)), view(failed))
    }

    @Test fun `a durable reply that does not advance fails as an invalid acknowledgment`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val pending = pend(opened(choice(listOf("racing"))), asked)
        for (revision in listOf(5L, 4L, -1L)) {
            assertEquals("$revision", listOf(listOf("action"), choice(listOf("racing")),
                Failed(op1, UserGenreFailure.InvalidAcknowledgment)),
                view(pending.complete(asked, UserGenreWrite.Durable(revision))))
        }
    }

    @Test fun `a conflict keeps the latest desired choice and the durable one`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val failed = pend(opened(choice(listOf("racing"))), asked).complete(asked, UserGenreWrite.Conflict(8))
        assertEquals(listOf(listOf("action"), choice(listOf("racing")), Failed(op1, UserGenreFailure.Conflict)),
            view(failed))
    }

    /** [outcome] for a pending command: the latest desired and durable choice kept, failed with [reason]. */
    private fun assertFailedKeeping(outcome: UserGenreWrite, reason: UserGenreFailure) {
        val asked = request(op1, emptyList(), expected = 5)
        val failed = pend(opened(choice(listOf("racing"))), asked).complete(asked, outcome)
        assertEquals(listOf(emptyList<String>(), choice(listOf("racing")), Failed(op1, reason)), view(failed))
    }

    @Test fun `an identity refusal keeps intent`() =
        assertFailedKeeping(UserGenreWrite.IdentityChanged, UserGenreFailure.IdentityChanged)

    @Test fun `a wrong generation refusal keeps intent`() =
        assertFailedKeeping(UserGenreWrite.WrongGeneration, UserGenreFailure.WrongGeneration)

    @Test fun `an invalid command refusal keeps intent`() =
        assertFailedKeeping(UserGenreWrite.InvalidCommand, UserGenreFailure.InvalidCommand)

    @Test fun `an operation reuse refusal keeps intent`() =
        assertFailedKeeping(UserGenreWrite.OperationIdReused, UserGenreFailure.OperationIdReused)

    @Test fun `an expired outcome keeps intent and is never success`() =
        assertFailedKeeping(UserGenreWrite.OutcomeExpired, UserGenreFailure.Expired)

    @Test fun `a not published refusal keeps intent`() =
        assertFailedKeeping(UserGenreWrite.NotPublished, UserGenreFailure.NotPublished)

    @Test fun `an exhausted revision keeps intent`() =
        assertFailedKeeping(UserGenreWrite.RevisionExhausted, UserGenreFailure.RevisionExhausted)

    @Test fun `a lost reply is unknown, never presumed saved`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val unknown = pend(opened(choice(listOf("racing"))), asked).complete(asked, null)
        assertEquals(listOf(listOf("action"), choice(listOf("racing")), Failed(op1, UserGenreFailure.Unknown)),
            view(unknown))
    }

    @Test fun `the exact retained receipt repairs an unknown reply`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val unknown = pend(opened(choice(listOf("racing"))), asked).complete(asked, null)
        val repaired = unknown.complete(asked, UserGenreWrite.Durable(6))
        assertEquals(listOf(listOf("action"), choice(listOf("action"), revision = 6, at = 2_000), Kept), view(repaired))
    }

    @Test fun `an altered command cannot repair an unknown reply`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val unknown = pend(opened(choice(listOf("racing"))), asked).complete(asked, null)
        assertSame(unknown, unknown.complete(request(op1, listOf("puzzle"), expected = 5), UserGenreWrite.Durable(6)))
        assertSame(unknown, unknown.complete(request(op2, listOf("action"), expected = 5), UserGenreWrite.Durable(6)))
    }

    @Test fun `a repeated durable reply changes nothing`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val kept = pend(opened(choice(listOf("racing"))), asked).complete(asked, UserGenreWrite.Durable(6))
        assertSame(kept, kept.complete(asked, UserGenreWrite.Durable(6)))
        assertSame(kept, kept.complete(asked, UserGenreWrite.Durable(7)))
        assertSame(kept, kept.complete(asked, null))
    }

    @Test fun `retrying the exact failed command makes it pending again`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val failed = pend(opened(choice(listOf("racing"))), asked).complete(asked, UserGenreWrite.NotPublished)
        val retried = pend(failed, asked)
        assertEquals(listOf(listOf("action"), choice(listOf("racing")), Pending(op1)), view(retried))
        val kept = retried.complete(asked, UserGenreWrite.Durable(6))
        assertEquals(Kept, kept.status)
    }

    @Test fun `a retry expecting a stale revision is refused`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val failed = pend(opened(choice(listOf("racing"))), asked).complete(asked, UserGenreWrite.Conflict(8))
        val stale = request(op3, listOf("puzzle"), expected = 4)
        assertEquals(Unavailable(failed, UserGenreRefusal.StaleRevision), failed.pending(stale))
        assertEquals(Failed(op1, UserGenreFailure.Conflict), failed.status)
    }

    // Observed durable choices.

    @Test fun `a newer observed choice while pending keeps the latest intent`() {
        val pending = pend(opened(choice(listOf("racing"))), request(op1, listOf("action"), expected = 5))
        val observed = ready(pending.observe(choice(listOf("sports"), revision = 9, at = 3_000)))
        assertEquals(listOf(listOf("action"), choice(listOf("sports"), revision = 9, at = 3_000), Pending(op1)),
            view(observed))
        assertEquals(9L, observed.durableRevision)
    }

    @Test fun `a newer observed choice while failed keeps the latest intent`() {
        val asked = request(op1, emptyList(), expected = 5)
        val failed = pend(opened(choice(listOf("racing"))), asked).complete(asked, UserGenreWrite.Conflict(9))
        val observed = ready(failed.observe(choice(null, revision = 9)))
        assertEquals(listOf(emptyList<String>(), choice(null, revision = 9), Failed(op1, UserGenreFailure.Conflict)),
            view(observed))
    }

    @Test fun `a newer observed choice while kept becomes the desired one`() {
        val observed = ready(opened(choice(listOf("racing"))).observe(choice(listOf("puzzle"), revision = 6)))
        assertEquals(listOf(listOf("puzzle"), choice(listOf("puzzle"), revision = 6), Kept), view(observed))
    }

    @Test fun `an observed choice with the same value does not clear a pending command`() {
        val asked = request(op1, listOf("action"), expected = 5)
        val pending = pend(opened(choice(listOf("racing"))), asked)
        val observed = ready(pending.observe(choice(listOf("action"), revision = 6, at = 2_000)))
        assertEquals(Pending(op1), observed.status)
        assertEquals(listOf("action"), observed.desired)
        val kept = observed.complete(asked, UserGenreWrite.Durable(6))
        assertEquals(listOf(listOf("action"), choice(listOf("action"), revision = 6, at = 2_000), Kept), view(kept))
    }

    @Test fun `an older or equal observed choice changes nothing`() {
        val state = pend(opened(choice(listOf("racing"))), request(op1, listOf("action"), expected = 5))
        assertSame(state, ready(state.observe(choice(listOf("sports"), revision = 4))))
        assertSame(state, ready(state.observe(choice(listOf("racing")))))
    }

    @Test fun `an equal revision with different content is refused`() {
        val state = opened(choice(listOf("racing")))
        val reads =
            listOf(choice(listOf("sports")), choice(null), choice(emptyList()), choice(listOf("racing"), at = 1_001))
        for (read in reads) {
            assertEquals("$read", Unavailable(state, UserGenreRefusal.ConflictingRead), state.observe(read))
        }
    }

    @Test fun `absent or malformed reads never erase intent`() {
        val state = pend(opened(choice(null, revision = 5)), request(op1, listOf("action"), expected = 5))
        assertSame(state, ready(state.observe(UserGenreRead.Absent)))
        assertEquals(Unavailable(state, UserGenreRefusal.IdentityChanged), state.observe(UserGenreRead.IdentityChanged))
        assertEquals(Unavailable(state, UserGenreRefusal.Unreadable), state.observe(UserGenreRead.Unreadable))
        assertEquals(Unavailable(state, UserGenreRefusal.InvalidChoice),
            state.observe(choice(listOf("racing", "racing"), revision = 8)))
        assertEquals(Unavailable(null, UserGenreRefusal.IdentityChanged), open(UserGenreRead.IdentityChanged))
        assertEquals(Unavailable(null, UserGenreRefusal.Unreadable), open(UserGenreRead.Unreadable))
        assertEquals(listOf(listOf("action"), choice(null, revision = 5), Pending(op1)), view(state))
    }

    /** One fixed trace up to the largest revision; each step's expected state is written out below. */
    private fun trace(): List<List<Any?>> {
        val top = Long.MAX_VALUE
        val start = opened(choice(listOf("racing"), revision = top - 1))
        val first = request(op1, listOf("action"), expected = top - 1)
        val pending = pend(start, first)
        val kept = pending.complete(first, UserGenreWrite.Durable(top))
        val second = request(op2, emptyList(), expected = top)
        val again = pend(kept, second)
        val invalid = again.complete(second, UserGenreWrite.Durable(top))
        val lost = invalid.complete(second, null)
        return listOf(start, pending, kept, again, invalid, lost).map { view(it) + it.durableRevision }
    }

    @Test fun `sixteen bounded traces match independently listed states and the API is effect free`() {
        val top = Long.MAX_VALUE
        val expected = listOf(
            listOf(listOf("racing"), choice(listOf("racing"), revision = top - 1), Kept, top - 1),
            listOf(listOf("action"), choice(listOf("racing"), revision = top - 1), Pending(op1), top - 1),
            listOf(listOf("action"), choice(listOf("action"), revision = top, at = 2_000), Kept, top),
            listOf(emptyList<String>(), choice(listOf("action"), revision = top, at = 2_000), Pending(op2), top),
            listOf(emptyList<String>(), choice(listOf("action"), revision = top, at = 2_000),
                Failed(op2, UserGenreFailure.InvalidAcknowledgment), top),
            listOf(emptyList<String>(), choice(listOf("action"), revision = top, at = 2_000),
                Failed(op2, UserGenreFailure.Unknown), top),
        )
        repeat(16) { round -> assertEquals("round $round", expected, trace()) }
        val type = UserGenrePresentation::class.java
        assertTrue(type.declaredConstructors.filter { !it.isSynthetic }.all { Modifier.isPrivate(it.modifiers) })
        assertTrue(Modifier.isFinal(type.modifiers))
        assertEquals(listOf("complete", "getDesired", "getDurable", "getDurableRevision", "getScope", "getStatus",
            "observe", "pending"), type.declaredMethods.filter { !it.isSynthetic && Modifier.isPublic(it.modifiers) &&
            !Modifier.isStatic(it.modifiers) }.map { it.name }.sorted())
        val fields = type.declaredFields.filter { !it.isSynthetic && !Modifier.isStatic(it.modifiers) }
        assertTrue("$fields", fields.all { Modifier.isPrivate(it.modifiers) && Modifier.isFinal(it.modifiers) })
        val forbidden = listOf(Function::class.java, Runnable::class.java, Thread::class.java,
            java.util.concurrent.Executor::class.java, java.util.Random::class.java, java.time.Clock::class.java)
        assertTrue("$fields", fields.none { field -> forbidden.any { it.isAssignableFrom(field.type) } })
        assertNull(opened().durable)
    }
}
