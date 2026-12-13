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
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bounded byte reader for one document inside a partition.
 * Used ONLY for:
 *  1) Descriptor files (`.cue`, `.m3u`, `.m3u8`, `.gdi`) inside partitions that contain them, and
 *  2) Genuinely ambiguous (`NeedsPlatform`) files whose extension + folder did not already decide the system.
 * Unambiguous cartridge ROMs are NEVER opened during scan (`headerState = "Deferred"`).
 */
internal interface PartitionBytesReader {
    suspend fun readPrefix(root: PartitionRootSpec, documentId: String, maxBytes: Int, offset: Long = 0L): ByteArray?
}

/** Default Android/SAF-backed [PartitionBytesReader] using [DescriptorReaderAndroidDocumentCalls]. */
internal class AndroidPartitionBytesReader(
    private val calls: DescriptorReaderAndroidDocumentCalls,
) : PartitionBytesReader {
    override suspend fun readPrefix(
        root: PartitionRootSpec,
        documentId: String,
        maxBytes: Int,
        offset: Long,
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (maxBytes <= 0 || offset < 0L) return@withContext null
        val uri: Uri = try {
            DocumentsContract.buildDocumentUriUsingTree(root.grantUri, documentId)
        } catch (_: Exception) {
            return@withContext null
        }
        val signal = CancellationSignal()
        val stream: InputStream = try {
            calls.openDescriptor(uri, signal) ?: return@withContext null
        } catch (_: Exception) {
            return@withContext null
        }
        stream.use { input ->
            if (offset > 0L && !skipExact(input, offset)) return@withContext null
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

    private fun skipExact(stream: InputStream, bytes: Long): Boolean {
        var remaining = bytes
        val scratch = ByteArray(minOf(bytes, 32_768L).toInt())
        while (remaining > 0L) {
            val read = stream.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
            if (read <= 0) return false
            remaining -= read
        }
        return true
    }
}

/** Active manual mapping record preloaded once per root for O(1) in-RAM partition classification. */
internal data class ActiveManualMapping(
    val mappingId: String,
    val mappingRevision: Long,
    val scopeKind: String,
    val ancestorDocumentId: String?,
    val extension: String?,
    val selectedPlatformId: String,
)

/** Preloaded manual mapping index for one root. Matches [ReconciledManualMappings] precedence exactly. */
internal class PartitionManualMappingIndex(records: List<ActiveManualMapping>) {
    val mappedDocumentIds: Set<String> = records.mapNotNullTo(HashSet()) { it.ancestorDocumentId }
    val digest: String = computeDigest(records)

    private val bySource: Map<String, List<ActiveManualMapping>> =
        records.filter { it.scopeKind == ManualMappingScope.Source.name && it.ancestorDocumentId != null }
            .groupBy { requireNotNull(it.ancestorDocumentId) }
    private val byAncestorExt: Map<Pair<String, String>, List<ActiveManualMapping>> =
        records.filter {
            it.scopeKind == ManualMappingScope.AncestorExtension.name &&
                it.ancestorDocumentId != null && it.extension != null
        }.groupBy { requireNotNull(it.ancestorDocumentId) to requireNotNull(it.extension).lowercase(Locale.ROOT) }
    private val byAncestor: Map<String, List<ActiveManualMapping>> =
        records.filter { it.scopeKind == ManualMappingScope.Ancestor.name && it.ancestorDocumentId != null }
            .groupBy { requireNotNull(it.ancestorDocumentId) }
    private val rootRules: List<ActiveManualMapping> =
        records.filter { it.scopeKind == ManualMappingScope.Root.name }

    sealed interface Resolution {
        data class Selected(val record: ActiveManualMapping) : Resolution
        data object Conflict : Resolution
        data object None : Resolution
    }

    /**
     * Resolves manual mappings in strict precedence:
     * exact file (`Source`) > nearest folder+extension (`AncestorExtension`) > nearest folder (`Ancestor`) > `Root`.
     */
    fun resolve(documentId: String, extension: String?, ancestorDocumentIds: List<String>): Resolution {
        choose(bySource[documentId])?.let { return it }
        if (extension != null) {
            val lowerExt = extension.lowercase(Locale.ROOT)
            for (ancestorDocId in ancestorDocumentIds) {
                choose(byAncestorExt[ancestorDocId to lowerExt])?.let { return it }
            }
        }
        for (ancestorDocId in ancestorDocumentIds) {
            choose(byAncestor[ancestorDocId])?.let { return it }
        }
        choose(rootRules)?.let { return it }
        return Resolution.None
    }

    private fun choose(candidates: List<ActiveManualMapping>?): Resolution? {
        if (candidates.isNullOrEmpty()) return null
        val distinctPlatforms = candidates.map { it.selectedPlatformId }.distinct()
        return if (distinctPlatforms.size > 1) Resolution.Conflict
        else Resolution.Selected(candidates.minBy { it.mappingId })
    }

    companion object {
        val EMPTY = PartitionManualMappingIndex(emptyList())

        private fun computeDigest(records: List<ActiveManualMapping>): String {
            if (records.isEmpty()) return ""
            val md = MessageDigest.getInstance("SHA-256")
            for (r in records.sortedBy { it.mappingId }) {
                md.update(r.mappingId.toByteArray(Charsets.UTF_8))
                md.update(0)
                md.update(r.mappingRevision.toString().toByteArray(Charsets.UTF_8))
                md.update(0)
                md.update(r.scopeKind.toByteArray(Charsets.UTF_8))
                md.update(0)
                md.update((r.ancestorDocumentId ?: "").toByteArray(Charsets.UTF_8))
                md.update(0)
                md.update((r.extension ?: "").toByteArray(Charsets.UTF_8))
                md.update(0)
                md.update(r.selectedPlatformId.toByteArray(Charsets.UTF_8))
                md.update(0)
            }
            return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
    }
}

/** Classified output for one walked partition, ready for atomic bulk SQLite commit. */
internal data class ClassifiedPartition(
    val walked: WalkedPartition,
    val games: List<ClassifiedPartitionFile>,
    val descriptorEdges: List<ScanPartitionDescriptorEdgeRow>,
    val eagerFileOpens: Int,
)

internal data class ClassifiedPartitionFile(
    val file: PartitionObservedFile,
    val platformId: String?,
    val classification: String,
    val disposition: String,
    val reason: String?,
    val mappingId: String?,
    val mappingRevision: Long?,
    val suppressedByDocumentId: String?,
    val headerState: String,
    val headerPlatformId: String?,
    val headerTitle: String?,
)

/**
 * Per-partition classifier (Project Warp Speed).
 *
 * Applies exact GoldenAge Retro recognition rules ([PlatformRecognition], [NonGameFiles],
 * [PendingLibraryEntries1201], manual mappings, and scoped `.cue`/`.m3u`/`.gdi` descriptor suppression)
 * completely in-memory per partition. Defers unambiguous cartridge header reads so first scan performs
 * zero cartridge file opens while keeping ambiguous (`NeedsPlatform`) header sniffing active.
 */
internal object PartitionClassifier {
    private const val MAX_DESCRIPTOR_BYTES = 1_048_576

    suspend fun classify(
        root: PartitionRootSpec,
        walked: WalkedPartition,
        registeredPlatforms: Set<String>,
        manualMappings: PartitionManualMappingIndex,
        bytesReader: PartitionBytesReader?,
        deferUnambiguousHeaders: Boolean = true,
        isStopped: () -> Boolean = { false },
    ): ClassifiedPartition {
        var opens = 0

        // O(1) in-RAM indices for sibling lookup, ancestor document-ID chain, and scoped descriptor resolution
        val dirParentMap = HashMap<String, String?>(walked.directories.size)
        val childDirsByParent = HashMap<String, MutableList<PartitionObservedDir>>()
        for (d in walked.directories) {
            dirParentMap[d.documentId] = d.parentDocumentId
            val parent = d.parentDocumentId ?: root.treeDocumentId
            childDirsByParent.getOrPut(parent) { mutableListOf() }.add(d)
        }
        val childFilesByParent = HashMap<String, MutableList<PartitionObservedFile>>()
        val siblingNamesByParent = HashMap<String, MutableSet<String>>()
        for (f in walked.files) {
            val parent = f.parentDocumentId ?: walked.folderDocumentId
            childFilesByParent.getOrPut(parent) { mutableListOf() }.add(f)
            siblingNamesByParent.getOrPut(parent) { HashSet() }.add(f.displayName)
        }

        fun ancestorDocIds(file: PartitionObservedFile): List<String> {
            val ids = mutableListOf<String>()
            var cur = file.parentDocumentId
            var guard = 0
            while (cur != null && guard++ < PartitionedFolderWalker.MAX_SUBTREE_DEPTH) {
                ids += cur
                if (cur == root.treeDocumentId) break
                cur = dirParentMap[cur]
            }
            if (ids.lastOrNull() != root.treeDocumentId) ids += root.treeDocumentId
            return ids
        }

        // Resolve relative descriptor locator segments inside this partition's in-RAM tree
        fun resolveRelativeFile(baseDirDocId: String, segments: List<String>): PartitionObservedFile? {
            var currentDir = baseDirDocId
            for (i in 0 until segments.lastIndex) {
                val seg = segments[i]
                val dirs = childDirsByParent[currentDir] ?: return null
                val exact = dirs.filter { it.displayName == seg }
                val matched = when {
                    exact.size == 1 -> exact[0]
                    exact.isEmpty() -> {
                        val ci = dirs.filter { it.displayName.equals(seg, ignoreCase = true) }
                        if (ci.size == 1) ci[0] else return null
                    }
                    else -> return null
                }
                currentDir = matched.documentId
            }
            val fileSeg = segments.last()
            val files = childFilesByParent[currentDir] ?: return null
            val exact = files.filter { it.displayName == fileSeg }
            return when {
                exact.size == 1 -> exact[0]
                exact.isEmpty() -> {
                    val ci = files.filter { it.displayName.equals(fileSeg, ignoreCase = true) }
                    if (ci.size == 1) ci[0] else null
                }
                else -> null
            }
        }

        // Step 1: Scoped descriptor parsing (only if this partition actually contains .cue/.m3u/.gdi files)
        val descriptorPass = parsePartitionDescriptors(
            root = root,
            walked = walked,
            bytesReader = bytesReader,
            resolveRelativeFile = ::resolveRelativeFile,
            isStopped = isStopped,
        )
        opens += descriptorPass.opens

        // Step 2: Classify every file inside this partition
        val classified = ArrayList<ClassifiedPartitionFile>(walked.files.size)
        for (file in walked.files) {
            if (isStopped()) throw CancellationException("Stopped")
            val (entry, fileOpens) = classifySingleFile(
                root = root,
                walked = walked,
                file = file,
                registeredPlatforms = registeredPlatforms,
                manualMappings = manualMappings,
                bytesReader = bytesReader,
                deferUnambiguousHeaders = deferUnambiguousHeaders,
                siblingNamesByParent = siblingNamesByParent,
                ancestorDocIds = ::ancestorDocIds,
                descriptors = descriptorPass,
            )
            opens += fileOpens
            classified += entry
        }

        return ClassifiedPartition(
            walked = walked,
            games = classified,
            descriptorEdges = descriptorPass.descriptorEdges,
            eagerFileOpens = opens,
        )
    }

    private data class DescriptorPassResult(
        val descriptorEdges: List<ScanPartitionDescriptorEdgeRow>,
        val descriptorReason: Map<String, String>,
        val suppressedBy: Map<String, String>,
        val cueDataTrackFile: Map<String, Triple<PartitionObservedFile, Long, String>>,
        val opens: Int,
    )

    private suspend fun parsePartitionDescriptors(
        root: PartitionRootSpec,
        walked: WalkedPartition,
        bytesReader: PartitionBytesReader?,
        resolveRelativeFile: (String, List<String>) -> PartitionObservedFile?,
        isStopped: () -> Boolean,
    ): DescriptorPassResult {
        val descriptorEdges = mutableListOf<ScanPartitionDescriptorEdgeRow>()
        val descriptorReason = HashMap<String, String>()
        val suppressedBy = HashMap<String, String>()
        val cueDataTrackFile = HashMap<String, Triple<PartitionObservedFile, Long, String>>()
        var opens = 0
        if (walked.descriptorCount <= 0L || bytesReader == null) {
            return DescriptorPassResult(descriptorEdges, descriptorReason, suppressedBy, cueDataTrackFile, 0)
        }
        val descriptorFiles = walked.files.filter {
            DescriptorEligibility.grammarForDisplayName(it.displayName) != null
        }
        for (desc in descriptorFiles) {
            if (isStopped()) throw CancellationException("Stopped")
            if (desc.sizeBytes > MAX_DESCRIPTOR_BYTES) {
                descriptorReason[desc.documentId] = DescriptorUnresolvedReason.LimitReached.name
                continue
            }
            opens++
            val bytes = bytesReader.readPrefix(root, desc.documentId, MAX_DESCRIPTOR_BYTES + 1)
            if (bytes == null) {
                descriptorReason[desc.documentId] = DescriptorUnresolvedReason.ReadUnavailable.name
                continue
            }
            if (bytes.size > MAX_DESCRIPTOR_BYTES) {
                descriptorReason[desc.documentId] = DescriptorUnresolvedReason.LimitReached.name
                continue
            }
            when (val parsed = DescriptorSyntaxReader.read(desc.displayName, bytes)) {
                is DescriptorSyntaxReadResult.Parsed -> {
                    val baseDir = desc.parentDocumentId ?: walked.folderDocumentId
                    val syntax = parsed.syntax
                    var allQualified = true
                    val resolvedTargets = mutableListOf<PartitionObservedFile>()
                    syntax.locators.forEachIndexed { ordinal, locator ->
                        val segments = descriptorReferenceSegments(locator)
                        val target = if (segments != null) resolveRelativeFile(baseDir, segments) else null
                        val validTarget = target?.takeUnless { it.documentId == desc.documentId }
                        val isChildDesc = validTarget != null &&
                            DescriptorEligibility.grammarForDisplayName(validTarget.displayName) != null
                        descriptorEdges += ScanPartitionDescriptorEdgeRow(
                            rootId = root.rootId,
                            partitionKey = walked.partitionKey,
                            parentDocumentId = desc.documentId,
                            ordinal = ordinal.toLong(),
                            targetDocumentId = validTarget?.documentId,
                            role = if (isChildDesc) "descriptor" else "member",
                            qualified = if (validTarget != null) 1L else 0L,
                        )
                        if (validTarget != null) resolvedTargets += validTarget else allQualified = false
                    }
                    if (allQualified) {
                        for (target in resolvedTargets) {
                            suppressedBy.putIfAbsent(target.documentId, desc.documentId)
                        }
                        if (syntax.format == DescriptorSyntaxFormat.Cue) {
                            val dataTrack = DiscImageReader.dataTrack(syntax)
                            if (dataTrack != null) {
                                val (track, offset) = dataTrack
                                val segments = descriptorReferenceSegments(syntax.locators[track.memberOrdinal])
                                val member = segments?.let { resolveRelativeFile(baseDir, it) }
                                if (member != null && member.documentId != desc.documentId) {
                                    cueDataTrackFile[desc.documentId] = Triple(member, offset, track.mode)
                                }
                            }
                        }
                    } else {
                        descriptorReason[desc.documentId] = DescriptorUnresolvedReason.OwnershipUnresolved.name
                    }
                }
                DescriptorSyntaxReadResult.LimitReached ->
                    descriptorReason[desc.documentId] = DescriptorUnresolvedReason.LimitReached.name
                DescriptorSyntaxReadResult.InvalidStructure ->
                    descriptorReason[desc.documentId] = DescriptorUnresolvedReason.InvalidStructure.name
                DescriptorSyntaxReadResult.ReferenceIneligible ->
                    descriptorReason[desc.documentId] = DescriptorUnresolvedReason.ReferenceIneligible.name
                DescriptorSyntaxReadResult.UnsupportedFormat ->
                    descriptorReason[desc.documentId] = DescriptorUnresolvedReason.UnsupportedFormat.name
            }
        }
        return DescriptorPassResult(descriptorEdges, descriptorReason, suppressedBy, cueDataTrackFile, opens)
    }

    private suspend fun classifySingleFile(
        root: PartitionRootSpec,
        walked: WalkedPartition,
        file: PartitionObservedFile,
        registeredPlatforms: Set<String>,
        manualMappings: PartitionManualMappingIndex,
        bytesReader: PartitionBytesReader?,
        deferUnambiguousHeaders: Boolean,
        siblingNamesByParent: Map<String, Set<String>>,
        ancestorDocIds: (PartitionObservedFile) -> List<String>,
        descriptors: DescriptorPassResult,
    ): Pair<ClassifiedPartitionFile, Int> {
        val name = file.displayName
        val descReason = descriptors.descriptorReason[file.documentId]
        val isDescriptor = DescriptorEligibility.grammarForDisplayName(name) != null
        if (NonGameFiles.unpublished(name) && !isDescriptor) {
            return ClassifiedPartitionFile(
                file = file, platformId = null, classification = "NonGameFile", disposition = "ignored",
                reason = null, mappingId = null, mappingRevision = null, suppressedByDocumentId = null,
                headerState = "NotApplicable", headerPlatformId = null, headerTitle = null,
            ) to 0
        }

        val ext = PlatformRecognition.extensionOf(name)
        val mappingRes = manualMappings.resolve(file.documentId, ext, ancestorDocIds(file))
        val selectedMapping = (mappingRes as? PartitionManualMappingIndex.Resolution.Selected)?.record
        val mappingConflict = mappingRes is PartitionManualMappingIndex.Resolution.Conflict
        val mappedPlatform = selectedMapping?.selectedPlatformId?.takeIf { it in registeredPlatforms }
        val mappingUnavailable = selectedMapping != null && mappedPlatform == null

        val parentDoc = file.parentDocumentId ?: walked.folderDocumentId
        val isNonGame = !isDescriptor && selectedMapping == null && !mappingConflict && run {
            if (PlatformRecognition.nonGame(name, file.ancestors) != null) true
            else {
                val siblings = siblingNamesByParent[parentDoc].orEmpty()
                val candidates = NonGameFiles.companionSiblings(name)
                if (candidates.isEmpty()) false
                else {
                    val present = candidates.filterTo(HashSet()) { c ->
                        siblings.any { it.equals(c, ignoreCase = true) }
                    }
                    NonGameFiles.discCompanion(name, present)
                }
            }
        }

        // A broken descriptor needs review. A folder name or track header cannot repair its
        // references. Preserve explicit mappings and the descriptor's diagnostic independently.
        val allowAutomatic = selectedMapping == null && !mappingConflict && !isNonGame && descReason == null
        val formatReader = FormatReaders.forName(name)
        val folderDecision = if (allowAutomatic) {
            PlatformRecognition.decide(name, file.ancestors)
        } else null

        var headerPlatform: String? = null
        var headerState = "NotApplicable"
        var opens = 0
        if (allowAutomatic) {
            val recognised = folderDecision as? PlatformRecognitionResult.Recognised
            if (recognised != null && deferUnambiguousHeaders) {
                headerState = if (formatReader != null) "Deferred" else "NotApplicable"
            } else if (
                bytesReader != null &&
                (formatReader != null || descriptors.cueDataTrackFile.containsKey(file.documentId))
            ) {
                val cueTarget = descriptors.cueDataTrackFile[file.documentId]
                val evidence = if (cueTarget != null) {
                    opens++
                    val prefix = bytesReader.readPrefix(
                        root, cueTarget.first.documentId, DiscImageReader.REQUIRED_PREFIX_BYTES, cueTarget.second,
                    )
                    prefix?.let { DiscImageReader.readTrack(it, cueTarget.third) }
                } else if (formatReader != null) {
                    opens++
                    val prefix = bytesReader.readPrefix(root, file.documentId, formatReader.prefixBytes, 0L)
                    prefix?.let { formatReader.read(it, file.sizeBytes) }
                } else null
                if (evidence != null &&
                    evidence.status == AutomaticClassification.ValidatedEvidence.Status.Validated &&
                    evidence.platformIds.size == 1 &&
                    evidence.platformIds[0] in registeredPlatforms
                ) {
                    headerPlatform = evidence.platformIds[0]
                    headerState = "Verified"
                }
            }
        }

        val recognisedPair: Pair<String, String>? =
            if (allowAutomatic && headerPlatform == null) {
                val rec = folderDecision as? PlatformRecognitionResult.Recognised
                if (rec != null && rec.platformId in registeredPlatforms) {
                    val cls = if (rec.mismatchFolderPlatform != null) "FolderMismatch" else rec.tier.name
                    rec.platformId to cls
                } else null
            } else null

        val finalPlatform = mappedPlatform ?: headerPlatform ?: recognisedPair?.first
        val finalClassification = when {
            mappingConflict -> "MappingConflict"
            mappingUnavailable -> "MappingUnavailable"
            selectedMapping != null -> "ManualMapping"
            headerPlatform != null -> "ValidatedReader"
            isNonGame -> "NonGameFile"
            recognisedPair != null -> recognisedPair.second
            else -> "NeedsPlatform"
        }
        val suppressor = descriptors.suppressedBy[file.documentId]
        val finalDisposition = when {
            suppressor != null && descReason == null -> "suppressed"
            descReason != null || mappingConflict || mappingUnavailable -> "review"
            isNonGame -> "ignored"
            else -> "visible"
        }
        return ClassifiedPartitionFile(
            file = file,
            platformId = finalPlatform,
            classification = finalClassification,
            disposition = finalDisposition,
            reason = descReason,
            mappingId = selectedMapping?.mappingId,
            mappingRevision = selectedMapping?.mappingRevision,
            suppressedByDocumentId = if (finalDisposition == "suppressed") suppressor else null,
            headerState = headerState,
            headerPlatformId = headerPlatform,
            headerTitle = null,
        ) to opens
    }
}
