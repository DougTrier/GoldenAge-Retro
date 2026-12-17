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
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import java.security.MessageDigest
import java.util.Locale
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
        val resolvedRootDisplayName: String?,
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
        const val DEFAULT_PARALLEL_WORKERS = 12
        const val MAX_SUBTREE_DEPTH = 32
        const val MAX_DIRECTORIES_PER_PARTITION = 16_384
        // Only folders containing descriptors need the corrected unresolved-descriptor rules.
        // Apply the same version check to timestamp shortcuts and to both fingerprint paths.
        fun rulesVersion(descriptorCount: Long): Long =
            (if (descriptorCount > 0L) 3_000L else 2_000L) + PlatformRecognition.FOLDER_RULES_VERSION.toLong()

        private fun ScanPlatformPartitionRow.hasCurrentRules() = rulesVersion == rulesVersion(descriptorCount)

        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        /**
         * Unpacked console game data directories whose contents are 100% ignored as [NonGameGroup.GameData]
         * by [PlatformRecognition.nonGame]. Skipping them avoids crawling tens of thousands of non-ROM assets.
         */
        internal val PRUNED_GAME_DATA_DIRS: Set<String> =
            NonGameFiles.GAME_DATA_FOLDERS + setOf("licdir")

        /**
         * Unambiguous scraper and frontend media/overlay subfolders inside platform ROM directories.
         * Never pruned at the picked root level, never pruned inside PICO-8 folders (`.png` carts),
         * and never pruned when targeted by an active user manual mapping.
         */
        internal val PRUNED_MEDIA_DIRS: Set<String> = setOf(
            "videos", "downloaded_media", "marquees", "wheel", "wheels",
            "screenshots", "boxart", "boxart2d", "boxart3d", "3dboxes",
            "miximages", "titlescreens", "fanart", "covers", "bezels",
            "overlays", "shaders", "backcovers", "physicalmedia",
        )

        /**
         * Ambiguous folder names (`images`, `media`, `manuals`, `snaps`, `snap`) that are ONLY pruned
         * when the same folder shows an EmulationStation / scraper layout (`gamelist.xml` or a sibling
         * directory in [PRUNED_MEDIA_DIRS]), so user disc/floppy folders like `PS1/images/game.iso` or
         * `ZX Spectrum/snaps/game.sna` are never hidden.
         */
        internal val PRUNED_CONTEXTUAL_MEDIA_DIRS: Set<String> = setOf(
            "images", "media", "manuals", "snaps", "snap",
        )

        /**
         * Decides whether an ambiguous contextual media directory (`images`, `media`, `manuals`, `snaps`, `snap`)
         * beside scraper sidecars (`gamelist.xml` / `videos/`) must be inspected/kept (INV-FA-01).
         * Returns true whenever it contains at least one eligible game candidate OR any subdirectory that is not an
         * unambiguous OS/game-data/unambiguous-media folder (including nested contextual folders like `media/images/`
         * so nested ROMs such as `psx/media/images/Game.chd` are inspected before pruning).
         */
        internal fun shouldKeepContextualMediaDir(
            fileNames: List<String>,
            subDirNames: List<String>,
            ancestors: List<String>,
        ): Boolean {
            if (fileNames.any { PlatformRecognition.nonGame(it, ancestors) == null }) return true
            return subDirNames.any { name ->
                val lower = name.lowercase(Locale.ROOT)
                lower !in PRUNED_OS_DIRS &&
                    lower !in PRUNED_GAME_DATA_DIRS &&
                    lower !in PRUNED_MEDIA_DIRS
            }
        }

        /** True only when [fileNames] or [subDirNames] immediately proves a contextual dir holds games or ordinary dirs. */
        internal fun hasDirectGameOrOrdinarySubdir(
            fileNames: List<String>,
            subDirNames: List<String>,
            ancestors: List<String>,
        ): Boolean {
            if (fileNames.any { PlatformRecognition.nonGame(it, ancestors) == null }) return true
            return subDirNames.any { name ->
                val lower = name.lowercase(Locale.ROOT)
                lower !in PRUNED_OS_DIRS &&
                    lower !in PRUNED_GAME_DATA_DIRS &&
                    lower !in PRUNED_MEDIA_DIRS &&
                    lower !in PRUNED_CONTEXTUAL_MEDIA_DIRS
            }
        }

        /** OS/filesystem metadata and trash folders that never hold games. */
        internal val PRUNED_OS_DIRS: Set<String> = setOf(
            ".git", ".thumbs", ".thumbnails", "lost.dir",
            "\$recycle.bin", "system volume information", ".trashed", ".trash",
        )

        /** Deterministic SHA-256 over a partition's sorted file, folder, and active manual-mapping metadata. */
        internal fun computeFingerprint(
            folderDisplayName: String,
            files: List<PartitionObservedFile>,
            directories: List<PartitionObservedDir>,
            manualMappingsDigest: String = "",
        ): String {
            val md = MessageDigest.getInstance("SHA-256")
            val longBuf = ByteArray(8)
            fun feed(s: String) {
                md.update(s.toByteArray(Charsets.UTF_8))
                md.update(0)
            }
            fun feedLong(v: Long) {
                for (i in 7 downTo 0) {
                    longBuf[7 - i] = ((v ushr (i * 8)) and 0xFFL).toByte()
                }
                md.update(longBuf)
            }
            feed("v3")
            feed(manualMappingsDigest)
            feed(folderDisplayName)
            for (d in directories.sortedBy { it.documentId }) {
                md.update('D'.code.toByte())
                feed(d.documentId)
                feed(d.displayName)
                feed(d.parentDocumentId ?: "")
            }
            for (f in files.sortedBy { it.documentId }) {
                md.update('F'.code.toByte())
                feed(f.documentId)
                feed(f.displayName)
                feedLong(f.sizeBytes)
                feedLong(f.lastModifiedMillis)
                feed(f.parentDocumentId ?: "")
            }
            val digest = md.digest()
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }

        private fun isPico8Context(ancestors: List<String>): Boolean =
            ancestors.any { PlatformRecognition.folderPlatform(it) == "pico-8" }

        private fun isProtectedDir(docId: String, protectedDirDocIds: Set<String>): Boolean {
            if (protectedDirDocIds.isEmpty()) return false
            if (docId in protectedDirDocIds) return true
            val prefix = "$docId/"
            return protectedDirDocIds.any { it.startsWith(prefix) }
        }
    }

    /**
     * Walks [root] over SAF.
     *
     * When [targetPartitionKeys] is non-null (single-platform rescan), ONLY those partitions are
     * walked and all other partitions in [existingPartitions] remain untouched without querying them.
     * When [includedTopDocIds] is non-null (Folder Checklist), only ticked top-level folders (and
     * loose root files if [root.treeDocumentId] is ticked) are walked.
     */
    suspend fun walkRoot(
        root: PartitionRootSpec,
        existingPartitions: Map<String, ScanPlatformPartitionRow>,
        fresh: Boolean,
        targetPartitionKeys: Set<String>? = null,
        includedTopDocIds: Set<String>? = null,
        fastMtimeSkip: Boolean = false,
        sharedPermits: Semaphore? = null,
        protectedDirDocIds: Set<String> = emptySet(),
        manualMappingsDigest: String = "",
        externalSignal: CancellationSignal? = null,
        isStopped: () -> Boolean = { false },
    ): PartitionRootWalkOutcome {
        if (isStopped()) return PartitionRootWalkOutcome.Stopped
        if (!grants.hasPersistedRead(root.grantUri)) {
            return PartitionRootWalkOutcome.AccessUnavailable(root)
        }

        val signal = externalSignal ?: CancellationSignal()
        val queries = AtomicInteger(0)
        val permits = sharedPermits ?: Semaphore(parallelWorkers.coerceAtLeast(1))

        return try {
            coroutineScope {
                val resolvedRootName = root.rootDisplayName ?: permits.withPermit {
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    reader.rootName(root.grantUri, root.treeDocumentId, signal)
                }
                val rootAncestors = listOfNotNull(resolvedRootName?.takeIf { it.isNotBlank() })

                if (targetPartitionKeys != null) {
                    walkTargetedPartitions(
                        root = root,
                        resolvedRootName = resolvedRootName,
                        existingPartitions = existingPartitions,
                        targetPartitionKeys = targetPartitionKeys,
                        includedTopDocIds = includedTopDocIds,
                        rootAncestors = rootAncestors,
                        permits = permits,
                        protectedDirDocIds = protectedDirDocIds,
                        manualMappingsDigest = manualMappingsDigest,
                        signal = signal,
                        queries = queries,
                        isStopped = isStopped,
                    )
                } else {
                    walkAllPartitions(
                        root = root,
                        resolvedRootName = resolvedRootName,
                        existingPartitions = existingPartitions,
                        fresh = fresh,
                        includedTopDocIds = includedTopDocIds,
                        fastMtimeSkip = fastMtimeSkip,
                        rootAncestors = rootAncestors,
                        permits = permits,
                        protectedDirDocIds = protectedDirDocIds,
                        manualMappingsDigest = manualMappingsDigest,
                        signal = signal,
                        queries = queries,
                        isStopped = isStopped,
                    )
                }
            }
        } catch (entry: OwnedEntryFailure) {
            signal.cancel()
            PartitionRootWalkOutcome.EntryUnavailable(root, entry.entryLabel)
        } catch (_: SecurityException) {
            signal.cancel()
            PartitionRootWalkOutcome.AccessUnavailable(root)
        } catch (cancelled: CancellationException) {
            signal.cancel()
            if (isStopped()) PartitionRootWalkOutcome.Stopped else throw cancelled
        } catch (cancelled: OperationCanceledException) {
            signal.cancel()
            if (isStopped()) PartitionRootWalkOutcome.Stopped else throw CancellationException("Cancelled", cancelled)
        } catch (_: Exception) {
            signal.cancel()
            if (isStopped()) PartitionRootWalkOutcome.Stopped
            else PartitionRootWalkOutcome.ProviderUnavailable(root)
        }
    }

    private suspend fun walkAllPartitions(
        root: PartitionRootSpec,
        resolvedRootName: String?,
        existingPartitions: Map<String, ScanPlatformPartitionRow>,
        fresh: Boolean,
        includedTopDocIds: Set<String>?,
        fastMtimeSkip: Boolean,
        rootAncestors: List<String>,
        permits: Semaphore,
        protectedDirDocIds: Set<String>,
        manualMappingsDigest: String,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): PartitionRootWalkOutcome = coroutineScope {
        val topDirs = mutableListOf<ScanObservation>()
        val rootFiles = mutableListOf<PartitionObservedFile>()
        val includeLooseRootFiles = includedTopDocIds == null || root.treeDocumentId in includedTopDocIds

        queries.incrementAndGet()
        val topResult = permits.withPermit {
            reader.read(root.grantUri, root.treeDocumentId, signal) { batch ->
                for (obs in batch) {
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    val name = obs.displayName ?: continue
                    if (obs.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (includedTopDocIds != null && obs.documentId !in includedTopDocIds) {
                            continue
                        }
                        val lower = name.lowercase(Locale.ROOT)
                        if (!isProtectedDir(obs.documentId, protectedDirDocIds) &&
                            (lower in PRUNED_OS_DIRS || lower in PRUNED_GAME_DATA_DIRS)
                        ) {
                            continue
                        }
                        topDirs += obs
                    } else if (includeLooseRootFiles) {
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
        }
        if (topResult != SafChildReadResult.Complete) {
            return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
        }

        val activeKeys = LinkedHashSet<String>()
        if (rootFiles.isNotEmpty()) activeKeys += ROOT_PARTITION_KEY
        for (dir in topDirs) activeKeys += dir.documentId

        val removedKeys = LinkedHashSet<String>(existingPartitions.keys - activeKeys)
        val dirty = mutableListOf<WalkedPartition>()
        val unchanged = LinkedHashSet<String>()

        // Handle loose files directly in the root folder (__root__ partition)
        if (rootFiles.isNotEmpty()) {
            val rootFp = computeFingerprint("", rootFiles, emptyList(), manualMappingsDigest)
            val prior = existingPartitions[ROOT_PARTITION_KEY]
            if (!fresh && prior != null && prior.status == "ready" &&
                prior.fingerprint == rootFp && prior.hasCurrentRules()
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
                    detectedPlatformId = resolvedRootName?.let(PlatformRecognition::folderPlatform),
                    folderMtimeMillis = 0L,
                    files = rootFiles,
                    directories = emptyList(),
                    fingerprint = rootFp,
                    descriptorCount = descriptors,
                )
            }
        }

        // Walk every top-level platform folder concurrently; subdirectories also share [permits]
        val folderOutcomes = topDirs.map { dirObs ->
            async(Dispatchers.IO) {
                coroutineContext.ensureActive()
                if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                val partitionKey = dirObs.documentId
                val folderName = dirObs.displayName ?: partitionKey
                val folderMtime = dirObs.lastModifiedMillis ?: 0L
                val prior = existingPartitions[partitionKey]

                if (!fresh && fastMtimeSkip && prior != null && prior.status == "ready" &&
                    prior.folderMtimeMillis == folderMtime && folderMtime > 0L &&
                    prior.folderDisplayName == folderName &&
                    prior.hasCurrentRules()
                ) {
                    return@async FolderOutcome.Unchanged(partitionKey)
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
                    permits = permits,
                    protectedDirDocIds = protectedDirDocIds,
                    manualMappingsDigest = manualMappingsDigest,
                    signal = signal,
                    queries = queries,
                    isStopped = isStopped,
                ) ?: return@async FolderOutcome.ProviderUnavailable

                if (!fresh && prior != null && prior.status == "ready" &&
                    prior.fingerprint == subtree.fingerprint &&
                    prior.folderDisplayName == subtree.folderDisplayName &&
                    prior.hasCurrentRules()
                ) {
                    FolderOutcome.Unchanged(partitionKey)
                } else {
                    FolderOutcome.Dirty(subtree)
                }
            }
        }.awaitAll()

        for (outcome in folderOutcomes) {
            when (outcome) {
                is FolderOutcome.Dirty -> dirty += outcome.partition
                is FolderOutcome.Unchanged -> unchanged += outcome.partitionKey
                is FolderOutcome.Removed -> removedKeys += outcome.partitionKey
                FolderOutcome.ProviderUnavailable ->
                    return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
            }
        }

        PartitionRootWalkOutcome.Complete(
            root = root,
            resolvedRootDisplayName = resolvedRootName,
            dirtyPartitions = dirty,
            unchangedPartitionKeys = unchanged,
            removedPartitionKeys = removedKeys,
            childQueries = queries.get(),
            targeted = false,
        )
    }

    private suspend fun walkTargetedPartitions(
        root: PartitionRootSpec,
        resolvedRootName: String?,
        existingPartitions: Map<String, ScanPlatformPartitionRow>,
        targetPartitionKeys: Set<String>,
        includedTopDocIds: Set<String>?,
        rootAncestors: List<String>,
        permits: Semaphore,
        protectedDirDocIds: Set<String>,
        manualMappingsDigest: String,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): PartitionRootWalkOutcome = coroutineScope {
        val dirty = mutableListOf<WalkedPartition>()
        val unchanged = LinkedHashSet<String>()
        val removed = LinkedHashSet<String>()
        val includeLooseRootFiles = includedTopDocIds == null || root.treeDocumentId in includedTopDocIds

        // All non-targeted existing partitions remain completely untouched (0 SAF calls!)
        for (key in existingPartitions.keys) {
            if (key !in targetPartitionKeys) unchanged += key
        }

        // If __root__ is targeted, list only root's direct non-directory children
        if (ROOT_PARTITION_KEY in targetPartitionKeys) {
            if (!includeLooseRootFiles) {
                if (ROOT_PARTITION_KEY in existingPartitions) removed += ROOT_PARTITION_KEY
            } else {
                val rootFiles = mutableListOf<PartitionObservedFile>()
                queries.incrementAndGet()
                val topResult = permits.withPermit {
                    reader.read(root.grantUri, root.treeDocumentId, signal) { batch ->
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
                }
                if (topResult != SafChildReadResult.Complete) {
                    return@coroutineScope PartitionRootWalkOutcome.ProviderUnavailable(root)
                }
                if (rootFiles.isEmpty()) {
                    if (ROOT_PARTITION_KEY in existingPartitions) removed += ROOT_PARTITION_KEY
                } else {
                    val fp = computeFingerprint("", rootFiles, emptyList(), manualMappingsDigest)
                    val prior = existingPartitions[ROOT_PARTITION_KEY]
                    if (prior != null && prior.status == "ready" &&
                        prior.fingerprint == fp && prior.hasCurrentRules()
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
                            detectedPlatformId = resolvedRootName?.let(PlatformRecognition::folderPlatform),
                            folderMtimeMillis = 0L,
                            files = rootFiles,
                            directories = emptyList(),
                            fingerprint = fp,
                            descriptorCount = descriptors,
                        )
                    }
                }
            }
        }

        val folderTargets = targetPartitionKeys.filter { it != ROOT_PARTITION_KEY }
        val results = folderTargets.mapNotNull { key ->
            val prior = existingPartitions[key] ?: return@mapNotNull null
            if (includedTopDocIds != null && prior.folderDocumentId !in includedTopDocIds) {
                removed += key
                return@mapNotNull null
            }
            async(Dispatchers.IO) {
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
                    permits = permits,
                    protectedDirDocIds = protectedDirDocIds,
                    manualMappingsDigest = manualMappingsDigest,
                    signal = signal,
                    queries = queries,
                    isStopped = isStopped,
                )
                if (subtree == null) {
                    // Never delete a platform partition on a transient SAF/ejected-SD failure; report unavailable so
                    // existing library entries are safely retained.
                    FolderOutcome.ProviderUnavailable
                } else if (prior.status == "ready" && prior.fingerprint == subtree.fingerprint &&
                    prior.hasCurrentRules()
                ) {
                    FolderOutcome.Unchanged(key)
                } else {
                    FolderOutcome.Dirty(subtree)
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
            resolvedRootDisplayName = resolvedRootName,
            dirtyPartitions = dirty,
            unchangedPartitionKeys = unchanged,
            removedPartitionKeys = removed,
            childQueries = queries.get(),
            targeted = true,
        )
    }

    private data class DirReadResult(
        val parentId: String,
        val ancestors: List<String>,
        val depth: Int,
        val files: List<PartitionObservedFile>,
        val subDirs: List<ScanObservation>,
        val complete: Boolean,
    )

    private suspend fun walkPartitionSubtree(
        root: PartitionRootSpec,
        partitionKey: String,
        folderDocId: String,
        folderName: String,
        folderMtime: Long,
        folderParentDocId: String?,
        folderFlags: Long,
        rootAncestors: List<String>,
        permits: Semaphore,
        protectedDirDocIds: Set<String>,
        manualMappingsDigest: String,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): WalkedPartition? = coroutineScope {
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
        val baseAncestors = (listOf(folderName) + rootAncestors).take(PlatformRecognition.MAX_ANCESTOR_DEPTH)
        var frontier: List<FrontierNode> = listOf(FrontierNode(folderDocId, baseAncestors, 0))

        while (frontier.isNotEmpty()) {
            if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
            val waveResults = if (frontier.size == 1) {
                val node = frontier[0]
                listOf(node to readSingleDir(root, node.parentId, node.ancestors, node.depth, permits, signal, queries, isStopped))
            } else {
                frontier.map { node ->
                    async(Dispatchers.IO) {
                        node to readSingleDir(root, node.parentId, node.ancestors, node.depth, permits, signal, queries, isStopped)
                    }
                }.awaitAll()
            }

            val nextFrontier = mutableListOf<FrontierNode>()
            for ((node, res) in waveResults) {
                if (!res.complete) return@coroutineScope null
                var deferContextualChildren = false
                if (node.contextualMediaCandidate) {
                    // INV-FA-01: Never prune an ambiguous media folder (`images`, `media`, `snaps`, etc.)
                    // until every descendant (including nested contextual folders like `media/images/`) is checked.
                    val directFiles = res.files.map { it.displayName }
                    val directSubDirs = res.subDirs.mapNotNull { it.displayName }
                    if (!shouldKeepContextualMediaDir(directFiles, directSubDirs, res.ancestors)) continue
                    if (hasDirectGameOrOrdinarySubdir(directFiles, directSubDirs, res.ancestors)) {
                        directories += node.pendingAncestors
                    } else {
                        // Only nested contextual media subdirs remain: inspect them before emitting ancestors.
                        deferContextualChildren = true
                    }
                }
                if (!deferContextualChildren) {
                    files.addAll(res.files)
                }
                if (res.subDirs.isEmpty() || res.depth >= MAX_SUBTREE_DEPTH) continue

                // Detect unpacked Wii U Loadiine game folder signature: sibling `code` + `content` + `meta`
                var hasCode = false
                var hasContent = false
                var hasMeta = false
                var hasUnambiguousMediaDir = false
                for (sub in res.subDirs) {
                    val lowerSub = sub.displayName?.lowercase(Locale.ROOT) ?: continue
                    when (lowerSub) {
                        "code" -> hasCode = true
                        "content" -> hasContent = true
                        "meta" -> hasMeta = true
                    }
                    if (lowerSub in PRUNED_MEDIA_DIRS) hasUnambiguousMediaDir = true
                }
                val isWiiULoadiineRoot = hasCode && hasContent && hasMeta
                val hasScraperLayout = hasUnambiguousMediaDir ||
                    res.files.any { it.displayName.equals("gamelist.xml", ignoreCase = true) }
                val pico8Context = isPico8Context(res.ancestors)

                for (obs in res.subDirs) {
                    val name = obs.displayName ?: continue
                    val lower = name.lowercase(Locale.ROOT)
                    var contextualCandidate = false
                    if (!isProtectedDir(obs.documentId, protectedDirDocIds)) {
                        if (lower in PRUNED_OS_DIRS || lower in PRUNED_GAME_DATA_DIRS) continue
                        if (isWiiULoadiineRoot && (lower == "content" || lower == "meta")) continue
                        if (!pico8Context && lower in PRUNED_MEDIA_DIRS) continue
                        if (!pico8Context && (hasScraperLayout || deferContextualChildren) && lower in PRUNED_CONTEXTUAL_MEDIA_DIRS) {
                            contextualCandidate = true
                        }
                    }
                    if (visitedDirs.size < MAX_DIRECTORIES_PER_PARTITION && visitedDirs.add(obs.documentId)) {
                        val observedDir = PartitionObservedDir(
                            documentId = obs.documentId,
                            parentDocumentId = obs.parentDocumentId ?: res.parentId,
                            displayName = name,
                            lastModifiedMillis = obs.lastModifiedMillis ?: 0L,
                            flags = obs.flags ?: 0L,
                        )
                        if (!contextualCandidate) directories += observedDir
                        val nextAncestors = (listOf(name) + res.ancestors).take(PlatformRecognition.MAX_ANCESTOR_DEPTH)
                        val nextPending = if (contextualCandidate) {
                            (if (deferContextualChildren) node.pendingAncestors else emptyList()) + observedDir
                        } else {
                            emptyList()
                        }
                        nextFrontier += FrontierNode(
                            parentId = obs.documentId,
                            ancestors = nextAncestors,
                            depth = res.depth + 1,
                            contextualMediaCandidate = contextualCandidate,
                            pendingAncestors = nextPending,
                        )
                    }
                }
            }
            frontier = nextFrontier
        }

        val fp = computeFingerprint(folderName, files, directories, manualMappingsDigest)
        val descriptors = files.count { DescriptorEligibility.grammarForDisplayName(it.displayName) != null }.toLong()
        WalkedPartition(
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

    private data class FrontierNode(
        val parentId: String,
        val ancestors: List<String>,
        val depth: Int,
        val contextualMediaCandidate: Boolean = false,
        val pendingAncestors: List<PartitionObservedDir> = emptyList(),
    )

    private suspend fun readSingleDir(
        root: PartitionRootSpec,
        parentId: String,
        ancestors: List<String>,
        depth: Int,
        permits: Semaphore,
        signal: CancellationSignal,
        queries: AtomicInteger,
        isStopped: () -> Boolean,
    ): DirReadResult {
        val dirFiles = mutableListOf<PartitionObservedFile>()
        val subDirs = mutableListOf<ScanObservation>()
        queries.incrementAndGet()
        val status = permits.withPermit {
            if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
            reader.read(root.grantUri, parentId, signal) { batch ->
                for (obs in batch) {
                    if (isStopped()) { signal.cancel(); throw CancellationException("Stopped") }
                    val name = obs.displayName ?: continue
                    if (obs.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        subDirs += obs
                    } else {
                        dirFiles += PartitionObservedFile(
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
        }
        return DirReadResult(
            parentId = parentId,
            ancestors = ancestors,
            depth = depth,
            files = dirFiles,
            subDirs = subDirs,
            complete = status == SafChildReadResult.Complete,
        )
    }

    private sealed interface FolderOutcome {
        data class Dirty(val partition: WalkedPartition) : FolderOutcome
        data class Unchanged(val partitionKey: String) : FolderOutcome
        data class Removed(val partitionKey: String) : FolderOutcome
        data object ProviderUnavailable : FolderOutcome
    }
}
