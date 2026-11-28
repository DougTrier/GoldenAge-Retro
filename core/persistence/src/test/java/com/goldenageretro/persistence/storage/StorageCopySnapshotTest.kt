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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bounded immutable capture and structural refusal over caller-trusted observations; no I/O is modelled. */
class StorageCopySnapshotTest {
    private fun id(value: Long) = UUID(0, value)

    private val set = ContentSetIdentity(id(1), id(2), id(3), "snes", ContentManifestDigest("a".repeat(64), 2))
    private val otherSet = set.copy(manifest = ContentManifestDigest("b".repeat(64), 2))

    private fun revision(source: Long, observation: Long = 1) =
        StorageSourceRevision(id(source), StorageSourceKind.Smb, 1, observation)

    private fun state(
        source: Long,
        names: StorageNameComparison = StorageNameComparison.CaseInsensitive,
        availability: StorageAvailability = StorageAvailability.Available,
    ) = StorageSourceState(revision(source), availability, names)

    private fun path(vararg segments: String): ScopedStoragePath {
        val result = ScopedStoragePath.admit(segments.toList())
        assertTrue("fixture path is admitted", result is StoragePathAdmission.Admitted)
        return (result as StoragePathAdmission.Admitted).path
    }

    private fun remote(
        source: Long,
        name: String,
        observation: Long = 1,
        identity: StorageCopyIdentity = StorageCopyIdentity.Known(set),
        version: String = "v1",
        integrity: StorageCopyIntegrity = StorageCopyIntegrity.Verified,
    ) = StorageCopyObservation(StorageCopyLocation.Remote(revision(source, observation), path("roms", name)),
        identity, StorageCopyVersion(version), integrity)

    private fun cache(
        entry: Long,
        generation: Long = 1,
        integrity: StorageCopyIntegrity = StorageCopyIntegrity.Verified,
    ) = StorageCopyObservation(StorageCopyLocation.Cache(id(entry), generation), StorageCopyIdentity.Known(set),
            StorageCopyVersion("c$generation"), integrity)

    private fun refused(reason: StorageSnapshotCapture.Reason) = StorageSnapshotCapture.Refused(reason)

    private fun capture(sources: List<StorageSourceState>, copies: List<StorageCopyObservation>) =
        StorageCopySnapshot.capture(sources, copies)

    private fun captured(sources: List<StorageSourceState>, copies: List<StorageCopyObservation>): StorageCopySnapshot {
        val result = capture(sources, copies)
        assertTrue("expected capture, got $result", result is StorageSnapshotCapture.Captured)
        return (result as StorageSnapshotCapture.Captured).snapshot
    }

    @Test fun boundsAdmitExactlyTheReviewedCountAndRefuseOneMore() {
        val sources = (1L..1025L).map { state(it) }
        val copies = (1L..1025L).map { cache(it) }
        assertEquals("1025 sources refuse instead of truncating", refused(StorageSnapshotCapture.Reason.TooManySources),
            capture(sources, emptyList()))
        assertEquals("1025 copies refuse instead of truncating", refused(StorageSnapshotCapture.Reason.TooManyCopies),
            capture(emptyList(), copies))
        assertEquals("the source bound is reported first", refused(StorageSnapshotCapture.Reason.TooManySources),
            capture(sources, copies))
        val snapshot = captured(sources.take(1024), copies.take(1024))
        assertEquals(1024, snapshot.sources.size)
        assertEquals(1024, snapshot.copies.size)
    }

    @Test fun capturedSnapshotIgnoresLaterCallerChanges() {
        val sources = mutableListOf(state(1))
        val copies = mutableListOf(remote(1, "Mario.sfc"))
        val snapshot = captured(sources, copies)
        sources.clear()
        copies += remote(1, "mario.SFC")
        assertEquals("sources are copied at capture", listOf(state(1)), snapshot.sources)
        assertEquals("copies are copied at capture", listOf(remote(1, "Mario.sfc")), snapshot.copies)
        val exposed = snapshot.copies as MutableList<StorageCopyObservation>
        assertThrows(UnsupportedOperationException::class.java) { exposed.add(cache(9)) }
    }

    @Test fun duplicateAndContradictorySourcesRefuse() {
        assertEquals("an identical source twice is a duplicate", refused(StorageSnapshotCapture.Reason.DuplicateSource),
            capture(listOf(state(1), state(1)), emptyList()))
        val offline = state(1, availability = StorageAvailability.Offline)
        assertEquals("one source with two states is ambiguous", refused(StorageSnapshotCapture.Reason.AmbiguousSource),
            capture(listOf(state(1), offline), emptyList()))
        val both = listOf(state(2), state(2), state(1), offline)
        assertEquals("ambiguity outranks duplication", refused(StorageSnapshotCapture.Reason.AmbiguousSource),
            capture(both, emptyList()))
        assertEquals("in either order", refused(StorageSnapshotCapture.Reason.AmbiguousSource),
            capture(both.reversed(), emptyList()))
    }

    @Test fun caseCollisionRefusesOnlyUnderACaseInsensitiveContract() {
        val variants = listOf(remote(1, "Mario.sfc"), remote(1, "mario.SFC", version = "v2"))
        assertEquals("case variants of one name collide on a case-insensitive source",
            refused(StorageSnapshotCapture.Reason.NameCollision), capture(listOf(state(1)), variants))
        assertEquals("an exact-name source keeps both", variants,
            captured(listOf(state(1, StorageNameComparison.Exact)), variants).copies)
        assertEquals("the folding over-approximation refuses sharp s against SS",
            refused(StorageSnapshotCapture.Reason.NameCollision),
            capture(listOf(state(1)), listOf(remote(1, "Straße.sfc"), remote(1, "STRASSE.sfc"))))
        assertEquals("the same name on two sources is not a collision", 2,
            captured(listOf(state(1), state(2)), listOf(remote(1, "Mario.sfc"), remote(2, "mario.SFC"))).copies.size)
    }

    @Test fun identicalObservationTwiceIsADuplicate() {
        assertEquals("the same observation twice is a duplicate",
            refused(StorageSnapshotCapture.Reason.DuplicateObservation),
            capture(listOf(state(1)), listOf(remote(1, "Mario.sfc"), remote(1, "Mario.sfc"))))
    }

    @Test fun contradictoryObservationsOfOnePathRefuseAsAmbiguous() {
        val first = remote(1, "Mario.sfc")
        listOf(
            remote(1, "Mario.sfc", identity = StorageCopyIdentity.Known(otherSet)),
            remote(1, "Mario.sfc", identity = StorageCopyIdentity.Unknown),
            remote(1, "Mario.sfc", version = "v9"),
            remote(1, "Mario.sfc", integrity = StorageCopyIntegrity.Partial),
        ).forEach { other ->
            assertEquals("contradictory observations of one path refuse as ambiguous",
                refused(StorageSnapshotCapture.Reason.AmbiguousObservation),
                capture(listOf(state(1)), listOf(first, other)))
            assertEquals("whichever arrives last", refused(StorageSnapshotCapture.Reason.AmbiguousObservation),
                capture(listOf(state(1)), listOf(other, first)))
        }
    }

    @Test fun differentObservationRevisionsAreNotContradictory() {
        val copies = listOf(
            remote(1, "Mario.sfc", observation = 1),
            remote(1, "Mario.sfc", observation = 2, version = "v2"),
        )
        assertEquals("the current fence decides later, not capture", copies, captured(listOf(state(1)), copies).copies)
    }

    @Test fun cacheEntriesAreUniquePerEntry() {
        assertEquals("one cache entry twice is a duplicate",
            refused(StorageSnapshotCapture.Reason.DuplicateObservation),
            capture(emptyList(), listOf(cache(9), cache(9))))
        assertEquals("one cache entry with two generations is ambiguous",
            refused(StorageSnapshotCapture.Reason.AmbiguousObservation),
            capture(emptyList(), listOf(cache(9, 1), cache(9, 2))))
        assertEquals("distinct entries are kept", 2, captured(emptyList(), listOf(cache(9), cache(8))).copies.size)
    }

    @Test fun unqualifiedOrUnknownSourcesStillRefuseExactDuplicates() {
        val unqualified = state(1, StorageNameComparison.Unqualified)
        assertEquals("unqualified source duplicate", refused(StorageSnapshotCapture.Reason.DuplicateObservation),
            capture(listOf(unqualified), listOf(remote(1, "Mario.sfc"), remote(1, "Mario.sfc"))))
        assertEquals("unknown source ambiguity", refused(StorageSnapshotCapture.Reason.AmbiguousObservation),
            capture(emptyList(), listOf(remote(7, "Mario.sfc"), remote(7, "Mario.sfc", version = "v2"))))
        assertEquals("case variants on an unqualified source are captured for refusal at selection", 2,
            captured(listOf(unqualified), listOf(remote(1, "Mario.sfc"), remote(1, "mario.SFC"))).copies.size)
    }

    @Test fun collisionOutranksAmbiguityInEitherOrder() {
        val copies = listOf(remote(1, "Mario.sfc"), remote(1, "Mario.sfc", version = "v2"), remote(1, "MARIO.sfc"))
        assertEquals("collision first", refused(StorageSnapshotCapture.Reason.NameCollision),
            capture(listOf(state(1)), copies))
        assertEquals("collision first, reversed", refused(StorageSnapshotCapture.Reason.NameCollision),
            capture(listOf(state(1)), copies.reversed()))
    }
}
