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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-07.03's "background scans cannot change a pending target" (IMPLEMENTATION-BASELINE-511) on the real store: a
 * library scanned and published by [withBulkLibrary], then scanned again by [rescanPublishedLibrary] while a launch is
 * prepared or sent. The launcher records its target by stable game ID ([GameLaunches.prepare]) and, right before the
 * send, reads [GameLaunches.source] again and sends only when it equals what it read at the press (GameLauncher's
 * dispatch proof). These cases pin what that recheck sees across a real scan: an unrelated scan leaves the target
 * exactly as chosen, a scan that loses the target's own file never hands over another game's file, and the launch
 * journal is the scan's to leave alone. Planned document IDs come from the scan fixture's provider ("root-0-extra-001"
 * is extra-1.rom, "root-0-entry" is game.m3u, whose disc image is "root-0-bin"); nothing is read from a device.
 */
@RunWith(AndroidJUnit4::class)
class PendingLaunchTargetScanTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * What the launcher records for [game] before it sends it. The journal stores the system and route the launcher chose
     * and never classifies them; these are the fixture's explicit inputs, as GameLaunchesTest's are.
     */
    private fun request(game: LibraryGamePreview, query: String? = null) = LaunchRequest(game.gameId.toString(),
        "psp", "org.ppsspp.ppsspp", "1.18.1", "view-content", "library", query)

    private suspend fun sourceOf(launches: GameLaunches, game: LibraryGamePreview): LaunchSource =
        launches.source(game.gameId.toString())

    /**
     * INV-04, INV-11, INV-13, INV-21, INV-117: while a launch of extra-1.rom is prepared, a background scan publishes two
     * new games and game.m3u loses its disc image. The target keeps its game ID, the file the send rechecks is exactly
     * the one read at the press (so the send is neither refused nor redirected), the scan leaves the prepared record as
     * it was, and that record is then sent once and returned to once.
     */
    @Test fun aScanWhileALaunchIsPreparedLeavesItsTargetExactlyAsChosen() = runBlocking {
        withBulkLibrary(3) { library ->
            val launches = GameLaunches.forTesting(library.store)
            val before = library.games().associateBy { requireNotNull(it.title) }
            val target = before.getValue("extra-1.rom")
            val chosen = sourceOf(launches, target)
            assertTrue("prerequisite: the target resolves to its file ($chosen)", chosen is LaunchSource.Ready)
            val file = chosen as LaunchSource.Ready
            assertEquals("the target's own document", "root-0-extra-001", file.documentId)
            assertEquals("extra-1.rom", file.title)
            val pending = launches.prepare(request(target), 1_000)
            assertEquals(LaunchState.Preparing, pending.state)

            library.f.extraOrdinaryDocuments = 5
            library.f.omittedDocumentIds = setOf("root-0-bin")
            rescanPublishedLibrary(library.f)

            val after = library.games().associateBy { requireNotNull(it.title) }
            assertEquals("the scan published the two new games", setOf("extra-3.rom", "extra-4.rom"),
                after.keys - before.keys)
            assertEquals("the target keeps its stable identity", target.gameId, after.getValue("extra-1.rom").gameId)
            assertEquals("what the send rechecks is exactly what the press read", chosen, sourceOf(launches, target))
            for (other in after.values.filter { it.gameId != target.gameId }) {
                val theirs = sourceOf(launches, other)
                assertTrue("${other.title} is never handed the target's file ($theirs)",
                    theirs !is LaunchSource.Ready || theirs.documentId != file.documentId)
            }
            assertEquals("the scan left the prepared launch untouched", pending, launches.latest())
            assertTrue("it is still sent", launches.dispatched(pending.launchId))
            assertFalse("and only once", launches.dispatched(pending.launchId))
            assertEquals("the return names the chosen game", pending.copy(state = LaunchState.Dispatched),
                launches.takeReturn(9_000))
            assertNull("returned to once", launches.takeReturn(9_500))
        }
    }

    /**
     * INV-04, INV-11, INV-13, INV-128, INV-418: a scan that loses the pending target's own file (a one-file game, then a
     * game whose disc image went missing) never redirects it. The target's game ID resolves to exactly the document read
     * at the press, or to nothing that can be sent; no other game is ever handed that document; and the prepared launch
     * still names the target and is untouched by the scan.
     */
    @Test fun aScanThatLosesThePendingGamesFileNeverRedirectsIt() = runBlocking {
        for ((title, document, lost) in listOf(Triple("extra-1.rom", "root-0-extra-001", "root-0-extra-001"),
            Triple("game.m3u", "root-0-entry", "root-0-bin"))) withBulkLibrary(3) { library ->
            val launches = GameLaunches.forTesting(library.store)
            val target = library.games().single { it.title == title }
            val chosen = sourceOf(launches, target)
            assertTrue("prerequisite: $title resolves to its file ($chosen)", chosen is LaunchSource.Ready)
            assertEquals("$title: its own document", document, (chosen as LaunchSource.Ready).documentId)
            val pending = launches.prepare(request(target), 1_000)

            library.f.omittedDocumentIds = setOf(lost)
            rescanPublishedLibrary(library.f)

            val now = sourceOf(launches, target)
            assertTrue("$title: never another file than the one chosen ($now)", now !is LaunchSource.Ready || now == chosen)
            for (other in library.games().filter { it.gameId != target.gameId }) {
                val theirs = sourceOf(launches, other)
                assertTrue("$title: ${other.title} is never handed the target's file ($theirs)",
                    theirs !is LaunchSource.Ready || theirs.documentId != document)
            }
            assertEquals("$title: the prepared launch still names its target, untouched", pending, launches.latest())
        }
    }

    /**
     * INV-21, INV-89, INV-177: a launch sent before a background scan and before the app's process went away (the store
     * closed and opened again by a new owner) is returned to exactly once, with the game, surface and place it left
     * from, and never sent again; the target still resolves to its own file in the rescanned library.
     */
    @Test fun aSentLaunchIsReturnedToOnceAfterAScanAndANewProcess() = runBlocking {
        withBulkLibrary(2) { library ->
            val target = library.games().single { it.title == "extra-0.rom" }
            val sent = GameLaunches.forTesting(library.store).let { launches ->
                launches.prepare(request(target, query = "Racing"), 1_000).also {
                    assertTrue("prerequisite: dispatched", launches.dispatched(it.launchId))
                }
            }
            library.f.extraOrdinaryDocuments = 4
            rescanPublishedLibrary(library.f)
            library.store.close()
            val reopened = DurableStore.open(context, library.f.name)
            try {
                val journal = GameLaunches.forTesting(reopened)
                assertEquals("the return names the game, surface and place it left from",
                    sent.copy(state = LaunchState.Dispatched), journal.takeReturn(60_000))
                assertNull("returned to once, never replayed", journal.takeReturn(61_000))
                val latest = journal.latest()
                assertEquals(LaunchState.Returned, latest?.state)
                assertEquals(60_000L, latest?.returnedMillis)
                val file = journal.source(target.gameId.toString())
                assertTrue("the target is still in the rescanned library ($file)", file is LaunchSource.Ready)
                assertEquals("root-0-extra-000", (file as LaunchSource.Ready).documentId)
            } finally { reopened.close() }
        }
    }
}
