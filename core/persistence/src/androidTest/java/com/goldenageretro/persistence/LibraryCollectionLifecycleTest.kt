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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A person's custom collection from start to end through the app-facing doors only (IMPLEMENTATION-BASELINE-511;
 * baselines 286–290): [LibraryCollectionCreate], [LibraryCollectionEditors], [LibraryCollectionMemberEditors],
 * [LibraryCollections] reads and the collection-scoped [LibraryBrowseCatalog], over a real library that
 * [withBulkLibrary] scanned and published (game.m3u and extra-0.rom to extra-2.rom). Earlier tests prove each writer
 * and reader on raw rows; these prove the whole round trip a person makes: create, rename, reorder, add and remove,
 * delete and recover, the store opening again in a new process, and a background scan losing and returning a member's
 * file. Collection IDs are fixed so that their UUID order is the reverse of the order a person gives them.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionLifecycleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** The two collections of every case: Racing sorts first by UUID, Puzzle first by the position a person gives it. */
    private val racing = UUID.fromString("00000000-0000-4000-8000-000000000511")
    private val puzzle = UUID.fromString("ffffffff-0000-4000-8000-000000000511")

    private suspend fun create(store: DurableStore, id: UUID, name: String, position: Long) {
        val admitted = LibraryCollectionCreate.forTesting(store, name, position, collectionId = id)
        assertTrue("$name is admitted ($admitted)", admitted is CollectionCreateAdmission.Accepted)
        val outcome = withTimeout(SETTLE_MILLIS) { (admitted as CollectionCreateAdmission.Accepted).handle.await() }
        val write = (outcome as? CollectionCreateOutcome.Written)?.write
        assertTrue("$name is created durably ($outcome)", write is CollectionWrite.Durable &&
            write.outcome == CollectionOutcome.APPLIED)
    }

    private suspend fun editor(store: DurableStore, id: UUID): LibraryCollectionEditor {
        val opened = LibraryCollectionEditors.forTesting(store, id)
        assertTrue("the collection opens for editing ($opened)", opened is CollectionEditorOpen.Opened)
        return (opened as CollectionEditorOpen.Opened).editor
    }

    /** Waits for the latest intent of the field [status] reads to settle, and requires it kept durably. */
    private suspend fun kept(editor: LibraryCollectionEditor,
        status: (CollectionEditorView) -> CollectionEditorStatus): CollectionEditorView {
        val settled = withTimeout(SETTLE_MILLIS) { editor.state.first { status(it) != CollectionEditorStatus.PENDING } }
        assertEquals("$settled", CollectionEditorStatus.KEPT, status(settled))
        return settled
    }

    /** One automatic membership change through its own pair editor, settled and kept. */
    private suspend fun member(store: DurableStore, id: UUID, game: LibraryGamePreview, present: Boolean) {
        val opened = LibraryCollectionMemberEditors.forTesting(store, id, game.gameId, game.identityLinkRevision)
        assertTrue("${game.title}'s membership opens ($opened)", opened is CollectionMemberEditorOpen.Opened)
        val pair = (opened as CollectionMemberEditorOpen.Opened).editor
        try {
            assertEquals(CollectionEditorEdit.Accepted, pair.setPresent(present))
            val settled = withTimeout(SETTLE_MILLIS) { pair.state.first { it.status != CollectionEditorStatus.PENDING } }
            assertEquals("${game.title} present=$present ($settled)", listOf(CollectionEditorStatus.KEPT, present, present),
                listOf(settled.status, settled.desired, settled.durable))
        } finally { pair.close() }
    }

    /** The whole list, one page, as the collections screen reads it. */
    private suspend fun shelf(store: DurableStore, includeInactive: Boolean = false): List<LibraryCollectionView> {
        val read = LibraryCollections.forTesting(store).list(includeInactive)
        assertTrue("the list reads ($read)", read is CollectionListRead.Ready)
        val ready = read as CollectionListRead.Ready
        assertNull("one page", ready.next)
        return ready.items
    }

    private suspend fun one(store: DurableStore, id: UUID): LibraryCollectionView {
        val read = LibraryCollections.forTesting(store).get(id)
        assertTrue("$id reads ($read)", read is CollectionOneRead.Ready)
        return (read as CollectionOneRead.Ready).view
    }

    /** Every retained present member as the reader reports it, checked against the collection's own count. */
    private suspend fun members(store: DurableStore, id: UUID): List<LibraryCollectionMember> {
        val view = one(store, id)
        val read = LibraryCollections.forTesting(store).members(view)
        assertTrue("$id's members read ($read)", read is CollectionMembersRead.Ready)
        val ready = read as CollectionMembersRead.Ready
        assertNull("one page", ready.next)
        assertEquals("the count is the members listed", ready.items.size.toLong(), ready.memberCount)
        assertEquals("the list's count agrees", view.memberCount, ready.memberCount)
        return ready.items
    }

    /** The collection's games as the Library shows them: every page of its scoped browse, with the first summary. */
    private suspend fun shown(store: DurableStore, id: UUID): Pair<LibraryBrowseSummary, List<LibraryGamePreview>> {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            var page = catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, null, LibraryCollectionSelector(id))
            assertTrue("$id's games read ($page)", page is LibraryBrowseView.Page)
            val first = page as LibraryBrowseView.Page
            val games = ArrayList(first.games)
            var next = first.nextToken
            while (next != null) {
                page = catalog.next(next)
                assertTrue("$page", page is LibraryBrowseView.Page)
                games += (page as LibraryBrowseView.Page).games
                next = page.nextToken
            }
            return first.summary to games
        } finally { catalog.close() }
    }

    private fun ids(games: List<LibraryGamePreview>) = games.map { it.gameId }.toSet()

    /**
     * Racing (position 0) and Puzzle (1) created; Racing renamed "Racing night", moved to position 2 and given game.m3u,
     * extra-0.rom and extra-1.rom, then extra-0.rom taken out again. Returns Racing's members: game.m3u and extra-1.rom.
     */
    private suspend fun racingAndPuzzle(library: LibraryBulkFixture): Set<UUID> {
        val store = library.store
        val games = library.games().associateBy { requireNotNull(it.title) }
        create(store, racing, "Racing", 0)
        create(store, puzzle, "Puzzle", 1)
        assertEquals("a new list is in the order given", listOf(racing, puzzle), shelf(store).map { it.collectionId })
        val edit = editor(store, racing)
        try {
            assertEquals(CollectionEditorEdit.Accepted, edit.rename("Racing night"))
            assertEquals("Racing night", kept(edit) { it.name.status }.name.durableName)
            assertEquals(CollectionEditorEdit.Accepted, edit.reposition(2))
            assertEquals(2L, kept(edit) { it.position.status }.position.durable)
        } finally { edit.close() }
        for (title in listOf("game.m3u", "extra-0.rom", "extra-1.rom")) member(store, racing, games.getValue(title), true)
        member(store, racing, games.getValue("extra-0.rom"), false)
        return setOf(games.getValue("game.m3u").gameId, games.getValue("extra-1.rom").gameId)
    }

    /**
     * INV-04, INV-89, INV-117, INV-128, INV-370: created, renamed, reordered, filled and thinned through the public
     * editors, a collection reads back as the person left it: the list follows the positions given (not the IDs), the
     * name is the new one, the members are exactly the games added and not removed, the Library shows exactly those games
     * with a count that matches, an empty collection is a truthful empty view, and no game's own state was written.
     */
    @Test fun aCollectionIsCreatedRenamedReorderedAndFilledThroughThePublicEditors() = runBlocking {
        withBulkLibrary(3) { library ->
            val store = library.store
            val statesBefore = library.games().associate { it.gameId to library.state(it.gameId) }
            val chosen = racingAndPuzzle(library)
            val list = shelf(store)
            assertEquals("the list follows the positions given", listOf(puzzle, racing), list.map { it.collectionId })
            assertEquals(listOf("Puzzle", "Racing night"), list.map { it.name })
            assertEquals(listOf(1L, 2L), list.map { it.position })
            assertEquals("the kept draft is the name", "Racing night", list[1].draftName)
            assertEquals(listOf(0L, 2L), list.map { it.memberCount })
            assertEquals("exactly the games added and not removed", chosen, members(store, racing).map { it.gameId }.toSet())
            assertTrue("every member is the stable game it was added as",
                members(store, racing).all { it.identity == CollectionMemberIdentity.STABLE })
            val (summary, games) = shown(store, racing)
            assertEquals("the Library shows exactly the members", chosen, ids(games))
            assertEquals(2L, summary.visibleCount)
            assertEquals("the view carries the collection's own proof", racing, summary.collection?.collectionId)
            val (empty, none) = shown(store, puzzle)
            assertEquals("an empty collection is a truthful empty view", 0L, empty.visibleCount)
            assertTrue(none.isEmpty())
            assertEquals("collections wrote no game's Favorite or Hidden",
                statesBefore, library.games().associate { it.gameId to library.state(it.gameId) })
        }
    }

    /**
     * INV-89, INV-92, INV-95, INV-128, INV-155: deleting a collection takes it out of the list and its Library view
     * refuses rather than showing an empty one, but nothing is lost: the deleted collection is still listed among the
     * deleted with its name, place and members, its games and their Favorites are untouched, and a newly opened editor
     * recovers it to the same place with the same members, shown again in the Library.
     */
    @Test fun aDeletedCollectionIsRecoveredWithItsNamePlaceAndMembers() = runBlocking {
        withBulkLibrary(3) { library ->
            val store = library.store
            val chosen = racingAndPuzzle(library)
            val favorite = library.games().single { it.title == "extra-1.rom" }
            library.userFavorite(favorite, true)
            val favoriteState = library.state(favorite.gameId)
            val allGames = ids(library.games())

            val delete = editor(store, racing)
            try {
                assertEquals(CollectionEditorEdit.Accepted, delete.setActive(false))
                assertFalse(kept(delete) { it.active.status }.active.durable)
            } finally { delete.close() }

            assertEquals("a deleted collection leaves the list", listOf(puzzle), shelf(store).map { it.collectionId })
            val withDeleted = shelf(store, includeInactive = true)
            assertEquals(listOf(puzzle, racing), withDeleted.map { it.collectionId })
            val deleted = withDeleted[1]
            assertEquals(listOf<Any>(false, "Racing night", 2L, 2L),
                listOf(deleted.active, deleted.name, deleted.position, deleted.memberCount))
            val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
            try {
                assertEquals("its view refuses, never an empty view", LibraryBrowseView.Changed,
                    catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, null, LibraryCollectionSelector(racing)))
            } finally { catalog.close() }
            assertEquals(LibraryPlatformRead.Refused(LibraryPlatformRefusal.CHANGED),
                LibraryBrowseCatalog.forTesting(store, "en-US").platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null,
                    LibraryCollectionSelector(racing)))
            val game = library.games().single { it.title == "extra-2.rom" }
            assertEquals("a deleted collection takes no new member",
                CollectionMemberEditorOpen.Unavailable(CollectionMemberUnavailable.INACTIVE),
                LibraryCollectionMemberEditors.forTesting(store, racing, game.gameId, game.identityLinkRevision))
            assertEquals("deleting a collection deletes no game", allGames, ids(library.games()))
            assertEquals("nor changes a member's Favorite", favoriteState, library.state(favorite.gameId))

            val recover = editor(store, racing)
            try {
                assertFalse("opening alone recovers nothing", recover.state.value.active.durable)
                assertEquals(listOf(puzzle), shelf(store).map { it.collectionId })
                assertEquals(CollectionEditorEdit.Accepted, recover.setActive(true))
                assertTrue(kept(recover) { it.active.status }.active.durable)
            } finally { recover.close() }

            val back = shelf(store)
            assertEquals("recovered to its place", listOf(puzzle, racing), back.map { it.collectionId })
            assertEquals(listOf<Any>(true, "Racing night", 2L, 2L),
                listOf(back[1].active, back[1].name, back[1].position, back[1].memberCount))
            assertEquals("with the same members", chosen, members(store, racing).map { it.gameId }.toSet())
            assertEquals("shown again in the Library", chosen, ids(shown(store, racing).second))
            assertEquals(favoriteState, library.state(favorite.gameId))
        }
    }

    /**
     * INV-21, INV-89, INV-92, INV-95: collections are durable user state, not screen state. After the store closes and a
     * new owner opens it (the app's process gone and back), every collection, a deleted one included, reads back with
     * the same names, places, revisions and members, nothing rewritten; the deleted one can still be recovered then.
     */
    @Test fun collectionsAndADeletedOneSurviveANewProcess() = runBlocking {
        withBulkLibrary(3) { library ->
            val chosen = racingAndPuzzle(library)
            val delete = editor(library.store, puzzle)
            try {
                assertEquals(CollectionEditorEdit.Accepted, delete.setActive(false))
                assertFalse(kept(delete) { it.active.status }.active.durable)
            } finally { delete.close() }
            val stamp = shelf(library.store, includeInactive = true).first().stamp
            val before = shelf(library.store, includeInactive = true).map { it.copy(stamp = stamp) }
            val membersBefore = members(library.store, racing)
            library.store.close()
            val reopened = DurableStore.open(context, library.f.name)
            try {
                val after = shelf(reopened, includeInactive = true)
                assertEquals("every collection reads back as it was", before, after.map { it.copy(stamp = stamp) })
                assertEquals("no collection was rewritten on opening", stamp.collectionsRevision,
                    after.first().stamp.collectionsRevision)
                assertEquals(membersBefore, members(reopened, racing))
                assertEquals("the deleted one is still out of the list", listOf(racing),
                    shelf(reopened).map { it.collectionId })
                assertEquals(chosen, ids(shown(reopened, racing).second))
                val recover = editor(reopened, puzzle)
                try {
                    assertEquals(CollectionEditorEdit.Accepted, recover.setActive(true))
                    assertTrue(kept(recover) { it.active.status }.active.durable)
                } finally { recover.close() }
                assertEquals("recovered after the restart", listOf(puzzle, racing), shelf(reopened).map { it.collectionId })
            } finally { reopened.close() }
        }
    }

    /**
     * INV-07, INV-92, INV-128, INV-155, INV-181, INV-370: a background scan that loses a member's file (game.m3u's disc
     * image) and adds two new games writes no membership: the members, their revisions and the collection are exactly
     * as before, the member stays in the collection's view marked unavailable and counted as such, the new games join
     * nothing; when the file comes back the same member is available again.
     */
    @Test fun aScanThatLosesAndReturnsAMembersFileKeepsTheMembership() = runBlocking {
        withBulkLibrary(3) { library ->
            val store = library.store
            val chosen = racingAndPuzzle(library)
            val disc = library.games().single { it.title == "game.m3u" }.gameId
            val membersBefore = members(store, racing)
            val viewBefore = one(store, racing)

            library.f.omittedDocumentIds = setOf("root-0-bin")
            library.f.extraOrdinaryDocuments = 5
            rescanPublishedLibrary(library.f)

            assertEquals("the scan wrote no membership", membersBefore, members(store, racing))
            val viewAfter = one(store, racing)
            assertEquals("nor the collection", viewBefore.copy(stamp = viewAfter.stamp), viewAfter)
            assertEquals("the collection clock did not move", viewBefore.stamp.collectionsRevision,
                viewAfter.stamp.collectionsRevision)
            val (missing, shownMissing) = shown(store, racing)
            assertEquals("the member whose file is gone stays in the view", chosen, ids(shownMissing))
            assertEquals(2L, missing.visibleCount)
            assertEquals("and is counted as unavailable", 1L, missing.unavailableCount)
            assertTrue(shownMissing.single { it.gameId == disc }.unavailable)
            assertFalse(shownMissing.single { it.gameId != disc }.unavailable)

            library.f.omittedDocumentIds = emptySet()
            rescanPublishedLibrary(library.f)

            assertEquals(membersBefore, members(store, racing))
            val (returned, shownReturned) = shown(store, racing)
            assertEquals("the same members when the file is back", chosen, ids(shownReturned))
            assertEquals(0L, returned.unavailableCount)
            assertTrue(shownReturned.none { it.unavailable })
        }
    }

    private companion object {
        const val SETTLE_MILLIS = 30_000L
    }
}
