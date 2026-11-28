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

private const val MAX_VERSION_TOKEN = 256
private val MANIFEST_SHA256 = Regex("[0-9a-f]{64}")
private val PLATFORM_KEY = Regex("[a-z0-9][a-z0-9-]{0,63}")

/** Protocol of one configured source. A later adapter adds its own kind with its own protocol qualification. */
enum class StorageSourceKind { Smb }

/** Current reachability observation. [Unknown] is neither offline nor available, and never eligible (INV-02). */
enum class StorageAvailability { Available, Offline, Unknown }

/**
 * Stable identity of one configured share/root and the fences an observation was made under. The configuration
 * revision changes only through the durable source writer; the observation revision is independent and advances
 * with each observation of that configuration. Neither is a time, and neither orders copies by "latest".
 */
data class StorageSourceRevision(
    val sourceId: UUID,
    val kind: StorageSourceKind,
    val configurationRevision: Long,
    val observationRevision: Long,
) {
    init { require(configurationRevision > 0 && observationRevision > 0) }
}

/** The current fence and name contract of one source as its owner supplies it; selection never changes it. */
data class StorageSourceState(
    val revision: StorageSourceRevision,
    val availability: StorageAvailability,
    val names: StorageNameComparison,
)

/**
 * The caller's already-qualified canonical whole-set SHA256 manifest identity. This model never hashes or reads
 * content, so it proves nothing about bytes on a NAS or in the cache.
 */
data class ContentManifestDigest(val sha256: String, val memberCount: Int) {
    init {
        require(sha256.matches(MANIFEST_SHA256))
        require(memberCount > 0)
    }
}

/**
 * Exact complete-content-set identity: canonical game plus qualified release, edition and platform evidence and the
 * whole-set manifest. There is deliberately no title, size, time or single-member field (INV-03/05/27).
 */
data class ContentSetIdentity(
    val gameId: UUID,
    val releaseId: UUID,
    val editionId: UUID,
    val platformKey: String,
    val manifest: ContentManifestDigest,
) {
    init { require(platformKey.matches(PLATFORM_KEY)) }
}

/** What a copy is known to be. [Unknown] never establishes a matching alternate copy. */
sealed interface StorageCopyIdentity {
    /** The caller has qualified this copy as exactly [set]. */
    data class Known(val set: ContentSetIdentity) : StorageCopyIdentity

    /** No qualified evidence; a name, size or time never promotes it to [Known]. */
    data object Unknown : StorageCopyIdentity
}

/** Opaque source version for later change detection; returned as observed, never compared and never identity. */
@JvmInline
value class StorageCopyVersion(val token: String) {
    init { require(token.length in 1..MAX_VERSION_TOKEN && token.none { it.isISOControl() }) }
}

/** Only [Verified] means a complete set whose manifest identity the caller has qualified. */
enum class StorageCopyIntegrity { Verified, Unverified, Partial, Corrupt }

/** Where one complete copy is observed. Local original emulator routes are outside this remote-copy model. */
sealed interface StorageCopyLocation {
    /** A launcher-owned cache entry; existence and content must still be revalidated before any launch. */
    data class Cache(val entryId: UUID, val generation: Long) : StorageCopyLocation {
        init { require(generation > 0) }
    }

    /** A copy below one configured source root, observed under [source]'s fences. */
    data class Remote(val source: StorageSourceRevision, val path: ScopedStoragePath) : StorageCopyLocation
}

/** One caller-trusted observation; no field is derived here from I/O, a clock or a label. */
data class StorageCopyObservation(
    val location: StorageCopyLocation,
    val identity: StorageCopyIdentity,
    val version: StorageCopyVersion,
    val integrity: StorageCopyIntegrity,
)
