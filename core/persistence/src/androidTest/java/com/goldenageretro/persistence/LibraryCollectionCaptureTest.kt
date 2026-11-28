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
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryCollectionCaptureTest {

    private fun computeExpectedQuery1(scope: LibraryBrowseScope, localeTag: String, order: LibraryGameQuery.Order): String {
        val titles = LibraryBrowseTitles(localeTag)
        val bytes = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeInt(1)
                out.writeUTF("Library/Game/title-key1/matcher1/empty-game-genres1/scope-filtered-hidden1")
                out.writeUTF(scope.name)
                out.writeBoolean(false)
                out.writeBoolean(false)
                out.writeUTF(titles.locale.toLanguageTag())
                out.writeUTF(titles.sortVersion)
                out.writeLong(titles.normalizerVersion)
                out.writeUTF(order.name)
                out.writeBoolean(false)
            }
        }.toByteArray()
        return "library-game-query1:" + Base64.getEncoder().encodeToString(bytes)
    }

    private fun computeExpectedQuery2(scope: LibraryBrowseScope, localeTag: String, order: LibraryGameQuery.Order, collectionId: UUID): String {
        val titles = LibraryBrowseTitles(localeTag)
        val bytes = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeInt(2)
                out.writeUTF("Library/Game/title-key1/matcher1/empty-game-genres1/scope-filtered-hidden1/collection1")
                out.writeUTF(scope.name)
                out.writeBoolean(false)
                out.writeBoolean(false)
                out.writeUTF(titles.locale.toLanguageTag())
                out.writeUTF(titles.sortVersion)
                out.writeLong(titles.normalizerVersion)
                out.writeUTF(order.name)
                out.writeBoolean(false)
                out.writeLong(collectionId.mostSignificantBits)
                out.writeLong(collectionId.leastSignificantBits)
            }
        }.toByteArray()
        return "library-game-query2:" + Base64.getEncoder().encodeToString(bytes)
    }

    private fun computeExpectedCaptureIdentity(
        operationId: UUID,
        expectedSnap: LibrarySelectionSnapshot,
        query: LibraryGameQuery,
        mode: LibraryCaptureMode,
        matchCount: Long,
        displayed: LibraryPlatformRead.Ready,
        proof: LibraryCollectionScopeProof?
    ): String {
        val change = displayed.change
        val bytes = ByteArrayOutputStream().also { buffer ->
            DataOutputStream(buffer).use { out ->
                if (proof == null) {
                    out.writeInt(1)
                    out.writeUTF(operationId.toString())
                    out.writeUTF(expectedSnap.generation.toString())
                    out.writeLong(expectedSnap.epoch)
                    out.writeUTF(expectedSnap.context.id.toString())
                    out.writeUTF(query.specification)
                    out.writeLong(expectedSnap.revision)
                    out.writeLong(expectedSnap.selectedCount)
                    out.writeUTF(mode.name)
                    out.writeLong(matchCount)
                    out.writeUTF(change.generation)
                    out.writeUTF(change.browseId)
                    out.writeLong(change.browseHeadRevision)
                    out.writeLong(change.gameState)
                    out.writeLong(change.roots)
                    out.writeLong(change.membership)
                    out.writeLong(change.folderChoices)
                    out.writeLong(change.browseClock)
                    out.writeLong(change.storeRevision)
                    out.writeLong(displayed.summary.visibleCount)
                    out.writeLong(displayed.summary.unavailableCount)
                    out.writeLong(displayed.summary.unclassifiedCount)
                    out.writeUTF(displayed.summary.sourceBuildId.toString())
                    out.writeBoolean(displayed.summary.completeScope)
                } else {
                    out.writeInt(2)
                    out.writeUTF(operationId.toString())
                    out.writeUTF(expectedSnap.generation.toString())
                    out.writeLong(expectedSnap.epoch)
                    out.writeUTF(expectedSnap.context.id.toString())
                    out.writeUTF(query.specification)
                    out.writeLong(expectedSnap.revision)
                    out.writeLong(expectedSnap.selectedCount)
                    out.writeUTF(mode.name)
                    out.writeLong(matchCount)
                    out.writeUTF(change.generation)
                    out.writeUTF(change.browseId)
                    out.writeLong(change.browseHeadRevision)
                    out.writeLong(change.gameState)
                    out.writeLong(change.roots)
                    out.writeLong(change.membership)
                    out.writeLong(change.folderChoices)
                    out.writeLong(change.browseClock)
                    out.writeLong(change.storeRevision)
                    out.writeLong(displayed.summary.visibleCount)
                    out.writeLong(displayed.summary.unavailableCount)
                    out.writeLong(displayed.summary.unclassifiedCount)
                    out.writeUTF(displayed.summary.sourceBuildId.toString())
                    out.writeBoolean(displayed.summary.completeScope)
                    out.writeUTF(proof.generation.toString())
                    out.writeLong(proof.epoch)
                    out.writeUTF(proof.collectionId.toString())
                    out.writeLong(proof.collectionsRevision)
                    out.writeLong(proof.collectionRevision)
                }
            }
        }.toByteArray()
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun sha256Hex(identity: String): String {
        val digestBytes = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        return digestBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** Deliberately distant fictional labels keep fuzzy title search's one-match fixture unambiguous. */
    private fun captureSourceName(index: Int): String = "entry-${sha256Hex("capture-fixture-$index")}.rom"

    private suspend fun publishSourceForCapture(f: LibraryScanFixture) {
        val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
        val action = (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer = LibraryProjectionProgress.forTesting(f.store, projectionVersion = 2)
        try {
            var result = writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("$result", result is LibraryProjectionResult.Found)
                val state = (result as LibraryProjectionResult.Found).state
                if (state.phase == "published") return
                result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
            }
            error("Source publication did not finish")
        } finally {
            writer.close()
        }
    }

    private suspend fun publishBrowseForCapture(f: LibraryScanFixture) {
        val result = LibraryBrowseProgress.forStore(f.store, "en-US").publish()
        assertTrue("$result", result is LibraryBrowseResult.Published)
    }

    private suspend fun drainAllGamesForCapture(catalog: LibraryBrowseCatalog): List<LibraryGamePreview> {
        val firstPage = catalog.firstPage() as LibraryBrowseView.Page
        val allGames = firstPage.games.toMutableList()
        var nextToken = firstPage.nextToken
        while (nextToken != null) {
            val nextPage = catalog.next(nextToken) as LibraryBrowseView.Page
            allGames.addAll(nextPage.games)
            nextToken = nextPage.nextToken
        }
        return allGames
    }

    /** A metadata proof owns a fresh single-use reader; the drained game session cannot be reused. */
    private suspend fun platformsForCapture(f: LibraryScanFixture,
        scope: LibraryBrowseScope, filter: LibraryPlatformFilter?,
        collection: LibraryCollectionSelector): LibraryPlatformRead {
        val reader = LibraryBrowseCatalog.forTesting(f.store, "en-US")
        return try {
            reader.platforms(scope, filter, collection)
        } finally {
            reader.close()
        }
    }

    private suspend fun createTestCollectionForCapture(
        collections: LibraryCollections,
        generation: UUID,
        epoch: Long,
        collectionId: UUID,
        name: String,
        position: Long
    ): Long {
        val res = collections.execute(CollectionCommand(
            generation = generation,
            epoch = epoch,
            operationId = UUID.randomUUID(),
            collectionId = collectionId,
            action = CollectionAction.CREATE,
            expectedRevision = 0L,
            committedAtMillis = 1000L,
            name = name,
            position = position
        ))
        assertTrue("Collection create must be Durable ($res)", res is CollectionWrite.Durable)
        return (res as CollectionWrite.Durable).revision
    }

    private suspend fun addMemberForCapture(
        collections: LibraryCollections,
        generation: UUID,
        epoch: Long,
        collectionId: UUID,
        game: LibraryGamePreview,
        expectedRevision: Long = 0L
    ): Long {
        val res = collections.execute(CollectionCommand(
            generation = generation,
            epoch = epoch,
            operationId = UUID.randomUUID(),
            collectionId = collectionId,
            action = CollectionAction.MEMBER,
            expectedRevision = expectedRevision,
            committedAtMillis = 1000L,
            gameId = game.gameId,
            identityLinkRevision = game.identityLinkRevision,
            present = true
        ))
        assertTrue("Member add must be Durable ($res)", res is CollectionWrite.Durable)
        return (res as CollectionWrite.Durable).revision
    }

    @Test
    fun test01_independentBinaryEncodingsQueryAndCaptureIdentity() = runBlocking {
        val fixedCollectionId = UUID.fromString("00000000-0000-0000-0000-000000000001")
        val fixedOperationId = UUID.fromString("00000000-0000-0000-0000-000000000002")
        val fixedGeneration = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val fixedContextId = UUID.fromString("00000000-0000-0000-0000-000000000004")
        val fixedBrowseId = UUID.fromString("00000000-0000-0000-0000-000000000005")
        val fixedBuildId = UUID.fromString("00000000-0000-0000-0000-000000000006")

        // 1. Verify query1 independent binary encoding
        val q1 = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, null)
        val expectedQ1Spec = computeExpectedQuery1(LibraryBrowseScope.LIBRARY_VISIBLE, "en-US", LibraryGameQuery.Order.Title)
        assertEquals(expectedQ1Spec, q1.specification)
        assertTrue(q1.specification.startsWith("library-game-query1:"))

        // 2. Verify query2 independent binary encoding with canonical collection UUID
        val selector = LibraryCollectionSelector(fixedCollectionId)
        val q2 = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selector)
        val expectedQ2Spec = computeExpectedQuery2(LibraryBrowseScope.LIBRARY_VISIBLE, "en-US", LibraryGameQuery.Order.Title, fixedCollectionId)
        assertEquals(expectedQ2Spec, q2.specification)
        assertTrue(q2.specification.startsWith("library-game-query2:"))
        assertNotEquals(q1.specification, q2.specification)

        // 3. Verify capture1 (unselected) identity and digest bytes
        val context1 = q1.context(fixedContextId)
        val snap1 = LibrarySelectionSnapshot(fixedGeneration, 1L, context1, 1L, 0L)
        val change = LibraryChangeStamp(fixedGeneration.toString(), fixedBrowseId.toString(), 1L, 1L, 1L, 1L, 1L, 1L, 1L)
        val summary1 = LibraryBrowseSummary(fixedBrowseId, fixedBuildId, true, 50L, 0L, 0L, false, 1L, null, LibraryBrowseScope.LIBRARY_VISIBLE, null)
        val authority = LibraryScopeAuthority(
            generation = fixedGeneration,
            browseId = fixedBrowseId,
            browseHeadRevision = 1L,
            browseClock = 1L,
            membershipRevision = 1L
        )
        val displayed1 = LibraryPlatformRead.Ready(summary1, emptyList(), change, authority, null, null)
        val cmd1 = LibraryCaptureCommand(fixedOperationId, snap1, q1, LibraryCaptureMode.Selected, displayed1, 0L)

        val expectedIdentity1 = computeExpectedCaptureIdentity(fixedOperationId, snap1, q1, LibraryCaptureMode.Selected, 0L, displayed1, null)
        assertEquals(expectedIdentity1, cmd1.identity())
        val expectedDigest1 = sha256Hex(expectedIdentity1)
        assertEquals(expectedDigest1, cmd1.digest())

        // 4. Verify capture2 (selected) identity and digest bytes with collection proof
        val context2 = q2.context(fixedContextId)
        val snap2 = LibrarySelectionSnapshot(fixedGeneration, 1L, context2, 1L, 0L)
        val proof = LibraryCollectionScopeProof(fixedGeneration, 1L, fixedCollectionId, 1L, 1L)
        val summary2 = summary1.copy(collection = proof)
        val displayed2 = displayed1.copy(summary = summary2, collection = proof)
        val cmd2 = LibraryCaptureCommand(fixedOperationId, snap2, q2, LibraryCaptureMode.Selected, displayed2, 0L)

        val expectedIdentity2 = computeExpectedCaptureIdentity(fixedOperationId, snap2, q2, LibraryCaptureMode.Selected, 0L, displayed2, proof)
        assertEquals(expectedIdentity2, cmd2.identity())
        val expectedDigest2 = sha256Hex(expectedIdentity2)
        assertEquals(expectedDigest2, cmd2.digest())
        assertNotEquals(cmd1.identity(), cmd2.identity())
        assertNotEquals(cmd1.digest(), cmd2.digest())
    }

    @Test
    fun test02_realStoreScanPublishAndCaptureExecutionWithDistinctContexts() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 55
            f.roots(1)
            publishSourceForCapture(f)
            publishBrowseForCapture(f)

            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val allGames = drainAllGamesForCapture(catalog)
            assertEquals(56, allGames.size)
            val expectedTitles = (0 until 55).map { "extra-$it.rom" }.toSet() + "game.m3u"
            assertEquals(expectedTitles, allGames.map { it.title }.toSet())

            val storeSnapshot = f.store.snapshot()
            val gen = storeSnapshot.generation
            val epoch = storeSnapshot.epoch
            val collections = LibraryCollections.forTesting(f.store)

            val colIdA = UUID.randomUUID()
            val colIdB = UUID.randomUUID()
            createTestCollectionForCapture(collections, gen, epoch, colIdA, "Same Name Collection", 0L)
            createTestCollectionForCapture(collections, gen, epoch, colIdB, "Same Name Collection", 1L)
            assertNotEquals(colIdA, colIdB)

            val selectorA = LibraryCollectionSelector(colIdA)
            val selectorB = LibraryCollectionSelector(colIdB)
            val qA = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selectorA)
            val qB = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selectorB)
            assertNotEquals("Same name with different UUIDs must have distinct query specifications", qA.specification, qB.specification)

            val contextA = qA.context(UUID.randomUUID())
            val contextB = qB.context(UUID.randomUUID())
            assertNotEquals(contextA.specification, contextB.specification)

            // Add 10 members from explicit known names; each first add has expectedRevision = 0L
            val controlledMemberNames = (0 until 10).map { "extra-$it.rom" }.toSet()
            val memberGamesA = allGames.filter { it.title in controlledMemberNames }
            assertEquals(10, memberGamesA.size)
            for (g in memberGamesA) {
                addMemberForCapture(collections, gen, epoch, colIdA, g, expectedRevision = 0L)
            }

            // Obtain displayed proof through catalog.platforms
            val platformsRead = platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selectorA)
            assertTrue("Platform read must be Ready", platformsRead is LibraryPlatformRead.Ready)
            val displayedA = platformsRead as LibraryPlatformRead.Ready
            assertEquals(colIdA, displayedA.collection?.collectionId)
            assertEquals(displayedA.collection, displayedA.summary.collection)

            // Create and populate selection draft
            val selections = LibrarySelections(f.store)
            var draftSnap = selections.read(contextA)
            for (g in memberGamesA) {
                val editRes = selections.edit(LibrarySelectionCommand(
                    operationId = UUID.randomUUID(),
                    expected = draftSnap,
                    action = LibrarySelectionAction.Select,
                    gameId = g.gameId,
                    identityLinkRevision = g.identityLinkRevision
                ))
                assertTrue(editRes is LibrarySelectionResult.Durable)
                draftSnap = (editRes as LibrarySelectionResult.Durable).snapshot
            }
            assertEquals(10L, draftSnap.selectedCount)

            // Capture
            val bulkCapture = LibraryBulkCapture(f.store)
            val cmd = LibraryCaptureCommand(
                operationId = UUID.randomUUID(),
                expected = draftSnap,
                query = qA,
                mode = LibraryCaptureMode.Selected,
                displayed = displayedA,
                matchCount = 10L
            )
            val capRes = bulkCapture.capture(cmd)
            assertTrue("Capture must be Recorded ($capRes)", capRes is LibraryCaptureResult.Recorded)
            val capturedSnap = (capRes as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Ready, capturedSnap.state)
            assertEquals(10L, capturedSnap.capturedCount)

            // Read every sealed target page
            val page = bulkCapture.page(capturedSnap)
            assertNull("10 targets must fit in single page", page.next)
            assertEquals(10, page.targets.size)
            assertTrue(page.targets.all { it.eligibleAtCapture })
            assertEquals(memberGamesA.map { it.gameId }.toSet(), page.targets.map { it.gameId }.toSet())
        }
    }

    @Test
    fun test03_allMatchesCapturesBeyondFirstPageAndFiltersByParsedSearch() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = (0 until 55).associate { captureSourceName(it) to ByteArray(32) }
            f.roots(1)
            publishSourceForCapture(f)
            publishBrowseForCapture(f)

            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val allGames = drainAllGamesForCapture(catalog)
            assertEquals(56, allGames.size)
            val expectedTitles = (0 until 55).map(::captureSourceName).toSet() + "game.m3u"
            assertEquals(expectedTitles, allGames.map { it.title }.toSet())

            val storeSnapshot = f.store.snapshot()
            val gen = storeSnapshot.generation
            val epoch = storeSnapshot.epoch
            val collections = LibraryCollections.forTesting(f.store)

            val colId = UUID.randomUUID()
            createTestCollectionForCapture(collections, gen, epoch, colId, "Full Page Collection", 0L)
            val controlled50Names = (0 until 50).map(::captureSourceName).toSet()
            val memberGames = allGames.filter { it.title in controlled50Names }
            assertEquals(50, memberGames.size)
            val memberIds = memberGames.map { it.gameId }.toSet()
            for (g in memberGames) {
                addMemberForCapture(collections, gen, epoch, colId, g, expectedRevision = 0L)
            }

            val selector = LibraryCollectionSelector(colId)
            val displayedProof = (platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selector) as LibraryPlatformRead.Ready)
            val qAll = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selector)
            val selections = LibrarySelections(f.store)
            val emptySnap = selections.read(qAll.context(UUID.randomUUID()))

            val bulkCapture = LibraryBulkCapture(f.store)
            val allMatchesCmd = LibraryCaptureCommand(
                operationId = UUID.randomUUID(),
                expected = emptySnap,
                query = qAll,
                mode = LibraryCaptureMode.AllMatches,
                displayed = displayedProof,
                matchCount = 50L
            )
            val capRes = bulkCapture.capture(allMatchesCmd)
            assertTrue("AllMatches capture must be Recorded", capRes is LibraryCaptureResult.Recorded)
            val snapAll = (capRes as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Ready, snapAll.state)
            assertEquals(50L, snapAll.capturedCount)

            // Paged enumeration beyond 48 rows
            val p1 = bulkCapture.page(snapAll)
            assertEquals(48, p1.targets.size)
            assertNotNull("Next cursor must exist beyond 48 rows", p1.next)
            val p2 = bulkCapture.page(snapAll, p1.next)
            assertEquals(2, p2.targets.size)
            assertNull("Last page next cursor must be null", p2.next)

            val capturedIds = (p1.targets + p2.targets).map { it.gameId }.toSet()
            assertEquals("AllMatches must capture all 50 members", memberIds, capturedIds)
            val nonMemberNames = expectedTitles - controlled50Names
            val nonMemberIds = allGames.filter { it.title in nonMemberNames }.map { it.gameId }.toSet()
            assertEquals(6, nonMemberIds.size)
            assertTrue("Nonmembers must be excluded", capturedIds.intersect(nonMemberIds).isEmpty())

            // Search query matching only an independently named member beyond the first 48 page
            val page1Ids = p1.targets.map { it.gameId }.toSet()
            val secondPageTargets = p2.targets
            assertEquals(2, secondPageTargets.size)
            val chosenTarget = secondPageTargets.first()
            val chosenGame = memberGames.first { it.gameId == chosenTarget.gameId }
            assertFalse("Chosen search title must be outside the selected first48 page", page1Ids.contains(chosenGame.gameId))

            val controlledTitle = requireNotNull(chosenGame.title)
            val normalisedTitle = SearchInterpreter.normalise(controlledTitle)
            val parsedSearch = SearchQuery(SearchIntent.Find, normalisedTitle, emptySet(), emptySet(), "")
            val independentlyMatched = SearchMatcher.all(parsedSearch, memberGames.map {
                SearchGame(it.gameId.toString(), requireNotNull(it.title), it.platformId.orEmpty())
            }, includeHidden = true).map { it.game.gameId }
            assertEquals("The fictional source labels must produce exactly one independent match",
                listOf(chosenGame.gameId.toString()), independentlyMatched)
            val qSearch = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, parsedSearch, selector)
            val searchSnap = selections.read(qSearch.context(UUID.randomUUID()))

            val searchCmd = LibraryCaptureCommand(
                operationId = UUID.randomUUID(),
                expected = searchSnap,
                query = qSearch,
                mode = LibraryCaptureMode.AllMatches,
                displayed = displayedProof,
                matchCount = 1L
            )
            val searchCapRes = bulkCapture.capture(searchCmd)
            assertTrue(searchCapRes is LibraryCaptureResult.Recorded)
            val searchSnapRecorded = (searchCapRes as LibraryCaptureResult.Recorded).snapshot
            assertEquals("$searchSnapRecorded; query=$normalisedTitle; independently matched=" +
                memberGames.filter { qSearch.matches(it.gameId, it.title, it.platformId, hidden = false) }
                    .map { it.title }, 1L, searchSnapRecorded.capturedCount)
            val searchPage = bulkCapture.page(searchSnapRecorded)
            assertEquals(1, searchPage.targets.size)
            assertEquals(chosenGame.gameId, searchPage.targets.single().gameId)
        }
    }

    @Test
    fun test04_selectedRetainsOriginalTargetsAndFlagsNonMembersIneligible() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments = 50
            f.roots(1)
            publishSourceForCapture(f)
            publishBrowseForCapture(f)

            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val allGames = drainAllGamesForCapture(catalog)
            val colId = UUID.randomUUID()
            val storeSnapshot = f.store.snapshot()
            val gen = storeSnapshot.generation
            val epoch = storeSnapshot.epoch
            val collections = LibraryCollections.forTesting(f.store)

            createTestCollectionForCapture(collections, gen, epoch, colId, "Selected Ineligible Test", 0L)
            val member0 = allGames.first { it.title == "extra-0.rom" }
            val member1 = allGames.first { it.title == "extra-1.rom" }
            val nonMemberGame = allGames.first { it.title == "extra-2.rom" }

            addMemberForCapture(collections, gen, epoch, colId, member0, expectedRevision = 0L)
            addMemberForCapture(collections, gen, epoch, colId, member1, expectedRevision = 0L)

            val selector = LibraryCollectionSelector(colId)
            val displayed = (platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selector) as LibraryPlatformRead.Ready)
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selector)
            val selections = LibrarySelections(f.store)
            var draft = selections.read(query.context(UUID.randomUUID()))

            // Draft selects all three
            draft = (selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Select, member0.gameId, member0.identityLinkRevision)) as LibrarySelectionResult.Durable).snapshot
            draft = (selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Select, member1.gameId, member1.identityLinkRevision)) as LibrarySelectionResult.Durable).snapshot
            draft = (selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Select, nonMemberGame.gameId, nonMemberGame.identityLinkRevision)) as LibrarySelectionResult.Durable).snapshot
            assertEquals(3L, draft.selectedCount)

            val bulkCapture = LibraryBulkCapture(f.store)
            val cmd = LibraryCaptureCommand(
                operationId = UUID.randomUUID(),
                expected = draft,
                query = query,
                mode = LibraryCaptureMode.Selected,
                displayed = displayed,
                matchCount = 3L
            )
            val res = bulkCapture.capture(cmd)
            assertTrue(res is LibraryCaptureResult.Recorded)
            val capSnap = (res as LibraryCaptureResult.Recorded).snapshot
            assertEquals(3L, capSnap.capturedCount)

            val targets = bulkCapture.page(capSnap).targets
            assertEquals(3, targets.size)
            val targetMap = targets.associateBy { it.gameId }

            assertTrue("Member 0 must be retained", targetMap.containsKey(member0.gameId))
            assertTrue("Member 1 must be retained", targetMap.containsKey(member1.gameId))
            assertTrue("Non-member must be retained in originals", targetMap.containsKey(nonMemberGame.gameId))

            assertTrue("Member 0 must be eligible", targetMap.getValue(member0.gameId).eligibleAtCapture)
            assertTrue("Member 1 must be eligible", targetMap.getValue(member1.gameId).eligibleAtCapture)
            assertFalse("Non-member must be explicitly ineligible at capture", targetMap.getValue(nonMemberGame.gameId).eligibleAtCapture)

            assertEquals(member0.identityLinkRevision, targetMap.getValue(member0.gameId).identityLinkRevision)
            assertEquals(member1.identityLinkRevision, targetMap.getValue(member1.gameId).identityLinkRevision)
            assertEquals(nonMemberGame.identityLinkRevision, targetMap.getValue(nonMemberGame.gameId).identityLinkRevision)
        }
    }

    @Test
    fun test05_proofValidationRefusesAbsentMismatchedForeignAndMalformedProofs() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            publishSourceForCapture(f)
            publishBrowseForCapture(f)

            val collections = LibraryCollections.forTesting(f.store)
            val storeSnapshot = f.store.snapshot()
            val gen = storeSnapshot.generation
            val epoch = storeSnapshot.epoch
            val colId = UUID.randomUUID()
            createTestCollectionForCapture(collections, gen, epoch, colId, "Proof Validation Test", 0L)

            val selector = LibraryCollectionSelector(colId)
            val ready = (platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selector) as LibraryPlatformRead.Ready)
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selector)
            val selections = LibrarySelections(f.store)
            val draft = selections.read(query.context(UUID.randomUUID()))
            val bulkCapture = LibraryBulkCapture(f.store)

            val validProof = requireNotNull(ready.collection)

            // Case 1: Absent Ready proof when query has selector
            val cmdAbsentReady = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, ready.copy(collection = null), 0L)
            try {
                cmdAbsentReady.digest()
                fail("Absent Ready proof must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(cmdAbsentReady))

            // Case 2: Mismatched summary and Ready proof
            val diffProof = validProof.copy(collectionRevision = validProof.collectionRevision + 1)
            val cmdMismatchedSummary = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, ready.copy(summary = ready.summary.copy(collection = diffProof)), 0L)
            try {
                cmdMismatchedSummary.digest()
                fail("Mismatched summary proof must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(cmdMismatchedSummary))

            // Case 3: Foreign collection UUID in proof
            val foreignColId = UUID.randomUUID()
            val foreignProof = validProof.copy(collectionId = foreignColId)
            val cmdForeign = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, ready.copy(collection = foreignProof, summary = ready.summary.copy(collection = foreignProof)), 0L)
            try {
                cmdForeign.digest()
                fail("Foreign collection UUID must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(cmdForeign))

            // Case 4: Foreign generation in proof
            val foreignGen = UUID.randomUUID()
            val foreignGenProof = validProof.copy(generation = foreignGen)
            val cmdForeignGen = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, ready.copy(collection = foreignGenProof, summary = ready.summary.copy(collection = foreignGenProof)), 0L)
            try {
                cmdForeignGen.digest()
                fail("Foreign generation must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(cmdForeignGen))

            // Case 5: Malformed collection revisions
            val malformedRevProof = validProof.copy(collectionRevision = 0L)
            val cmdMalformedRev = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, ready.copy(collection = malformedRevProof, summary = ready.summary.copy(collection = malformedRevProof)), 0L)
            try {
                cmdMalformedRev.digest()
                fail("Malformed revision <= 0 must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(cmdMalformedRev))

            // Case 6: Null query selector with non-null displayed proof
            val qNullCol = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, null)
            val draftNull = selections.read(qNullCol.context(UUID.randomUUID()))
            val cmdNullMismatch = LibraryCaptureCommand(UUID.randomUUID(), draftNull, qNullCol, LibraryCaptureMode.Selected, ready, 0L)
            try {
                cmdNullMismatch.digest()
                fail("Query null selector with displayed proof must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(cmdNullMismatch))
        }
    }

    @Test
    fun test06_membershipAndActiveMutationsBeforeCaptureYieldIncompleteChanged() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            publishSourceForCapture(f)
            publishBrowseForCapture(f)

            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val collections = LibraryCollections.forTesting(f.store)
            val storeSnapshot = f.store.snapshot()
            val gen = storeSnapshot.generation
            val epoch = storeSnapshot.epoch
            val allGames = drainAllGamesForCapture(catalog)
            val game = allGames.first()
            val bulkCapture = LibraryBulkCapture(f.store)
            val selections = LibrarySelections(f.store)

            // Case A: Deactivation before capture
            val colIdDeact = UUID.randomUUID()
            createTestCollectionForCapture(collections, gen, epoch, colIdDeact, "Deactivation Test", 0L)
            addMemberForCapture(collections, gen, epoch, colIdDeact, game, expectedRevision = 0L)

            val selectorDeact = LibraryCollectionSelector(colIdDeact)
            val readyDeact = (platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selectorDeact) as LibraryPlatformRead.Ready)
            val queryDeact = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selectorDeact)
            var draftDeact = selections.read(queryDeact.context(UUID.randomUUID()))
            draftDeact = (selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draftDeact, LibrarySelectionAction.Select, game.gameId, game.identityLinkRevision)) as LibrarySelectionResult.Durable).snapshot

            val cmdDeact = LibraryCaptureCommand(UUID.randomUUID(), draftDeact, queryDeact, LibraryCaptureMode.Selected, readyDeact, 1L)
            assertNotNull(cmdDeact.digest())

            // Read actual activeRevision from collections.get
            val viewDeact = (collections.get(colIdDeact) as CollectionOneRead.Ready).view
            val deactRes = collections.execute(CollectionCommand(
                generation = gen,
                epoch = epoch,
                operationId = UUID.randomUUID(),
                collectionId = colIdDeact,
                action = CollectionAction.ACTIVE,
                expectedRevision = viewDeact.activeRevision,
                committedAtMillis = 2000L,
                active = false
            ))
            assertTrue(deactRes is CollectionWrite.Durable)

            val capResDeact = bulkCapture.capture(cmdDeact)
            assertFalse("Deactivation must prevent Ready seal", capResDeact is LibraryCaptureResult.Recorded && capResDeact.snapshot.state == LibraryCaptureState.Ready)

            val resolvedDeact = bulkCapture.resolve(cmdDeact)
            assertTrue("Deactivation must record an Incomplete Changed snapshot", resolvedDeact is LibraryCaptureResult.Recorded)
            val recordDeact = (resolvedDeact as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Incomplete, recordDeact.state)
            assertEquals(LibraryCaptureFailure.Changed, recordDeact.failure)
            assertEquals(draftDeact, selections.read(draftDeact.context))

            // Case B: Member removal before capture
            val colIdMember = UUID.randomUUID()
            createTestCollectionForCapture(collections, gen, epoch, colIdMember, "Member Removal Test", 0L)
            val memberReceiptRev = addMemberForCapture(collections, gen, epoch, colIdMember, game, expectedRevision = 0L)

            val selectorMember = LibraryCollectionSelector(colIdMember)
            val readyMember = (platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selectorMember) as LibraryPlatformRead.Ready)
            val queryMember = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selectorMember)
            var draftMember = selections.read(queryMember.context(UUID.randomUUID()))
            draftMember = (selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draftMember, LibrarySelectionAction.Select, game.gameId, game.identityLinkRevision)) as LibrarySelectionResult.Durable).snapshot

            val cmdMember = LibraryCaptureCommand(UUID.randomUUID(), draftMember, queryMember, LibraryCaptureMode.Selected, readyMember, 1L)
            assertNotNull(cmdMember.digest())

            // Remove member using the pair's actual MEMBER receipt revision
            val removeRes = collections.execute(CollectionCommand(
                generation = gen,
                epoch = epoch,
                operationId = UUID.randomUUID(),
                collectionId = colIdMember,
                action = CollectionAction.MEMBER,
                expectedRevision = memberReceiptRev,
                committedAtMillis = 3000L,
                gameId = game.gameId,
                identityLinkRevision = game.identityLinkRevision,
                present = false
            ))
            assertTrue(removeRes is CollectionWrite.Durable)

            val capResMember = bulkCapture.capture(cmdMember)
            assertFalse("Member removal must prevent Ready seal", capResMember is LibraryCaptureResult.Recorded && capResMember.snapshot.state == LibraryCaptureState.Ready)

            val resolvedMember = bulkCapture.resolve(cmdMember)
            assertTrue("Member removal must record an Incomplete Changed snapshot", resolvedMember is LibraryCaptureResult.Recorded)
            val recordMember = (resolvedMember as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Incomplete, recordMember.state)
            assertEquals(LibraryCaptureFailure.Changed, recordMember.failure)
            assertEquals(draftMember, selections.read(draftMember.context))

            // Prove no favorite or source writes occurred
            val favCount = f.count("library_game_state", "favorite=1")
            assertEquals(0L, favCount)
        }
    }

    @Test
    fun test07_corruptedStoredMemberShapeRefusesSealWithInvalidAndCapacityCheck() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            publishSourceForCapture(f)
            publishBrowseForCapture(f)

            val catalog = LibraryBrowseCatalog.forTesting(f.store, "en-US")
            val collections = LibraryCollections.forTesting(f.store)
            val storeSnapshot = f.store.snapshot()
            val gen = storeSnapshot.generation
            val epoch = storeSnapshot.epoch
            val colId = UUID.randomUUID()
            createTestCollectionForCapture(collections, gen, epoch, colId, "Corruption Test", 0L)
            val game = drainAllGamesForCapture(catalog).first()
            addMemberForCapture(collections, gen, epoch, colId, game, expectedRevision = 0L)

            val selector = LibraryCollectionSelector(colId)
            val ready = (platformsForCapture(f, scope = LibraryBrowseScope.LIBRARY_VISIBLE, filter = null, collection = selector) as LibraryPlatformRead.Ready)
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US", LibraryGameQuery.Order.Title, null, selector)
            val selections = LibrarySelections(f.store)
            var draft = selections.read(query.context(UUID.randomUUID()))
            draft = (selections.edit(LibrarySelectionCommand(UUID.randomUUID(), draft, LibrarySelectionAction.Select, game.gameId, game.identityLinkRevision)) as LibrarySelectionResult.Durable).snapshot

            val bulkCapture = LibraryBulkCapture(f.store)
            val cmd = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, ready, 1L)

            // Capture original typed link/present/revision values
            var origIdentityLinkRev = 0L
            var origPresent = 0L
            var origRevision = 0L
            f.store.assetTransaction {
                usePrepared("SELECT identityLinkRevision, present, revision FROM library_collection_member WHERE collectionId=? AND gameId=?") {
                    it.bindText(1, colId.toString())
                    it.bindText(2, game.gameId.toString())
                    check(it.step())
                    origIdentityLinkRev = it.getLong(0)
                    origPresent = it.getLong(1)
                    origRevision = it.getLong(2)
                }
            }

            // Corrupt stored member shape: present = 2 violates present IN (0,1)
            f.store.assetTransaction {
                execSQL("UPDATE library_collection_member SET present = 2 WHERE collectionId = '$colId' AND gameId = '${game.gameId}'")
            }

            val capRes = bulkCapture.capture(cmd)
            assertFalse("Corrupted member shape must not seal Ready", capRes is LibraryCaptureResult.Recorded && capRes.snapshot.state == LibraryCaptureState.Ready)
            val resolved = bulkCapture.resolve(cmd)
            assertTrue("Corrupted member shape must resolve to Recorded Incomplete Invalid", resolved is LibraryCaptureResult.Recorded)
            val snap = (resolved as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Incomplete, snap.state)
            assertEquals(LibraryCaptureFailure.Invalid, snap.failure)

            // Restore original typed values exactly
            f.store.assetTransaction {
                usePrepared("UPDATE library_collection_member SET identityLinkRevision=?, present=?, revision=? WHERE collectionId=? AND gameId=?") {
                    it.bindLong(1, origIdentityLinkRev)
                    it.bindLong(2, origPresent)
                    it.bindLong(3, origRevision)
                    it.bindText(4, colId.toString())
                    it.bindText(5, game.gameId.toString())
                    it.step()
                }
            }

            // Verify all original typed fields are restored exactly
            f.store.assetTransaction {
                usePrepared("SELECT identityLinkRevision, present, revision FROM library_collection_member WHERE collectionId=? AND gameId=?") {
                    it.bindText(1, colId.toString())
                    it.bindText(2, game.gameId.toString())
                    check(it.step())
                    assertEquals(origIdentityLinkRev, it.getLong(0))
                    assertEquals(origPresent, it.getLong(1))
                    assertEquals(origRevision, it.getLong(2))
                }
            }

            // Capture-command capacity limit verification on declared MAX_TARGETS bounds ONLY;
            // retained-pair capacity helper at 100,001 pairs is authored by Sol separately.
            val overCapacityCmd = LibraryCaptureCommand(
                operationId = UUID.randomUUID(),
                expected = draft,
                query = query,
                mode = LibraryCaptureMode.AllMatches,
                displayed = ready,
                matchCount = LibraryCaptureRows.MAX_TARGETS + 1L
            )
            try {
                overCapacityCmd.digest()
                fail("matchCount exceeding MAX_TARGETS must fail digest")
            } catch (_: IllegalArgumentException) { }
            assertEquals(LibraryCaptureResult.InvalidCommand, bulkCapture.capture(overCapacityCmd))
        }
    }
}
