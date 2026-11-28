/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The per-game screen order store (IMPLEMENTATION-BASELINE-558; INV-77): a game's order is written only against the exact
 * order a surface showed, a stale or repeated press changes it at most once, an uncertain save resolves from its receipt
 * without writing, changing back writes "not swapped" at the next revision rather than deleting the row, and a write
 * touches only that game's own row, never the arrangement or another game's order. Every case uses real scanned games.
 */
@RunWith(AndroidJUnit4::class)
class GameScreenOrdersTest {
    private fun cartridge(title: String): ByteArray {
        val bytes = ByteArray(32 * 1024)
        title.forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** Two published games in a real store: the orders, the store and both game IDs. */
    private fun withGames(test: suspend (GameScreenOrders, DurableStore, String, String) -> Unit) = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to mapOf("Game Boy/One.gbc" to cartridge("ONE"),
                "Game Boy/Two.gbc" to cartridge("TWO")))
            f.roots(1)
            val single = RootScopeProofVerifier { _, _ -> error("single folder") }
            val status = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true,
                fastPath = true).scanGames()
            assertTrue("$status", status is LibraryScanStatus.Published)
            val games = f.store.assetTransaction {
                usePrepared("SELECT gameId FROM library_browse_entry ORDER BY gameId LIMIT 3") {
                    buildList { while (it.step()) add(it.getText(0)) }
                }
            }
            assertEquals("$games", 2, games.size)
            test(GameLaunches.forTesting(f.store).screenOrders(), f.store, games[0], games[1])
        }
    }

    private fun command(shown: GameScreenOrder, swapped: Boolean, id: UUID = UUID.randomUUID()) =
        GameScreenOrderCommand(id, shown, swapped)

    private suspend fun rows(store: DurableStore, query: String): List<List<String?>> = store.assetTransaction {
        usePrepared(query) {
            buildList {
                while (it.step()) add((0 until it.getColumnCount()).map { column ->
                    if (it.isNull(column)) null else it.getText(column)
                })
            }
        }
    }

    @Test fun aNewGameIsNotSwappedAndChangingBackKeepsItsRowAtTheNextRevision() = withGames { orders, store, game, _ ->
        val first = orders.read(game)
        assertFalse("a game that never had an order shows the configuration's games display", first.swapped)
        assertEquals(0L, first.revision)
        assertEquals("no row is invented by reading", emptyList<List<String?>>(),
            rows(store, "SELECT * FROM game_screen_order"))
        val swapped = orders.choose(command(first, true)) as GameScreenOrderResult.Durable
        assertTrue(swapped.order.swapped)
        assertEquals(1L, swapped.order.revision)
        assertEquals("the durable answer is what a fresh read shows", swapped.order, orders.read(game))
        val back = orders.choose(command(swapped.order, false)) as GameScreenOrderResult.Durable
        assertFalse(back.order.swapped)
        assertEquals("changing back is a newer revision, never a reset to 0", 2L, back.order.revision)
        assertEquals("changing back writes not swapped; the row is kept", listOf(listOf(game, "0", "2")),
            rows(store, "SELECT gameId,swapped,revision FROM game_screen_order"))
    }

    @Test fun aStaleShownOrderIsAConflictAndNeverOverwritesTheNewerOne() = withGames { orders, _, game, _ ->
        val shown = orders.read(game)
        val newer = orders.choose(command(shown, true)) as GameScreenOrderResult.Durable
        val stale = orders.choose(command(shown, false))
        assertEquals("the conflict shows the current order", GameScreenOrderResult.Conflict(newer.order), stale)
        assertEquals(newer.order, orders.read(game))
        val elsewhere = orders.choose(command(newer.order.copy(generation = UUID.randomUUID()), false))
        assertEquals("another store generation's order is stale too", GameScreenOrderResult.Conflict(newer.order),
            elsewhere)
        assertEquals(newer.order, orders.read(game))
    }

    @Test fun aRepeatedPressAnswersFromItsReceiptAndALaterChangeSupersedesIt() = withGames { orders, _, game, _ ->
        val once = command(orders.read(game), true)
        val first = orders.choose(once) as GameScreenOrderResult.Durable
        assertEquals("the same answer, no second write", first, orders.choose(once))
        assertEquals(1L, orders.read(game).revision)
        assertEquals("resolving reads the receipt", first, orders.resolve(once))
        assertTrue(orders.choose(command(orders.read(game), false)) is GameScreenOrderResult.Durable)
        val later = orders.resolve(once)
        assertEquals("an older durable write is superseded, never current", GameScreenOrderResult.Superseded(
            orders.read(game)), later)
        assertEquals("a late repeat of the old press changes nothing", later, orders.choose(once))
        assertFalse(orders.read(game).swapped)
    }

    @Test fun anUnsentOperationIsUnknownAndAReusedIdentityIsRefused() = withGames { orders, _, game, _ ->
        val unsent = command(orders.read(game), true)
        assertEquals("never sent, never acknowledged", GameScreenOrderResult.Unknown(unsent.operationId),
            orders.resolve(unsent))
        assertEquals("resolving never creates the write", 0L, orders.read(game).revision)
        assertTrue(orders.choose(unsent) is GameScreenOrderResult.Durable)
        val reused = command(orders.read(game), false, unsent.operationId)
        assertEquals(GameScreenOrderResult.OperationIdReused, orders.choose(reused))
        assertTrue(orders.read(game).swapped)
    }

    @Test fun aWriteTouchesOnlyThisGamesRowNeverTheArrangementOrAnotherGame() = withGames { orders, store, game, other ->
        val arrangements = DisplayArrangements.forStore(store)
        val digest = DisplayArrangements.configurationDigest("handheld-key")
        assertTrue(arrangements.confirm(digest, "layout-a", null, 0, UUID.randomUUID()) is DisplayArrangementResult.Recorded)
        val otherOrder = orders.choose(command(orders.read(other), true)) as GameScreenOrderResult.Durable
        val arrangementBefore = rows(store, "SELECT * FROM display_arrangement")
        assertEquals(1, arrangementBefore.size)
        assertTrue(orders.choose(command(orders.read(game), true)) is GameScreenOrderResult.Durable)
        assertTrue(orders.choose(command(orders.read(game), false)) is GameScreenOrderResult.Durable)
        assertEquals("the arrangement is a separate record", arrangementBefore,
            rows(store, "SELECT * FROM display_arrangement"))
        assertEquals("another game's order is untouched", otherOrder.order, orders.read(other))
        val stray = UUID.randomUUID().toString()
        try { orders.read(stray); fail("a game the store does not know has no order") } catch (_: IllegalStateException) {}
        val malformed = command(orders.read(game), true).let { it.copy(expected = it.expected.copy(gameId = "not-a-uuid")) }
        assertEquals(GameScreenOrderResult.InvalidCommand, orders.choose(malformed))
        assertEquals(GameScreenOrderResult.InvalidCommand, orders.resolve(malformed))
        assertEquals(listOf(listOf("0")), rows(store, "SELECT COUNT(*) FROM game_screen_order WHERE gameId='$stray'"))
    }

    @Test fun receiptsStayBoundedAndTheOldestBecomesUnknown() = withGames { orders, store, game, _ ->
        val first = command(orders.read(game), true)
        assertTrue(orders.choose(first) is GameScreenOrderResult.Durable)
        repeat(128) { index ->
            assertTrue(orders.choose(command(orders.read(game), index % 2 == 1)) is GameScreenOrderResult.Durable)
        }
        assertEquals("128 receipts are kept", listOf(listOf("128")),
            rows(store, "SELECT COUNT(*) FROM game_screen_order_receipt"))
        assertEquals("the oldest receipt was dropped, so its outcome is no longer claimed",
            GameScreenOrderResult.Unknown(first.operationId), orders.resolve(first))
        assertEquals(129L, orders.read(game).revision)
    }
}
