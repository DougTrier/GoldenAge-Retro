/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import com.goldenageretro.persistence.AutomaticClassification.ValidatedEvidence
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One pinned reader and the rule that may select it. Readers are pure: bytes in, evidence out. */
internal data class FormatReader(val ruleId: String, val readerId: String, val readerVersion: String,
    val prefixBytes: Int, val read: (ByteArray, Long) -> ValidatedEvidence)

/** Shipped reader table. A rule absent here has no reader, and its files keep only suffix hints. */
internal object FormatReaders {
    private val gameBoy = listOf("cartridge.gb", "cartridge.gbc").map {
        FormatReader(it, GameBoyHeaderReader.READER_ID, GameBoyHeaderReader.READER_VERSION,
            GameBoyHeaderReader.REQUIRED_PREFIX_BYTES, GameBoyHeaderReader::read)
    }
    private val nes = FormatReader("cartridge.nes", NesHeaderReader.READER_ID, NesHeaderReader.READER_VERSION,
        NesHeaderReader.REQUIRED_PREFIX_BYTES, NesHeaderReader::read)
    private val gba = FormatReader("cartridge.gba", GbaHeaderReader.READER_ID, GbaHeaderReader.READER_VERSION,
        GbaHeaderReader.REQUIRED_PREFIX_BYTES, GbaHeaderReader::read)
    private val snes = listOf("cartridge.sfc", "cartridge.smc").map {
        FormatReader(it, SnesHeaderReader.READER_ID, SnesHeaderReader.READER_VERSION,
            SnesHeaderReader.REQUIRED_PREFIX_BYTES, SnesHeaderReader::read)
    }
    // Disc images by what is inside them (IMP-32.19, INV-785): a CHD's metadata and first sectors, an ISO's marks.
    /** A CHD: read by its prefix, then at its data track when that follows audio (INV-804). */
    const val CHD_RULE = "container.chd"
    private val chd = FormatReader(CHD_RULE, DiscImageReader.READER_ID, DiscImageReader.READER_VERSION,
        DiscImageReader.REQUIRED_PREFIX_BYTES, DiscImageReader::readChd)
    private val iso = FormatReader("shared.iso", DiscImageReader.READER_ID, DiscImageReader.READER_VERSION,
        DiscImageReader.REQUIRED_PREFIX_BYTES, DiscImageReader::readIso)
    /** A cue sheet's game, read through its first data track (INV-791); the sheet's own bytes never prove a system. */
    const val CUE_RULE = "descriptor.cue"
    val cue = FormatReader(CUE_RULE, DiscImageReader.CUE_READER_ID, DiscImageReader.CUE_READER_VERSION,
        DiscImageReader.CUE_SHEET_BYTES) { _, _ -> DiscImageReader.cueDeferred() }
    val BY_RULE: Map<String, FormatReader> = (gameBoy + nes + gba + snes + chd + iso + cue).associateBy { it.ruleId }

    /** The reader for [displayName]'s longest known suffix, or null when that rule has none. */
    fun forName(displayName: String?): FormatReader? =
        displayName?.let(ClassificationRules::match)?.let { BY_RULE[it.ruleId] }
}

/** Stored evidence, decoded strictly. See docs/critical/PLATFORM-EVIDENCE.md Part B. */
internal data class SourceFormatEvidence(val rootId: String, val documentId: String, val observationDigest: String,
    val ruleId: String, val readerId: String, val readerVersion: String, val status: ValidatedEvidence.Status,
    val platformIds: List<String>, val evidenceRevision: Long) {
    fun asValidated() = ValidatedEvidence(readerId, readerVersion, platformIds, status)
}

internal object SourceFormatEvidenceCodec {
    const val MAX_PLATFORMS = 16
    private val STORED = setOf(ValidatedEvidence.Status.Validated, ValidatedEvidence.Status.UnsupportedVersion,
        ValidatedEvidence.Status.InvalidStructure)

    /** Null when [evidence] may not be stored: transient outcomes, or platforms that break the shape. */
    fun encode(evidence: ValidatedEvidence): Pair<String, String>? {
        if (evidence.status !in STORED) return null
        val platforms = evidence.platformIds
        if (evidence.status != ValidatedEvidence.Status.Validated) return if (platforms.isEmpty()) evidence.status.name to "" else null
        if (platforms.size !in 1..MAX_PLATFORMS || platforms != platforms.sorted() || platforms.toSet().size != platforms.size ||
            !platforms.all(PlatformRegistry::wellFormed)) return null
        return evidence.status.name to platforms.joinToString("|")
    }

    /** Null for anything [encode] could not have produced. */
    fun decodePlatforms(status: String, text: String): Pair<ValidatedEvidence.Status, List<String>>? {
        val decoded = STORED.singleOrNull { it.name == status } ?: return null
        val platforms = if (text.isEmpty()) emptyList() else text.split('|')
        return if (encode(ValidatedEvidence("", "", platforms, decoded)) == (status to text)) decoded to platforms else null
    }
}

internal sealed interface SourceFormatEvidenceResult {
    data class Recorded(val value: SourceFormatEvidence) : SourceFormatEvidenceResult
    data class AlreadyRecorded(val value: SourceFormatEvidence) : SourceFormatEvidenceResult
    data object StoreChanged : SourceFormatEvidenceResult
    data object ObservationChanged : SourceFormatEvidenceResult
    data object EvidenceIneligible : SourceFormatEvidenceResult
    data object ConstraintRefused : SourceFormatEvidenceResult
}

internal class SourceFormatEvidenceMalformed : RuntimeException()

/** Store-owned derived evidence. It holds no assignment, mapping, identity or publication authority. */
internal class SourceFormatEvidenceStore(private val store: DurableStore, internal val ownerGeneration: UUID) {

    data class Pending(val observation: ScanObservation, val reader: FormatReader, val evidence: ValidatedEvidence)
    private class BatchRefused : RuntimeException()

    /** Records what [reader] proved about [observation] under the exact current action and receipt. */
    suspend fun record(action: ScanActionSnapshot, receipt: ScanPublicationReceipt, observation: ScanObservation,
        reader: FormatReader, evidence: ValidatedEvidence): SourceFormatEvidenceResult {
        val caller = currentCoroutineContext()
        val item = Pending(observation, reader, evidence)
        val (status, platforms) = eligible(item) ?: return SourceFormatEvidenceResult.EvidenceIneligible
        return try { store.assetTransaction { meta ->
            caller.ensureActive()
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction SourceFormatEvidenceResult.StoreChanged
            try { DescriptorBatchTransactions.fence(this, action, receipt) }
            catch (_: DescriptorBatchRejected) { return@assetTransaction SourceFormatEvidenceResult.ObservationChanged }
            recordCurrent(this, caller, receipt, item, status, platforms)
        } } catch (_: SourceFormatEvidenceMalformed) { SourceFormatEvidenceResult.ConstraintRefused }
        catch (_: android.database.SQLException) { SourceFormatEvidenceResult.ConstraintRefused }
    }

    /**
     * Short writer batches share only the action/receipt fence. The durable write changes evidence rows and
     * their evidence epoch, never the action, root, receipts or completed observations proved by the fence.
     * Any irregular result rolls the attempt back and replays the original addressed writes in the same order.
     * No Android provider operation runs on this connection.
     */
    suspend fun recordOrdinaryBatch(action: ScanActionSnapshot, receipt: ScanPublicationReceipt,
        items: List<Pending>, writeBudgetMs: Long): List<SourceFormatEvidenceResult> {
        require(items.size in 1..MAX_WRITE_GROUP && items.none { it.reader.ruleId == FormatReaders.CUE_RULE })
        if (items.size == 1) return strictRecords(action, receipt, items)
        val prepared = items.map { eligible(it) ?: return strictRecords(action, receipt, items) }
        val caller = currentCoroutineContext()
        val result = try { store.formatBatchTransaction { meta ->
            caller.ensureActive()
            if (meta.generation != ownerGeneration.toString()) throw BatchRefused()
            val start = android.os.SystemClock.elapsedRealtime()
            DescriptorBatchTransactions.fence(this, action, receipt)
            buildList<SourceFormatEvidenceResult> {
                for ((index, item) in items.withIndex()) {
                    caller.ensureActive()
                    if (index > 0 && android.os.SystemClock.elapsedRealtime() - start >= writeBudgetMs) {
                        ScanTrace.detail("format.budget_stops")
                        break
                    }
                    val (status, platforms) = prepared[index]
                    val result = recordCurrent(this@formatBatchTransaction, caller, receipt, item, status, platforms)
                    if (result !is SourceFormatEvidenceResult.Recorded &&
                        result !is SourceFormatEvidenceResult.AlreadyRecorded) throw BatchRefused()
                    add(result)
                }
                caller.ensureActive()
            }
        } } catch (_: BatchRefused) { null }
        catch (_: DescriptorBatchRejected) { null }
        catch (_: SourceFormatEvidenceMalformed) { null }
        catch (_: android.database.SQLException) { null }
        return result ?: strictRecords(action, receipt, items)
    }

    private suspend fun strictRecords(action: ScanActionSnapshot, receipt: ScanPublicationReceipt,
        items: List<Pending>): List<SourceFormatEvidenceResult> = buildList {
        for ((observation, reader, evidence) in items) {
            val result = record(action, receipt, observation, reader, evidence)
            add(result)
            if (result == SourceFormatEvidenceResult.StoreChanged || result == SourceFormatEvidenceResult.ObservationChanged) break
        }
    }

    private fun eligible(item: Pending): Pair<String, String>? {
        val (observation, reader, evidence) = item
        if (evidence.readerId != reader.readerId || evidence.readerVersion != reader.readerVersion ||
            FormatReaders.forName(observation.displayName) != reader) return null
        return SourceFormatEvidenceCodec.encode(evidence)
    }

    private suspend fun recordCurrent(db: PooledConnection, caller: kotlin.coroutines.CoroutineContext,
        receipt: ScanPublicationReceipt, item: Pending, status: String, platforms: String): SourceFormatEvidenceResult {
        val (observation, reader, evidence) = item
        val current = try { CompletedScanObservationQueries.current(db, receipt, observation.documentId) }
            catch (_: CompletedObservationRejected) { null }
        // A sheet's evidence comes only from the cue reader, and that reader records only for a sheet (INV-791).
        val sheet = reader.ruleId == FormatReaders.CUE_RULE
        if (current?.metadata != observation || (current.descriptorGrammar == DescriptorEligibilityFormat.Cue) != sheet ||
            (!sheet && current.descriptorGrammar != null)) return SourceFormatEvidenceResult.ObservationChanged
        val digest = digest(observation)
        val value = SourceFormatEvidence(receipt.rootId, observation.documentId, digest, reader.ruleId, reader.readerId,
            reader.readerVersion, evidence.status, evidence.platformIds, 1)
        val existing = stored(db, receipt.rootId, observation.documentId)
        if (existing != null && existing.copy(evidenceRevision = 1) == value) return SourceFormatEvidenceResult.AlreadyRecorded(existing)
        val written = if (existing == null) {
            db.usePrepared("INSERT INTO source_format_evidence(rootId,documentId,observationDigest,ruleId,readerId,readerVersion,status,platformIds,evidenceRevision) VALUES (?,?,?,?,?,?,?,?,1)") {
                bind(it, value, status, platforms); it.step()
            }
            value
        } else {
            if (existing.evidenceRevision >= Long.MAX_VALUE - 1) return SourceFormatEvidenceResult.ConstraintRefused
            db.usePrepared("UPDATE source_format_evidence SET observationDigest=?3,ruleId=?4,readerId=?5,readerVersion=?6,status=?7,platformIds=?8,evidenceRevision=?9 WHERE rootId=?1 AND documentId=?2 AND evidenceRevision=?10") {
                bind(it, value, status, platforms); it.bindLong(9, existing.evidenceRevision + 1); it.bindLong(10, existing.evidenceRevision); it.step()
            }
            value.copy(evidenceRevision = existing.evidenceRevision + 1)
        }
        if (db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L)
            throw android.database.sqlite.SQLiteConstraintException("Format evidence write not acknowledged")
        if (stored(db, receipt.rootId, observation.documentId) != written)
            throw android.database.sqlite.SQLiteConstraintException("Format evidence readback mismatch")
        caller.ensureActive()
        return SourceFormatEvidenceResult.Recorded(written)
    }

    private fun bind(statement: androidx.sqlite.SQLiteStatement, value: SourceFormatEvidence, status: String, platforms: String) {
        statement.bindText(1, value.rootId); statement.bindText(2, value.documentId); statement.bindText(3, value.observationDigest)
        statement.bindText(4, value.ruleId); statement.bindText(5, value.readerId); statement.bindText(6, value.readerVersion)
        statement.bindText(7, status); statement.bindText(8, platforms)
    }

    companion object {
        const val MAX_WRITE_GROUP = 16

        suspend fun forStore(store: DurableStore) = SourceFormatEvidenceStore(store, store.snapshot().generation)

        fun digest(observation: ScanObservation): String = descriptorObservationEvidenceDigest(observation.documentId,
            observation.parentDocumentId, observation.mimeType, observation.displayName, observation.sizeBytes,
            observation.lastModifiedMillis, observation.flags)

        /**
         * The stored row, or null when none exists. Malformed retained bytes throw rather than read as
         * missing, so corruption is surfaced instead of silently degrading to "no evidence".
         */
        suspend fun stored(db: PooledConnection, rootId: String, documentId: String): SourceFormatEvidence? =
            db.usePrepared("SELECT observationDigest,ruleId,readerId,readerVersion,status,platformIds,evidenceRevision," +
                "typeof(observationDigest),typeof(ruleId),typeof(readerId),typeof(readerVersion),typeof(status),typeof(platformIds),typeof(evidenceRevision) " +
                "FROM source_format_evidence WHERE rootId=? AND documentId=?") {
                it.bindText(1, rootId); it.bindText(2, documentId)
                if (!it.step()) return@usePrepared null
                if ((7..12).any { index -> it.getText(index) != "text" } || it.getText(13) != "integer") throw SourceFormatEvidenceMalformed()
                val digest = it.getText(0); val rule = it.getText(1); val readerId = it.getText(2); val version = it.getText(3)
                val revision = it.getLong(6)
                val decoded = SourceFormatEvidenceCodec.decodePlatforms(it.getText(4), it.getText(5)) ?: throw SourceFormatEvidenceMalformed()
                if (digest.length != 64 || digest.any { c -> c !in '0'..'9' && c !in 'a'..'f' } || revision !in 1 until Long.MAX_VALUE ||
                    rule.isBlank() || rule.length > 64 || readerId.isBlank() || readerId.length > 64 || version.isBlank() || version.length > 16)
                    throw SourceFormatEvidenceMalformed()
                SourceFormatEvidence(rootId, documentId, digest, rule, readerId, version, decoded.first, decoded.second, revision)
            }

        /**
         * Evidence usable for [observation] right now: same digest, and the reader the shipped table
         * currently names for its rule at the same version. Anything else is treated as absent.
         */
        suspend fun current(db: PooledConnection, rootId: String, observation: ScanObservation): SourceFormatEvidence? {
            val stored = stored(db, rootId, observation.documentId) ?: return null
            val reader = FormatReaders.forName(observation.displayName) ?: return null
            return stored.takeIf { it.observationDigest == digest(observation) && it.ruleId == reader.ruleId &&
                it.readerId == reader.readerId && it.readerVersion == reader.readerVersion }
        }
    }
}
