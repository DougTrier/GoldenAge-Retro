/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal class LibraryScanFixture(val store: DurableStore, val name: String) {
    var data = "game.bin\n".toByteArray()
    var includeDescriptor = true
    var omittedDocumentIds: Set<String> = emptySet()
    var entryDisplayName = "game.m3u"
    var folderDepth = 0
    /** Display names for the nested folders, outermost first; missing ones default to "folder-N". */
    var folderNames: List<String> = emptyList()
    /** Provider display names for picked roots, by tree document ID ("root-0"); absent roots report no name. */
    var rootNames: Map<String,String> = emptyMap()
    var rootNameFails = false
    val rootNameQueries = AtomicInteger()
    var extraOrdinaryDocuments = 0
    var extraDescriptors: Map<String,ByteArray> = emptyMap()
    var separateAuthorities = false
    var deniedRoots: Set<String> = emptySet()
    var overlap = false
    var outerEmpty = false
    var outerPlaylist = false
    var outerData = "inner/game.m3u\n".toByteArray()
    var innerBinSize = 4096L
    /** The first root's game.bin size, so a data track past its start can be read (INV-804). */
    var binSize = 4096L
    /** Named ordinary files listed beside the descriptor; bytes are served to the format evidence route. */
    var flatFiles: Map<String,ByteArray> = emptyMap()
    /** Modified time the provider reports for flat files, so a re-dated file can be simulated. */
    var flatModified = 1L
    var flatOpenFails: Set<String> = emptySet()
    /** Bytes the format evidence route serves for exact document IDs (a cue sheet and its track, INV-791). */
    var prefixDocuments: Map<String,ByteArray> = emptyMap()
    var flatMetadataChanges: Set<String> = emptySet()
    /**
     * Nested folder trees per root ID ("root-0", "root-1"), keyed by slash-separated relative path. Each root can
     * stand for a different storage volume (device storage, SD card) when [separateAuthorities] is set.
     */
    var treeFiles: Map<String,Map<String,ByteArray>> = emptyMap()
    val flatOpens = AtomicInteger()
    /** What the evidence phase returned or threw, so a controller-level Failed can name its cause. */
    var evidenceOutcome: String? = null

    private fun observedEvidence(inner: FormatEvidenceWork) = object : FormatEvidenceWork {
        override val needsRetry: Boolean get() = inner.needsRetry
        override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus? = try {
            inner.run(action).also { evidenceOutcome = "returned $it" }
        } catch (failure: Throwable) { evidenceOutcome = "threw ${failure.stackTraceToString().take(2000)}"; throw failure }
        override fun close() = inner.close()
    }
    val queries = AtomicInteger(); val opens = AtomicInteger(); val factories = AtomicInteger()
    /**
     * Runs before each child query with (tree root, directory, running query count): it may throw, as a removed SD card
     * or a failing provider does, or change [deniedRoots] mid-scan (IMPLEMENTATION-BASELINE-43).
     */
    var beforeQuery: (root: String, directory: String, count: Int) -> Unit = { _, _, _ -> }
    var open: (CancellationSignal) -> InputStream = { ByteArrayInputStream(data) }
    suspend fun roots(number: Int) {
        val roots = StoreLibraryFolderRoots(store)
        repeat(number) { index ->
            val id = "root-$index"
            val authority=if(separateAuthorities) "fixture-$index" else "fixture"
            check(roots.register(LibraryFolderCandidate("content://$authority/tree/$id", "personal", authority, id)) != null)
        }
    }
    suspend fun controller(preparation: (suspend () -> LibraryPreparationWork)? = null,
        publication: (suspend () -> LibraryPublicationWork)? = null,
        formatEvidence: Boolean = false, fastPath: Boolean = false, retire: Boolean = false,
        factory: (suspend () -> LibraryDescriptorWork)? = null): LibraryScanController {
        val events = ScanSessionEventCoordinator.open(store, object : PersistedSafGrants {
            override fun hasPersistedRead(uri: Uri) = android.provider.DocumentsContract.getTreeDocumentId(uri) !in deniedRoots
            override fun takePersistedRead(uri: Uri, activityResultFlags: Int) = true
        }, SafChildReader(documentQuery = { uri, projection, _ ->
            // The picked folder's own name (baseline 21): served only for roots a test names; otherwise absent.
            rootNameQueries.incrementAndGet()
            if (rootNameFails) throw SecurityException("fixture root name failure")
            val name = rootNames[android.provider.DocumentsContract.getDocumentId(uri)]
            if (name == null) null else MatrixCursor(projection).also { it.addRow(arrayOf<Any>(name)) }
        }) { uri, _, _ ->
            val count = queries.incrementAndGet()
            val root = android.provider.DocumentsContract.getTreeDocumentId(uri)
            val directory = android.provider.DocumentsContract.getDocumentId(uri)
            beforeQuery(root, directory, count)
            val depth = if (directory.startsWith("$root-folder-")) directory.substringAfterLast("-folder-").toInt() else 0
            val documentRoot = if (overlap) "root-1" else root
            MatrixCursor(SafChildReader.projection()).also { cursor ->
                fun add(values: Array<Any>) { if(values[0] !in omittedDocumentIds) cursor.addRow(values) }
                if (overlap && root=="root-0" && directory=="root-0") {
                    if (!outerEmpty) add(arrayOf<Any>("root-1","vnd.android.document/directory","inner",0L,1L,0L))
                    if (outerPlaylist) add(arrayOf<Any>("root-0-outer","text/plain","outer.m3u",outerData.size.toLong(),1L,0L))
                } else if (root in treeFiles) {
                    // Children of one folder in a nested tree: sub-folders once each, then files at this level.
                    val prefix = if (directory == root) "" else directory.substringAfter("$root-dir-") + "/"
                    val folders = LinkedHashSet<String>()
                    for ((path, bytes) in treeFiles.getValue(root)) {
                        if (!path.startsWith(prefix)) continue
                        val rest = path.removePrefix(prefix)
                        if ('/' in rest) folders += rest.substringBefore('/')
                        else add(arrayOf<Any>("$root-file-$path","application/octet-stream",rest,bytes.size.toLong(),1L,0L))
                    }
                    for (folder in folders) add(arrayOf<Any>("$root-dir-$prefix$folder","vnd.android.document/directory",folder,0L,1L,0L))
                } else if (depth < folderDepth) {
                    add(arrayOf<Any>("$root-folder-${depth+1}","vnd.android.document/directory",folderNames.getOrNull(depth) ?: "folder-${depth+1}",0L,1L,0L))
                } else if (includeDescriptor) {
                    add(arrayOf<Any>("$documentRoot-entry", "text/plain", entryDisplayName, data.size.toLong(), 1L, 0L))
                    add(arrayOf<Any>("$documentRoot-bin", "application/octet-stream", "game.bin", if(root=="root-1") innerBinSize else binSize, 1L, 0L))
                    repeat(extraOrdinaryDocuments) { index ->
                        add(arrayOf<Any>("$documentRoot-extra-${index.toString().padStart(3,'0')}","application/octet-stream","extra-$index.rom",32L,1L,0L))
                    }
                    for((name,bytes) in extraDescriptors) add(arrayOf<Any>("$documentRoot-$name","text/plain",name,bytes.size.toLong(),1L,0L))
                    for((name,bytes) in flatFiles) add(arrayOf<Any>("$documentRoot-flat-$name","application/octet-stream",name,bytes.size.toLong(),flatModified,0L))
                }
            }
        })
        return LibraryScanController.forTesting(store, preparationFactory = preparation,
            publicationFactory = publication, descriptorFactory = {
            factories.incrementAndGet()
            if (factory != null) factory() else descriptors()
        }, formatEvidenceFactory = if (formatEvidence) ({ observedEvidence(FormatEvidenceCoordinator.forStore(store, prefixSource())) }) else null,
            basisFactory = if (fastPath) ({ PublicationBasisStore.forStore(store) }) else null,
            retirement = if (retire) ({ stop -> ScanRetirement.run(store, stop = stop) }) else null) { events }
    }

    /** The shipped Android prefix route over fixture provider calls: grant, containment and metadata checks all run. */
    fun prefixSource(): FormatPrefixSource = AndroidFormatPrefixSource(store, object : DescriptorReaderAndroidDocumentCalls {
        override fun hasPersistedRead(treeUri: Uri) = true
        override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri) = true
        override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow, cancellation: CancellationSignal): ScanObservationRow {
            val name = flatName(documentUri)
            return if (name in flatMetadataChanges) expected.copy(lastModifiedMillis = 2L) else expected
        }
        override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream? {
            flatOpens.incrementAndGet()
            val name = flatName(documentUri)
            if (name in flatOpenFails) return null
            val id = android.provider.DocumentsContract.getDocumentId(documentUri)
            prefixDocuments[id]?.let { return ByteArrayInputStream(it) }
            // Any other sheet or track the evidence route asks for is unavailable, as a provider would answer.
            if ("-file-" !in id && "-flat-" !in id) return null
            if ("-file-" in id) return ByteArrayInputStream(treeFiles.getValue(id.substringBefore("-file-")).getValue(id.substringAfter("-file-")))
            return ByteArrayInputStream(flatFiles.getValue(name))
        }
    }, { "personal" })

    private fun flatName(documentUri: Uri) = android.provider.DocumentsContract.getDocumentId(documentUri).substringAfter("-flat-")
    suspend fun descriptors(): LibraryDescriptorWork {
        val authority = DescriptorReaderAndroidAuthority(StoreDescriptorReaderAndroidAuthoritySnapshots(store, store.snapshot().generation),
            object : DescriptorReaderAndroidDocumentCalls {
                override fun hasPersistedRead(treeUri: Uri) = true
                override fun isChildDocument(rootDocumentUri: Uri, documentUri: Uri) = true
                override fun currentDescriptor(documentUri: Uri, expected: ScanObservationRow, cancellation: CancellationSignal) = expected
                override fun openDescriptor(documentUri: Uri, cancellation: CancellationSignal): InputStream {
                    opens.incrementAndGet()
                    val document=android.provider.DocumentsContract.getDocumentId(documentUri)
                    if(outerPlaylist && document=="root-0-outer") return ByteArrayInputStream(outerData)
                    val extra=extraDescriptors.entries.singleOrNull { document.endsWith("-${it.key}") }
                    return if(extra!=null) ByteArrayInputStream(extra.value) else open(cancellation)
                }
            }, { "personal" }, DescriptorReaderStreamBinding(android.os.SystemClock::elapsedRealtime),
            resolveReferences = StoreDescriptorObservationReferenceLookup.forStore(store)::resolve)
        return DescriptorActionBatch.forStore(store, DescriptorReaderForegroundBinding(authority::bindForPlanner),
            RootScopeProofVerifier { first, second ->
                check(overlap)
                when (first.treeDocumentId to second.treeDocumentId) {
                    "root-0" to "root-1" -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
                    "root-1" to "root-0" -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
                    else -> error("Unexpected fixture proof")
                }
            })
    }
    suspend fun count(table: String, where: String = "1=1") = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM $table WHERE $where") { check(it.step()); it.getLong(0) }
    }
    suspend fun currentCandidates(): List<UUID> = store.assetTransaction {
        usePrepared("SELECT o.candidateGameId FROM reconciliation_outcome o JOIN scan_publication_receipt r ON r.rootId=o.rootId AND r.generationId=o.generationId ORDER BY o.candidateGameId") {
            buildList { while (it.step()) add(UUID.fromString(it.getText(0))) }
        }
    }
    suspend fun mapping(candidate: UUID, scope: ManualMappingScope, platform: String, ancestor: String?=null): ManualMappingRecord {
        val source=store.assetTransaction {
            usePrepared("SELECT c.rootId,c.setId FROM content_set c JOIN content_member m ON m.setId=c.setId AND m.ordinal=0 JOIN reconciliation_observed_scope s ON s.candidateGameId=c.gameId AND s.entryDescriptorDocumentId=m.documentIdentity WHERE c.gameId=?") {
                it.bindText(1,candidate.toString()); check(it.step()); UUID.fromString(it.getText(0)) to UUID.fromString(it.getText(1))
            }
        }
        val change=ManualMappingChange(UUID.randomUUID(),UUID.randomUUID(),source.first,scope,
            UUID.randomUUID().toString().replace("-","").repeat(2),if(scope==ManualMappingScope.ContentSet) source.second else null,ancestor,platform,null)
        return (store.manualMappings().record(change) as ManualMappingResult.Recorded).value
    }
    suspend fun correct(record: ManualMappingRecord, platform: String?): ManualMappingRecord =
        (store.manualMappings().record(ManualMappingChange(UUID.randomUUID(),record.mappingId,record.sourceRootId,record.scope,
            record.scopeTargetDigest,record.contentSetId,record.ancestorDocumentId,platform,record.revision)) as ManualMappingResult.Recorded).value
}

internal suspend fun withLibraryScanFixture(test: suspend (LibraryScanFixture) -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "persistence-test-library-descriptors-${UUID.randomUUID()}.db"
    val store = DurableStore.open(context, name)
    try { test(LibraryScanFixture(store, name)) } finally { store.close(); deleteTestDatabase(context, name) }
}
