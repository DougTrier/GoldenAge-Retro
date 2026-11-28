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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The durable launch record (IMPLEMENTATION-BASELINE-52; INV-21, INV-177). */
@RunWith(AndroidJUnit4::class)
class GameLaunchesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withStore(test: suspend (DurableStore) -> Unit) = runBlocking {
        val name = "persistence-test-launches-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { test(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private fun request(game: String = UUID.randomUUID().toString()) =
        LaunchRequest(game, "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", "voice", "star racer")

    /** Recorded before dispatch; each move happens once; a returned launch is never dispatched or returned again. */
    @Test fun aLaunchMovesForwardOnceAndIsReturnedToOnce() = withStore { store ->
        val launches = GameLaunches.forTesting(store)
        val record = launches.prepare(request(), 1_000)
        assertEquals(LaunchState.Preparing, record.state)
        assertEquals(record, launches.latest())
        assertTrue(launches.dispatched(record.launchId))
        assertFalse("dispatched once", launches.dispatched(record.launchId))
        assertFalse("a dispatched launch is not refused afterwards", launches.refused(record.launchId, "EmulatorRefused"))
        assertTrue(launches.returned(record.launchId, 5_000))
        assertFalse("returned once, never replayed", launches.returned(record.launchId, 6_000))
        assertEquals(LaunchState.Returned, launches.latest()?.state)
    }

    /** A refusal is recorded with its kind and is never returned to. */
    @Test fun aRefusedLaunchKeepsItsReasonAndIsNotReturnedTo() = withStore { store ->
        val launches = GameLaunches.forTesting(store)
        val record = launches.prepare(request(), 1_000)
        assertTrue(launches.refused(record.launchId, "EmulatorMissing"))
        assertFalse(launches.returned(record.launchId, 2_000))
        val latest = launches.latest()!!
        assertEquals(LaunchState.Refused, latest.state); assertEquals("EmulatorMissing", latest.failure)
    }

    /** INV-21: a launch left preparing (the app died before dispatch) is abandoned by the next one, never replayed. */
    @Test fun aLaunchThatNeverDispatchedIsAbandonedNotReplayed() = withStore { store ->
        val launches = GameLaunches.forTesting(store)
        val first = launches.prepare(request(), 1_000)
        val second = launches.prepare(request(), 2_000)
        assertNotEquals(first.launchId, second.launchId)
        assertFalse("the abandoned launch can no longer be dispatched", launches.dispatched(first.launchId))
        assertEquals(second, launches.latest())
    }

    /**
     * The record survives the store closing and opening again, as it must survive the app being killed: its stable game,
     * platform, emulator and route identity, state and timing. A voice launch's heard words are never part of it (INV-162).
     */
    @Test fun theRecordIsDurableAcrossReopen() = runBlocking {
        val name = "persistence-test-launches-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val sent = request()
            val record = GameLaunches.forTesting(store).prepare(sent, 1_000)
            assertTrue(GameLaunches.forTesting(store).dispatched(record.launchId))
            store.close()
            store = DurableStore.open(context, name)
            val reopened = GameLaunches.forTesting(store).latest()!!
            assertEquals(LaunchRecord(record.launchId, sent.gameId, sent.platformId, sent.emulatorPackage, sent.emulatorVersion,
                sent.route, LaunchState.Dispatched, null, "voice", null, 1_000, null), reopened)
            assertEquals("the heard words are not stored", null, reopened.returnQuery)
        } finally { store.close(); deleteTestDatabase(context, name) }
    }

    /** History is bounded to the most recent launches. */
    @Test fun historyIsBounded() = withStore { store ->
        val launches = GameLaunches.forTesting(store)
        repeat(40) { launches.prepare(request(), it.toLong()) }
        val rows = store.assetTransaction { usePrepared("SELECT count(*) FROM launch_record") { it.step(); it.getLong(0) } }
        assertEquals(32L, rows)
    }

    /** A scanned game resolves to its folder grant and document; an unknown game is not in the library. */
    @Test fun aScannedGameResolvesToItsFile() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to mapOf("Game Boy/Test.gbc" to cartridge()))
            f.roots(1)
            val single = RootScopeProofVerifier { _, _ -> error("single folder") }
            val status = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()
            assertTrue("$status", status is LibraryScanStatus.Published)
            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val game = (catalog.firstFiltered(LibraryBrowseScope.SOURCE_ALL) as LibraryBrowseView.Page).games.single()
            catalog.close()
            val launches = GameLaunches.forTesting(f.store)
            val source = launches.source(game.gameId.toString()) as LaunchSource.Ready
            assertTrue("the document is under the folder's grant", source.documentId.isNotEmpty() && source.treeUri.isNotEmpty())
            assertEquals(LaunchSource.NotInLibrary, launches.source(UUID.randomUUID().toString()))
        }
    }

    /** Slice A2: a quick return is one within 30 seconds of the send; a longer game is not. */
    @Test fun aQuickReturnIsOneWithinThirtySeconds() = withStore { store ->
        val launches = GameLaunches.forTesting(store)
        val game = UUID.randomUUID().toString()
        val quick = launches.prepare(request(game), 10_000)
        launches.dispatched(quick.launchId); launches.returned(quick.launchId, 25_000)
        assertTrue(launches.latestFor(game)!!.quickReturn)
        val played = launches.prepare(request(game), 100_000)
        launches.dispatched(played.launchId); launches.returned(played.launchId, 100_000 + 30 * 60_000)
        assertFalse(launches.latestFor(game)!!.quickReturn)
    }

    /** INV-133: a game's chosen emulator is kept until the user changes or clears it, and survives reopening. */
    @Test fun aGamesChosenEmulatorIsKeptUntilTheUserChangesIt() = runBlocking {
        val name = "persistence-test-choices-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val game = UUID.randomUUID().toString()
            GameLaunches.forTesting(store).choose(game, "retroarch.aarch64.playstation")
            store.close(); store = DurableStore.open(context, name)
            val launches = GameLaunches.forTesting(store)
            assertEquals("retroarch.aarch64.playstation", launches.choice(game))
            launches.choose(game, "duckstation.boot"); assertEquals("duckstation.boot", launches.choice(game))
            launches.choose(game, null); assertEquals(null, launches.choice(game))
        } finally { store.close(); deleteTestDatabase(context, name) }
    }
}
