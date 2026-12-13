/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.persistence.NativeGameSyncResult
import com.goldenageretro.persistence.UnifiedLibraryRefresh
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The open Library hears that the unified index was published (INV-747). Found on the Thor, 2026-11-03: Find games
 * brought two Sunshine titles into the index, but the open Library still said "No games yet" until it was restarted,
 * because its change watch reads only the scanned library's clocks.
 */
class UnifiedPublishedTest {
    @Test fun aResumeCannotDowngradePendingImportsOrPackageDiscovery() {
        for (request in ProviderRefresh.entries) {
            assertEquals(request, request.merge(null))
            assertEquals(request, request.merge(request))
            assertEquals(request, request.merge(ProviderRefresh.CHECK))
            assertEquals(request, ProviderRefresh.CHECK.merge(request))
            val combined = ProviderRefresh.DISCOVER_AND_PUBLISH
            val discovery = if (request == ProviderRefresh.PUBLISH || request == combined) combined
                else ProviderRefresh.DISCOVER
            assertEquals(discovery, request.merge(ProviderRefresh.DISCOVER))
            assertEquals(discovery, ProviderRefresh.DISCOVER.merge(request))
            assertEquals(combined, request.merge(combined))
            assertEquals(combined, combined.merge(request))
        }
    }

    @Test fun discoveryAlwaysRunsAndOnlyTheVerifiedUnchangedHeadSkipsPublication() = runBlocking {
        val unchanged = NativeGameSyncResult.Done(imported = 0, unchanged = 1, refused = 0, partial = false)
        val request = ProviderRefresh.DISCOVER
        val calls = mutableListOf<String>()
        assertTrue(request.canSkip({ calls += "discover"; unchanged }, { calls += "verify"; true }))
        assertEquals(listOf("discover", "verify"), calls)
        // Removal and exclusions can change membership without a new import.
        assertFalse(request.canSkip({ unchanged }, { false }))
        for (changed in listOf(
            unchanged.copy(imported = 1), unchanged.copy(refused = 1), unchanged.copy(partial = true),
            NativeGameSyncResult.Unavailable, NativeGameSyncResult.Changed, NativeGameSyncResult.SourceAmbiguous, null,
        )) {
            assertFalse(request.canSkip({ changed }, { error("Inconclusive discovery cannot skip") }))
        }
        assertTrue(ProviderRefresh.CHECK.canSkip({ error("Unexpected discovery") }, { true }))
    }

    @Test fun queuedEditsStillForcePublicationAfterDiscoveryInEitherOrder() = runBlocking {
        val discover = ProviderRefresh.DISCOVER
        val publish = ProviderRefresh.PUBLISH
        for (request in listOf(discover.merge(publish), publish.merge(discover))) {
            var discoveries = 0
            val skipped = ProviderRefresh.CHECK.merge(request).canSkip(
                discover = {
                    discoveries++
                    NativeGameSyncResult.Done(imported = 0, unchanged = 1, refused = 0, partial = false)
                },
                current = { error("A forced publication cannot be downgraded to a check") },
            )
            assertEquals(1, discoveries)
            assertFalse(skipped)
        }
        assertFalse(publish.canSkip({ error("Unexpected discovery") }, { error("Unexpected check") }))
    }

    @Test fun onlyACompleteUnchangedInventoryCanSkipRebuildingTheIndex() {
        val complete = NativeGameSyncResult.Done(imported = 0, unchanged = 4, refused = 0, partial = false)
        assertTrue(AndroidGameList.canCheckCurrent(complete))
        assertFalse(AndroidGameList.canCheckCurrent(complete.copy(imported = 1)))
        assertFalse(AndroidGameList.canCheckCurrent(complete.copy(refused = 1)))
        assertFalse(AndroidGameList.canCheckCurrent(complete.copy(partial = true)))
    }

    @Test fun onlyAPublicationIsCounted() {
        val before = AndroidGameList.unifiedPublished.value
        AndroidGameList.notePublished(UnifiedLibraryRefresh.Outcome.PUBLISHED)
        assertEquals(before + 1, AndroidGameList.unifiedPublished.value)
        for (other in UnifiedLibraryRefresh.Outcome.entries.filter { it != UnifiedLibraryRefresh.Outcome.PUBLISHED }) {
            AndroidGameList.notePublished(other)
        }
        assertEquals(before + 1, AndroidGameList.unifiedPublished.value)
    }

    @Test fun theLibraryReloadsOnAPublication() {
        val browser = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/LibraryBrowser.kt",
            until = "phase 4: the Library's state holder (Q07)")
        val publication = browser.substringAfter("AndroidGameList.unifiedPublished", "").take(500)
        assertTrue(publication.contains("if (unifiedSeen != unifiedBase)"))
        assertTrue(publication.contains("latest()"))
        val observation = browser.substringAfter("ObserveUnifiedPublication {", "").substringBefore("}")
        assertTrue(observation.contains("s.liveChoice().localPlatformForPublication()?.let(platformRefresh)"))
        assertTrue(observation.contains("?: refreshLibrary(keepSearch = s.searchWords.hasTypedQuery)"))
        val refresh = "rememberPlatformRefresh(s, vm, ui.reload, meta) { refreshLibrary(keepSearch = true) }"
        assertTrue(browser.contains(refresh))
        assertTrue(browser.contains("fun libraryChanged() = refreshLibrary(keepSearch = false)"))
        assertTrue(browser.contains("if (keepSearch || s.liveChoice().collection != null) reloadSameView()"))
    }

    @Test fun anInFlightPublicationRetiresTheFailedReadOnlyWhenItActuallyPublishes() = runBlocking {
        val running = MutableStateFlow(true)
        val published = MutableStateFlow(4L)
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            AndroidGameList.publicationSuperseded(4L, running, published)
        }
        assertFalse(pending.isCompleted)
        published.value = 5L
        running.value = false
        assertTrue(pending.await())
        assertTrue(AndroidGameList.publicationSuperseded(4L, running, published))
        assertFalse(AndroidGameList.publicationSuperseded(5L, running, published))
        running.value = true
        assertFalse(AndroidGameList.publicationSuperseded(5L, running, published, limitMs = 10))
    }
}
