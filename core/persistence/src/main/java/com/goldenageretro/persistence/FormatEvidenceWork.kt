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
import android.provider.DocumentsContract
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Outcome of reading one bounded prefix. Only [Bytes] may reach a reader. */
internal sealed interface FormatPrefixRead {
    class Bytes(val value: ByteArray) : FormatPrefixRead
    data object Unavailable : FormatPrefixRead
    data object EndOfDocument : FormatPrefixRead
    data object Changed : FormatPrefixRead
    data object Deadline : FormatPrefixRead
    data object Cancelled : FormatPrefixRead
}

/** Reads at most [maxBytes] from one exact current document; no enumeration, no write, no retry. */
internal fun interface FormatPrefixSource {
    suspend fun read(receipt: ScanPublicationReceipt, observation: ScanObservation, maxBytes: Int): FormatPrefixRead

    /**
     * At most [maxBytes] from [offset] in the same document, under the same checks (INV-804: a disc's data track after
     * audio, a CHD's map and one hunk). A source that cannot seek gives Unavailable, so the file keeps no evidence.
     */
    suspend fun readAt(receipt: ScanPublicationReceipt, observation: ScanObservation, offset: Long, maxBytes: Int): FormatPrefixRead =
        if (offset == 0L) read(receipt, observation, maxBytes) else FormatPrefixRead.Unavailable
}

/**
 * The one-document Android route. It reuses the descriptor reader's persisted-grant checks and provider
 * lifetime, and re-queries the document's metadata before and after the read, so a file that changed
 * underneath yields [FormatPrefixRead.Changed] rather than evidence under a stale digest.
 */
internal class AndroidFormatPrefixSource(
    private val store: DurableStore,
    private val calls: DescriptorReaderAndroidDocumentCalls,
    private val currentProfile: () -> String,
    private val lifetimeFactory: () -> ForegroundProviderLifetime = { ForegroundProviderLifetime() },
) : FormatPrefixSource {
    private data class Root(val grant: Uri, val profile: String, val authority: String, val tree: String)

    override suspend fun read(receipt: ScanPublicationReceipt, observation: ScanObservation, maxBytes: Int): FormatPrefixRead =
        readAt(receipt, observation, 0L, maxBytes)

    override suspend fun readAt(receipt: ScanPublicationReceipt, observation: ScanObservation, offset: Long, maxBytes: Int): FormatPrefixRead {
        require(maxBytes in 1..MAX_PREFIX_BYTES)
        val size = observation.sizeBytes ?: return FormatPrefixRead.Unavailable
        if (offset < 0 || offset >= size) return FormatPrefixRead.EndOfDocument
        val sql = "SELECT grantUri, androidProfile, providerAuthority, treeDocumentId, availability, " +
            "availabilityRevision FROM library_root WHERE rootId=?"
        val root = ScanTrace.time("format.root") { store.formatRootLookup {
            ScanTrace.plan(this, "format.root", sql)
            ScanTrace.time("format.root.sql") {
                usePrepared(sql) {
                    it.bindText(1, receipt.rootId)
                    if (!it.step() || (0..4).any { index -> it.isNull(index) } || it.getText(4) != "available" ||
                        it.getLong(5) != receipt.rootAvailabilityRevision) null
                    else try { Root(Uri.parse(it.getText(0)), it.getText(1), it.getText(2), it.getText(3)) } catch (_: Exception) { null }
                }
            }
        } } ?: return FormatPrefixRead.Changed
        val expected = ScanObservationRow(receipt.generationId.toString(), observation.documentId, observation.parentDocumentId,
            observation.mimeType, observation.displayName, observation.sizeBytes, observation.lastModifiedMillis, observation.flags)
        ScanTrace.providerStart()
        return try {
            lifetimeFactory().run {
                val grantBucket = ScanTrace.providerGrantBucket()
                val document = ScanTrace.time("format.grant") {
                    ScanTrace.time("format.grant.concurrency.$grantBucket") { documentUri(root, observation.documentId, this) }
                }
                    ?: return@run FormatPrefixRead.Unavailable
                val before = ScanTrace.time("format.metadata.before") { calls.currentDescriptor(document, expected, signal) }
                if (before != expected) return@run FormatPrefixRead.Changed
                val stream = ScanTrace.time("format.open") { calls.openDescriptor(document, signal) }?.let(::register)
                    ?: return@run FormatPrefixRead.Unavailable
                val result = ScanTrace.time("format.read_and_close") {
                    try {
                        when (skipTo(stream, offset)) {
                            Seek.Positioned -> readPrefix(stream, maxBytes)?.let { FormatPrefixRead.Bytes(it) }
                                ?: FormatPrefixRead.Unavailable
                            Seek.End -> FormatPrefixRead.EndOfDocument
                            Seek.Unavailable -> FormatPrefixRead.Unavailable
                        }
                    } finally { stream.close() }
                }
                if (result == FormatPrefixRead.Unavailable) return@run result
                val after = ScanTrace.time("format.metadata.after") { calls.currentDescriptor(document, expected, signal) }
                if (after != expected) return@run FormatPrefixRead.Changed
                result
            }
        } catch (_: ForegroundProviderDeadline) { FormatPrefixRead.Deadline }
        catch (_: ForegroundProviderCloseFailure) { FormatPrefixRead.Unavailable }
        catch (_: CancellationException) { FormatPrefixRead.Cancelled }
        catch (_: android.os.OperationCanceledException) { FormatPrefixRead.Cancelled }
        finally { ScanTrace.providerEnd() }
    }

    private fun documentUri(root: Root, documentId: String, lifetime: ForegroundProviderLifetime): Uri? = try {
        lifetime.ensureOpen()
        if (currentProfile() != root.profile || root.grant.scheme != ContentResolver.SCHEME_CONTENT ||
            root.grant.authority != root.authority || DocumentsContract.getTreeDocumentId(root.grant) != root.tree ||
            !ScanTrace.time("format.grant.persisted") { calls.hasPersistedRead(root.grant) }) null
        else {
            val document = DocumentsContract.buildDocumentUriUsingTree(root.grant, documentId)
            val rootDocument = DocumentsContract.buildDocumentUriUsingTree(root.grant, root.tree)
            document.takeIf { ScanTrace.time("format.grant.descendant") { calls.isChildDocument(rootDocument, it) } }
        }
    } catch (_: Exception) { null }

    private enum class Seek { Positioned, End, Unavailable }

    /** Distinguish terminal EOF from an interrupted provider read. */
    private suspend fun skipTo(stream: InputStream, offset: Long): Seek {
        var left = offset
        ScanTrace.detail("format.seek_scratch_allocated_bytes", 64L * 1024)
        if (offset == 0L) ScanTrace.detail("format.unused_zero_offset_scratch_bytes", 64L * 1024)
        val scratch = ByteArray(64 * 1024)
        while (left > 0) {
            currentCoroutineContext().ensureActive()
            val skipped = try { stream.skip(left) } catch (_: java.io.IOException) { return Seek.Unavailable }
            if (skipped > 0) { ScanTrace.detail("format.skip_bytes", skipped); left -= skipped; continue }
            val read = try { stream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt()) } catch (_: java.io.IOException) { return Seek.Unavailable }
            if (read < 0) return Seek.End
            if (read == 0) return Seek.Unavailable
            ScanTrace.detail("format.read_bytes", read.toLong())
            left -= read
        }
        return Seek.Positioned
    }

    /** Up to [maxBytes], stopping early only at end of file. Null on a provider failure or a zero-length read. */
    private suspend fun readPrefix(stream: InputStream, maxBytes: Int): ByteArray? {
        val output = ByteArray(maxBytes)
        var count = 0
        while (count < maxBytes) {
            currentCoroutineContext().ensureActive()
            val read = try { stream.read(output, count, maxBytes - count) } catch (_: java.io.IOException) { return null }
            if (read < 0) break
            if (read == 0) return null
            ScanTrace.detail("format.read_bytes", read.toLong())
            count += read
        }
        return output.copyOf(count)
    }

    companion object {
        /** DOC-18.03 ordinary binary evidence ceiling per candidate. */
        const val MAX_PREFIX_BYTES = 256 * 1024

        fun forStore(store: DurableStore, resolver: ContentResolver, currentProfile: () -> String) =
            AndroidFormatPrefixSource(store, AndroidDescriptorReaderAndroidDocumentCalls(resolver), currentProfile)
    }
}

internal interface FormatEvidenceWork {
    /** Null when the phase finished (including documents left without evidence); otherwise the status to stop with. */
    suspend fun run(action: ScanActionSnapshot): LibraryScanStatus?
    /** A successful pass can leave a known incomplete document eligible for the next refresh. */
    val needsRetry: Boolean
    fun close()
}

/** Counts from one pass. A readable but unclassified file is distinct from an ordinary read that must be retried. */
internal data class FormatEvidencePassCounts(val considered: Long, val recorded: Long, val unchanged: Long,
    val incomplete: Long, val retryableReads: Long)

/**
 * Registry install, then one bounded foreground pass over every completed root of the action.
 * Runs before preparation because projection refuses any evidence-epoch change after preparation.
 * See docs/critical/PLATFORM-EVIDENCE.md Part B.
 */
internal class FormatEvidenceCoordinator private constructor(
    private val store: DurableStore,
    private val evidence: SourceFormatEvidenceStore,
    private val newPages: suspend () -> CompletedScanObservationPages,
    private val source: FormatPrefixSource,
    private val inspectionWorkers: Int,
    private val evidenceBatchSize: Int,
    private val evidenceWriteBudgetMs: Long,
) : FormatEvidenceWork {
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    private val pages = AtomicReference<CompletedScanObservationPages?>(null)
    @Volatile internal var lastCounts: FormatEvidencePassCounts? = null
        private set
    override val needsRetry: Boolean get() = lastCounts?.retryableReads != 0L

    override fun close() {
        closed.set(true)
        job.get()?.cancel()
        pages.get()?.close()
    }

    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus? {
        if (closed.get()) return LibraryScanStatus.Stopped
        if (!started.compareAndSet(false, true)) return LibraryScanStatus.Busy
        val lifetime = Job(currentCoroutineContext()[Job])
        job.set(lifetime)
        if (closed.get()) lifetime.cancel()
        return try { withContext(lifetime) { process(action) } }
        catch (_: CancellationException) { LibraryScanStatus.Stopped }
        finally { close(); lifetime.cancel(); job.compareAndSet(lifetime, null) }
    }

    private suspend fun process(action: ScanActionSnapshot): LibraryScanStatus? {
        if (action.phase !in setOf("ready", "partial")) return LibraryScanStatus.NotStarted
        if (PlatformRegistry.install(store) !is PlatformRegistryInstallResult.Installed) return LibraryScanStatus.Failed
        ScanTrace.detail("format.config.workers", inspectionWorkers.toLong())
        ScanTrace.detail("format.config.records", evidenceBatchSize.toLong())
        ScanTrace.detail("format.config.budget_ms", evidenceWriteBudgetMs)
        var considered = 0L; var recorded = 0L; var unchanged = 0L; var incomplete = 0L
        var retryableReads = 0L
        // Start fresh scan reads every header again; a changed result replaces the stored one (baseline 35).
        val fresh = store.assetTransaction { PreparationCarry.fresh(this, action.actionId.toString()) }
        var after: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val roots = try { store.assetTransaction { meta ->
                if (meta.generation != evidence.ownerGeneration.toString()) null
                else ScanActionScopeQueries.page(this, action, after, ROOT_PAGE + 1)
            } } catch (_: DescriptorBatchRejected) { ScanTrace.ended("evidence-roots", "DescriptorBatchRejected"); return LibraryScanStatus.StoreChanged }
                ?: run { ScanTrace.ended("evidence-roots", "GenerationMismatch"); return LibraryScanStatus.StoreChanged }
            for (entry in roots.take(ROOT_PAGE)) {
                after = entry.member.rootId
                val receipt = entry.receipt ?: continue
                // Each page is a fresh fenced read that begins after the last file handled. Recording evidence advances
                // the projection evidence epoch, so one continuation spanning our own writes was refused as a foreign
                // change on every folder of more than one page (Odin, IMPLEMENTATION-BASELINE-30). Each record below
                // still re-fences the action and receipt and checks the file's current metadata.
                var afterDocument: String? = null
                while (true) {
                    currentCoroutineContext().ensureActive()
                    ScanPacing.pace()
                    val reader = newPages()
                    pages.set(reader)
                    try {
                        if (closed.get()) reader.close()
                        val page = reader.begin(action, receipt, afterDocument)
                        val current = when (page) {
                            is CompletedObservationPageResult.Page -> page
                            CompletedObservationPageResult.Cancelled, CompletedObservationPageResult.Closed -> return LibraryScanStatus.Stopped
                            CompletedObservationPageResult.Changed -> { ScanTrace.ended("evidence-page", "Changed"); return LibraryScanStatus.StoreChanged }
                            CompletedObservationPageResult.Busy -> return LibraryScanStatus.Busy
                            else -> return LibraryScanStatus.Failed
                        }
                        val readable = current.observations.mapNotNull { observed ->
                            val metadata = observed.metadata
                            if (observed.descriptorGrammar != null || metadata.mimeType == DocumentsContract.Document.MIME_TYPE_DIR) return@mapNotNull null
                            val format = FormatReaders.forName(metadata.displayName) ?: return@mapNotNull null
                            val size = metadata.sizeBytes ?: return@mapNotNull null
                            Triple(metadata, format, size)
                        }
                        // One read for the page asks which files already hold current evidence (IMPLEMENTATION-BASELINE-44).
                        // Only this pass writes evidence, and only after this read, so each answer stands for its file;
                        // every record below still re-fences. Start fresh reads every header, so it needs no answers.
                        val held = if (fresh || readable.isEmpty()) emptySet() else store.assetTransaction {
                            readable.mapNotNullTo(HashSet()) { (metadata) ->
                                metadata.documentId.takeIf { SourceFormatEvidenceStore.current(this, receipt.rootId, metadata) != null }
                            }
                        }
                        val pending = ArrayList<SourceFormatEvidenceStore.Pending>(evidenceBatchSize)
                        suspend fun flush(): LibraryScanStatus? {
                            var offset = 0
                            while (offset < pending.size) {
                                val result = ScanTrace.time("format.record.batch") {
                                    evidence.recordOrdinaryBatch(action, receipt,
                                        pending.subList(offset, pending.size), evidenceWriteBudgetMs)
                                }
                                check(result.isNotEmpty() && result.size <= pending.size - offset)
                                for (one in result) when (one) {
                                    is SourceFormatEvidenceResult.Recorded -> recorded++
                                    is SourceFormatEvidenceResult.AlreadyRecorded -> unchanged++
                                    SourceFormatEvidenceResult.StoreChanged -> {
                                        ScanTrace.ended("evidence-record", "StoreChanged"); return LibraryScanStatus.StoreChanged
                                    }
                                    SourceFormatEvidenceResult.ObservationChanged -> {
                                        ScanTrace.ended("evidence-record", "ObservationChanged"); return LibraryScanStatus.StoreChanged
                                    }
                                    SourceFormatEvidenceResult.EvidenceIneligible, SourceFormatEvidenceResult.ConstraintRefused -> incomplete++
                                }
                                offset += result.size
                            }
                            pending.clear()
                            return null
                        }
                        val inspectedItems = ArrayList<Triple<ScanObservation, FormatReader, Long>>(readable.size)
                        for (item in readable) {
                            considered++
                            if (item.first.documentId in held) unchanged++ else inspectedItems += item
                        }

                        suspend fun save(result: List<Inspection>): LibraryScanStatus? {
                            for (one in result) when (one) {
                                is Inspection.Ready -> {
                                    pending += one.item
                                    if (pending.size == evidenceBatchSize) flush()?.let { return it }
                                }
                                is Inspection.Incomplete -> {
                                    incomplete++
                                    if (one.retryable) retryableReads++
                                }
                                Inspection.Stopped -> return LibraryScanStatus.Stopped
                            }
                            return null
                        }

                        if (inspectionWorkers == 1 || ScanPacing.throttled) {
                            for ((metadata, format, size) in inspectedItems) {
                                currentCoroutineContext().ensureActive()
                                save(listOf(inspect(receipt, metadata, format, size)))?.let { return it }
                            }
                        } else {
                            val state = withPipeline(receipt, inspectedItems) { window ->
                                save(window) ?: flush()
                            }
                            if (state != null) return state
                        }
                        flush()?.let { return it }
                        // A cue sheet's game, through its first data track (IMP-32.19, INV-791). Read again on every pass,
                        // so a track file changed under an unchanged sheet never keeps the old answer.
                        for (sheet in current.observations) {
                            if (sheet.descriptorGrammar != DescriptorEligibilityFormat.Cue) continue
                            currentCoroutineContext().ensureActive()
                            considered++
                            val result = when (val read = cueTrack(receipt, sheet.metadata)) {
                                CueRead.Stopped -> return LibraryScanStatus.Stopped
                                is CueRead.Incomplete -> {
                                    incomplete++
                                    if (read.retryable) retryableReads++
                                    continue
                                }
                                is CueRead.Read -> read.evidence
                            }
                            when (ScanTrace.time("format.record.cue") { evidence.record(action, receipt, sheet.metadata, FormatReaders.cue, result) }) {
                                is SourceFormatEvidenceResult.Recorded -> recorded++
                                is SourceFormatEvidenceResult.AlreadyRecorded -> unchanged++
                                SourceFormatEvidenceResult.StoreChanged -> { ScanTrace.ended("evidence-cue", "StoreChanged"); return LibraryScanStatus.StoreChanged }
                                SourceFormatEvidenceResult.ObservationChanged -> { ScanTrace.ended("evidence-cue", "ObservationChanged"); return LibraryScanStatus.StoreChanged }
                                SourceFormatEvidenceResult.EvidenceIneligible, SourceFormatEvidenceResult.ConstraintRefused -> incomplete++
                            }
                        }
                        if (current.nextToken == null) break
                        afterDocument = current.observations.last().metadata.documentId
                    } finally { pages.compareAndSet(reader, null); reader.close() }
                }
            }
            if (roots.size <= ROOT_PAGE) break
        }
        lastCounts = FormatEvidencePassCounts(considered, recorded, unchanged, incomplete, retryableReads)
        return null
    }

    /**
     * A CHD CD whose first track is audio (a PC Engine CD, INV-804): its hunk map (at most
     * [DiscImageReader.MAX_MAP_BYTES], trusted only when its CRC matches), then only the one or two hunks holding the data
     * track's sector 1. No plan, no matching map or no mark gives no evidence, as before.
     */
    private sealed interface Inspection {
        data class Ready(val item: SourceFormatEvidenceStore.Pending) : Inspection
        data class Incomplete(val retryable: Boolean) : Inspection
        data object Stopped : Inspection
    }

    private suspend fun inspect(receipt: ScanPublicationReceipt, metadata: ScanObservation, format: FormatReader,
        size: Long): Inspection {
        val bytes = when (val read = source.read(receipt, metadata, format.prefixBytes)) {
            is FormatPrefixRead.Bytes -> read.value
            FormatPrefixRead.Cancelled -> return Inspection.Stopped
            else -> return Inspection.Incomplete(read != FormatPrefixRead.EndOfDocument)
        }
        val first = ScanTrace.time("format.parse") { format.read(bytes, size) }
        val result = if (format.ruleId == FormatReaders.CHD_RULE && first.status ==
            AutomaticClassification.ValidatedEvidence.Status.Deferred) {
            when (val read = chdDataTrack(receipt, metadata, bytes, size)) {
                CueRead.Stopped -> return Inspection.Stopped
                is CueRead.Incomplete -> return Inspection.Incomplete(read.retryable)
                is CueRead.Read -> read.evidence
            }
        } else first
        return Inspection.Ready(SourceFormatEvidenceStore.Pending(metadata, format, result))
    }

    private data class WriteWindow(val status: LibraryScanStatus?, val start: Long, val end: Long)

    /**
     * At most one window writes and one window is inspecting. The next page cannot be opened until both drain.
     * awaitAll preserves input order. Only the writer applies results to the store or updates counters.
     */
    private suspend fun withPipeline(receipt: ScanPublicationReceipt,
        items: List<Triple<ScanObservation, FormatReader, Long>>,
        write: suspend (List<Inspection>) -> LibraryScanStatus?): LibraryScanStatus? = coroutineScope {
        val permits = Semaphore(inspectionWorkers)
        var previous: Deferred<WriteWindow>? = null
        val windowSize = maxOf(evidenceBatchSize, inspectionWorkers)
        for (window in items.chunked(windowSize)) {
            currentCoroutineContext().ensureActive()
            val inspectStart = android.os.SystemClock.elapsedRealtimeNanos()
            val inspected = ScanTrace.time("pipeline.inspect-window") {
                if (ScanPacing.throttled) {
                    window.map { (metadata, format, size) ->
                        ScanPacing.pace()
                        inspect(receipt, metadata, format, size)
                    }
                } else {
                    window.map { (metadata, format, size) ->
                        async {
                            ScanTrace.time("pipeline.permit-wait") { permits.acquire() }
                            try { inspect(receipt, metadata, format, size) } finally { permits.release() }
                        }
                    }.awaitAll()
                }
            }
            val inspectEnd = android.os.SystemClock.elapsedRealtimeNanos()
            if (previous?.isCompleted == false) {
                ScanTrace.detail("pipeline.writer_backlog_windows")
                ScanTrace.maxDetail("pipeline.max_ready_waiting_for_writer",
                    inspected.count { it is Inspection.Ready }.toLong())
            }
            val earlier = ScanTrace.time("pipeline.writer-wait") { previous?.await() }
            if (earlier != null) {
                val overlap = minOf(inspectEnd, earlier.end) - maxOf(inspectStart, earlier.start)
                if (overlap > 0) ScanTrace.detail("pipeline.overlap_ns", overlap)
                if (earlier.status != null) return@coroutineScope earlier.status
            }
            previous = async {
                val start = android.os.SystemClock.elapsedRealtimeNanos()
                val status = ScanTrace.time("pipeline.write-window") { write(inspected) }
                WriteWindow(status, start, android.os.SystemClock.elapsedRealtimeNanos())
            }
        }
        ScanTrace.time("pipeline.writer-wait") { previous?.await() }?.status
    }

    private suspend fun chdDataTrack(receipt: ScanPublicationReceipt, file: ScanObservation, prefix: ByteArray, size: Long): CueRead {
        val nothing = CueRead.Read(AutomaticClassification.ValidatedEvidence(DiscImageReader.READER_ID, DiscImageReader.READER_VERSION,
            emptyList(), AutomaticClassification.ValidatedEvidence.Status.Deferred))
        val plan = DiscImageReader.chdTrackPlan(prefix, size) ?: return nothing
        val mapLength = minOf(DiscImageReader.MAX_MAP_BYTES.toLong(), size - plan.mapOffset).toInt()
        val map = when (val read = source.readAt(receipt, file, plan.mapOffset, mapLength)) {
            is FormatPrefixRead.Bytes -> read.value
            FormatPrefixRead.Cancelled -> return CueRead.Stopped
            else -> return CueRead.Incomplete(read != FormatPrefixRead.EndOfDocument)
        }
        val reads = DiscImageReader.chdTrackHunks(plan, map, size) ?: return nothing
        val hunks = HashMap<Int, ByteArray>()
        for (hunk in reads) {
            when (val read = source.readAt(receipt, file, hunk.offset, hunk.length)) {
                is FormatPrefixRead.Bytes -> hunks[hunk.index] = read.value
                FormatPrefixRead.Cancelled -> return CueRead.Stopped
                else -> return CueRead.Incomplete(read != FormatPrefixRead.EndOfDocument)
            }
        }
        return CueRead.Read(DiscImageReader.readChdTrack(plan, reads, hunks))
    }

    private sealed interface CueRead {
        data class Read(val evidence: AutomaticClassification.ValidatedEvidence) : CueRead
        data class Incomplete(val retryable: Boolean) : CueRead
        data object Stopped : CueRead
    }

    /**
     * Reads [sheet] (at most [DiscImageReader.CUE_SHEET_BYTES]) by the scanner's own strict grammar, finds its first data
     * track's file as the descriptor reader does (exact name, never ambiguous, no traversal), and reads that file's first
     * [DiscImageReader.REQUIRED_PREFIX_BYTES]. A sheet with no track to read gives no evidence; a read that fails leaves
     * the sheet without evidence, as any incomplete read does.
     */
    private suspend fun cueTrack(receipt: ScanPublicationReceipt, sheet: ScanObservation): CueRead {
        val bytes = when (val read = source.read(receipt, sheet, DiscImageReader.CUE_SHEET_BYTES)) {
            is FormatPrefixRead.Bytes -> read.value
            FormatPrefixRead.Cancelled -> return CueRead.Stopped
            else -> return CueRead.Incomplete(read != FormatPrefixRead.EndOfDocument)
        }
        if ((sheet.sizeBytes ?: return CueRead.Incomplete(false)) > bytes.size) return CueRead.Read(DiscImageReader.cueDeferred())
        val syntax = (DescriptorSyntaxReader.read(sheet.displayName, bytes) as? DescriptorSyntaxReadResult.Parsed)?.syntax
            ?: return CueRead.Read(DiscImageReader.cueDeferred())
        val (track, offset) = DiscImageReader.dataTrack(syntax) ?: return CueRead.Read(DiscImageReader.cueDeferred())
        val row = store.assetTransaction { meta ->
            DescriptorObservationNominationTransactions.current(this, meta, evidence.ownerGeneration,
                DescriptorObservationNominationRequest(receipt, null, sheet.documentId))
        }
        val descriptor = when (row) {
            is DescriptorObservationNominationResult.Current -> row.observation
            DescriptorObservationNominationResult.Cancelled -> return CueRead.Stopped
            else -> return CueRead.Incomplete(row == DescriptorObservationNominationResult.Changed)
        }
        val graph = StoreDescriptorObservationReferenceLookup.forStore(store).resolve(DescriptorObservationReferenceLookupRequest(
            receipt, null, descriptor, listOf(syntax.locators[track.memberOrdinal])))
        val member = when (graph) {
            is DescriptorObservationReferenceLookupResult.Graph -> graph.observations.last()
            DescriptorObservationReferenceLookupResult.Cancelled -> return CueRead.Stopped
            else -> return CueRead.Incomplete(graph == DescriptorObservationReferenceLookupResult.Changed)
        }
        if (member.documentId == descriptor.documentId) return CueRead.Incomplete(false)
        val file = ScanObservation(member.documentId, member.parentDocumentId, member.mimeType, member.displayName,
            member.sizeBytes, member.lastModifiedMillis, member.flags)
        return when (val read = source.readAt(receipt, file, offset, DiscImageReader.REQUIRED_PREFIX_BYTES)) {
            is FormatPrefixRead.Bytes -> CueRead.Read(DiscImageReader.readTrack(read.value, track.mode))
            FormatPrefixRead.Cancelled -> CueRead.Stopped
            else -> CueRead.Incomplete(read != FormatPrefixRead.EndOfDocument)
        }
    }

    companion object {
        /** The shared scope reader accepts exactly 1 or 129: one page of 128 plus a lookahead row. */
        private const val ROOT_PAGE = 128

        suspend fun forStore(store: DurableStore, source: FormatPrefixSource, inspectionWorkers: Int = 2,
            evidenceBatchSize: Int = 8, evidenceWriteBudgetMs: Long = 200L): FormatEvidenceCoordinator {
            require(inspectionWorkers == 1 || inspectionWorkers in setOf(2, 4, 8, 32, 48, 64))
            require(evidenceBatchSize in 8..16)
            require(evidenceWriteBudgetMs == 100L || evidenceWriteBudgetMs == 200L)
            return FormatEvidenceCoordinator(store, SourceFormatEvidenceStore.forStore(store),
                { CompletedScanObservationPages.forStore(store) }, source, inspectionWorkers, evidenceBatchSize,
                evidenceWriteBudgetMs)
        }

        internal suspend fun forTesting(store: DurableStore, source: FormatPrefixSource, newPages: suspend () -> CompletedScanObservationPages) =
            FormatEvidenceCoordinator(store, SourceFormatEvidenceStore.forStore(store), newPages, source, 2, 8, 200L)
    }
}
