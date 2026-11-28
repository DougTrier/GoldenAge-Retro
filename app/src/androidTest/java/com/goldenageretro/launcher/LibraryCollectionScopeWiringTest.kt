/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.CollectionAction
import com.goldenageretro.persistence.CollectionCommand
import com.goldenageretro.persistence.CollectionMembersRead
import com.goldenageretro.persistence.CollectionOneRead
import com.goldenageretro.persistence.CollectionOutcome
import com.goldenageretro.persistence.CollectionWrite
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCaptureState
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryCollections
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibrarySearchRead
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual public store and Browser callbacks; fictional65-row graph, no owner games or simulated commit proof. */
@RunWith(AndroidJUnit4::class)
class LibraryCollectionScopeWiringTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var fixture: GenreEditorFixture
    private lateinit var collections: LibraryCollections
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val probe = AtomicReference<LibraryCollectionBrowserProbe?>()
    private val origin = mutableStateOf<LocalReturn?>(null)

    @Before fun prepare() = runBlocking {
        fixture = GenreEditorFixture(65)
        collections = LibraryCollections.open(fixture.context)
    }

    @After fun close() {
        if (::fixture.isInitialized) {
            ui.runOnUiThread { ui.activity.setContent { } }
            ui.waitForIdle()
            fixture.close()
        }
    }

    private suspend fun command(id: UUID, action: CollectionAction, revision: Long,
        index: Int? = null, present: Boolean? = null, active: Boolean? = null): CollectionWrite.Durable {
        val identity = fixture.identity()
        val result = collections.execute(CollectionCommand(identity.generation, identity.epoch,
            UUID.randomUUID(), id, action, revision, 7_000,
            name = if (action == CollectionAction.CREATE) "Shared name" else null,
            position = if (action == CollectionAction.CREATE) 0 else null, active = active,
            gameId = index?.let { fixture.games[it].gameId },
            identityLinkRevision = index?.let { fixture.games[it].identityLinkRevision }, present = present))
        assertTrue("Actual transaction: $result", result is CollectionWrite.Durable)
        return (result as CollectionWrite.Durable).also { assertEquals(CollectionOutcome.APPLIED, it.outcome) }
    }

    private suspend fun create(indices: IntRange): UUID = UUID.randomUUID().also { id ->
        command(id, CollectionAction.CREATE, 0)
        for (index in indices) command(id, CollectionAction.MEMBER, 0, index, true)
    }

    private fun returned(view: PlatformLibraryView?) = LocalReturn("library", "", null, false,
        LocalSearchScope.ALL, libraryView = view, libraryViewPresent = true)

    private fun show(view: PlatformLibraryView) {
        origin.value = returned(view)
        ui.runOnUiThread { ui.activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context, LocalActivityResultRegistryOwner provides ui.activity) {
                LibraryBrowser(theme, restore = origin.value, collectionProbe = { probe.set(it) }, onOpenFolders = {})
            }
        } }
    }

    private fun current(view: PlatformLibraryView, count: Long): LibraryCollectionBrowserProbe {
        ui.waitUntil(20_000) { probe.get()?.let { it.choice == view && it.count == count && it.heldCurrent() } == true }
        return checkNotNull(probe.get())
    }

    private fun selected(id: UUID, filter: LibraryPlatformFilter? = null) =
        PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, filter, LibraryCollectionSelector(id))

    @Test fun sameNamedCollectionsReadDistinctCanonicalMembers() = runBlocking {
        val first = create(0..0)
        val second = create(1..1)
        for ((id, index) in listOf(first to 0, second to 1)) {
            val input = LibrarySearchInput.previews(fixture.context, LibraryBrowseScope.LIBRARY_VISIBLE,
                collection = LibraryCollectionSelector(id)) as LibrarySearchRead.Ready
            assertEquals(listOf(fixture.games[index].gameId), input.games.map { it.gameId })
            assertEquals(id, input.platforms.collection?.collectionId)
        }
    }

    @Test fun selectedCountSearchAndWholeCaptureIncludeMembersBeyondFirstPage() = runBlocking {
        val id = create(0..63)
        val selector = LibraryCollectionSelector(id)
        val catalog = LibraryBrowseCatalog.open(fixture.context)
        try {
            val page = catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE, collection = selector) as LibraryBrowseView.Page
            assertEquals(48, page.games.size)
            assertEquals(64L, page.summary.visibleCount)
            val input = LibrarySearchInput.previews(fixture.context, LibraryBrowseScope.LIBRARY_VISIBLE,
                collection = selector) as LibrarySearchRead.Ready
            assertEquals(64, input.games.size)
            assertEquals(page.summary.collection, input.platforms.collection)
            assertEquals(fixture.games.take(64).map { it.gameId }.toSet(), input.games.map { it.gameId }.toSet())
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Title, collection = selector)
            val shelf = LibraryShelf.open(fixture.context)
            val draft = shelf.selections().read(query.context(UUID.randomUUID()))
            val result = shelf.bulkCapture().capture(LibraryCaptureCommand(UUID.randomUUID(), draft, query,
                LibraryCaptureMode.AllMatches, input.platforms, 64)) as LibraryCaptureResult.Recorded
            assertEquals(LibraryCaptureState.Ready, result.snapshot.state)
            assertEquals(64L, result.snapshot.capturedCount)
            val targets = mutableSetOf<UUID>()
            var captured = shelf.bulkCapture().page(result.snapshot)
            while (true) {
                targets += captured.targets.map { it.gameId }
                val next = captured.next ?: break
                captured = shelf.bulkCapture().page(result.snapshot, next)
            }
            assertEquals(input.games.map { it.gameId }.toSet(), targets)
        } finally { catalog.close() }
    }

    @Test fun actualPlatformCallbackAndBackKeepCollection() = runBlocking {
        val id = create(0..1)
        val all = selected(id)
        val platform = selected(id, LibraryPlatformFilter(null))
        show(all)
        val before = current(all, 2)
        ui.runOnIdle { before.choose(platform) }
        current(platform, 2)
        assertFalse(before.heldCurrent())
        ui.runOnIdle { origin.value = returned(all) }
        assertEquals(id, current(all, 2).choice.collection?.collectionId)
    }

    @Test fun explicitAllCallbackClearsCollectionAndReadsWholeLibrary() = runBlocking {
        val id = create(0..1)
        show(selected(id))
        val before = current(selected(id), 2)
        ui.runOnIdle { before.explicitAll() }
        val after = current(PlatformLibraryView(LibraryBrowseScope.LIBRARY_VISIBLE, null), 65)
        assertNull(after.choice.collection)
        assertFalse(before.heldCurrent())
    }

    @Test fun sameCountMembershipReplacementRetiresHeldInputViaActualObserver() = runBlocking {
        val id = create(0..1)
        val choice = selected(id)
        show(choice)
        val before = current(choice, 2)
        val members = collections.get(id) as CollectionOneRead.Ready
        val pair = (collections.members(members.view) as CollectionMembersRead.Ready)
            .items.single { it.gameId == fixture.games[0].gameId }
        command(id, CollectionAction.MEMBER, pair.revision, 0, false)
        command(id, CollectionAction.MEMBER, 0, 2, true)
        ui.waitUntil(20_000) { probe.get()?.let {
            it.choice == choice && it.count == 2L && it.proof != before.proof && it.heldCurrent()
        } == true }
        assertFalse(before.heldCurrent())
        assertNotEquals(before.proof, probe.get()?.proof)
        assertEquals(id, probe.get()?.choice?.collection?.collectionId)
    }

    @Test fun actualExternalChangeCallbackRetainsSelectedScope() = runBlocking {
        val id = create(0..1)
        val choice = selected(id)
        show(choice)
        val before = current(choice, 2)
        ui.runOnIdle { before.changed() }
        assertEquals(id, current(choice, 2).choice.collection?.collectionId)
        assertFalse(before.heldCurrent())
    }

    @Test fun inactiveCollectionRetainsRequestedUUIDAndRefusesCounts() = runBlocking {
        val id = create(0..1)
        val choice = selected(id)
        show(choice)
        val before = current(choice, 2)
        val metadata = collections.get(id) as CollectionOneRead.Ready
        command(id, CollectionAction.ACTIVE, metadata.view.activeRevision, active = false)
        ui.waitUntil(20_000) { probe.get()?.let { it.choice == choice && it.count == null && !it.heldCurrent() } == true }
        assertFalse(before.heldCurrent())
        assertEquals(id, probe.get()?.choice?.collection?.collectionId)
        assertTrue(LibrarySearchInput.platforms(fixture.context, collection = LibraryCollectionSelector(id))
            is LibraryPlatformRead.Refused)
    }

    @Test fun missingRestoredCollectionRefusesRatherThanShowingAll() {
        val choice = selected(UUID.randomUUID())
        show(choice)
        ui.waitUntil(20_000) { probe.get()?.let { it.choice == choice && it.count == null && !it.heldCurrent() } == true }
        assertEquals(choice.collection, probe.get()?.choice?.collection)
        assertNull(probe.get()?.count)
    }
}
