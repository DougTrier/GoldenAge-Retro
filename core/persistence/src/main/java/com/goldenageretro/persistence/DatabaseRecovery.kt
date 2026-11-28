/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal enum class RecoveryReadability { Readable, UnsupportedSchema, Invalid, Retiring, MetadataPending }
internal data class RecoveryCandidate(
    val namespace: String,
    val physicalGeneration: UUID?, // null is the fixed legacy file, never an arbitrary path.
    val schema: Int?,
    val logicalGeneration: UUID?,
    val revision: Long?,
    val fingerprint: String?,
    val selectorToken: String,
    val readability: RecoveryReadability,
)
internal data class RecoveryInventory(val candidates: List<RecoveryCandidate>, val truncated: Boolean)
internal data class RecoveryApplied(val operationId: UUID, val logicalGeneration: UUID, val revision: Long)

/** Store-owned, explicit recovery only. Inspection never picks the newest-looking directory. */
internal object DatabaseRecovery {
    /** [schema] is the fingerprint's schema (GARREC2), or null for a legacy GARREC1 receipt (baseline 194). */
    internal data class Receipt(val request: String, val logical: UUID, val revision: Long, val previous: UUID,
        val fingerprint: String, val applied: Boolean, val schema: Int?)

    suspend fun inspect(context: Context, name: String, reviewMaintenance: Boolean = false): RecoveryInventory = withContext(Dispatchers.IO) {
        val root = DatabaseGenerations.directory(context, name)
        val rootExists = DatabaseGenerations.exists(root)
        if (rootExists) check(OsConstants.S_ISDIR(Os.lstat(root.path).st_mode))
        val token = selectorToken(root)
        val candidates = mutableListOf<RecoveryCandidate>()
        val legacy = context.getDatabasePath(name)
        if (DatabaseGenerations.exists(legacy)) candidates += inspectFile(root, legacy, null, token)
        if (!rootExists) return@withContext RecoveryInventory(candidates.toList(), false)
        var truncated = false
        var metadataPending = RetirementStop.blocksInspection(root) || DatabaseGenerations.exists(File(root, "retirement.record.tmp"))
        val retiring = if (metadataPending) null else try { GenerationRetirement.pendingGeneration(root) }
            catch (_: Exception) { metadataPending = true; null }
        if (reviewMaintenance) metadataPending = false
        Files.newDirectoryStream(root.toPath()).use { entries ->
            var inspectedEntries = 0
            var inspectedGenerations = 0
            for (entry in entries) {
                if (++inspectedEntries > 32) { truncated = true; break }
                val text = entry.fileName.toString()
                if (!text.startsWith("g-")) continue
                if (++inspectedGenerations > 8) { truncated = true; break }
                val id = try { UUID.fromString(text.removePrefix("g-")) } catch (_: IllegalArgumentException) { continue }
                if (text != "g-$id") continue
                candidates += if (metadataPending) RecoveryCandidate(root.name, id, null, null, null, null, token, RecoveryReadability.MetadataPending)
                    else if (!reviewMaintenance && id == retiring) RecoveryCandidate(root.name, id, null, null, null, null, token, RecoveryReadability.Retiring)
                    else inspectFile(root, DatabaseGenerations.database(root, id), id, token)
            }
        }
        RecoveryInventory(candidates.toList(), truncated)
    }

    suspend fun apply(context: Context, name: String, selected: RecoveryCandidate, operationId: UUID,
        maintenance: MaintenanceRecoveryChoice? = null): RecoveryApplied =
        applySelected(context, name, selected, operationId, maintenance, null)

    /** Only the fixed verified-start copy, never an arbitrary caller pathname or an inventory guess (750). */
    suspend fun applyKnownGood(context: Context, name: String, markers: File, operationId: UUID): RecoveryApplied {
        val copy = KnownGoodCopy.readable(context, name, markers)
        val root = DatabaseGenerations.directory(context, name)
        val selected = inspectFile(root, copy, null, selectorToken(root))
        check(selected.readability == RecoveryReadability.Readable)
        return applySelected(context, name, selected, operationId, null, copy)
    }

    private suspend fun applySelected(context: Context, name: String, selected: RecoveryCandidate, operationId: UUID,
        maintenance: MaintenanceRecoveryChoice?, knownGood: File?): RecoveryApplied =
        withContext(NonCancellable + Dispatchers.IO) {
            val root = DatabaseGenerations.directory(context, name)
            check(selected.namespace == root.name && selected.readability == RecoveryReadability.Readable)
            check(selected.physicalGeneration != operationId)
            DatabaseGenerations.makeDirectory(root)
            if (maintenance == null) GenerationRetirement.requireIdle(root)
            else check(maintenance.source == selected)
            val request = if (knownGood == null) requestDigest(selected, maintenance)
                else digest("known-good-copy750\n${requestDigest(selected, null)}".toByteArray(Charsets.UTF_8))
            val target = DatabaseGenerations.database(root, operationId)
            if (DatabaseGenerations.exists(requireNotNull(target.parentFile))) {
                check(OsConstants.S_ISDIR(Os.lstat(requireNotNull(target.parentFile).path).st_mode))
            }
            val receiptFile = File(requireNotNull(target.parentFile), "recovery.record")
            if (DatabaseGenerations.exists(receiptFile)) {
                val receipt = readReceipt(receiptFile)
                check(receipt.request == request) { "Recovery operation ID reused" }
                val active = activeId(root)
                if (receipt.applied || active == operationId) {
                    // A known past outcome must never republish over a later recovered generation.
                    if (!receipt.applied) {
                        DatabaseGenerations.regular(target)
                        DatabaseGenerations.validateSqlite(target)
                        val current = requireNotNull(metadata(target))
                        check(current.first == receipt.logical && current.second >= receipt.revision)
                        // Later edits may legitimately change its fingerprint. The active selector
                        // proves publication; synchronize it before repairing the lost acknowledgment.
                        DatabaseGenerations.synchronizeFile(File(root, "active.record"))
                        DatabaseGenerations.syncDirectory(root)
                        maintenance?.let { MaintenanceRecovery.finish(root, target, MaintenanceRecoveryRequest(operationId, it)) }
                        writeReceipt(receiptFile, receipt.copy(applied = true))
                    }
                    return@withContext RecoveryApplied(operationId, receipt.logical, receipt.revision)
                }
                // A prepared candidate is not proof of publication; require the original selection again.
                maintenance?.let { MaintenanceRecovery.validate(root, it) }
                revalidate(context, name, selected, knownGood)
                DatabaseGenerations.validateStage(context, target)
                val metadata = metadata(target)
                check(metadata == (receipt.logical to receipt.revision))
                RecoveryReceipts.verifyPrepared(target, receipt) // Its own schema only (baseline 194).
                publish(root, operationId, receiptFile, receipt, maintenance) {
                    maintenance?.let { MaintenanceRecovery.validate(root, it) }
                    revalidate(context, name, selected, knownGood)
                }
                return@withContext RecoveryApplied(operationId, receipt.logical, receipt.revision)
            }
            if (DatabaseGenerations.exists(requireNotNull(target.parentFile))) {
                throw DatabaseRecoveryRequired("Incomplete recovery attempt retained; inspect before retrying")
            }
            maintenance?.let { MaintenanceRecovery.validate(root, it) }
            val source = revalidate(context, name, selected, knownGood)
            requireCapacity(root)
            DatabaseGenerations.reserve(root, source)
            val previous = UUID.randomUUID()
            val snapshot = DatabaseGenerations.newDatabase(root, previous)
            DatabaseGenerations.vacuum(source, snapshot)
            DatabaseGenerations.validateSqlite(snapshot)
            check(DatabaseGenerations.fingerprint(snapshot, requireNotNull(selected.schema)) == selected.fingerprint)
            DatabaseGenerations.newDatabase(root, operationId)
            DatabaseGenerations.vacuum(snapshot, target)
            DatabaseGenerations.validateStage(context, target)
            check(DatabaseGenerations.fingerprint(target, requireNotNull(selected.schema)) == selected.fingerprint)
            val logical = UUID.randomUUID()
            rotateGeneration(target, logical)
            DatabaseGenerations.validateStage(context, target)
            val revision = metadata(target)?.second ?: error("Recovered metadata is missing")
            val receipt = prepared(request, logical, revision, previous, target)
            // Retain even a damaged old selector for diagnosis; only bounded bytes are accepted.
            boundedRead(File(root, "active.record"))?.let {
                durableWrite(File(requireNotNull(target.parentFile), "prior-selector.record"), it)
            }
            maintenance?.let { MaintenanceRecovery.prepare(root, target, MaintenanceRecoveryRequest(operationId, it)) }
            writeReceipt(receiptFile, receipt)
            publish(root, operationId, receiptFile, receipt, maintenance) {
                maintenance?.let { MaintenanceRecovery.validate(root, it) }
                revalidate(context, name, selected, knownGood)
            }
            RecoveryApplied(operationId, logical, revision)
        }

    /** A new prepared receipt, binding its fingerprint to the schema it was taken at (GARREC2, baseline 194). */
    private fun prepared(request: String, logical: UUID, revision: Long, previous: UUID, target: File): Receipt {
        val schema = DatabaseGenerations.VERSION
        return Receipt(request, logical, revision, previous, DatabaseGenerations.fingerprint(target, schema), false,
            schema)
    }

    private fun publish(root: File, id: UUID, receiptFile: File, receipt: Receipt,
        maintenance: MaintenanceRecoveryChoice?, validateSelection: () -> Unit) {
        UpgradeProbe.reached(UpgradeStep.RecoveryBeforeManifest)
        validateSelection()
        DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(id, receipt.previous,
            if (maintenance != null) id else UUID.randomUUID()))
        UpgradeProbe.reached(UpgradeStep.RecoveryAfterManifest)
        maintenance?.let { MaintenanceRecovery.finish(root, DatabaseGenerations.database(root, id), MaintenanceRecoveryRequest(id, it)) }
        writeReceipt(receiptFile, receipt.copy(applied = true))
        UpgradeProbe.reached(UpgradeStep.RecoveryAfterReceipt)
    }

    internal fun requestDigest(selected: RecoveryCandidate, maintenance: MaintenanceRecoveryChoice?): String {
        val original = "${selected.namespace}\n${selected.physicalGeneration ?: "legacy"}\n${selected.schema}\n${selected.fingerprint}\n${selected.selectorToken}\n"
        return digest((original + (maintenance?.let { "maintenance:${MaintenanceRecovery.token(it)}\n" } ?: "")).toByteArray())
    }

    private fun revalidate(context: Context, name: String, selected: RecoveryCandidate, knownGood: File?): File {
        val root = DatabaseGenerations.directory(context, name)
        if (selectorToken(root) != selected.selectorToken) throw DatabaseRecoveryRequired("Recovery selection is stale")
        val source = knownGood ?: selected.physicalGeneration?.let { DatabaseGenerations.database(root, it) }
            ?: context.getDatabasePath(name)
        val now = inspectFile(root, source, selected.physicalGeneration, selected.selectorToken)
        if (now != selected) throw DatabaseRecoveryRequired("Selected recovery source changed")
        return source
    }

    private fun inspectFile(root: File, file: File, id: UUID?, token: String): RecoveryCandidate {
        var version: Int? = null
        return try {
            DatabaseGenerations.regular(file)
            version = DatabaseGenerations.version(file)
            if (version !in 1..DatabaseGenerations.VERSION) RecoveryCandidate(root.name, id, version, null, null, null, token, RecoveryReadability.UnsupportedSchema)
            else {
                DatabaseGenerations.validateSqlite(file)
                val fingerprint = DatabaseGenerations.fingerprint(file, version)
                val metadata = metadata(file)
                RecoveryCandidate(root.name, id, version, metadata?.first, metadata?.second, fingerprint, token, RecoveryReadability.Readable)
            }
        } catch (_: Exception) {
            RecoveryCandidate(root.name, id, version, null, null, null, token, RecoveryReadability.Invalid)
        }
    }

    private fun metadata(file: File): Pair<UUID, Long>? = DatabaseGenerations.readOnly(file).use { db ->
        db.prepare("SELECT generation, revision FROM store_meta WHERE id = 1").use {
            if (!it.step()) null else UUID.fromString(it.getText(0)) to it.getLong(1).also { value -> check(value >= 0) }
        }
    }

    private fun rotateGeneration(file: File, logical: UUID) {
        BundledSQLiteDriver().open(file.path).use { db ->
            db.execSQL("PRAGMA synchronous = FULL")
            db.execSQL("PRAGMA foreign_keys = ON")
            val sync = db.prepare("PRAGMA synchronous").use { check(it.step()); it.getLong(0).also { value -> check(value == 2L) } }
            val foreignKeys = db.prepare("PRAGMA foreign_keys").use { check(it.step()); it.getLong(0).also { value -> check(value == 1L) } }
            val journal = db.prepare("PRAGMA journal_mode").use { check(it.step()); it.getText(0).also { value -> check(value == "wal") } }
            val sqlite = db.prepare("SELECT sqlite_version()").use { check(it.step()); it.getText(0) }
            TransactionProbe.reached(TransactionStep.BeforeBegin, WriterPolicy(sync, foreignKeys, journal, sqlite))
            db.execSQL("BEGIN IMMEDIATE")
            try {
                val epoch = db.prepare("SELECT epoch FROM store_meta WHERE id = 1").use { if (it.step()) it.getLong(0) else null }
                if (epoch == null) {
                    db.prepare("SELECT COUNT(*) FROM user_field").use { check(it.step() && it.getLong(0) == 0L) }
                    db.prepare("SELECT COUNT(*) FROM operation_receipt").use { check(it.step() && it.getLong(0) == 0L) }
                    db.prepare("SELECT COUNT(*) FROM undo_operation").use { check(it.step() && it.getLong(0) == 0L) }
                    db.prepare("INSERT INTO store_meta VALUES(1, ?, 0, 1, 0, 0, 0)").use { it.bindText(1, logical.toString()); it.step() }
                } else {
                    check(epoch in 1 until Long.MAX_VALUE)
                    db.prepare("UPDATE store_meta SET generation = ?, epoch = ?, retiredThrough = ?, receiptCount = 0, receiptBytes = 0 WHERE id = 1").use {
                        it.bindText(1, logical.toString()); it.bindLong(2, epoch + 1); it.bindLong(3, epoch); it.step()
                    }
                }
                db.execSQL("DELETE FROM operation_receipt")
                val navigationEpoch = db.prepare("SELECT epoch FROM navigation_meta WHERE id = 1").use {
                    if (it.step()) it.getLong(0) else null
                }
                if (navigationEpoch != null) {
                    check(navigationEpoch in 1 until Long.MAX_VALUE)
                    db.prepare("UPDATE navigation_meta SET epoch = ?, retiredThrough = ?, receiptCount = 0, receiptBytes = 0 WHERE id = 1").use {
                        it.bindLong(1, navigationEpoch + 1); it.bindLong(2, navigationEpoch); it.step()
                    }
                } else {
                    db.prepare("SELECT COUNT(*) FROM navigation_checkpoint").use { check(it.step() && it.getLong(0) == 0L) }
                }
                db.execSQL("DELETE FROM navigation_receipt")
                val providerEpoch = db.prepare("SELECT epoch FROM provider_meta WHERE id=1").use {
                    if (it.step()) it.getLong(0) else null
                }
                if (providerEpoch != null) {
                    check(providerEpoch in 1 until Long.MAX_VALUE)
                    db.prepare("UPDATE provider_meta SET epoch=?,retiredThrough=?,receiptCount=0,receiptBytes=0 WHERE id=1").use {
                        it.bindLong(1, providerEpoch + 1); it.bindLong(2, providerEpoch); it.step()
                    }
                } else {
                    db.prepare("SELECT COUNT(*) FROM provider_connection").use { check(it.step() && it.getLong(0) == 0L) }
                }
                db.execSQL("DELETE FROM provider_receipt")
                // Explicit recovery retains nonsecret intent but never revives raw credential authority.
                db.execSQL("UPDATE provider_connection SET vaultId=NULL,secretGeneration=NULL,secretRevision=NULL," +
                    "referenceStoreGeneration=NULL,referenceOperation=NULL,referenceRevision=NULL,referenceExpectedRevision=NULL")
                db.execSQL("COMMIT")
            } catch (error: Exception) { db.execSQL("ROLLBACK"); throw error }
            db.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use {
                check(it.step() && it.getLong(0) == 0L && it.getLong(1) == 0L && it.getLong(2) == 0L)
            }
        }
        DatabaseGenerations.synchronizeFile(file)
        DatabaseGenerations.syncDirectory(requireNotNull(file.parentFile))
    }

    private fun requireCapacity(root: File) {
        Files.newDirectoryStream(root.toPath()).use { entries ->
            var count = 0
            for (entry in entries) if (entry.fileName.toString().startsWith("g-") && ++count > 6) {
                throw DatabaseRecoveryRequired("Recovery reserve full; generations retained for explicit cleanup")
            }
        }
    }
    private fun activeId(root: File): UUID? = try {
        DatabaseGenerations.readManifest(File(root, "active.record")).active
    } catch (_: Exception) { null }

    internal fun selectorToken(root: File): String {
        val pointer = boundedRead(File(root, "active.record"))
        val marker = DatabaseGenerations.exists(File(root, "published.marker"))
        return digest((if (pointer == null) byteArrayOf(0) else byteArrayOf(1) + pointer) + if (marker) byteArrayOf(1) else byteArrayOf(0))
    }
    internal fun boundedRead(file: File, limit: Int = 1024): ByteArray? {
        require(limit in 1..MaintenanceRecovery.ARCHIVE_LIMIT)
        if (!DatabaseGenerations.exists(file)) return null
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return try {
            FileInputStream(fd).use { input ->
                check(OsConstants.S_ISREG(Os.fstat(fd).st_mode))
                val buffer = ByteArray(limit + 1)
                var total = 0
                while (total < buffer.size) {
                    val count = input.read(buffer, total, buffer.size - total)
                    if (count < 0) break
                    total += count
                }
                if (total > limit) throw DatabaseRecoveryRequired("Recovery metadata exceeds its bound")
                buffer.copyOf(total)
            }
        } finally {
            Os.close(fd)
        }
    }
    private fun durableWrite(file: File, bytes: ByteArray) {
        check(bytes.size <= 1024)
        val parent = requireNotNull(file.parentFile)
        check(OsConstants.S_ISDIR(Os.lstat(parent.path).st_mode))
        // One reserved slot per record. An interrupted write remains explicit, never accumulates.
        val temporary = File(parent, "${file.name}.tmp")
        val fd = Os.open(temporary.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        try {
            FileOutputStream(fd).use { it.write(bytes); Os.fsync(fd) }
        } finally {
            Os.close(fd)
        }
        UpgradeProbe.reached(UpgradeStep.RecoveryMetadataTemporarySynced)
        Os.rename(temporary.path, file.path)
        DatabaseGenerations.syncDirectory(parent)
    }
    /** Writes [receipt] in its own format (baseline 194): a legacy receipt stays GARREC1, a new one is GARREC2. */
    private fun writeReceipt(file: File, receipt: Receipt) = durableWrite(file, RecoveryReceipts.encode(receipt))
    internal fun readReceipt(file: File): Receipt = RecoveryReceipts.decode(requireNotNull(boundedRead(file)))
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
