/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.NoSuchAlgorithmException
import java.security.ProviderException
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A possible new binding. The writer alone decides whether a document needs one. */
internal class PartitionIdentityCandidate private constructor(
    val gameId: String,
    val documentId: String,
    val origin: ByteArray,
    val digest: String,
) {
    fun withIdFrom(other: PartitionIdentityCandidate): PartitionIdentityCandidate =
        PartitionIdentityCandidate(other.gameId, documentId, origin, digest)

    companion object {
        fun create(rootId: String, documentId: String): PartitionIdentityCandidate {
            val gameId = UUID.randomUUID().toString()
            val origin = "warp-v1\n$rootId\n$documentId".toByteArray(Charsets.UTF_8)
            val digest = PartitionedBrowseSqlPublisher.sha256Hex(origin)
            return PartitionIdentityCandidate(gameId, documentId, origin, digest)
        }
    }
}

/** One cold publication, with exact raw keys and one-shot consumption after the live identity lookup. */
internal class PartitionIdentityPreparation private constructor(
    private val candidates: MutableMap<Pair<String, String>, PartitionIdentityCandidate>,
) {
    // Only request extra page cache space when there are enough distinct cold rows to justify it.
    val largeInitialScan: Boolean get() = candidates.size >= LARGE_SCAN

    fun take(rootId: String, documentId: String): PartitionIdentityCandidate? =
        if (eligible(rootId, documentId)) candidates.remove(rootId to documentId) else null

    companion object {
        private const val LARGE_SCAN = 2_048
        private const val MAX_KEYS = 8_192
        private const val MAX_PAYLOAD = 4 * 1_024 * 1_024
        private fun eligible(root: String, document: String) = root.length <= 8_192 && document.length <= 8_192

        suspend fun prepare(
            keys: Sequence<Pair<String, String>>,
            isStopped: () -> Boolean,
        ): PartitionIdentityPreparation {
            val caller = currentCoroutineContext()
            val candidates = LinkedHashMap<Pair<String, String>, PartitionIdentityCandidate>()
            var remaining = MAX_PAYLOAD
            // Bound attempted work even for repeated keys or keys too large to retain.
            for (key in keys.take(MAX_KEYS)) {
                caller.ensureActive()
                if (isStopped()) break
                val (root, document) = key
                if (!eligible(root, document) || key in candidates) continue
                val candidate = try {
                    PartitionIdentityCandidate.create(root, document)
                } catch (_: NoSuchAlgorithmException) {
                    // Only a binding actually required by the writer may fail the scan.
                    break
                } catch (_: ProviderException) {
                    break
                }
                val chars = root.length + document.length + candidate.gameId.length + candidate.digest.length
                val bytes = chars * 2 + candidate.origin.size
                if (bytes > remaining) break
                remaining -= bytes
                candidates[key] = candidate
            }
            caller.ensureActive()
            if (candidates.size >= LARGE_SCAN && !isStopped()) {
                // Improve locality for writes indexed by gameId. The commit visits keys in this order
                // and checks for a live binding first. Only new, unbound IDs can be reassigned here.
                val ordered = candidates.values.sortedBy { it.gameId }
                for ((index, entry) in candidates.entries.withIndex()) {
                    caller.ensureActive()
                    // A partial permutation could contain duplicate IDs. Discard all hints on Stop.
                    if (isStopped()) return PartitionIdentityPreparation(mutableMapOf())
                    entry.setValue(entry.value.withIdFrom(ordered[index]))
                }
            }
            return PartitionIdentityPreparation(candidates)
        }
    }
}
