/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryCollectionReadsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var collections: LibraryCollections

    @Before
    fun setup() = runBlocking {
        name = "persistence-test-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        collections = LibraryCollections.forTesting(store)
        // Baseline450: opening constructs the owner only. One ordinary public read lets the store create and
        // initialize its own database generation before any raw fixture access opens its active file.
        val initial = collections.list()
        assertTrue("prerequisite: the new store initializes through its normal read: $initial",
            initial is CollectionListRead.Ready)
        assertTrue("prerequisite: a new store has no collections",
            (initial as CollectionListRead.Ready).items.isEmpty())
        Unit
    }

    @After
    fun cleanup() = runBlocking {
        store.close()
        check(name.startsWith("persistence-test-"))
        deleteTestDatabase(context, name)
        Unit
    }

    private fun raw(sql: String) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare(sql).use { it.step() }
        }
    }

    private fun rawBind(sql: String, bind: androidx.sqlite.SQLiteStatement.() -> Unit) {
        BundledSQLiteDriver().open(DatabaseGenerations.activeFile(context, name).path).use { connection ->
            connection.prepare(sql).use { statement ->
                statement.bind()
                statement.step()
            }
        }
    }

    /**
     * Baseline450 C1: the collection read stamp the disposable store reports NOW, from its own transaction metadata and
     * guarded collection clock; never guessed or incremented here. Raw fixture writes to library_collection or
     * library_collection_member advance that clock through its AFTER triggers, so a view read before them is stale.
     */
    private suspend fun currentStamp(): CollectionReadStamp = store.assetTransaction { meta ->
        val clock = LibraryCollectionEpoch.current(this)
        assertNotNull("prerequisite: the guarded collection clock is readable", clock)
        assertTrue("prerequisite: the collection clock is positive after fixture writes", clock!! > 0L)
        val generation = UUID.fromString(meta.generation)
        assertEquals("prerequisite: canonical store generation", meta.generation, generation.toString())
        CollectionReadStamp(generation, meta.epoch, meta.revision, clock)
    }

    /** [view] with ONLY its stamp replaced by the current one; every row field stays exactly as originally read. */
    private suspend fun current(view: LibraryCollectionView): LibraryCollectionView = view.copy(stamp = currentStamp())

    /** The newer view differs from the older only by a later collection clock: same generation and epoch. */
    private fun assertStaleOnlyByClock(older: LibraryCollectionView, newer: LibraryCollectionView) {
        assertEquals("prerequisite: same store generation", older.stamp.generation, newer.stamp.generation)
        assertEquals("prerequisite: same store epoch", older.stamp.epoch, newer.stamp.epoch)
        assertTrue("prerequisite: the raw member write advanced the collection clock " +
            "(${older.stamp.collectionsRevision} -> ${newer.stamp.collectionsRevision})",
            newer.stamp.collectionsRevision > older.stamp.collectionsRevision)
        assertEquals("prerequisite: only the stamp is refreshed", older.copy(stamp = newer.stamp), newer)
    }

    private fun insertCollection(
        id: UUID,
        name: String = "Favorites",
        draftName: String = name,
        nameRevision: Long = 1L,
        draftRevision: Long = 1L,
        revision: Long = 1L,
        position: Long = 0L,
        orderRevision: Long = 1L,
        active: Boolean = true,
        activeRevision: Long = 1L,
        createdAtMillis: Long = 1000L
    ) {
        rawBind(
            "INSERT INTO library_collection(collectionId, name, draftName, nameRevision, draftRevision, " +
                "revision, position, orderRevision, active, activeRevision, createdAtMillis) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ) {
            bindText(1, id.toString())
            bindText(2, name)
            bindText(3, draftName)
            bindLong(4, nameRevision)
            bindLong(5, draftRevision)
            bindLong(6, revision)
            bindLong(7, position)
            bindLong(8, orderRevision)
            bindLong(9, if (active) 1L else 0L)
            bindLong(10, activeRevision)
            bindLong(11, createdAtMillis)
        }
    }

    private fun insertMember(
        collectionId: UUID,
        gameId: UUID,
        identityLinkRevision: Long = 1L,
        present: Boolean = true,
        revision: Long = 1L
    ) {
        rawBind(
            "INSERT INTO library_collection_member(collectionId, gameId, identityLinkRevision, present, revision) " +
                "VALUES (?, ?, ?, ?, ?)"
        ) {
            bindText(1, collectionId.toString())
            bindText(2, gameId.toString())
            bindLong(3, identityLinkRevision)
            bindLong(4, if (present) 1L else 0L)
            bindLong(5, revision)
        }
    }

    private fun insertGameIdentity(
        gameId: UUID,
        kind: String = "local_library",
        canonicalGameId: UUID? = null,
        linkRevision: Long = 1L,
        tombstoned: Boolean = false
    ) {
        rawBind(
            "INSERT OR REPLACE INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) " +
                "VALUES (?, ?, ?, ?, ?)"
        ) {
            bindText(1, gameId.toString())
            bindText(2, kind)
            if (canonicalGameId != null) bindText(3, canonicalGameId.toString()) else bindNull(3)
            bindLong(4, linkRevision)
            bindLong(5, if (tombstoned) 1L else 0L)
        }
    }

    @Test
    fun boundaryCrossing_7fffAnd8000_orderedByCanonicalUuidString() = runBlocking {
        val id7f = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff")
        val id80 = UUID.fromString("80000000-0000-0000-0000-000000000000")

        assertTrue("Sanity check: UUID.compareTo puts id80 before id7f due to signed long", id80.compareTo(id7f) < 0)
        assertTrue("Sanity check: canonical string order puts id7f before id80", id7f.toString().compareTo(id80.toString()) < 0)

        // 1. Collection list ordering with tied positions
        insertCollection(id = id80, name = "Collection 80", position = 1L)
        insertCollection(id = id7f, name = "Collection 7F", position = 1L)

        val listRead = collections.list()
        assertTrue(listRead is CollectionListRead.Ready)
        val listPage = listRead as CollectionListRead.Ready
        assertEquals(2, listPage.items.size)
        assertEquals("id7f must precede id80 in SQL string ordering", id7f, listPage.items[0].collectionId)
        assertEquals("id80 must succeed id7f in SQL string ordering", id80, listPage.items[1].collectionId)

        // Keyset cursor traversal across the boundary
        val cursor7f = CollectionListCursor(
            stamp = listPage.stamp,
            includeInactive = false,
            afterPosition = 1L,
            afterCollectionId = id7f
        )
        val listPage2 = collections.list(after = cursor7f)
        assertTrue(listPage2 is CollectionListRead.Ready)
        val ready2 = listPage2 as CollectionListRead.Ready
        assertEquals(1, ready2.items.size)
        assertEquals(id80, ready2.items[0].collectionId)

        // 2. Member ordering across boundary
        val collId = UUID.randomUUID()
        insertCollection(id = collId, name = "Boundary Members")
        insertGameIdentity(gameId = id7f)
        insertGameIdentity(gameId = id80)
        insertMember(collectionId = collId, gameId = id80)
        insertMember(collectionId = collId, gameId = id7f)

        val oneRead = collections.get(collId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view

        val membersRead = collections.members(view)
        assertTrue(membersRead is CollectionMembersRead.Ready)
        val membersPage = membersRead as CollectionMembersRead.Ready
        assertEquals(2, membersPage.items.size)
        assertEquals("id7f must precede id80 in member string ordering", id7f, membersPage.items[0].gameId)
        assertEquals("id80 must succeed id7f in member string ordering", id80, membersPage.items[1].gameId)

        val memberCursor7f = CollectionMemberCursor(
            stamp = view.stamp,
            collectionId = collId,
            afterGameId = id7f
        )
        val membersPage2 = collections.members(view, after = memberCursor7f)
        assertTrue(membersPage2 is CollectionMembersRead.Ready)
        val membersReady2 = membersPage2 as CollectionMembersRead.Ready
        assertEquals(1, membersReady2.items.size)
        assertEquals(id80, membersReady2.items[0].gameId)
    }

    @Test
    fun corruptStorage_oversizedNameOrDraftBlob_throwsIllegalStateException() = runBlocking {
        val collId = UUID.randomUUID()
        val oversizedName = "a".repeat(1025)

        rawBind(
            "INSERT INTO library_collection(collectionId, name, draftName, nameRevision, draftRevision, " +
                "revision, position, orderRevision, active, activeRevision, createdAtMillis) " +
                "VALUES (?, ?, ?, 1, 1, 1, 0, 1, 1, 1, 1000)"
        ) {
            bindText(1, collId.toString())
            bindText(2, oversizedName)
            bindText(3, "valid draft")
        }

        try {
            collections.list()
            fail("list() must throw on oversized name blob (>1024 bytes)")
        } catch (_: IllegalStateException) {
            // Expected
        }

        // Test oversized draftName blob
        val collId2 = UUID.randomUUID()
        val oversizedDraft = "b".repeat(1025)
        rawBind(
            "INSERT INTO library_collection(collectionId, name, draftName, nameRevision, draftRevision, " +
                "revision, position, orderRevision, active, activeRevision, createdAtMillis) " +
                "VALUES (?, ?, ?, 1, 1, 1, 1, 1, 1, 1, 1000)"
        ) {
            bindText(1, collId2.toString())
            bindText(2, "Valid Name")
            bindText(3, oversizedDraft)
        }

        try {
            collections.list()
            fail("list() must throw on oversized draftName blob (>1024 bytes)")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun corruptStorage_activeEquals2WithIncludeInactiveFalse_throwsIllegalStateException() = runBlocking {
        val collId = UUID.randomUUID()
        insertCollection(id = collId, name = "Active Guard Test")

        // Corrupt active flag to 2
        raw("UPDATE library_collection SET active = 2 WHERE collectionId = '${collId}'")

        try {
            // Must throw rather than vanish as false/empty
            collections.list(includeInactive = false)
            fail("list(includeInactive=false) must throw on active=2 rather than silently filtering out")
        } catch (_: IllegalStateException) {
            // Expected
        }

        try {
            collections.list(includeInactive = true)
            fail("list(includeInactive=true) must throw on active=2")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun corruptStorage_presentEquals2_throwsIllegalStateException() = runBlocking {
        val collId = UUID.randomUUID()
        insertCollection(id = collId, name = "Present Guard Test")
        val gameId = UUID.randomUUID()
        insertGameIdentity(gameId = gameId)
        insertMember(collectionId = collId, gameId = gameId, present = true)

        val oneRead = collections.get(collId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view

        // Corrupt present flag to 2
        raw("UPDATE library_collection_member SET present = 2 WHERE collectionId = '${collId}' AND gameId = '${gameId}'")

        try {
            collections.get(collId)
            fail("get() must throw on present=2 rather than counting as 0")
        } catch (_: IllegalStateException) {
            // Expected
        }

        // Baseline450 C1: the raw member UPDATE advanced the guarded collection clock, so the earlier view is stale
        // (refused as Changed before any row guard); the row guard is exercised on the CURRENT stamp.
        val currentView = current(view)
        assertStaleOnlyByClock(view, currentView)
        assertEquals(CollectionMembersRead.Changed, collections.members(view))

        try {
            collections.members(currentView)
            fail("members() must throw on present=2 rather than vanishing")
        } catch (_: IllegalStateException) {
            // Expected
        }

        try {
            collections.list()
            fail("list() must throw on present=2 in member table")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun corruptStorage_tombstonedEquals2_throwsIllegalStateException() = runBlocking {
        val collId = UUID.randomUUID()
        insertCollection(id = collId, name = "Tombstoned Guard Test")
        val gameId = UUID.randomUUID()
        insertGameIdentity(gameId = gameId)
        insertMember(collectionId = collId, gameId = gameId, present = true)

        val oneRead = collections.get(collId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view

        // Corrupt tombstoned flag in game_identity to 2
        raw("UPDATE game_identity SET tombstoned = 2 WHERE gameId = '${gameId}'")
        // Baseline450 C1: game_identity has no collection clock trigger, so this view's stamp is still current and
        // members() reaches the tombstoned row guard rather than the stale-view refusal.
        assertEquals("prerequisite: identity damage leaves the collection stamp current", view.stamp, currentStamp())

        try {
            collections.members(view)
            fail("members() must throw on tombstoned=2 rather than treating as STABLE or false")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun corruptStorage_malformedIntegerOrIdentityMetadata_throwsIllegalStateException() = runBlocking {
        val collId = UUID.randomUUID()
        insertCollection(id = collId, name = "Metadata Guard Test")
        val gameId = UUID.randomUUID()
        insertGameIdentity(gameId = gameId)
        insertMember(collectionId = collId, gameId = gameId, present = true)

        val oneRead = collections.get(collId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view

        // Non-positive linkRevision in member row
        raw("UPDATE library_collection_member SET identityLinkRevision = 0 WHERE collectionId = '${collId}'")
        // Baseline450 C1: the raw member UPDATE advanced the guarded collection clock; the earlier view is stale
        // and refused as Changed, so the row guard is exercised on the CURRENT stamp.
        val afterLinkDamage = current(view)
        assertStaleOnlyByClock(view, afterLinkDamage)
        assertEquals(CollectionMembersRead.Changed, collections.members(view))
        try {
            collections.members(afterLinkDamage)
            fail("members() must throw on identityLinkRevision=0")
        } catch (_: IllegalStateException) {
            // Expected
        }
        raw("UPDATE library_collection_member SET identityLinkRevision = 1 WHERE collectionId = '${collId}'")

        // Oversized kind in game_identity (>64 bytes)
        val oversizedKind = "k".repeat(65)
        raw("UPDATE game_identity SET kind = '${oversizedKind}' WHERE gameId = '${gameId}'")
        // The restoring member UPDATE advanced the clock again; the identity UPDATE does not touch it.
        val afterKindDamage = current(view)
        assertStaleOnlyByClock(afterLinkDamage, afterKindDamage)
        try {
            collections.members(afterKindDamage)
            fail("members() must throw on oversized kind")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun corruptStorage_multibyteOrNonCanonicalUuid_throwsIllegalStateException() = runBlocking {
        // Uppercase UUID (non-canonical)
        val uppercaseId = UUID.randomUUID().toString().uppercase()
        rawBind(
            "INSERT INTO library_collection(collectionId, name, draftName, nameRevision, draftRevision, " +
                "revision, position, orderRevision, active, activeRevision, createdAtMillis) " +
                "VALUES (?, ?, ?, 1, 1, 1, 0, 1, 1, 1, 1000)"
        ) {
            bindText(1, uppercaseId)
            bindText(2, "Uppercase UUID")
            bindText(3, "Uppercase UUID")
        }

        try {
            collections.list()
            fail("list() must throw on uppercase/non-canonical UUID")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun metadataPageBoundary_49Items_pages48Then1WithNextCursor() = runBlocking {
        val ids = (1..49).map { UUID.randomUUID() }.sortedBy { it.toString() }
        for (i in ids.indices) {
            insertCollection(id = ids[i], name = "Collection $i", position = i.toLong())
        }

        val firstRead = collections.list(includeInactive = false)
        assertTrue("First page must be Ready", firstRead is CollectionListRead.Ready)
        val firstPage = firstRead as CollectionListRead.Ready
        assertEquals("First page must cap at 48 items", 48, firstPage.items.size)
        assertNotNull("First page must provide next cursor", firstPage.next)
        for (i in 0 until 48) {
            assertEquals(ids[i], firstPage.items[i].collectionId)
            assertEquals(i.toLong(), firstPage.items[i].position)
        }

        val secondRead = collections.list(includeInactive = false, after = firstPage.next)
        assertTrue("Second page must be Ready", secondRead is CollectionListRead.Ready)
        val secondPage = secondRead as CollectionListRead.Ready
        assertEquals("Second page must contain 1 remaining item", 1, secondPage.items.size)
        assertNull("Second page has no subsequent items", secondPage.next)
        assertEquals(ids[48], secondPage.items[0].collectionId)
        assertEquals(48L, secondPage.items[0].position)
    }

    @Test
    fun memberPageBoundary_49Members_pages48Then1WithCoherentCount() = runBlocking {
        val collectionId = UUID.randomUUID()
        insertCollection(id = collectionId, name = "Large Set")

        val gameIds = (1..49).map { UUID.randomUUID() }.sortedBy { it.toString() }
        for (gameId in gameIds) {
            insertGameIdentity(gameId = gameId, linkRevision = 1L)
            insertMember(collectionId = collectionId, gameId = gameId, identityLinkRevision = 1L, present = true)
        }

        val oneRead = collections.get(collectionId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view
        assertEquals("Total member count must be 49", 49L, view.memberCount)

        val firstRead = collections.members(view)
        assertTrue("First page must be Ready", firstRead is CollectionMembersRead.Ready)
        val firstPage = firstRead as CollectionMembersRead.Ready
        assertEquals("First page must cap at 48 members", 48, firstPage.items.size)
        assertEquals("Total member count must be coherent", 49L, firstPage.memberCount)
        assertNotNull("First page must provide next cursor", firstPage.next)
        for (i in 0 until 48) {
            assertEquals(gameIds[i], firstPage.items[i].gameId)
            assertEquals(CollectionMemberIdentity.STABLE, firstPage.items[i].identity)
        }

        val secondRead = collections.members(view, after = firstPage.next)
        assertTrue("Second page must be Ready", secondRead is CollectionMembersRead.Ready)
        val secondPage = secondRead as CollectionMembersRead.Ready
        assertEquals("Second page must contain 1 remaining member", 1, secondPage.items.size)
        assertEquals("Total member count must be coherent", 49L, secondPage.memberCount)
        assertNull("Second page has no subsequent items", secondPage.next)
        assertEquals(gameIds[48], secondPage.items[0].gameId)
    }

    @Test
    fun tiedPositionsAndDuplicateNames_deterministicallyOrderedByCollectionId() = runBlocking {
        val sortedIds = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()).sortedBy { it.toString() }
        for (id in sortedIds.shuffled()) {
            insertCollection(id = id, name = "Duplicated Title", position = 5L)
        }

        val read = collections.list()
        assertTrue(read is CollectionListRead.Ready)
        val page = read as CollectionListRead.Ready
        assertEquals(3, page.items.size)
        for (i in sortedIds.indices) {
            assertEquals("Tied positions must order by collectionId ascending", sortedIds[i], page.items[i].collectionId)
            assertEquals("Duplicated Title", page.items[i].name)
            assertEquals(5L, page.items[i].position)
        }
    }

    @Test
    fun tombstonesExcludedFromCountsAndPages_distinctRetainedMembersCounted() = runBlocking {
        val collectionId = UUID.randomUUID()
        insertCollection(id = collectionId, name = "Mixed Tombstones")

        val presentIds = listOf(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()).sortedBy { it.toString() }
        for (gameId in presentIds) {
            insertGameIdentity(gameId = gameId)
            insertMember(collectionId = collectionId, gameId = gameId, present = true)
        }

        val tombstoneIds = listOf(UUID.randomUUID(), UUID.randomUUID())
        for (gameId in tombstoneIds) {
            insertGameIdentity(gameId = gameId)
            insertMember(collectionId = collectionId, gameId = gameId, present = false)
        }

        val oneRead = collections.get(collectionId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view
        assertEquals("Tombstones must not contribute to memberCount", 3L, view.memberCount)

        val membersRead = collections.members(view)
        assertTrue(membersRead is CollectionMembersRead.Ready)
        val page = membersRead as CollectionMembersRead.Ready
        assertEquals(3L, page.memberCount)
        assertEquals(3, page.items.size)
        val returnedIds = page.items.map { it.gameId }.toSet()
        assertEquals(presentIds.toSet(), returnedIds)
        for (tombstoneId in tombstoneIds) {
            assertFalse("Tombstone must not appear in member page", returnedIds.contains(tombstoneId))
        }
    }

    @Test
    fun retainedIndependentIdentityStates_reportsAllFiveStates() = runBlocking {
        val collectionId = UUID.randomUUID()
        insertCollection(id = collectionId, name = "Identity State Suite")

        val stableGameId = UUID.randomUUID()
        insertGameIdentity(stableGameId, kind = "local_library", linkRevision = 5L, tombstoned = false)
        insertMember(collectionId, stableGameId, identityLinkRevision = 5L, present = true)

        val missingGameId = UUID.randomUUID()
        insertMember(collectionId, missingGameId, identityLinkRevision = 2L, present = true)

        val relinkedGameId = UUID.randomUUID()
        val redirectTarget = UUID.randomUUID()
        insertGameIdentity(relinkedGameId, kind = "local_library", canonicalGameId = redirectTarget, linkRevision = 5L, tombstoned = false)
        insertMember(collectionId, relinkedGameId, identityLinkRevision = 5L, present = true)

        val tombstonedGameId = UUID.randomUUID()
        insertGameIdentity(tombstonedGameId, kind = "local_library", linkRevision = 5L, tombstoned = true)
        insertMember(collectionId, tombstonedGameId, identityLinkRevision = 5L, present = true)

        val unsupportedGameId = UUID.randomUUID()
        insertGameIdentity(unsupportedGameId, kind = "remote_stream", linkRevision = 5L, tombstoned = false)
        insertMember(collectionId, unsupportedGameId, identityLinkRevision = 5L, present = true)

        val oneRead = collections.get(collectionId)
        assertTrue(oneRead is CollectionOneRead.Ready)
        val view = (oneRead as CollectionOneRead.Ready).view
        assertEquals(5L, view.memberCount)

        val membersRead = collections.members(view)
        assertTrue(membersRead is CollectionMembersRead.Ready)
        val page = membersRead as CollectionMembersRead.Ready
        assertEquals(5, page.items.size)

        val byGameId = page.items.associateBy { it.gameId }
        val stableMember = checkNotNull(byGameId[stableGameId]) { "stable member missing" }
        assertEquals(CollectionMemberIdentity.STABLE, stableMember.identity)
        assertEquals(5L, stableMember.identityLinkRevision)

        val missingMember = checkNotNull(byGameId[missingGameId]) { "missing member absent" }
        assertEquals(CollectionMemberIdentity.MISSING, missingMember.identity)
        assertEquals(2L, missingMember.identityLinkRevision)

        val relinkedMember = checkNotNull(byGameId[relinkedGameId]) { "relinked member absent" }
        assertEquals(CollectionMemberIdentity.RELINKED, relinkedMember.identity)

        val tombstonedMember = checkNotNull(byGameId[tombstonedGameId]) { "tombstoned member absent" }
        assertEquals(CollectionMemberIdentity.TOMBSTONED, tombstonedMember.identity)

        val unsupportedMember = checkNotNull(byGameId[unsupportedGameId]) { "unsupported member absent" }
        assertEquals(CollectionMemberIdentity.UNSUPPORTED, unsupportedMember.identity)
    }

    @Test
    fun outputListsAreDefensivelyFrozen_rejectMutation() = runBlocking {
        val collectionId = UUID.randomUUID()
        insertCollection(collectionId, name = "Freeze Verification")
        val gameId = UUID.randomUUID()
        insertGameIdentity(gameId)
        insertMember(collectionId, gameId)

        val listRead = collections.list()
        assertTrue(listRead is CollectionListRead.Ready)
        val listItems = (listRead as CollectionListRead.Ready).items
        try {
            (listItems as MutableList<LibraryCollectionView>).clear()
            fail("list items must be unmodifiable")
        } catch (_: UnsupportedOperationException) {
            // Expected
        }

        val getRead = collections.get(collectionId)
        assertTrue(getRead is CollectionOneRead.Ready)
        val view = (getRead as CollectionOneRead.Ready).view

        val membersRead = collections.members(view)
        assertTrue(membersRead is CollectionMembersRead.Ready)
        val memberItems = (membersRead as CollectionMembersRead.Ready).items
        try {
            (memberItems as MutableList<LibraryCollectionMember>).clear()
            fail("member items must be unmodifiable")
        } catch (_: UnsupportedOperationException) {
            // Expected
        }
    }

    @Test
    fun staleCursorRefusal_alteredStampFieldsReturnChanged() = runBlocking {
        for (i in 0..49) {
            insertCollection(UUID.randomUUID(), position = i.toLong())
        }
        val firstRead = collections.list()
        assertTrue(firstRead is CollectionListRead.Ready)
        val cursor = checkNotNull((firstRead as CollectionListRead.Ready).next) { "next cursor expected" }

        val wrongGen = cursor.copy(stamp = cursor.stamp.copy(generation = UUID.randomUUID()))
        assertEquals(CollectionListRead.Changed, collections.list(after = wrongGen))

        val wrongEpoch = cursor.copy(stamp = cursor.stamp.copy(epoch = cursor.stamp.epoch + 1L))
        assertEquals(CollectionListRead.Changed, collections.list(after = wrongEpoch))

        val wrongStoreRev = cursor.copy(stamp = cursor.stamp.copy(storeRevision = cursor.stamp.storeRevision + 1L))
        assertEquals(CollectionListRead.Changed, collections.list(after = wrongStoreRev))

        val wrongCollRev = cursor.copy(stamp = cursor.stamp.copy(collectionsRevision = cursor.stamp.collectionsRevision + 1L))
        assertEquals(CollectionListRead.Changed, collections.list(after = wrongCollRev))
    }

    @Test
    fun wrongScopeOrWrongCollectionCursor_returnsChanged() = runBlocking {
        val collA = UUID.randomUUID()
        insertCollection(collA, name = "Collection A", position = 0L)
        val collB = UUID.randomUUID()
        insertCollection(collB, name = "Collection B", position = 1L)

        val gameId = UUID.randomUUID()
        insertGameIdentity(gameId)
        insertMember(collA, gameId)

        val listRead = collections.list(includeInactive = false)
        assertTrue(listRead is CollectionListRead.Ready)
        val listCursor = CollectionListCursor(
            stamp = (listRead as CollectionListRead.Ready).stamp,
            includeInactive = true,
            afterPosition = 0L,
            afterCollectionId = collA
        )
        assertEquals(CollectionListRead.Changed, collections.list(includeInactive = false, after = listCursor))

        val getA = collections.get(collA)
        val viewA = (getA as CollectionOneRead.Ready).view
        val memberCursorForA = CollectionMemberCursor(
            stamp = viewA.stamp,
            collectionId = collA,
            afterGameId = gameId
        )

        val getB = collections.get(collB)
        val viewB = (getB as CollectionOneRead.Ready).view
        assertEquals(CollectionMembersRead.Changed, collections.members(viewB, after = memberCursorForA))

        val staleView = viewA.copy(revision = viewA.revision + 10L)
        assertEquals(CollectionMembersRead.Changed, collections.members(staleView))
    }

    @Test
    fun unreadableCollectionClock_returnsUnknown() = runBlocking {
        val collectionId = UUID.randomUUID()
        insertCollection(collectionId, name = "Clock Test")

        val getRead = collections.get(collectionId)
        assertTrue(getRead is CollectionOneRead.Ready)
        val view = (getRead as CollectionOneRead.Ready).view

        // Tamper with trigger definitions in isolated test so LibraryCollectionEpoch.current returns null
        raw("DROP TRIGGER library_collection_clock_library_collection_insert")

        assertEquals(CollectionListRead.Unknown, collections.list())
        assertEquals(CollectionOneRead.Unknown, collections.get(collectionId))
        assertEquals(CollectionMembersRead.Unknown, collections.members(view))
    }

    @Test
    fun getAbsentCollection_returnsNotFound() = runBlocking {
        val result = collections.get(UUID.randomUUID())
        assertEquals(CollectionOneRead.NotFound, result)
    }

    @Test
    fun includeInactiveFlag_filtersCorrectly() = runBlocking {
        val active1 = UUID.randomUUID()
        val active2 = UUID.randomUUID()
        val inactive1 = UUID.randomUUID()

        insertCollection(active1, name = "Active 1", position = 0L, active = true)
        insertCollection(inactive1, name = "Inactive 1", position = 1L, active = false)
        insertCollection(active2, name = "Active 2", position = 2L, active = true)

        val activeOnlyRead = collections.list(includeInactive = false)
        assertTrue(activeOnlyRead is CollectionListRead.Ready)
        val activeItems = (activeOnlyRead as CollectionListRead.Ready).items
        assertEquals(2, activeItems.size)
        assertEquals(active1, activeItems[0].collectionId)
        assertEquals(active2, activeItems[1].collectionId)

        val allRead = collections.list(includeInactive = true)
        assertTrue(allRead is CollectionListRead.Ready)
        val allItems = (allRead as CollectionListRead.Ready).items
        assertEquals(3, allItems.size)
        assertEquals(active1, allItems[0].collectionId)
        assertEquals(inactive1, allItems[1].collectionId)
        assertEquals(active2, allItems[2].collectionId)
    }
}
