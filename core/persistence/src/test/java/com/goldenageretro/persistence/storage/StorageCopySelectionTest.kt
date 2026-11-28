/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exact-copy ranking over caller-trusted observations. Model evidence only: no cache presence, hash, network,
 * referral, SMB transfer or emulator launch is exercised or implied.
 */
class StorageCopySelectionTest {
    private fun id(value: Long) = UUID(0, value)

    private val set = ContentSetIdentity(id(1), id(2), id(3), "snes", ContentManifestDigest("a".repeat(64), 2))
    private val preferred = id(11)

    private fun revision(source: UUID, configuration: Long = 1, observation: Long = 1) =
        StorageSourceRevision(source, StorageSourceKind.Smb, configuration, observation)

    private fun state(
        source: UUID,
        availability: StorageAvailability = StorageAvailability.Available,
        names: StorageNameComparison = StorageNameComparison.CaseInsensitive,
        configuration: Long = 1,
        observation: Long = 1,
    ) = StorageSourceState(revision(source, configuration, observation), availability, names)

    private fun path(vararg segments: String): ScopedStoragePath {
        val result = ScopedStoragePath.admit(segments.toList())
        assertTrue("fixture path is admitted", result is StoragePathAdmission.Admitted)
        return (result as StoragePathAdmission.Admitted).path
    }

    private fun remote(
        source: UUID,
        name: String = "Chrono Trigger.sfc",
        identity: ContentSetIdentity? = set,
        version: String = "v1",
        integrity: StorageCopyIntegrity = StorageCopyIntegrity.Verified,
        configuration: Long = 1,
        observation: Long = 1,
    ) = StorageCopyObservation(
        StorageCopyLocation.Remote(revision(source, configuration, observation), path("roms", name)),
        identity?.let { StorageCopyIdentity.Known(it) } ?: StorageCopyIdentity.Unknown,
        StorageCopyVersion(version), integrity,
    )

    private fun cache(
        entry: Long,
        integrity: StorageCopyIntegrity = StorageCopyIntegrity.Verified,
        generation: Long = 1,
    ) = StorageCopyObservation(StorageCopyLocation.Cache(id(entry), generation), StorageCopyIdentity.Known(set),
            StorageCopyVersion("cache-$generation"), integrity)

    private fun select(
        sources: List<StorageSourceState>,
        copies: List<StorageCopyObservation>,
        desired: UUID? = preferred,
        requested: ContentSetIdentity = set,
    ): StorageCopySelection {
        val capture = StorageCopySnapshot.capture(sources, copies)
        assertTrue("fixture snapshot is captured: $capture", capture is StorageSnapshotCapture.Captured)
        return StorageCopySelector.select((capture as StorageSnapshotCapture.Captured).snapshot, requested, desired)
    }

    private fun selected(copy: StorageCopyObservation, route: StorageCopyRoute, desired: UUID? = preferred) =
        StorageCopySelection.Selected(copy, route, desired)

    private fun ineligible(vararg reasons: StorageCopyIneligibility) =
        StorageCopySelection.NoEligibleCopy(reasons.toSet(), preferred)

    private val alternate = id(12)
    private val third = id(13)
    private val online = listOf(state(preferred), state(alternate), state(third))

    @Test fun verifiedCacheThenPreferredThenAlternate() {
        val cached = cache(9)
        val atPreferred = remote(preferred)
        val atAlternate = remote(alternate)
        assertEquals("verified cache precedes the preferred source", selected(cached, StorageCopyRoute.Cache),
            select(online, listOf(atAlternate, atPreferred, cached)))
        assertEquals("the preferred source precedes an alternate", selected(atPreferred, StorageCopyRoute.Preferred),
            select(online, listOf(atAlternate, atPreferred)))
        assertEquals("an alternate serves alone", selected(atAlternate, StorageCopyRoute.Alternate),
            select(online, listOf(atAlternate)))
    }

    @Test fun offlinePreferredUsesAlternateAndKeepsTheDesiredSource() {
        val sources = listOf(state(preferred, StorageAvailability.Offline), state(alternate))
        val atAlternate = remote(alternate)
        assertEquals("the desired source is retained while an alternate serves",
            selected(atAlternate, StorageCopyRoute.Alternate, preferred),
            select(sources, listOf(remote(preferred), atAlternate)))
        val result = select(sources, listOf(remote(preferred), atAlternate)) as StorageCopySelection.Selected
        assertEquals("the exact path is returned", listOf("roms", "Chrono Trigger.sfc"),
            (result.copy.location as StorageCopyLocation.Remote).path.segments)
        assertEquals("the exact version is returned", StorageCopyVersion("v1"), result.copy.version)
    }

    @Test fun bothRemoteSourcesOfflineStillUseAVerifiedCache() {
        val sources = listOf(
            state(preferred, StorageAvailability.Offline),
            state(alternate, StorageAvailability.Offline),
        )
        assertEquals("cache serves while every source is offline", selected(cache(9), StorageCopyRoute.Cache),
            select(sources, listOf(remote(preferred), remote(alternate), cache(9))))
    }

    @Test fun noMatchForAnotherGameOrUnknownIdentity() {
        val otherGame = set.copy(gameId = id(99))
        assertEquals("another game's copy and an unknown identity never match",
            StorageCopySelection.NoMatchingCopy(preferred),
            select(online, listOf(remote(preferred, identity = otherGame), remote(alternate, identity = null))))
        assertEquals("an empty snapshot has no match", StorageCopySelection.NoMatchingCopy(preferred),
            select(emptyList(), emptyList()))
    }

    @Test fun anotherEditionOrSetWithTheSameNameIsNeverSubstituted() {
        val variants = listOf(
            set.copy(editionId = id(30)),
            set.copy(releaseId = id(31)),
            set.copy(platformKey = "sfc"),
            set.copy(manifest = ContentManifestDigest("b".repeat(64), 2)),
            set.copy(manifest = ContentManifestDigest("a".repeat(64), 3)),
        )
        variants.forEach { variant ->
            val exact = remote(alternate)
            assertEquals("the preferred source's different set is skipped for the exact set",
                selected(exact, StorageCopyRoute.Alternate),
                select(online, listOf(remote(preferred, identity = variant), exact)))
            assertEquals("a different set alone is no match", StorageCopySelection.NoMatchingCopy(preferred),
                select(online, listOf(remote(preferred, identity = variant))))
        }
    }

    @Test fun staleConfigurationAndObservationFencesAreIneligible() {
        val current = listOf(state(preferred, configuration = 2, observation = 3))
        assertEquals("an older configuration is stale", ineligible(StorageCopyIneligibility.StaleConfiguration),
            select(current, listOf(remote(preferred, configuration = 1, observation = 3))))
        assertEquals("an older observation of the current configuration is stale",
            ineligible(StorageCopyIneligibility.StaleObservation),
            select(current, listOf(remote(preferred, configuration = 2, observation = 2))))
        assertEquals("a newer observation than the current fence is not picked as latest",
            ineligible(StorageCopyIneligibility.StaleObservation),
            select(current, listOf(remote(preferred, configuration = 2, observation = 2),
                remote(preferred, version = "v2", configuration = 2, observation = 4))))
        val fresh = remote(alternate)
        assertEquals("a stale preferred copy yields to a current alternate",
            selected(fresh, StorageCopyRoute.Alternate),
            select(current + state(alternate), listOf(remote(preferred, configuration = 2, observation = 2), fresh)))
    }

    @Test fun partialUnverifiedOrCorruptCacheFallsThroughToRemote() {
        val atPreferred = remote(preferred)
        assertEquals("a partial cache is never selected", selected(atPreferred, StorageCopyRoute.Preferred),
            select(online, listOf(cache(9, StorageCopyIntegrity.Partial), atPreferred)))
        assertEquals("an unverified cache is never selected", selected(atPreferred, StorageCopyRoute.Preferred),
            select(online, listOf(cache(9, StorageCopyIntegrity.Unverified), atPreferred)))
        assertEquals("a corrupt cache is never selected", selected(atPreferred, StorageCopyRoute.Preferred),
            select(online, listOf(cache(9, StorageCopyIntegrity.Corrupt), atPreferred)))
        assertEquals("a corrupt remote copy is never selected either", ineligible(StorageCopyIneligibility.Corrupt),
            select(online, listOf(remote(preferred, integrity = StorageCopyIntegrity.Corrupt))))
    }

    @Test fun unknownAvailabilityIsNotOffline() {
        assertEquals("unknown availability stays unknown", ineligible(StorageCopyIneligibility.UnknownAvailability),
            select(listOf(state(preferred, StorageAvailability.Unknown)), listOf(remote(preferred))))
    }

    @Test fun copyFromAnUnconfiguredSourceIsUnknown() {
        assertEquals("a source absent from the snapshot is unknown", ineligible(StorageCopyIneligibility.UnknownSource),
            select(listOf(state(alternate)), listOf(remote(id(77)))))
    }

    @Test fun unqualifiedNameContractIsIneligible() {
        assertEquals("an unqualified name contract admits no copy",
            ineligible(StorageCopyIneligibility.UnqualifiedNames),
            select(listOf(state(preferred, names = StorageNameComparison.Unqualified)), listOf(remote(preferred))))
    }

    @Test fun choiceIsIndependentOfInputOrderAndVersionText() {
        val copies = listOf(
            remote(third, "b.sfc", version = "zzz"),
            remote(alternate, "b.sfc", version = "v1"),
            remote(alternate, "a.sfc", version = "v0"),
            remote(third, "a.sfc", version = "zzzz"),
        )
        val expected = selected(copies[2], StorageCopyRoute.Alternate)
        permutations(copies).forEach { order ->
            assertEquals("the same copy wins in every order", expected, select(online, order))
        }
    }

    @Test fun alternateSourcesOrderByUuidTextThenUnsignedPath() {
        val low = UUID(1, 0)
        val high = UUID(-1, 0)
        val sources = listOf(state(low), state(high))
        val atLow = remote(low, "zzz.sfc")
        assertEquals("alternate sources order by UUID text, not path",
            selected(atLow, StorageCopyRoute.Alternate, null),
            select(sources, listOf(remote(high, "aaa.sfc"), atLow), desired = null))
        val plain = remote(low, "z.sfc")
        assertEquals("paths within one source order by unsigned bytes",
            selected(plain, StorageCopyRoute.Alternate, null),
            select(sources, listOf(remote(low, "é.sfc"), plain), desired = null))
    }

    @Test fun noEligibleCopyReportsEveryDistinctReason() {
        val sources = listOf(state(preferred, StorageAvailability.Offline), state(alternate, observation = 2))
        assertEquals("every reason is reported once",
            ineligible(StorageCopyIneligibility.Corrupt, StorageCopyIneligibility.Offline,
                StorageCopyIneligibility.StaleObservation),
            select(sources, listOf(cache(9, StorageCopyIntegrity.Corrupt), remote(preferred), remote(alternate),
                remote(alternate, "other.sfc"))))
    }

    @Test fun desiredSourceAbsentFromTheSnapshotIsStillEchoed() {
        val absent = id(42)
        val atAlternate = remote(alternate)
        assertEquals("an absent desired source is retained", selected(atAlternate, StorageCopyRoute.Alternate, absent),
            select(online, listOf(atAlternate), desired = absent))
        assertEquals("a refusal retains it too", StorageCopySelection.NoMatchingCopy(absent),
            select(online, emptyList(), desired = absent))
    }

    @Test fun withoutADesiredSourceEveryRemoteCopyIsAnAlternate() {
        val atPreferred = remote(preferred)
        assertEquals("no preferred tier without a desired source",
            selected(atPreferred, StorageCopyRoute.Alternate, null),
            select(online, listOf(remote(alternate), atPreferred), desired = null))
    }

    @Test fun selectionIsPureAndRepeatable() {
        val capture = StorageCopySnapshot.capture(online, listOf(remote(alternate), cache(9)))
        val snapshot = (capture as StorageSnapshotCapture.Captured).snapshot
        val first = StorageCopySelector.select(snapshot, set, preferred)
        assertEquals("the same snapshot selects the same copy", first,
            StorageCopySelector.select(snapshot, set, preferred))
        assertEquals("the snapshot is unchanged", listOf(remote(alternate), cache(9)), snapshot.copies)
    }

    private fun <T> permutations(items: List<T>): List<List<T>> = if (items.size <= 1) listOf(items) else {
        items.indices.flatMap { index ->
            permutations(items.take(index) + items.drop(index + 1)).map { listOf(items[index]) + it }
        }
    }
}
