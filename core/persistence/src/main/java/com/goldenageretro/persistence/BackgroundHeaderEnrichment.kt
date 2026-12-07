/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.ContentResolver
import android.net.Uri
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/** Summary of one non-blocking background cartridge header enrichment pass. */
internal data class HeaderEnrichmentSummary(
    val inspected: Int,
    val verified: Int,
    val disputed: Int,
    val skipped: Int,
)

/** Simple ContentResolver-backed [PartitionBytesReader] for production SAF roots. */
internal class ContentResolverPartitionBytesReader(
    private val resolver: ContentResolver,
) : PartitionBytesReader {
    override suspend fun readPrefix(
        root: PartitionRootSpec,
        documentId: String,
        maxBytes: Int,
        offset: Long,
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (maxBytes <= 0 || offset < 0L) return@withContext null
        val uri = try {
            android.provider.DocumentsContract.buildDocumentUriUsingTree(root.grantUri, documentId)
        } catch (_: Exception) {
            return@withContext null
        }
        val stream = try {
            resolver.openInputStream(uri) ?: return@withContext null
        } catch (_: Exception) {
            return@withContext null
        }
        stream.use { input ->
            if (offset > 0L) {
                var remaining = offset
                val scratch = ByteArray(minOf(offset, 32_768L).toInt())
                while (remaining > 0L) {
                    val skipped = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                    if (skipped <= 0) return@withContext null
                    remaining -= skipped
                }
            }
            val buffer = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buffer, total, maxBytes - total)
                if (read <= 0) break
                total += read
            }
            if (total == buffer.size) buffer else buffer.copyOf(total)
        }
    }
}

/**
 * Non-blocking post-scan cartridge header enrichment worker (Project Warp Speed).
 *
 * Processes `scan_partition_game` rows left in `headerState = 'Deferred'` in small cooperative
 * chunks after the user is already browsing/playing. Yields on every chunk, cancels cleanly if a
 * foreground scan or game launch starts, and never blocks library availability.
 */
internal class BackgroundHeaderEnrichment(
    private val store: DurableStore,
    private val bytesReader: PartitionBytesReader,
    private val batchSize: Int = 32,
) {
    private val stopped = AtomicBoolean(false)

    fun stop() {
        stopped.set(true)
    }

    private data class DeferredCandidate(
        val root: PartitionRootSpec,
        val partitionKey: String,
        val documentId: String,
        val displayName: String,
        val sizeBytes: Long,
        val assignedPlatformId: String?,
    )

    private data class EnrichmentUpdate(
        val rootId: String,
        val partitionKey: String,
        val documentId: String,
        val headerState: String,
        val headerPlatformId: String?,
    )

    suspend fun runOnce(maxGames: Int = Int.MAX_VALUE): HeaderEnrichmentSummary {
        stopped.set(false)
        var inspected = 0
        var verified = 0
        var disputed = 0
        var skipped = 0

        while (!stopped.get() && inspected < maxGames) {
            currentCoroutineContext().ensureActive()
            val remaining = minOf(batchSize, maxGames - inspected)
            val batch = loadBatch(remaining)
            if (batch.isEmpty()) break

            val updates = ArrayList<EnrichmentUpdate>(batch.size)
            for (item in batch) {
                if (stopped.get()) break
                currentCoroutineContext().ensureActive()
                val reader = FormatReaders.forName(item.displayName)
                if (reader == null) {
                    updates += EnrichmentUpdate(
                        item.root.rootId,
                        item.partitionKey,
                        item.documentId,
                        "NotApplicable",
                        null,
                    )
                    skipped++
                    inspected++
                    continue
                }
                val prefix = bytesReader.readPrefix(item.root, item.documentId, reader.prefixBytes, 0L)
                if (prefix == null) {
                    updates += EnrichmentUpdate(
                        rootId = item.root.rootId,
                        partitionKey = item.partitionKey,
                        documentId = item.documentId,
                        headerState = "Unreadable",
                        headerPlatformId = null,
                    )
                    skipped++
                    inspected++
                    continue
                }
                val evidence = reader.read(prefix, item.sizeBytes)
                when {
                    evidence.status == AutomaticClassification.ValidatedEvidence.Status.Validated &&
                        evidence.platformIds.isNotEmpty() -> {
                        val headerPlat = evidence.platformIds.firstOrNull()
                        val isDispute = item.assignedPlatformId != null &&
                            item.assignedPlatformId !in evidence.platformIds
                        updates += EnrichmentUpdate(
                            rootId = item.root.rootId,
                            partitionKey = item.partitionKey,
                            documentId = item.documentId,
                            headerState = if (isDispute) "Disputed" else "Verified",
                            headerPlatformId = headerPlat,
                        )
                        if (isDispute) disputed++ else verified++
                    }
                    else -> {
                        updates += EnrichmentUpdate(
                            item.root.rootId,
                            item.partitionKey,
                            item.documentId,
                            "Verified",
                            null,
                        )
                        verified++
                    }
                }
                inspected++
            }

            if (updates.isEmpty()) break
            try {
                store.assetTransaction {
                    for (u in updates) {
                        usePrepared(
                            "UPDATE scan_partition_game SET headerState = ?, headerPlatformId = ? " +
                                "WHERE rootId = ? AND partitionKey = ? AND documentId = ? AND headerState = " +
                                "'Deferred'"
                        ) { st ->
                            st.bindText(1, u.headerState)
                            if (u.headerPlatformId == null) st.bindNull(2) else st.bindText(2, u.headerPlatformId)
                            st.bindText(3, u.rootId)
                            st.bindText(4, u.partitionKey)
                            st.bindText(5, u.documentId)
                            st.step()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                break
            }
            yield()
        }

        return HeaderEnrichmentSummary(inspected, verified, disputed, skipped)
    }

    private suspend fun loadBatch(limit: Int): List<DeferredCandidate> = store.assetTransaction {
        val out = ArrayList<DeferredCandidate>(limit)
        usePrepared(
            "SELECT g.rootId, g.partitionKey, g.documentId, g.displayName, g.sizeBytes, g.platformId, " +
                "r.grantUri, r.androidProfile, r.providerAuthority, r.treeDocumentId, r.availabilityRevision " +
                "FROM scan_partition_game g " +
                "JOIN library_root r ON r.rootId = g.rootId " +
                "WHERE g.headerState = 'Deferred' AND r.grantUri IS NOT NULL AND r.availability = 'available' " +
                "LIMIT ?"
        ) { st ->
            st.bindLong(1, limit.toLong())
            while (st.step()) {
                val uri = try { Uri.parse(st.getText(6)) } catch (_: Exception) { continue }
                val root = PartitionRootSpec(
                    rootId = st.getText(0),
                    grantUri = uri,
                    androidProfile = if (st.isNull(7)) "" else st.getText(7),
                    providerAuthority = if (st.isNull(8)) "" else st.getText(8),
                    treeDocumentId = if (st.isNull(9)) "" else st.getText(9),
                    rootDisplayName = null,
                    availabilityRevision = st.getLong(10),
                )
                out += DeferredCandidate(
                    root = root,
                    partitionKey = st.getText(1),
                    documentId = st.getText(2),
                    displayName = st.getText(3),
                    sizeBytes = st.getLong(4),
                    assignedPlatformId = if (st.isNull(5)) null else st.getText(5),
                )
            }
        }
        out
    }
}
