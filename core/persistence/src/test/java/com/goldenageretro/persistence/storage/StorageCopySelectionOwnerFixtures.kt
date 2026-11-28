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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertTrue

/** Failure bound for every await and join; never a success premise and never an elapsed-time assumption. */
internal const val SELECTION_BOUND_SECONDS = 10L

/** Waits up to the failure bound; a false return is a failed prerequisite, never a pass. */
internal fun CountDownLatch.awaitSelection(): Boolean = await(SELECTION_BOUND_SECONDS, TimeUnit.SECONDS)

/** A test-owned Error, so identity (not a generic type) proves it was never converted. */
internal class SelectionInjectedError : Error("selection checkpoint injected error")

/** A call that blocks until released: [entered] opens when the call arrives, [release] lets it continue. */
internal class SelectionGate {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)

    fun pass() {
        entered.countDown()
        check(release.awaitSelection()) { "gate was never released" }
    }
}

/**
 * The owner's publication checkpoint as a recorder: every call is counted with the actual selection it saw. A [gate]
 * blocks only the first call after it is set, and a [failure] is thrown only once; both are test input.
 */
internal class SelectionCheckpoint : (StorageCopySelection) -> Unit {
    val calls = AtomicInteger()
    val seen = CopyOnWriteArrayList<StorageCopySelection>()
    @Volatile var gate: SelectionGate? = null
    @Volatile var failure: Throwable? = null

    override fun invoke(selection: StorageCopySelection) {
        seen += selection
        calls.incrementAndGet()
        val blocking = gate
        gate = null
        blocking?.pass()
        val thrown = failure
        failure = null
        if (thrown != null) throw thrown
    }
}

/** One owned test thread: its outcome or throwable is kept; [join] is bounded and must be called in finally. */
internal class SelectionThread(name: String, block: () -> Any?) {
    @Volatile var outcome: Any? = null
        private set
    private val thread = Thread({ outcome = runCatching(block).fold({ it }, { it }) }, name)

    fun start() = thread.start()

    /** Whether the thread has finished within the failure bound (an unstarted thread has nothing to join). */
    fun join(): Boolean {
        thread.join(TimeUnit.SECONDS.toMillis(SELECTION_BOUND_SECONDS))
        return !thread.isAlive
    }
}

/** The selection an [Observed][StorageCopySelectionOwnerResult.Observed] result carries, or null for anything else. */
internal fun observed(result: Any?): StorageCopySelection? =
    (result as? StorageCopySelectionOwnerResult.Observed)?.selection

/** Caller-trusted snapshot builders for the owner tests; model observations only, no I/O of any kind. */
internal object SelectionSnapshots {
    private fun id(value: Long) = UUID(0, value)

    val set = ContentSetIdentity(id(1), id(2), id(3), "snes", ContentManifestDigest("b".repeat(64), 2))
    val preferred: UUID = id(11)
    val other: UUID = id(12)
    private val entry = id(21)

    private fun revision(source: UUID) = StorageSourceRevision(source, StorageSourceKind.Smb, 1, 1)

    fun state(source: UUID, availability: StorageAvailability = StorageAvailability.Available) =
        StorageSourceState(revision(source), availability, StorageNameComparison.CaseInsensitive)

    private fun path(): ScopedStoragePath {
        val admitted = ScopedStoragePath.admit(listOf("roms", "Chrono Trigger.sfc"))
        assertTrue("prerequisite: the fixture path is admitted", admitted is StoragePathAdmission.Admitted)
        return (admitted as StoragePathAdmission.Admitted).path
    }

    fun remote(
        source: UUID,
        integrity: StorageCopyIntegrity = StorageCopyIntegrity.Verified,
        identity: StorageCopyIdentity = StorageCopyIdentity.Known(set),
    ) = StorageCopyObservation(StorageCopyLocation.Remote(revision(source), path()), identity,
        StorageCopyVersion("v1"), integrity)

    fun cache(integrity: StorageCopyIntegrity = StorageCopyIntegrity.Verified) =
        StorageCopyObservation(StorageCopyLocation.Cache(entry, 1), StorageCopyIdentity.Known(set),
            StorageCopyVersion("cache-1"), integrity)

    fun snapshot(sources: List<StorageSourceState>, copies: List<StorageCopyObservation>): StorageCopySnapshot {
        val capture = StorageCopySnapshot.capture(sources, copies)
        assertTrue("prerequisite: the fixture snapshot is captured: $capture",
            capture is StorageSnapshotCapture.Captured)
        return (capture as StorageSnapshotCapture.Captured).snapshot
    }

    /** A verified cache entry plus verified copies on the preferred and the other source. */
    fun full() = snapshot(listOf(state(preferred), state(other)), listOf(cache(), remote(preferred), remote(other)))

    /** Verified copies on both sources, no cache. */
    fun remotes(preferredAvailability: StorageAvailability = StorageAvailability.Available) =
        snapshot(listOf(state(preferred, preferredAvailability), state(other)),
            listOf(remote(preferred), remote(other)))

    /** Only a copy of unknown identity: nothing matches. */
    fun unknown() =
        snapshot(listOf(state(preferred)), listOf(remote(preferred, identity = StorageCopyIdentity.Unknown)))

    /** Two copies of the set, each ineligible for a distinct reason (so the selector's own set is a LinkedHashSet). */
    fun ineligible() = snapshot(listOf(state(preferred)),
        listOf(remote(preferred, StorageCopyIntegrity.Unverified), cache(StorageCopyIntegrity.Partial)))

    /** The unchanged selector's own result for [snapshot], computed without any owner. */
    fun direct(snapshot: StorageCopySnapshot, desired: UUID? = preferred) =
        StorageCopySelector.select(snapshot, set, desired)
}
