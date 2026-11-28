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
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** One foreground request; it contains no URI, provider handle or fallback root. */
internal data class DescriptorReaderAndroidAuthorityRequest(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
    val descriptorDocumentId: String,
)

/** Private exact persisted-root tuple supplied only to the foreground Android authority. */
internal data class DescriptorReaderAndroidRoot(
    val grantUri: Uri,
    val androidProfile: String,
    val providerAuthority: String,
    val treeDocumentId: String,
)

/** A single immutable current snapshot. Its grant URI must never be exposed to UI consumers. */
internal data class DescriptorReaderAndroidAuthoritySnapshot(
    val root: DescriptorReaderAndroidRoot,
    val readerRequest: DescriptorReadRequest,
    val fence: DescriptorReaderStreamFence,
)

internal sealed interface DescriptorReaderAndroidAuthoritySnapshotResult {
    data class Current(val snapshot: DescriptorReaderAndroidAuthoritySnapshot) : DescriptorReaderAndroidAuthoritySnapshotResult
    data object Missing : DescriptorReaderAndroidAuthoritySnapshotResult
    data object Changed : DescriptorReaderAndroidAuthoritySnapshotResult
    data object Ineligible : DescriptorReaderAndroidAuthoritySnapshotResult
}

/** A later store implementation owns atomic root/receipt/provenance/observation reads. */
internal interface DescriptorReaderAndroidAuthoritySnapshots {
    suspend fun current(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderAndroidAuthoritySnapshotResult
}

/** One-store atomic authority snapshot. It is read-only and never exposes its grant outside this adapter package. */
internal class StoreDescriptorReaderAndroidAuthoritySnapshots(
    private val store: DurableStore,
    private val ownerGeneration: UUID,
) : DescriptorReaderAndroidAuthoritySnapshots {
    override suspend fun current(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderAndroidAuthoritySnapshotResult =
        store.assetTransaction { meta ->
            val nominated = DescriptorObservationNominationTransactions.current(this, meta, ownerGeneration,
                DescriptorObservationNominationRequest(request.receipt, request.provenance, request.descriptorDocumentId))
            val descriptor = when (nominated) {
                is DescriptorObservationNominationResult.Current -> nominated.observation
                DescriptorObservationNominationResult.Missing -> return@assetTransaction DescriptorReaderAndroidAuthoritySnapshotResult.Missing
                DescriptorObservationNominationResult.Changed -> return@assetTransaction DescriptorReaderAndroidAuthoritySnapshotResult.Changed
                DescriptorObservationNominationResult.Ineligible, DescriptorObservationNominationResult.Cancelled ->
                    return@assetTransaction DescriptorReaderAndroidAuthoritySnapshotResult.Ineligible
            }
            val root = usePrepared("SELECT grantUri, androidProfile, providerAuthority, treeDocumentId, availability, availabilityRevision FROM library_root WHERE rootId = ?") {
                it.bindText(1, request.receipt.rootId)
                if (!it.step() || it.isNull(0) || it.isNull(1) || it.isNull(2) || it.isNull(3)) null else listOf(it.getText(0), it.getText(1), it.getText(2), it.getText(3), it.getText(4), it.getLong(5).toString())
            } ?: return@assetTransaction DescriptorReaderAndroidAuthoritySnapshotResult.Missing
            if (root[4] != "available" || root[5].toLong() != request.receipt.rootAvailabilityRevision) return@assetTransaction DescriptorReaderAndroidAuthoritySnapshotResult.Changed
            val uri = try { Uri.parse(root[0]) } catch (_: Exception) { null } ?: return@assetTransaction DescriptorReaderAndroidAuthoritySnapshotResult.Missing
            DescriptorReaderAndroidAuthoritySnapshotResult.Current(DescriptorReaderAndroidAuthoritySnapshot(
                DescriptorReaderAndroidRoot(uri, root[1], root[2], root[3]),
                DescriptorReadRequest(request.receipt, request.descriptorDocumentId, ByteArray(0), listOf(descriptor)),
                DescriptorReaderStreamFence(request.receipt, request.provenance),
            ))
        }
}

/** Android provider calls for exactly one document; no child enumeration is part of this contract. */
internal interface DescriptorReaderAndroidDocumentCalls {
    fun hasPersistedRead(treeUri: Uri): Boolean
    fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri): Boolean
    fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow, cancellation: CancellationSignal): ScanObservationRow?
    fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream?
}

/** Concrete one-document ContentResolver calls; it has no child-query or grant-mutation path. */
internal class AndroidDescriptorReaderAndroidDocumentCalls(private val resolver: ContentResolver) : DescriptorReaderAndroidDocumentCalls {
    override fun hasPersistedRead(treeUri: Uri): Boolean = rootReadAccess(resolver, treeUri)
    override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri): Boolean =
        DocumentsContract.isChildDocument(resolver, rootDocumentUri, documentUri)

    override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow,
        cancellation: CancellationSignal): ScanObservationRow? = try {
        resolver.query(documentUri, PROJECTION, null, null, null, cancellation)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val values = PROJECTION.map(cursor::getColumnIndexOrThrow)
            val documentId = cursor.text(values[0]) ?: return@use null
            // Android's single-document projection has no parent-ID column. Root containment is
            // validated separately; this frozen parent remains relationship evidence, not provider metadata.
            val observation = ScanObservationRow(expected.generationId, documentId, expected.parentDocumentId, cursor.text(values[1]),
                cursor.text(values[2]), cursor.number(values[3]), cursor.number(values[4]), cursor.number(values[5]))
            // Read while positioned on the row; testing for a second row moves the cursor past it.
            if (cursor.moveToNext()) null else observation
        }
    } catch (_: Exception) { null }

    override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream? = try {
        val descriptor = resolver.openAssetFileDescriptor(documentUri, "r", cancellation) ?: return null
        val input = try { descriptor.createInputStream() } catch (failure: Exception) {
            descriptor.close()
            throw failure
        }
        object : InputStream() {
            override fun read(): Int = input.read()
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, length)
            override fun close() { try { input.close() } finally { descriptor.close() } }
        }
    } catch (_: Exception) { null }

    private fun Cursor.text(column: Int): String? = when {
        isNull(column) -> null
        getType(column) == Cursor.FIELD_TYPE_STRING -> getString(column)
        else -> null
    }
    private fun Cursor.number(column: Int): Long? = when {
        isNull(column) -> null
        getType(column) == Cursor.FIELD_TYPE_INTEGER -> getLong(column).takeIf { it >= 0L }
        else -> null
    }
    private companion object {
        val PROJECTION = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    }
}

/**
 * Caller-owned foreground bridge from an exact Android tree grant to the completed bounded stream seam.
 * It neither persists nor changes a grant/root and never opens a member document.
 */
internal class DescriptorReaderAndroidAuthority(
    private val snapshots: DescriptorReaderAndroidAuthoritySnapshots,
    private val calls: DescriptorReaderAndroidDocumentCalls,
    private val currentProfile: () -> String,
    private val binding: DescriptorReaderStreamBinding,
    private val lifetimeFactory: () -> ForegroundProviderLifetime = { ForegroundProviderLifetime() },
    private val resolveReferences: suspend (DescriptorObservationReferenceLookupRequest) -> DescriptorObservationReferenceLookupResult,
) {
    companion object {
        /** Builds the foreground adapter from one store generation; it does not start a read or a scan. */
        suspend fun forStore(store: DurableStore, resolver: ContentResolver, currentProfile: () -> String,
            binding: DescriptorReaderStreamBinding): DescriptorReaderAndroidAuthority = DescriptorReaderAndroidAuthority(
            StoreDescriptorReaderAndroidAuthoritySnapshots(store, store.snapshot().generation),
            AndroidDescriptorReaderAndroidDocumentCalls(resolver), currentProfile, binding,
            resolveReferences = StoreDescriptorObservationReferenceLookup.forStore(store)::resolve,
        )
    }

    suspend fun bind(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderStreamBindingResult {
        return bindForPlanner(request).result
    }

    /**
     * Returns the exact read-only snapshot used for one binding so the foreground caller can
     * construct its planner from the same receipt and observations. It does not retain either.
     */
    internal suspend fun bindForPlanner(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundBoundRead {
        return try { lifetimeFactory().run { readBound(request, this) } }
        catch (_: ForegroundProviderDeadline) { DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.DeadlineExceeded) }
        catch (_: ForegroundProviderCloseFailure) { DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.ResourceCloseFailed) }
        catch (_: CancellationException) { DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.Cancelled) }
    }

    private suspend fun readBound(request: DescriptorReaderAndroidAuthorityRequest, lifetime: ForegroundProviderLifetime): DescriptorReaderForegroundBoundRead {
        val snapshot = (snapshots.current(request) as? DescriptorReaderAndroidAuthoritySnapshotResult.Current)?.snapshot
            ?: return DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.DurableFenceChanged)
        if (!snapshot.matches(request)) return DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.EvidenceIneligible)
        return binding.bindForPlanner(
            DescriptorReaderStreamBindingRequest(snapshot.readerRequest, request.provenance),
            BoundAuthority(request, snapshot, lifetime),
        ) { bytes ->
            val descriptor = snapshot.readerRequest.observations.single()
            val syntax = DescriptorSyntaxReader.read(descriptor.displayName, bytes)
            if (syntax !is DescriptorSyntaxReadResult.Parsed) {
                // The shared grammar produces the same finite refusal without a graph lookup.
                DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.ReaderResult(
                    DescriptorRelationshipReader.read(snapshot.readerRequest.copy(bytes = bytes))))
            } else {
                when (val graph = resolveReferences(DescriptorObservationReferenceLookupRequest(
                    request.receipt, request.provenance, descriptor, syntax.syntax.locators))) {
                    is DescriptorObservationReferenceLookupResult.Graph -> {
                        val resolved = snapshot.readerRequest.copy(observations = graph.observations)
                        DescriptorReaderForegroundBoundRead(resolved, DescriptorReaderStreamBindingResult.ReaderResult(
                            DescriptorRelationshipReader.read(resolved.copy(bytes = bytes))))
                    }
                    else -> DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.ReferenceRefused(graph))
                }
            }
        }
    }

    private inner class BoundAuthority(
        private val request: DescriptorReaderAndroidAuthorityRequest,
        private val initial: DescriptorReaderAndroidAuthoritySnapshot,
        private val lifetime: ForegroundProviderLifetime,
    ) : DescriptorReaderStreamAuthority {

        override suspend fun currentFence(): DescriptorReaderStreamFence? =
            (snapshots.current(request) as? DescriptorReaderAndroidAuthoritySnapshotResult.Current)
                ?.snapshot?.takeIf {
                    it.matches(request) && it.root == initial.root &&
                        it.readerRequest.observations == initial.readerRequest.observations
                }?.fence

        override suspend fun currentDescriptor(documentId: String): ScanObservationRow? {
            if (documentId != request.descriptorDocumentId) return null
            val documentUri = documentUriOrNull() ?: return null
            val expected = initial.readerRequest.observations.singleOrNull { it.documentId == documentId } ?: return null
            return calls.currentDescriptor(documentUri, expected, lifetime.signal)
        }

        override fun openDescriptor(documentId: String): InputStream? {
            if (documentId != request.descriptorDocumentId) return null
            val documentUri = documentUriOrNull() ?: return null
            return calls.openDescriptor(documentUri, lifetime.signal)?.let(lifetime::register)
        }

        private fun documentUriOrNull(): Uri? = try {
            lifetime.ensureOpen()
            val root = initial.root
            if (currentProfile() != root.androidProfile || root.grantUri.scheme != ContentResolver.SCHEME_CONTENT ||
                root.grantUri.authority != root.providerAuthority ||
                DocumentsContract.getTreeDocumentId(root.grantUri) != root.treeDocumentId ||
                !calls.hasPersistedRead(root.grantUri)) return null
            val document = DocumentsContract.buildDocumentUriUsingTree(root.grantUri, request.descriptorDocumentId)
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(root.grantUri, root.treeDocumentId)
            document.takeIf { calls.isChildDocument(rootDocument, it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun DescriptorReaderAndroidAuthoritySnapshot.matches(
        request: DescriptorReaderAndroidAuthorityRequest,
    ): Boolean = fence == DescriptorReaderStreamFence(request.receipt, request.provenance) &&
        readerRequest.receipt == request.receipt && readerRequest.descriptorDocumentId == request.descriptorDocumentId &&
        readerRequest.bytes.isEmpty() && readerRequest.observations.size == 1 &&
        readerRequest.observations.singleOrNull { it.documentId == request.descriptorDocumentId }?.let {
            DescriptorEligibility.check(DescriptorEligibilityInput(request.receipt, request.provenance, it)) is DescriptorEligibilityResult.Eligible
        } == true
}
