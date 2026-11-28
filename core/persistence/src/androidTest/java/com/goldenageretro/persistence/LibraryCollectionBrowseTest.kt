/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Indexed collection browse (baseline 288; INV-09/91/117/118/128/181/267/370) through the real catalog, reader,
 * platform groups and collection facade over a controlled library scanned on the real format-evidence route:
 * exact current member pages past one page, whole-scope alphabet seek over unloaded rows, selected totals and pages
 * for every positively classified platform and for unclassified, choice scopes, retained missing/relinked/
 * tombstoned/absent pairs that are not rows, continuation refusal on any collection change, and malformed stored
 * membership with exact repair. Names, platform IDs, membership and counts are planned here from the fixture files
 * and the documented header rules, and checked on the ordinary pages before any selected read is trusted.
 */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionBrowseTest {
    /** The controlled library: its scanned fixture, and each planned file name's ordinary preview. */
    private class Library(val fixture: LibraryScanFixture, val games: Map<String, LibraryGamePreview>) {
        val store: DurableStore get() = fixture.store
        fun game(name: String): LibraryGamePreview = games.getValue(name)
        fun all(names: List<String>): List<LibraryGamePreview> = names.map(::game)
    }

    private fun withCollectionLibrary(test: suspend (Library) -> Unit) = runBlocking {
        withLibraryScanFixture { fixture ->
            fixture.treeFiles = mapOf("root-0" to COLLECTION_BROWSE_FILES.associateWith { collectionBrowseBytes(it) })
            fixture.roots(1)
            val scanned = fixture.controller(
                preparation = { LibraryPreparationCoordinator.forStore(fixture.store, COLLECTION_BROWSE_SINGLE) },
                publication = { LibraryPublicationCoordinator.forStore(fixture.store) },
                formatEvidence = true, fastPath = true).scanGames()
            assertTrue("prerequisite: the controlled library publishes ($scanned)",
                scanned is LibraryScanStatus.Published)
            val browse = LibraryBrowseProgress.forStore(fixture.store, "en-US").publish()
            assertTrue("prerequisite: the browse publishes ($browse)", browse is LibraryBrowseResult.Published)
            val previews = collectionBrowseOrdinary(fixture.store)
            // Each planned file is one ordinary game with its planned source label and header/extension platform.
            assertEquals("prerequisite: one game per file", COLLECTION_BROWSE_FILES.size, previews.size)
            val byName = previews.associateBy { requireNotNull(it.title) { "prerequisite: a source label" } }
            assertEquals("prerequisite: the planned source labels", COLLECTION_BROWSE_FILES.toSet(), byName.keys)
            for (name in COLLECTION_BROWSE_FILES) {
                assertEquals("prerequisite: $name platform", collectionBrowsePlatform(name), byName.getValue(name).platformId)
                assertFalse("prerequisite: $name is available", byName.getValue(name).unavailable)
            }
            test(Library(fixture, byName))
        }
    }

    private suspend fun catalog(store: DurableStore) = LibraryBrowseCatalog.forTesting(store, "en-US")

    private suspend fun command(store: DurableStore, id: UUID, action: CollectionAction, expected: Long,
        name: String? = null, position: Long? = null, active: Boolean? = null, game: LibraryGamePreview? = null,
        present: Boolean? = null): CollectionCommand {
        val snapshot = store.snapshot()
        return CollectionCommand(snapshot.generation, snapshot.epoch, UUID.randomUUID(), id, action, expected, 7_000,
            name, position, active, game?.gameId, game?.identityLinkRevision, present)
    }

    private suspend fun durable(store: DurableStore, request: CollectionCommand): CollectionWrite.Durable {
        val write = LibraryCollections.forTesting(store).execute(request)
        assertTrue("prerequisite: ${request.action} is durable ($write)", write is CollectionWrite.Durable)
        return write as CollectionWrite.Durable
    }

    /** A new active collection named [name] whose present members are exactly [members]. */
    private suspend fun collection(store: DurableStore, name: String, members: List<LibraryGamePreview>): UUID {
        val id = UUID.randomUUID()
        durable(store, command(store, id, CollectionAction.CREATE, 0, name, 0))
        members.forEach { add(store, id, it) }
        return id
    }

    private suspend fun add(store: DurableStore, id: UUID, game: LibraryGamePreview): CollectionWrite.Durable =
        durable(store, command(store, id, CollectionAction.MEMBER, 0, game = game, present = true))

    private suspend fun view(store: DurableStore, id: UUID): LibraryCollectionView =
        (LibraryCollections.forTesting(store).get(id) as CollectionOneRead.Ready).view

    private suspend fun rename(store: DurableStore, id: UUID, name: String) =
        durable(store, command(store, id, CollectionAction.NAME, view(store, id).draftRevision, name))

    private suspend fun deactivate(store: DurableStore, id: UUID) =
        durable(store, command(store, id, CollectionAction.ACTIVE, view(store, id).activeRevision, active = false))

    private fun page(view: LibraryBrowseView): LibraryBrowseView.Page {
        assertTrue("a page ($view)", view is LibraryBrowseView.Page)
        return view as LibraryBrowseView.Page
    }

    /** Every page of one selected read, followed to its end, with its first summary. */
    private suspend fun selected(store: DurableStore, scope: LibraryBrowseScope, id: UUID,
        filter: LibraryPlatformFilter? = null): Pair<LibraryBrowseSummary, List<LibraryGamePreview>> {
        val reader = catalog(store)
        var current = page(reader.firstScoped(scope, filter, null, LibraryCollectionSelector(id)))
        val summary = current.summary
        val games = ArrayList(current.games)
        while (current.nextToken != null) {
            current = page(reader.next(requireNotNull(current.nextToken)))
            assertEquals("every page carries the same proof", summary.collection, current.summary.collection)
            games += current.games
        }
        return summary to games
    }

    private fun ids(games: List<LibraryGamePreview>) = games.map { it.gameId }

    private fun ready(read: LibraryPlatformRead): LibraryPlatformRead.Ready {
        assertTrue("platforms are ready ($read)", read is LibraryPlatformRead.Ready)
        return read as LibraryPlatformRead.Ready
    }

    // Pages and proof.

    @Test fun aSelectedCollectionPagesExactlyItsMembersPastOnePage() = withCollectionLibrary { library ->
        val store = library.store
        val members = library.all(COLLECTION_BROWSE_MEMBERS)
        assertEquals(49, members.size)
        val id = collection(store, "Weekend", members)
        val reader = catalog(store)
        val first = page(reader.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, null,
            LibraryCollectionSelector(id)))
        assertEquals(48, first.games.size)
        assertNotNull(first.nextToken)
        assertEquals(49L, first.summary.visibleCount)
        assertEquals("only the planned raw member is unclassified", 1L, first.summary.unclassifiedCount)
        assertEquals(0L, first.summary.unavailableCount)
        val last = page(reader.next(requireNotNull(first.nextToken)))
        assertNull(last.nextToken)
        assertEquals("exact members in planned title order", ids(members), ids(first.games + last.games))
        // The proof names this store generation, epoch, collection and its stored clocks, never a display name.
        val proof = requireNotNull(first.summary.collection)
        val snapshot = store.snapshot()
        assertEquals(LibraryCollectionScopeProof(snapshot.generation, snapshot.epoch, id,
            collectionBrowseClock(store), collectionBrowseRevision(store, id)), proof)
        assertEquals(proof, last.summary.collection)
        val platforms = ready(catalog(store).platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            LibraryCollectionSelector(id)))
        assertEquals("summary and Ready agree", proof, platforms.collection)
        assertEquals(proof, platforms.summary.collection)
        assertEquals(49L, platforms.summary.visibleCount)
        // Ordinary reads stay whole and carry no collection.
        val ordinary = page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE))
        assertEquals(COLLECTION_BROWSE_FILES.size.toLong(), ordinary.summary.visibleCount)
        assertNull(ordinary.summary.collection)
        assertNull(page(catalog(store).firstPage()).summary.collection)
        assertNull(ready(catalog(store).platforms()).collection)
    }

    @Test fun sameNamesStaySeparateIdentitiesAndOneGameCanBelongToBoth() = withCollectionLibrary { library ->
        val store = library.store
        val firstNames = listOf("Alpha 00.gbc", "Alpha 20.gb", "Beta Colour.gbc")
        val secondNames = listOf("Alpha 20.gb", "Alpha 36.nes", "Beta Famicom.nes", "Zulu Raw.rom")
        val first = collection(store, "Couch", library.all(firstNames))
        val second = collection(store, "Couch", library.all(secondNames))
        val (one, oneGames) = selected(store, LibraryBrowseScope.SOURCE_ALL, first)
        val (two, twoGames) = selected(store, LibraryBrowseScope.SOURCE_ALL, second)
        assertEquals(firstNames.toSet(), oneGames.map { it.title }.toSet())
        assertEquals(secondNames.toSet(), twoGames.map { it.title }.toSet())
        assertEquals(3L, one.visibleCount)
        assertEquals(4L, two.visibleCount)
        assertEquals(first, one.collection?.collectionId)
        assertEquals(second, two.collection?.collectionId)
        assertNotEquals(one.collection, two.collection)
    }

    @Test fun alphabetSeekFindsMembersBeyondTheLoadedPage() = withCollectionLibrary { library ->
        val store = library.store
        // 48 A-titled members fill the whole first page; the Z member is beyond it.
        val id = collection(store, "Seek", library.all(COLLECTION_BROWSE_MEMBERS))
        val seek = page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, "Z",
            LibraryCollectionSelector(id)))
        assertTrue(seek.letterFound)
        assertEquals(listOf("Zulu Raw.rom"), seek.games.map { it.title })
        assertEquals("seek counts are whole-scope", 49L, seek.summary.visibleCount)
        assertNotNull(seek.summary.collection)
        // B games exist in the ordinary library but not in this collection.
        val notMember = page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, "B",
            LibraryCollectionSelector(id)))
        assertFalse(notMember.letterFound)
        assertTrue(notMember.games.isEmpty())
        // A collection without the Z member finds nothing for Z; it is not given the ordinary game.
        val other = collection(store, "Seekless", library.all(listOf("Alpha 00.gbc")))
        val none = page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, "Z",
            LibraryCollectionSelector(other)))
        assertFalse(none.letterFound)
        assertTrue(none.games.isEmpty())
        assertEquals(1L, none.summary.visibleCount)
        val ordinaryB = page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, "B"))
        assertTrue(ordinaryB.letterFound)
        assertEquals("Beta", ordinaryB.games.first().title?.substringBefore(' '))
    }

    // Platforms and choice scopes.

    @Test fun everySelectedPlatformAndUnclassifiedCountsAndPagesOnlyMembers() = withCollectionLibrary { library ->
        val store = library.store
        val members = library.all(COLLECTION_BROWSE_MEMBERS)
        val id = collection(store, "Platforms", members)
        val selector = LibraryCollectionSelector(id)
        val planned = mapOf("gameboy-color" to 20L, "gameboy" to 16L, "nes" to 12L, null to 1L)
        val all = ready(catalog(store).platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null, selector))
        assertEquals(planned.map { (key, games) -> LibraryPlatformGroup(key, games, 0) }.toSet(), all.groups.toSet())
        assertEquals(49L, all.summary.visibleCount)
        assertEquals(1L, all.summary.unclassifiedCount)
        // Each exact key, non-null keys included, binds its platform and collection at every placeholder.
        for ((key, games) in planned) {
            val filter = LibraryPlatformFilter(key)
            val expectedNames = COLLECTION_BROWSE_MEMBERS.filter { collectionBrowsePlatform(it) == key }
            assertEquals("$key", games, expectedNames.size.toLong())
            val grouped = ready(catalog(store).platforms(LibraryBrowseScope.LIBRARY_VISIBLE, filter, selector))
            assertEquals("$key", listOf(LibraryPlatformGroup(key, games, 0)), grouped.groups)
            assertEquals("$key", games, grouped.summary.visibleCount)
            assertEquals("$key", filter, grouped.filter)
            assertNotNull("$key", grouped.collection)
            val (summary, paged) = selected(store, LibraryBrowseScope.LIBRARY_VISIBLE, id, filter)
            assertEquals("$key", games, summary.visibleCount)
            assertEquals("$key", key, summary.platformId)
            assertEquals("$key: exact members only, Beta games excluded", expectedNames, paged.map { it.title })
        }
        // The ordinary inventory still counts the whole library, Beta games included.
        val whole = ready(catalog(store).platforms())
        assertEquals(setOf(LibraryPlatformGroup("gameboy-color", 21, 0), LibraryPlatformGroup("gameboy", 17, 0),
            LibraryPlatformGroup("nes", 13, 0), LibraryPlatformGroup(null, 2, 0)), whole.groups.toSet())
        assertNull(whole.collection)
        val ordinaryNes = page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE,
            LibraryPlatformFilter("nes")))
        assertEquals(13L, ordinaryNes.summary.visibleCount)
    }

    @Test fun hiddenAndVisibleScopesComposeWithMembership() = withCollectionLibrary { library ->
        val store = library.store
        val memberNames = COLLECTION_BROWSE_MEMBERS.take(10)
        val id = collection(store, "Hidden", library.all(memberNames))
        val snapshot = store.snapshot()
        for (game in library.all(listOf("Alpha 00.gbc", "Beta Colour.gbc"))) {
            val hidden = store.setGameState(GameStateSet(snapshot.generation, snapshot.epoch, UUID.randomUUID(),
                game.gameId, GameStateField.Hidden, game.identityLinkRevision, 0, true))
            assertTrue("prerequisite: hidden ($hidden)", hidden is GameStateWrite.Durable)
        }
        val (visible, shown) = selected(store, LibraryBrowseScope.LIBRARY_VISIBLE, id)
        assertEquals(memberNames.drop(1), shown.map { it.title })
        assertEquals(9L, visible.visibleCount)
        val (hiddenSummary, hiddenGames) = selected(store, LibraryBrowseScope.LOCAL_HIDDEN, id)
        assertEquals(listOf("Alpha 00.gbc"), hiddenGames.map { it.title })
        assertEquals(1L, hiddenSummary.visibleCount)
        val ordinaryHidden = page(catalog(store).firstScoped(LibraryBrowseScope.LOCAL_HIDDEN))
        assertEquals(setOf("Alpha 00.gbc", "Beta Colour.gbc"), ordinaryHidden.games.map { it.title }.toSet())
    }

    // Retained pairs.

    @Test fun retainedMissingRelinkedTombstonedAndAbsentPairsStayStoredButAreNotRows() =
        withCollectionLibrary { library ->
            val store = library.store
            val shownNames = listOf("Alpha 00.gbc", "Alpha 01.gbc")
            val id = collection(store, "Retained", library.all(shownNames))
            // Absent: added, then removed through the real facade; the pair keeps present=0.
            val absent = library.game("Alpha 02.gbc")
            val added = add(store, id, absent)
            durable(store, command(store, id, CollectionAction.MEMBER, added.revision, game = absent,
                present = false))
            // Relinked: the pair names a different identity link than the published game's current one.
            val relinked = library.game("Alpha 03.gbc")
            val relinkedPair = relinked.identityLinkRevision + 1
            // Tombstoned: a real identity row marked tombstoned, with a retained pair.
            val tombstoned = UUID.randomUUID()
            store.assetTransaction {
                usePrepared("INSERT INTO game_identity VALUES (?,'local_library',NULL,1,1)") {
                    it.bindText(1, "$tombstoned"); it.step()
                }
                for ((game, link) in listOf(relinked.gameId to relinkedPair, tombstoned to 1L)) {
                    usePrepared("INSERT INTO library_collection_member VALUES (?,?,?,1,1)") {
                        it.bindText(1, "$id"); it.bindText(2, "$game"); it.bindLong(3, link); it.step()
                    }
                }
            }
            // Missing: a pair whose game has no identity row at all. The store enforces its foreign key, so the
            // disposable fixture writes it on a raw connection, as the existing collection read fixtures do.
            val missing = UUID.randomUUID()
            collectionBrowseRaw(library.fixture, "INSERT INTO library_collection_member VALUES (?,?,1,1,1)") {
                bindText(1, "$id"); bindText(2, "$missing")
            }
            // Each retained fact, proven separately from the stored rows.
            assertEquals("missing has no identity", 0L, collectionBrowseCount(store,
                "SELECT COUNT(*) FROM game_identity WHERE gameId='$missing'"))
            assertEquals("tombstoned identity", 1L, collectionBrowseCount(store,
                "SELECT tombstoned FROM game_identity WHERE gameId='$tombstoned'"))
            assertEquals("relinked: the current identity link is not the pair's", relinked.identityLinkRevision,
                collectionBrowseCount(store, "SELECT linkRevision FROM game_identity WHERE gameId='${relinked.gameId}'"))
            val before = collectionBrowseMembers(store, id)
            fun pair(game: UUID) = before.single { it[1] == "text:$game" }
            assertEquals(6, before.size)
            assertEquals("integer:0", pair(absent.gameId)[3])
            assertEquals("integer:$relinkedPair", pair(relinked.gameId)[2])
            assertEquals("integer:1", pair(missing)[3])
            assertEquals("integer:1", pair(tombstoned)[3])
            for (scope in listOf(LibraryBrowseScope.SOURCE_ALL, LibraryBrowseScope.LIBRARY_VISIBLE)) {
                val (summary, shown) = selected(store, scope, id)
                assertEquals("$scope", shownNames, shown.map { it.title })
                assertEquals("$scope", 2L, summary.visibleCount)
                assertEquals("$scope: reads never rewrite retained pairs", before, collectionBrowseMembers(store, id))
            }
            assertEquals(2L, ready(catalog(store).platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null,
                LibraryCollectionSelector(id))).summary.visibleCount)
            assertEquals("after platforms too", before, collectionBrowseMembers(store, id))
            assertEquals("the relinked and absent games are still ordinary rows", COLLECTION_BROWSE_FILES.size.toLong(),
                page(catalog(store).firstScoped(LibraryBrowseScope.SOURCE_ALL)).summary.visibleCount)
        }

    // Continuations and refusals.

    @Test fun aSelectedContinuationRefusesOnceItsCollectionChanges() = withCollectionLibrary { library ->
        val store = library.store
        val id = collection(store, "Moving", library.all(COLLECTION_BROWSE_MEMBERS))
        for (label in listOf("renamed", "membership changed", "deactivated")) {
            val reader = catalog(store)
            val first = page(reader.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, null, null,
                LibraryCollectionSelector(id)))
            val token = requireNotNull(first.nextToken) { "prerequisite: $label starts with more than one page" }
            when (label) {
                "renamed" -> rename(store, id, "Moved")
                "membership changed" -> add(store, id, library.game("Beta Mono.gb"))
                else -> deactivate(store, id)
            }
            assertEquals(label, LibraryBrowseView.Changed, reader.next(token))
        }
        // An inactive or missing collection is a refusal, never an empty successful page or inventory.
        for (refused in listOf(id, UUID.randomUUID())) {
            assertEquals(LibraryBrowseView.Changed, catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE,
                null, null, LibraryCollectionSelector(refused)))
            assertEquals(LibraryPlatformRead.Refused(LibraryPlatformRefusal.CHANGED), catalog(store)
                .platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null, LibraryCollectionSelector(refused)))
        }
    }

    @Test fun anOrdinaryContinuationDoesNotDependOnTheCollectionClock() = withCollectionLibrary { library ->
        val store = library.store
        val id = collection(store, "Elsewhere", library.all(listOf("Alpha 00.gbc")))
        val reader = catalog(store)
        val first = page(reader.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE))
        assertEquals(48, first.games.size)
        rename(store, id, "Elsewhere again")
        val last = page(reader.next(requireNotNull(first.nextToken)))
        assertEquals(COLLECTION_BROWSE_FILES.toSet(), (first.games + last.games).map { it.title }.toSet())
        assertNull(last.summary.collection)
    }

    @Test fun malformedStoredMembershipRefusesOnlySelectedReadsAndExactRepairRestoresThem() =
        withCollectionLibrary { library ->
            val store = library.store
            val names = listOf("Alpha 00.gbc", "Alpha 20.gb", "Alpha 36.nes")
            val id = collection(store, "Damaged", library.all(names))
            val target = library.game("Alpha 00.gbc").gameId
            val original = collectionBrowseMembers(store, id)
            val saved = original.single { it[1] == "text:$target" }
            fun long(cell: String) = cell.substringAfter("integer:").toLong()
            for (corruption in listOf("present=2", "revision='seven'", "identityLinkRevision=0")) {
                store.assetTransaction {
                    execSQL("UPDATE library_collection_member SET $corruption " +
                        "WHERE collectionId='$id' AND gameId='$target'")
                }
                assertNotEquals(corruption, original, collectionBrowseMembers(store, id))
                assertEquals(corruption, LibraryBrowseView.InvalidView, catalog(store).firstScoped(
                    LibraryBrowseScope.LIBRARY_VISIBLE, null, null, LibraryCollectionSelector(id)))
                assertEquals(corruption, LibraryPlatformRead.Refused(LibraryPlatformRefusal.INVALID_VIEW),
                    catalog(store).platforms(LibraryBrowseScope.LIBRARY_VISIBLE, null, LibraryCollectionSelector(id)))
                assertEquals("$corruption: ordinary reads do not read collections",
                    COLLECTION_BROWSE_FILES.size.toLong(),
                    page(catalog(store).firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE)).summary.visibleCount)
                // Restore the exact saved typed values, then compare every stored column of every pair.
                store.assetTransaction {
                    usePrepared("UPDATE library_collection_member SET identityLinkRevision=?,present=?,revision=? " +
                        "WHERE collectionId=? AND gameId=?") {
                        it.bindLong(1, long(saved[2])); it.bindLong(2, long(saved[3])); it.bindLong(3, long(saved[4]))
                        it.bindText(4, "$id"); it.bindText(5, "$target"); it.step()
                    }
                }
                assertEquals("$corruption: exact repair", original, collectionBrowseMembers(store, id))
                val (summary, shown) = selected(store, LibraryBrowseScope.LIBRARY_VISIBLE, id)
                assertEquals(corruption, names, shown.map { it.title })
                assertEquals(corruption, 3L, summary.visibleCount)
            }
        }
}

/** The controlled source files: 48 A-titled members across three platforms, one Z raw member, four B non-members. */
private val COLLECTION_BROWSE_MEMBERS: List<String> = (0..47).map { index ->
    val extension = when (index) {
        in 0..19 -> "gbc"
        in 20..35 -> "gb"
        else -> "nes"
    }
    "Alpha %02d.%s".format(index, extension)
} + "Zulu Raw.rom"

private val COLLECTION_BROWSE_FILES: List<String> = COLLECTION_BROWSE_MEMBERS +
    listOf("Beta Colour.gbc", "Beta Mono.gb", "Beta Famicom.nes", "Beta Raw.rom")

private val COLLECTION_BROWSE_SINGLE = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }

/**
 * The platform each planned file must be published with, from its bytes and extension: a colour-only Game Boy
 * header is gameboy-color, a pre-colour header gameboy, a length-exact iNES header nes, and raw .rom bytes have
 * no platform evidence at all.
 */
private fun collectionBrowsePlatform(name: String): String? = when (name.substringAfterLast('.')) {
    "gbc" -> "gameboy-color"
    "gb" -> "gameboy"
    "nes" -> "nes"
    else -> null
}

private fun collectionBrowseBytes(name: String): ByteArray = when (name.substringAfterLast('.')) {
    "gbc" -> collectionBrowseCartridge(0xC0)
    "gb" -> collectionBrowseCartridge(0x00)
    "nes" -> collectionBrowseNes()
    else -> ByteArray(32) { it.toByte() }
}

/** A 32 KiB ROM-only Game Boy cartridge with a valid header checksum and the given colour flag byte. */
private fun collectionBrowseCartridge(colourFlag: Int): ByteArray {
    val bytes = ByteArray(32 * 1024)
    "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
    bytes[0x143] = colourFlag.toByte()
    bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
    return bytes
}

/** An iNES image with one 16 KiB PRG and one 8 KiB CHR unit, no trainer, and exactly that length. */
private fun collectionBrowseNes(): ByteArray {
    val bytes = ByteArray(16 + 16 * 1024 + 8 * 1024)
    bytes[0] = 0x4E; bytes[1] = 0x45; bytes[2] = 0x53; bytes[3] = 0x1A
    bytes[4] = 1; bytes[5] = 1
    return bytes
}

/** Every ordinary game of the published library, in title order, through the ordinary pages. */
private suspend fun collectionBrowseOrdinary(store: DurableStore): List<LibraryGamePreview> {
    val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
    var page = catalog.firstPage() as LibraryBrowseView.Page
    val games = ArrayList(page.games)
    while (page.nextToken != null) {
        page = catalog.next(requireNotNull(page.nextToken)) as LibraryBrowseView.Page
        games += page.games
    }
    return games
}

/** The stored collection clock, read directly from its table. */
private suspend fun collectionBrowseClock(store: DurableStore): Long = store.assetTransaction {
    usePrepared("SELECT revision FROM library_collection_epoch WHERE id=1") { check(it.step()); it.getLong(0) }
}

/** The stored collection row revision, read directly from its table. */
private suspend fun collectionBrowseRevision(store: DurableStore, id: UUID): Long = store.assetTransaction {
    usePrepared("SELECT revision FROM library_collection WHERE collectionId=?") {
        it.bindText(1, "$id"); check(it.step()); it.getLong(0)
    }
}

/** One integer from [query]'s single row. */
private suspend fun collectionBrowseCount(store: DurableStore, query: String): Long = store.assetTransaction {
    usePrepared(query) { check(it.step()); it.getLong(0) }
}

/** Every stored member pair of [id] in key order: all five columns, each as "storage type:value". */
private suspend fun collectionBrowseMembers(store: DurableStore, id: UUID): List<List<String>> =
    store.assetTransaction {
        usePrepared("SELECT typeof(collectionId)||':'||collectionId,typeof(gameId)||':'||gameId," +
            "typeof(identityLinkRevision)||':'||identityLinkRevision,typeof(present)||':'||present," +
            "typeof(revision)||':'||revision FROM library_collection_member WHERE collectionId=? ORDER BY gameId") { s ->
            s.bindText(1, "$id")
            buildList { while (s.step()) add((0 until 5).map { s.getText(it) }) }
        }
    }

/**
 * Fixture-only raw write on this disposable store's own database file, the existing collection read fixtures'
 * pattern; a raw connection does not enforce foreign keys, which is what lets a retained missing pair exist.
 */
private fun collectionBrowseRaw(fixture: LibraryScanFixture, sql: String,
    bind: androidx.sqlite.SQLiteStatement.() -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, fixture.name).path).use { connection ->
        connection.prepare(sql).use { statement ->
            statement.bind()
            statement.step()
        }
    }
}
