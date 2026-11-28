/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opaque native choices never acquire launch/persistence authority; source proof and exact producer stay separate. */
class ThemeDetailsOffersTest {
    private fun candidate(n: Long = 1) = ThemeDetailsCandidate(LibraryGamePreview(UUID(0, n), "gb",
        "Theme fixture $n", LibraryTitleSource.SOURCE_LABEL, false, false, false, 0, 0, 0, true), "Theme fixture $n")

    /** Native game identities are private; a fresh token selects only its offered immutable value. */
    @Test fun opaqueChoicesNeedCurrentProofAndDoNotExposeTheGameIdentifier() = runBlocking<Unit> {
        val offers = ThemeDetailsOffers()
        val producer = offers.producer()
        var allowed = true
        val game = candidate()
        producer.publish(listOf(game)) { allowed }
        val choice = offers.choices().single()
        assertTrue(choice.choice.matches(Regex("[0-9a-f]{32}")))
        assertNotEquals(game.game.gameId.toString().replace("-", ""), choice.choice)
        assertEquals(game.label, choice.label)
        assertNull(offers.select(game.game.gameId.toString()))
        val selected = checkNotNull(offers.select(choice.choice))
        assertEquals(game.game, selected.game)
        assertTrue(selected.permitted())
        allowed = false
        assertTrue(offers.choices().isEmpty())
        assertNull(offers.select(choice.choice))
        assertFalse(selected.permitted())
    }

    /** Reject a whole malformed publication, including all bounds and private/nonlocal provider metadata. */
    @Test fun invalidNativeListsRevokeTheWholePreviousOffer() = runBlocking<Unit> {
        val game = candidate()
        val invalid = listOf(List(41) { candidate(it.toLong()) }, listOf(game, game),
            listOf(game.copy(label = " ")), listOf(game.copy(label = "x".repeat(257))),
            listOf(game.copy(game = game.game.copy(unavailable = true))),
            listOf(game.copy(game = game.game.copy(hidden = true))),
            listOf(game.copy(game = game.game.copy(hasCurrentLocalSource = false)))) +
            listOf(GameProviderKind.ANDROID, GameProviderKind.APP_SHORTCUT).map {
                listOf(game.copy(game = game.game.copy(providerKinds = listOf(it))))
            }
        for (games in invalid) {
            val offers = ThemeDetailsOffers()
            val producer = offers.producer()
            producer.publish(listOf(game)) { true }
            val old = offers.choices().single().choice
            producer.publish(games) { true }
            assertTrue(offers.choices().isEmpty())
            assertNull(offers.select(old))
        }
        val offers = ThemeDetailsOffers()
        offers.producer().publish(List(40) { candidate(it.toLong()).copy(label = "x".repeat(256)) }) { true }
        assertEquals(40, offers.choices().size)
    }

    /** Old producer writes/disposal and the same game republished cannot revive old opaque choices. */
    @Test fun producerReplacementRepublishAndDisposalRetireOldChoices() = runBlocking<Unit> {
        val offers = ThemeDetailsOffers()
        val old = offers.producer()
        old.publish(listOf(candidate())) { true }
        val first = offers.choices().single().choice
        val current = offers.producer()
        current.publish(listOf(candidate(2))) { true }
        old.publish(listOf(candidate(3))) { true }
        old.close()
        val second = offers.choices().single()
        assertEquals("Theme fixture 2", second.label)
        assertNull(offers.select(first))
        current.publish(listOf(candidate(2))) { true }
        assertNotEquals(second.choice, offers.choices().single().choice)
        assertNull(offers.select(second.choice))
        current.close()
        assertTrue(offers.choices().isEmpty())
    }

    /** A suspended successful proof cannot publish labels after replacement or a same-game ABA. */
    @Test fun suspendedListProofCannotReturnAReplacedOrDisposedSnapshot() = runBlocking<Unit> {
        for (retire in listOf("replace", "republish", "close")) {
            val offers = ThemeDetailsOffers()
            val producer = offers.producer()
            val gate = CompletableDeferred<Boolean>()
            producer.publish(listOf(candidate())) { gate.await() }
            val pending = async(start = CoroutineStart.UNDISPATCHED) { offers.choices() }
            when (retire) {
                "replace" -> offers.producer().publish(listOf(candidate(2))) { true }
                "republish" -> producer.publish(listOf(candidate())) { true }
                else -> producer.close()
            }
            gate.complete(true)
            assertTrue(retire, pending.await().isEmpty())
        }
    }

    /** A suspended selection never hands out the older game after its exact publication is retired. */
    @Test fun suspendedSelectionProofCannotReturnAnOldGame() = runBlocking<Unit> {
        val offers = ThemeDetailsOffers()
        val gate = CompletableDeferred<Boolean>()
        var waiting = false
        val producer = offers.producer()
        producer.publish(listOf(candidate())) { if (waiting) gate.await() else true }
        val token = offers.choices().single().choice
        waiting = true
        val pending = async(start = CoroutineStart.UNDISPATCHED) { offers.select(token) }
        producer.publish(listOf(candidate(2))) { true }
        gate.complete(true)
        assertNull(pending.await())
    }

    /** Deliberate Library disposal need not kill the chosen preview, but live source withdrawal still does. */
    @Test fun selectedValueKeepsItsSourceProofAfterItsOfferCompositionCloses() = runBlocking<Unit> {
        val offers = ThemeDetailsOffers()
        val producer = offers.producer()
        var ready = true
        producer.publish(listOf(candidate())) { ready }
        val selected = checkNotNull(offers.select(offers.choices().single().choice))
        producer.close()
        assertTrue(offers.choices().isEmpty())
        assertTrue(selected.permitted())
        ready = false
        assertFalse(selected.permitted())
    }

    /** Proof failures deny; structured cancellation propagates instead of becoming stale permission. */
    @Test fun exceptionsDenyAndCancellationStillCancels() = runBlocking<Unit> {
        val offers = ThemeDetailsOffers()
        val producer = offers.producer()
        producer.publish(listOf(candidate())) { throw IllegalStateException("fixture") }
        assertTrue(offers.choices().isEmpty())
        producer.publish(listOf(candidate())) { throw CancellationException("fixture cancellation") }
        var cancelled = false
        try { offers.choices() } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }

    /** Caller-owned mutable collections cannot rewrite a previously admitted game value. */
    @Test fun publishedValuesDefensivelyCopyTheirNativeProviderMetadata() = runBlocking<Unit> {
        val providers = mutableListOf<GameProviderKind>()
        val games = mutableListOf(candidate().let { it.copy(game = it.game.copy(providerKinds = providers)) })
        val offers = ThemeDetailsOffers()
        offers.producer().publish(games) { true }
        providers += GameProviderKind.ANDROID
        games.clear()
        val choice = offers.choices().single()
        assertTrue(checkNotNull(offers.select(choice.choice)).game.providerKinds.isEmpty())
    }

    /** The same callback cannot revive a suspended old result across native withhold/recertification. */
    @Test fun selectedProofRecertificationFencesASameCallbackAba() = runBlocking<Unit> {
        val gate = CompletableDeferred<Boolean>()
        val proof: suspend () -> Boolean = { gate.await() }
        val game = candidate()
        val selected = ThemeDetailsSelection(game.game, game.label, proof)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { selected.permitted() }
        selected.withhold()
        assertFalse(selected.permitted())
        selected.certify(proof)
        gate.complete(true)
        assertFalse(pending.await())
        assertTrue(selected.permitted())
    }

    /** Renewed native certificates preserve default-deny errors and structured cancellation. */
    @Test fun renewedSelectedProofErrorsDenyAndCancellationPropagates() = runBlocking<Unit> {
        val game = candidate()
        val selected = ThemeDetailsSelection(game.game, game.label) { true }
        selected.certify { throw IllegalStateException("fixture") }
        assertFalse(selected.permitted())
        selected.certify { throw CancellationException("fixture cancellation") }
        var cancelled = false
        try { selected.permitted() } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }
}
