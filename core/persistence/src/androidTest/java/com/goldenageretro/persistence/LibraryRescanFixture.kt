/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * A background scan of a library that [withBulkLibrary] already published (IMPLEMENTATION-BASELINE-511): the scan
 * fixture's provider is read again as it stands now (games added through [LibraryScanFixture.extraOrdinaryDocuments],
 * files lost through [LibraryScanFixture.omittedDocumentIds]), and the projection and browse publish exactly as the first
 * scan's did. The scan, projection and browse writers are the real ones; nothing here writes a game's state, a
 * collection or a launch record, so whatever of those changes was changed by the scan itself.
 */
internal suspend fun rescanPublishedLibrary(fixture: LibraryScanFixture, reached: suspend (RescanStep) -> Unit = {}) {
    val verifier = RootScopeProofVerifier { _, _ -> error("Single-root fixture has no peer") }
    assertEquals(LibraryScanStatus.PreparationFinished,
        fixture.controller(preparation = { LibraryPreparationCoordinator.forStore(fixture.store, verifier) }).scanGames())
    reached(RescanStep.AfterRescanPrepared)
    publishRescanSource(fixture.store)
    reached(RescanStep.AfterSourcePublication)
    publishRescanBrowse(fixture.store)
    reached(RescanStep.AfterBrowsePublication)
}

/**
 * The boundaries between the rescan's three durable stages, where [rescanPublishedLibrary] reports it has arrived; the
 * launch-journal process-death families (baseline 542) end the process at each one.
 */
internal enum class RescanStep { AfterRescanPrepared, AfterSourcePublication, AfterBrowsePublication }

/** Publishes the active scan action's source projection, by the real writer, to its end. */
internal suspend fun publishRescanSource(store: DurableStore) {
    val action = (ScanActionMembership.forStore(store).active() as ScanActionMembershipResult.Found).action
    val writer = LibraryProjectionProgress.forTesting(store, projectionVersion = 2)
    try {
        var result = writer.begin(action.actionId)
        var published = false
        repeat(1000) {
            if (published) return@repeat
            assertTrue("$result", result is LibraryProjectionResult.Found)
            val state = (result as LibraryProjectionResult.Found).state
            if (state.phase == "published") published = true
            else result = writer.advance(UUID.fromString(state.buildId), state.buildRevision)
        }
        assertTrue("the rescan's source publication finished", published)
    } finally { writer.close() }
}

/** Publishes the browse catalog from the current source projection. */
internal suspend fun publishRescanBrowse(store: DurableStore) {
    val browse = LibraryBrowseProgress.forStore(store, "en-US").publish()
    assertTrue("$browse", browse is LibraryBrowseResult.Published)
}
