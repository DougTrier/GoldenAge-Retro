/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** One file discovered inside a single platform partition during a parallel SAF walk. */
internal data class PartitionObservedFile(
    val documentId: String,
    val parentDocumentId: String?,
    val displayName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val flags: Long,
    /** Ancestor folder display names from nearest parent outward (capped for [PlatformRecognition]). */
    val ancestors: List<String>,
)

/** One directory discovered inside a platform partition (kept for scan_observation provenance). */
internal data class PartitionObservedDir(
    val documentId: String,
    val parentDocumentId: String?,
    val displayName: String,
    val lastModifiedMillis: Long,
    val flags: Long,
)

/** Full walk result for one new or changed platform partition. */
internal data class WalkedPartition(
    val rootId: String,
    val partitionKey: String,
    val folderDocumentId: String,
    val folderDisplayName: String,
    val detectedPlatformId: String?,
    val folderMtimeMillis: Long,
    val files: List<PartitionObservedFile>,
    val directories: List<PartitionObservedDir>,
    val fingerprint: String,
    val descriptorCount: Long,
)

/** Descriptor for one registered library root eligible for partitioned walking. */
internal data class PartitionRootSpec(
    val rootId: String,
    val grantUri: Uri,
    val androidProfile: String,
    val providerAuthority: String,
    val treeDocumentId: String,
    val rootDisplayName: String?,
    val availabilityRevision: Long,
)

/** Outcome of walking one library root across all (or targeted) platform partitions. */
internal sealed interface PartitionRootWalkOutcome {
    data class Complete(
        val root: PartitionRootSpec,
        val dirtyPartitions: List<WalkedPartition>,
        val unchangedPartitionKeys: Set<String>,
        val removedPartitionKeys: Set<String>,
        val childQueries: Int,
        val targeted: Boolean,
    ) : PartitionRootWalkOutcome

    data class AccessUnavailable(val root: PartitionRootSpec) : PartitionRootWalkOutcome
    data class ProviderUnavailable(val root: PartitionRootSpec) : PartitionRootWalkOutcome
    data class EntryUnavailable(val root: PartitionRootSpec, val entryLabel: String) : PartitionRootWalkOutcome
    data object Stopped : PartitionRootWalkOutcome
}

/**
 * Parallel per-platform SAF folder walker (Project Warp Speed).
 *
 * Each top-level folder inside a registered library root is treated as an independent partition
 * (plus [ROOT_PARTITION_KEY] for loose files directly under the root). Partitions are walked
 * concurrently with bounded worker permits so Android's document provider stays responsive while
 * saturating flash I/O. Unchanged partitions are detected by deterministic metadata fingerprint
 * and skipped before classification or SQLite writes.
 */
internal class PartitionedFolderWalker(
    private val grants: PersistedSafGrants,
    private val reader: SafChildReader,
    private val parallelWorkers: Int = DEFAULT_PARALLEL_WORKERS,
) {
    companion object {
        const val ROOT_PARTITION_KEY = "__root__"
        const val DEFAULT_PARALLEL_WORKERS = 8
        const val MAX_SUBTREE_DEPTH = 32
        const val MAX_DIRECTORIES_PER_PARTITION = 16_384
        const val PARTITION_ENGINE_RULES_VERSION =
            1_000L + PlatformRecognition.FOLDER_RULES_VERSION.toLong()

        /** Deterministic SHA-256 over a partition's sorted file and folder metadata. */
        internal fun computeFingerprint(
            folderDisplayName: String,
            files: List<PartitionObservedFile>,
            directories: List<PartitionObservedDir>,
        ): String {
            val md = MessageDigest.getInstance("SHA-256")
            fun feed(s: String) {
                val b = s.toByteArray(Charsets.UTF_8)
                md.update(b)
                md.update(0)
            }
            feed("v1")
            feed(folderDisplayName)
            for (d in directories.sortedBy { it.documentId }) {
                feed("D")
                feed(d.documentId)
                feed(d.displayName)
                feed(d.parentDocumentId ?: "")
            }
            for (f in files.sortedBy { it.documentId }) {
                feed("F")
                feed(f.documentId)
                feed(f.displayName)
                feed(f.sizeBytes.toString())
                feed(f.lastModifiedMillis.toString())
                feed(f.parentDocumentId ?: "")
            }
            return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
    }

    /**
     * Walks [root] over SAF.
     *
     * When [targetPartitionKeys] is non-null (single-platform rescan), ONLY those partitions are
     * walked and all other partitions in [existingPartitions] remain untouched without querying them.
     * When [fastMtimeSkip] is true and a partition's top-level directory `lastModifiedMillis` matches
     * its persisted `folderMtimeMillis` (> 0) with matching rules version, the subtree walk is skipped
     * entirely. Standard global scans default to `fastMtimeSkip = false` so nested subfolder changes
     * are always detected while still running in sub-second parallel time.
     */
    suspend fun walkRoot(
        root: PartitionRootSpec,
        existingPartitions: Map<String, ScanPlatformPartitionRow>,
        fresh: Boolean,
        targetPartitionKeys: Set<String>? = null,
        fastMtimeSkip: Boolean = false,
        isStopped: () -> Boolean = { false },
    ): PartitionRootWalkOutcome {
        if (isStopped()) return PartitionRootWalkOutcome.Stopped
        if (!grants.hasPersistedRead(root.grantUri)) {
            return PartitionRootWalkOutcome.AccessUnavailable(root)
        }

        val signal = CancellationSignal()
        val queries = AtomicInteger(0)
        val rootAncestors = listOfNotNull(root.rootDisplayName?.takeIf { it.isNotBlank() })

        return try {
            coroutineScope {
                if (targetPartitionKeys != null) {
                    walkTargetedPartitions(
                        root = root,
                        existingPartitions = existingPartitions,
                        targetPartitionKeys = targetPartitionKeys,
                        rootAncestors = rootAncestors,
                        signal = signal,
                        queries = queries,
                        isStopped = isStopped,
                    )
                } else {
                    walkAllPartitions(
                        root = root,
                        existingPartitions = existingPartitions,
                        fresh = fresh,
                        fastMtimeSkip = fastMtimeSkip,
                        rootAncestors = rootAncestors,
                        signal = signal,
                        queries = queries,
                        isStopped = isStopped,
                    )
                }
            }
        } catch (entry: OwnedEntryFailure) {
            PartitionRootWalkOutcome.EntryUnavailable(root, entry.entryLabel)
        } catch (_: SecurityException) {
            PartitionRootWalkOutcome.AccessUnavailable(root)
        } catch (cancelled: CancellationException) {
            signal.cancel()
            if (isStopped()) PartitionRootWalkOutcome.Stopped else throw cancelled
        } catch (_: Exception) {
            if (isStopped()) PartitionRootWalkOutcome.Stopped
            else PartitionRootWalkOutcome.ProviderUnavailable(root)
        }
    }

    private suspend fun walkAllPartitions(
        root: PartitionRootSpec,
        existingPartitions: Map<String, ScanPlatformPartitionRow>,
        fresh: Boolean,
        fastMtimeSkip: Boolean,
        rootAncestors: List<String>,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): PartitionRootWalkOutcome = coroutineScope {
        val topDirs = mutableListOf<ScanObservation>()
        val rootFiles = mutableListOf<PartitionObservedFile>()

        queries.incrementAndGet()
        val topResult = reader.read(root.grantUri, root.treeDocumentId, signal) { batch ->
            for (obs in batch) {
                if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                val name = obs.displayName ?: continue
                if (obs.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    topDirs += obs
                } else {
                    rootFiles += PartitionObservedFile(
                        documentId = obs.documentId,
                        parentDocumentId = obs.parentDocumentId,
                        displayName = name,
                        mimeType = obs.mimeType,
                        sizeBytes = obs.sizeBytes ?: 0L,
                        lastModifiedMillis = obs.lastModifiedMillis ?: 0L,
                        flags = obs.flags ?: 0L,
                        ancestors = rootAncestors,
                    )
                }
            }
        }
        if (topResult != SafChildReadResult.Complete) {
            return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
        }

        val activeKeys = LinkedHashSet<String>()
        if (rootFiles.isNotEmpty()) activeKeys += ROOT_PARTITION_KEY
        for (dir in topDirs) activeKeys += dir.documentId

        val removedKeys = existingPartitions.keys - activeKeys
        val dirty = mutableListOf<WalkedPartition>()
        val unchanged = LinkedHashSet<String>()

        // Handle loose files directly in the root folder (__root__ partition)
        if (rootFiles.isNotEmpty()) {
            val rootFp = computeFingerprint("", rootFiles, emptyList())
            val prior = existingPartitions[ROOT_PARTITION_KEY]
            if (!fresh && prior != null && prior.status == "ready" &&
                prior.fingerprint == rootFp && prior.rulesVersion == PARTITION_ENGINE_RULES_VERSION
            ) {
                unchanged += ROOT_PARTITION_KEY
            } else {
                val descriptors = rootFiles.count {
                    DescriptorEligibility.grammarForDisplayName(it.displayName) != null
                }.toLong()
                dirty += WalkedPartition(
                    rootId = root.rootId,
                    partitionKey = ROOT_PARTITION_KEY,
                    folderDocumentId = root.treeDocumentId,
                    folderDisplayName = "",
                    detectedPlatformId = root.rootDisplayName?.let(PlatformRecognition::folderPlatform),
                    folderMtimeMillis = 0L,
                    files = rootFiles,
                    directories = emptyList(),
                    fingerprint = rootFp,
                    descriptorCount = descriptors,
                )
            }
        }

        // Walk every top-level platform folder concurrently with bounded SAF permits
        val permits = Semaphore(parallelWorkers.coerceAtLeast(1))
        val folderOutcomes = topDirs.map { dirObs ->
            async(Dispatchers.IO) {
                permits.withPermit {
                    coroutineContext.ensureActive()
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    val partitionKey = dirObs.documentId
                    val folderName = dirObs.displayName ?: partitionKey
                    val folderMtime = dirObs.lastModifiedMillis ?: 0L
                    val prior = existingPartitions[partitionKey]

                    if (!fresh && fastMtimeSkip && prior != null && prior.status == "ready" &&
                        prior.folderMtimeMillis == folderMtime && folderMtime > 0L &&
                        prior.folderDisplayName == folderName &&
                        prior.rulesVersion == PARTITION_ENGINE_RULES_VERSION
                    ) {
                        return@withPermit FolderOutcome.Unchanged(partitionKey)
                    }

                    val subtree = walkPartitionSubtree(
                        root = root,
                        partitionKey = partitionKey,
                        folderDocId = dirObs.documentId,
                        folderName = folderName,
                        folderMtime = folderMtime,
                        folderParentDocId = dirObs.parentDocumentId,
                        folderFlags = dirObs.flags ?: 0L,
                        rootAncestors = rootAncestors,
                        signal = signal,
                        queries = queries,
                        isStopped = isStopped,
                    ) ?: return@withPermit FolderOutcome.ProviderUnavailable

                    if (!fresh && prior != null && prior.status == "ready" &&
                        prior.fingerprint == subtree.fingerprint &&
                        prior.folderDisplayName == subtree.folderDisplayName &&
                        prior.rulesVersion == PARTITION_ENGINE_RULES_VERSION
                    ) {
                        FolderOutcome.Unchanged(partitionKey)
                    } else {
                        FolderOutcome.Dirty(subtree)
                    }
                }
            }
        }.awaitAll()

        for (outcome in folderOutcomes) {
            when (outcome) {
                is FolderOutcome.Dirty -> dirty += outcome.partition
                is FolderOutcome.Unchanged -> unchanged += outcome.partitionKey
                is FolderOutcome.Removed -> removedKeys + outcome.partitionKey
                FolderOutcome.ProviderUnavailable ->
                    return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
            }
        }

        PartitionRootWalkOutcome.Complete(
            root = root,
            dirtyPartitions = dirty,
            unchangedPartitionKeys = unchanged,
            removedPartitionKeys = removedKeys,
            childQueries = queries.get(),
            targeted = false,
        )
    }

    private suspend fun walkTargetedPartitions(
        root: PartitionRootSpec,
        existingPartitions: Map<String, ScanPlatformPartitionRow>,
        targetPartitionKeys: Set<String>,
        rootAncestors: List<String>,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): PartitionRootWalkOutcome = coroutineScope {
        val dirty = mutableListOf<WalkedPartition>()
        val unchanged = LinkedHashSet<String>()
        val removed = LinkedHashSet<String>()

        // All non-targeted existing partitions remain completely untouched (0 SAF calls!)
        for (key in existingPartitions.keys) {
            if (key !in targetPartitionKeys) unchanged += key
        }

        // If __root__ is targeted, list only root's direct non-directory children
        if (ROOT_PARTITION_KEY in targetPartitionKeys) {
            val rootFiles = mutableListOf<PartitionObservedFile>()
            queries.incrementAndGet()
            val topResult = reader.read(root.grantUri, root.treeDocumentId, signal) { batch ->
                for (obs in batch) {
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    val name = obs.displayName ?: continue
                    if (obs.mimeType != DocumentsContract.Document.MIME_TYPE_DIR) {
                        rootFiles += PartitionObservedFile(
                            documentId = obs.documentId,
                            parentDocumentId = obs.parentDocumentId,
                            displayName = name,
                            mimeType = obs.mimeType,
                            sizeBytes = obs.sizeBytes ?: 0L,
                            lastModifiedMillis = obs.lastModifiedMillis ?: 0L,
                            flags = obs.flags ?: 0L,
                            ancestors = rootAncestors,
                        )
                    }
                }
            }
            if (topResult != SafChildReadResult.Complete) {
                return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
            }
            if (rootFiles.isEmpty()) {
                if (ROOT_PARTITION_KEY in existingPartitions) removed += ROOT_PARTITION_KEY
            } else {
                val fp = computeFingerprint("", rootFiles, emptyList())
                val prior = existingPartitions[ROOT_PARTITION_KEY]
                if (prior != null && prior.status == "ready" &&
                    prior.fingerprint == fp && prior.rulesVersion == PARTITION_ENGINE_RULES_VERSION
                ) {
                    unchanged += ROOT_PARTITION_KEY
                } else {
                    val descriptors = rootFiles.count {
                    DescriptorEligibility.grammarForDisplayName(it.displayName) != null
                }.toLong()
                    dirty += WalkedPartition(
                        rootId = root.rootId,
                        partitionKey = ROOT_PARTITION_KEY,
                        folderDocumentId = root.treeDocumentId,
                        folderDisplayName = "",
                        detectedPlatformId = root.rootDisplayName?.let(PlatformRecognition::folderPlatform),
                        folderMtimeMillis = 0L,
                        files = rootFiles,
                        directories = emptyList(),
                        fingerprint = fp,
                        descriptorCount = descriptors,
                    )
                }
            }
        }

        val folderTargets = targetPartitionKeys.filter { it != ROOT_PARTITION_KEY }
        val permits = Semaphore(parallelWorkers.coerceAtLeast(1))
        val results = folderTargets.mapNotNull { key ->
            val prior = existingPartitions[key] ?: return@mapNotNull null
            async(Dispatchers.IO) {
                permits.withPermit {
                    coroutineContext.ensureActive()
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    val subtree = walkPartitionSubtree(
                        root = root,
                        partitionKey = key,
                        folderDocId = prior.folderDocumentId,
                        folderName = prior.folderDisplayName,
                        folderMtime = prior.folderMtimeMillis,
                        folderParentDocId = root.treeDocumentId,
                        folderFlags = 0L,
                        rootAncestors = rootAncestors,
                        signal = signal,
                        queries = queries,
                        isStopped = isStopped,
                    )
                    if (subtree == null) {
                        FolderOutcome.Removed(key)
                    } else if (prior.status == "ready" && prior.fingerprint == subtree.fingerprint &&
                        prior.rulesVersion == PARTITION_ENGINE_RULES_VERSION
                    ) {
                        FolderOutcome.Unchanged(key)
                    } else {
                        FolderOutcome.Dirty(subtree)
                    }
                }
            }
        }.awaitAll()

        for (outcome in results) {
            when (outcome) {
                is FolderOutcome.Dirty -> dirty += outcome.partition
                is FolderOutcome.Unchanged -> unchanged += outcome.partitionKey
                is FolderOutcome.Removed -> removed += outcome.partitionKey
                FolderOutcome.ProviderUnavailable ->
                    return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
            }
        }

        PartitionRootWalkOutcome.Complete(
            root = root,
            dirtyPartitions = dirty,
            unchangedPartitionKeys = unchanged,
            removedPartitionKeys = removed,
            childQueries = queries.get(),
            targeted = true,
        )
    }

    private suspend fun walkPartitionSubtree(
        root: PartitionRootSpec,
        partitionKey: String,
        folderDocId: String,
        folderName: String,
        folderMtime: Long,
        folderParentDocId: String?,
        folderFlags: Long,
        rootAncestors: List<String>,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): WalkedPartition? {
        val files = mutableListOf<PartitionObservedFile>()
        val directories = mutableListOf<PartitionObservedDir>()
        directories += PartitionObservedDir(
            documentId = folderDocId,
            parentDocumentId = folderParentDocId ?: root.treeDocumentId,
            displayName = folderName,
            lastModifiedMillis = folderMtime,
            flags = folderFlags,
        )

        val visitedDirs = HashSet<String>().apply { add(folderDocId) }
        val stack = ArrayDeque<Triple<String, List<String>, Int>>()
        val baseAncestors = (listOf(folderName) + rootAncestors).take(PlatformRecognition.MAX_ANCESTOR_DEPTH)
        stack.addLast(Triple(folderDocId, baseAncestors, 0))

        while (stack.isNotEmpty()) {
            if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
            val (parentId, ancestors, depth) = stack.removeLast()
            queries.incrementAndGet()
            val status = reader.read(root.grantUri, parentId, signal) { batch ->
                for (obs in batch) {
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    val name = obs.displayName ?: continue
                    if (obs.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < MAX_SUBTREE_DEPTH &&
                            visitedDirs.size < MAX_DIRECTORIES_PER_PARTITION &&
                            visitedDirs.add(obs.documentId)
                        ) {
                            directories += PartitionObservedDir(
                                documentId = obs.documentId,
                                parentDocumentId = obs.parentDocumentId ?: parentId,
                                displayName = name,
                                lastModifiedMillis = obs.lastModifiedMillis ?: 0L,
                                flags = obs.flags ?: 0L,
                            )
                            val nextAncestors = (listOf(name) + ancestors).take(PlatformRecognition.MAX_ANCESTOR_DEPTH)
                            stack.addLast(Triple(obs.documentId, nextAncestors, depth + 1))
                        }
                    } else {
                        files += PartitionObservedFile(
                            documentId = obs.documentId,
                            parentDocumentId = obs.parentDocumentId ?: parentId,
                            displayName = name,
                            mimeType = obs.mimeType,
                            sizeBytes = obs.sizeBytes ?: 0L,
                            lastModifiedMillis = obs.lastModifiedMillis ?: 0L,
                            flags = obs.flags ?: 0L,
                            ancestors = ancestors,
                        )
                    }
                }
            }
            if (status != SafChildReadResult.Complete) return null
        }

        val fp = computeFingerprint(folderName, files, directories)
        val descriptors = files.count { DescriptorEligibility.grammarForDisplayName(it.displayName) != null }.toLong()
        return WalkedPartition(
            rootId = root.rootId,
            partitionKey = partitionKey,
            folderDocumentId = folderDocId,
            folderDisplayName = folderName,
            detectedPlatformId = PlatformRecognition.folderPlatform(folderName),
            folderMtimeMillis = folderMtime,
            files = files,
            directories = directories,
            fingerprint = fp,
            descriptorCount = descriptors,
        )
    }

    private sealed interface FolderOutcome {
        data class Dirty(val partition: WalkedPartition) : FolderOutcome
        data class Unchanged(val partitionKey: String) : FolderOutcome
        data class Removed(val partitionKey: String) : FolderOutcome
        data object ProviderUnavailable : FolderOutcome
    }
}
