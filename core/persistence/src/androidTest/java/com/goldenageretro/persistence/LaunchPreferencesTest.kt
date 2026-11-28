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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The guarded emulator choice store (IMPLEMENTATION-BASELINE-264, whose device tests were deferred): a game's choice and
 * its system's default are written only against the exact revisions a chooser showed, a stale prompt never overwrites a
 * newer choice, a repeated or uncertain command answers from its receipt without writing twice, and clearing never
 * invents a replacement (INV-89, INV-90, INV-91, INV-133, INV-148). Every case uses one real scanned library game.
 */
@RunWith(AndroidJUnit4::class)
class LaunchPreferencesTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    /** One published game in a real store: its preferences, its ID and its current system. */
    private fun withGame(test: suspend (LaunchPreferences, String, String) -> Unit) = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to mapOf("Game Boy/Test.gbc" to cartridge()))
            f.roots(1)
            val single = RootScopeProofVerifier { _, _ -> error("single folder") }
            val status = f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()
            assertTrue("$status", status is LibraryScanStatus.Published)
            val (gameId, platform) = f.store.assetTransaction {
                usePrepared("SELECT gameId, platformId FROM library_browse_entry LIMIT 2") {
                    check(it.step()); (it.getText(0) to it.getText(1)).also { _ -> check(!it.step()) }
                }
            }
            test(GameLaunches.forTesting(f.store).preferences(), gameId, SearchLibrary.canonicalSystem(platform))
        }
    }

    private fun command(expected: LaunchChoiceSnapshot, route: String?, fingerprint: String?,
        scope: LaunchChoiceScope = LaunchChoiceScope.Game, ask: Boolean? = false, id: UUID = UUID.randomUUID()) =
        LaunchChoiceCommand(id, expected, scope, route, fingerprint, ask)

    @Test fun aGamesChoiceIsDurableAndOutranksItsSystemsDefault() = withGame { preferences, game, system ->
        val first = preferences.read(game, system)
        assertNull("nothing is chosen at first", first.desired.routeId)
        val default = preferences.choose(command(first, "system.route", a, LaunchChoiceScope.System))
        assertTrue("$default", default is LaunchChoiceResult.Durable)
        assertEquals("system.route", preferences.read(game, system).desired.routeId)
        val own = preferences.choose(command(preferences.read(game, system), "game.route", b))
        assertTrue("$own", own is LaunchChoiceResult.Durable)
        val now = preferences.read(game, system)
        assertEquals("the game's own choice outranks the default", "game.route", now.desired.routeId)
        assertEquals(b, now.desired.routeFingerprint)
        assertEquals("system.route", now.system.routeId)
        assertEquals("the durable answer is what a fresh read shows", (own as LaunchChoiceResult.Durable).snapshot, now)
    }

    /**
     * INV-796: a Needs review trial reads the choices of the system being tried, which the library does not hold for
     * this game, with only that system's default (the game's own choice belongs to its library system), and writes
     * nothing. An ordinary read for another system still refuses.
     */
    @Test fun aTrialReadsTheTriedSystemsDefaultOnly1122() = withGame { preferences, game, system ->
        val own = preferences.choose(command(preferences.read(game, system), "game.route", b))
        assertTrue("$own", own is LaunchChoiceResult.Durable)
        val other = "nes"
        assertTrue("an ordinary read never reads another system", runCatching { preferences.read(game, other) }.isFailure)
        val trial = preferences.readForTrial(game, other)
        assertNull("the game's own choice is not the tried system's", trial.desired.routeId)
        assertEquals(other, trial.platformId)
        assertEquals("read only: the game's choice is as it was", "game.route", preferences.read(game, system).desired.routeId)
    }

    @Test fun aStalePromptIsAConflictAndNeverOverwritesANewerChoice() = withGame { preferences, game, system ->
        val shown = preferences.read(game, system)
        assertTrue(preferences.choose(command(shown, "newer.route", a)) is LaunchChoiceResult.Durable)
        val stale = preferences.choose(command(shown, "older.route", b))
        assertTrue("$stale", stale is LaunchChoiceResult.Conflict)
        assertEquals("newer.route", preferences.read(game, system).game.routeId)
        assertEquals("the conflict shows the current choice", "newer.route",
            (stale as LaunchChoiceResult.Conflict).current.game.routeId)
    }

    @Test fun aRepeatedCommandAnswersFromItsReceiptWithoutWritingTwice() = withGame { preferences, game, system ->
        val shown = preferences.read(game, system)
        val once = command(shown, "one.route", a)
        val first = preferences.choose(once) as LaunchChoiceResult.Durable
        val again = preferences.choose(once)
        assertEquals("the same answer, no second write", first, again)
        assertEquals(first.snapshot.game.revision, preferences.read(game, system).game.revision)
        assertEquals("resolving reads the receipt", first, preferences.resolve(once))
        assertTrue(preferences.choose(command(preferences.read(game, system), "two.route", b)) is LaunchChoiceResult.Durable)
        val later = preferences.resolve(once)
        assertTrue("an older durable write is superseded, never current: $later", later is LaunchChoiceResult.Superseded)
    }

    @Test fun anUnsentOperationIsUnknownAndAReusedIdentityIsRefused() = withGame { preferences, game, system ->
        val shown = preferences.read(game, system)
        val unsent = command(shown, "one.route", a)
        assertEquals("never sent, never acknowledged", LaunchChoiceResult.Unknown(unsent.operationId), preferences.resolve(unsent))
        assertTrue(preferences.choose(unsent) is LaunchChoiceResult.Durable)
        val reused = command(preferences.read(game, system), "other.route", c, id = unsent.operationId)
        assertEquals(LaunchChoiceResult.OperationIdReused, preferences.choose(reused))
        assertEquals("one.route", preferences.read(game, system).game.routeId)
    }

    @Test fun theSystemScopeReturnsThisGameToTheDefaultAndAnOldPromptCannotReviveIt() = withGame { preferences, game, system ->
        assertTrue(preferences.choose(command(preferences.read(game, system), "game.route", a)) is LaunchChoiceResult.Durable)
        val beforeSystem = preferences.read(game, system)
        val all = preferences.choose(command(beforeSystem, "system.route", b, LaunchChoiceScope.System))
        assertTrue("$all", all is LaunchChoiceResult.Durable)
        val now = preferences.read(game, system)
        assertNull("this game follows the default again", now.game.routeId)
        assertEquals("system.route", now.desired.routeId)
        assertTrue("the cleared game keeps a newer revision", now.game.revision > beforeSystem.game.revision)
        val revived = preferences.choose(command(beforeSystem, "game.route", a))
        assertTrue("$revived", revived is LaunchChoiceResult.Conflict)
        assertNull(preferences.read(game, system).game.routeId)
    }

    @Test fun clearingKeepsTheRevisionAndNeverInventsAReplacement() = withGame { preferences, game, system ->
        assertTrue(preferences.choose(command(preferences.read(game, system), "game.route", a)) is LaunchChoiceResult.Durable)
        val chosen = preferences.read(game, system)
        assertTrue(preferences.choose(command(chosen, null, null, ask = null)) is LaunchChoiceResult.Durable)
        val cleared = preferences.read(game, system)
        assertNull(cleared.game.routeId); assertNull(cleared.desired.routeId)
        assertEquals("a cleared choice still moves forward", chosen.game.revision + 1, cleared.game.revision)
    }

    @Test fun aMalformedCommandIsInvalidAndWritesNothing() = withGame { preferences, game, system ->
        val shown = preferences.read(game, system)
        for (bad in listOf(command(shown, "route", "not-a-fingerprint"), command(shown, "route", null),
                command(shown, null, a), command(shown, "bad route!", a))) {
            assertEquals(LaunchChoiceResult.InvalidCommand, preferences.choose(bad))
        }
        assertEquals("nothing written", shown, preferences.read(game, system))
    }

    @Test fun aMalformedGameIdIsAnInvalidCommandNotAnEscapedException() = withGame { preferences, game, system ->
        val shown = preferences.read(game, system)
        for (id in listOf(game.uppercase(), "not-a-game", "")) {
            val bad = command(shown.copy(gameId = id), "route", a)
            assertEquals(id, LaunchChoiceResult.InvalidCommand, preferences.choose(bad))
            assertEquals(id, LaunchChoiceResult.InvalidCommand, preferences.resolve(bad))
        }
        assertEquals("nothing written", shown, preferences.read(game, system))
    }
}
