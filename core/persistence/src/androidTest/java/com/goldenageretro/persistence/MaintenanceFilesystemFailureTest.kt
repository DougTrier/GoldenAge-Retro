/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

/**
 * Real filesystem refusals in disposable app-UID fixtures (INV-37/90/91/95).
 * Probes change fixture permissions, never manufacture the subject error. File.delete exposes
 * only a boolean refusal; those cases deliberately make no numeric errno claim.
 * Finally restores permissions/closes owners, while TestWatcher retains every failed fixture.
 */
@RunWith(AndroidJUnit4::class)
class MaintenanceFilesystemFailureTest {
    private enum class Fault(val syscall: String?, val unlink: Int = 0) {
        ArchiveCreateCollision("open"), ArchiveRename("rename"),
        PreparedReceiptCreate("open"), PreparedReceiptRename("rename"),
        Unlink1(null, 1), Unlink2(null, 2), Unlink3(null, 3), Unlink4(null, 4),
        AppliedReceiptCreate("open"), AppliedReceiptRename("rename");

        val incomplete get() = ordinal <= PreparedReceiptRename.ordinal
        val cleared get() = this == AppliedReceiptCreate || this == AppliedReceiptRename
    }

    companion object {
        private const val ORIGINAL_SIZE = 64 * 1024
        private const val ARCHIVE_LIMIT = 73728
        private const val PRIVATE_MODE = 448 // 0700.
        private const val DENIED_MODE = 320 // 0500: preserve read/search, deny parent mutation.
        private const val BASE_REVISION = 2L
        private const val LATER_REVISION = 3L
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val original = ByteArray(ORIGINAL_SIZE) { (it % 251).toByte() }
    private val damagedSelector = "synthetic damaged maintenance selector".toByteArray(Charsets.UTF_8)
    private val collision = "retained pre-existing uncommitted archive".toByteArray(Charsets.UTF_8)
    private val rawRecords = linkedMapOf(
        "retirement.record" to ByteArray(8192) { 2 }, "retirement.record.tmp" to ByteArray(8192) { 3 },
        "retirement-stop.record" to ByteArray(16384) { 4 }, "retirement-stop.record.tmp" to ByteArray(16384) { 5 },
    )
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var baseline: StoreSnapshot
    private lateinit var source: RecoveryCandidate
    private lateinit var asset: UUID
    private lateinit var originalCommand: EditCommand
    private lateinit var baselineUndo: List<UUID>
    private val laterOperation = UUID.randomUUID()

    @get:Rule val retainFailures = object : TestWatcher() {
        override fun succeeded(description: Description) { deleteTestDatabase(context, name) }
        override fun failed(error: Throwable, description: Description) {
            trace("MAINTENANCE_FS_RETAINED test=${description.methodName} database=${if (::name.isInitialized) name else "not-created"}")
        }
    }

    private fun trace(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0,
        Bundle().apply { putString("stream", "$text\n") })
    private fun root() = DatabaseGenerations.directory(context, name)
    private fun target(operation: UUID) = DatabaseGenerations.database(root(), operation)
    private fun beside(target: File, name: String) = File(requireNotNull(target.parentFile), name)
    private fun selector() = File(root(), "active.record")
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun exact(file: File, bytes: ByteArray) {
        check(file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) {
            "Unexpected fixture bytes: ${file.name}"
        }
    }

    @Before fun setup(): Unit = runBlocking {
        name = "persistence-test-maintenance-fs-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        val initial = store.snapshot()
        val assets = store.assets()
        val imported = AssetImportRequest(initial.generation, UUID.randomUUID(), original.size.toLong(), initial.epoch)
        assets.stage(imported, ByteArrayInputStream(original))
        asset = requireNotNull(assets.register(imported).assetId)
        originalCommand = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(asset), imported.operationId),
                FieldEdit(SettingKey.ManualCover, 0, FieldValue.Unset)))
        check(store.edit(originalCommand) == EditResult.Durable(originalCommand.operationId, 1))
        val preference = EditCommand(initial.generation, initial.epoch, UUID.randomUUID(), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(false))))
        check(store.edit(preference) == EditResult.Durable(preference.operationId, BASE_REVISION))
        baseline = store.snapshot()
        baselineUndo = store.undoHistory().map { it.operationId }
        check(baselineUndo == listOf(preference.operationId, originalCommand.operationId))
        source = store.inspectRecovery().candidates.single()
        check(source.schema == DatabaseGenerations.VERSION && source.revision == BASE_REVISION && source.readability == RecoveryReadability.Readable)
        selector().writeBytes(damagedSelector)
        rawRecords.forEach { (name, bytes) -> File(root(), name).writeBytes(bytes) }
    }

    @After fun close(): Unit = runBlocking {
        UpgradeProbe.onStep = {}
        if (::store.isInitialized) store.close()
    }

    private suspend fun request(physical: UUID = requireNotNull(source.physicalGeneration)) =
        MaintenanceRecoveryRequest(UUID.randomUUID(), store.inspectMaintenanceRecovery().choices.single {
            it.source.physicalGeneration == physical
        })

    private suspend fun reopen() {
        store.close()
        store = DurableStore.open(context, name)
    }

    private fun protectedSource() {
        check(DatabaseGenerations.fingerprint(target(requireNotNull(source.physicalGeneration)), DatabaseGenerations.VERSION) == source.fingerprint)
        exact(File(context.noBackupFilesDir,
            "assets-${root().name.removePrefix("database-")}/objects/${hash(original)}/original.blob"), original)
    }

    private fun remaining(removed: Int) {
        rawRecords.entries.forEachIndexed { index, entry ->
            val file = File(root(), entry.key)
            if (index < removed) check(!file.exists()) else exact(file, entry.value)
        }
    }

    private fun archive(request: MaintenanceRecoveryRequest, temporary: Boolean = false,
        records: Map<String, ByteArray> = rawRecords, prior: ByteArray = damagedSelector) {
        val target = target(request.operationId)
        val file = beside(target, "maintenance-archive.record" + if (temporary) ".tmp" else "")
        check(file.isFile && file.length() in 1..ARCHIVE_LIMIT)
        val lines = file.readText(Charsets.UTF_8).split('\n')
        check(lines.size == 3 && lines.last().isEmpty() && hash(lines[0].toByteArray(Charsets.UTF_8)) == lines[1])
        val body = JSONObject(lines[0])
        check(body.getInt("version") == 1 && body.getString("operation") == request.operationId.toString())
        val raw = body.getJSONObject("originals")
        check(raw.length() == records.size)
        records.forEach { (name, bytes) -> check(Base64.decode(raw.getString(name), Base64.NO_WRAP).contentEquals(bytes)) }
        exact(beside(target, "prior-selector.record"), prior)
    }

    private suspend fun inject(fault: Fault, request: MaintenanceRecoveryRequest) {
        val target = target(request.operationId)
        var restricted: File? = null
        var originalMode = 0
        var armed = false
        var metadataWrites = 0
        var beforeUnlinks = 0
        fun restrict(directory: File) {
            check(restricted == null && root().canonicalFile.parentFile == context.noBackupFilesDir.canonicalFile)
            check(directory.canonicalFile == root().canonicalFile || directory.canonicalFile == target.parentFile!!.canonicalFile)
            check(target.parentFile!!.canonicalFile.parentFile == root().canonicalFile)
            val stat = Os.lstat(directory.path)
            check(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
            originalMode = stat.st_mode and 511
            check(originalMode == PRIVATE_MODE)
            restricted = directory
            Os.chmod(directory.path, DENIED_MODE)
            check(Os.lstat(directory.path).st_mode and 511 == DENIED_MODE)
            armed = true
        }
        UpgradeProbe.onStep = { step ->
            if (step == UpgradeStep.RecoveryMetadataTemporarySynced) metadataWrites++
            if (step == UpgradeStep.BeforeMaintenanceUnlink) beforeUnlinks++
            when {
                fault == Fault.ArchiveCreateCollision && step == UpgradeStep.RecoveryMetadataTemporarySynced && metadataWrites == 1 -> {
                    val temporary = beside(target, "maintenance-archive.record.tmp")
                    check(!temporary.exists())
                    temporary.writeBytes(collision)
                    armed = true
                }
                fault == Fault.ArchiveRename && step == UpgradeStep.MaintenanceArchiveSynced -> restrict(requireNotNull(target.parentFile))
                fault == Fault.PreparedReceiptCreate && step == UpgradeStep.MaintenanceArchived -> restrict(requireNotNull(target.parentFile))
                fault == Fault.PreparedReceiptRename && step == UpgradeStep.RecoveryMetadataTemporarySynced && metadataWrites == 2 -> restrict(requireNotNull(target.parentFile))
                fault.unlink > 0 && step == UpgradeStep.BeforeMaintenanceUnlink && beforeUnlinks == fault.unlink -> restrict(root())
                fault == Fault.AppliedReceiptCreate && step == UpgradeStep.MaintenanceCleared -> restrict(requireNotNull(target.parentFile))
                fault == Fault.AppliedReceiptRename && step == UpgradeStep.RecoveryMetadataTemporarySynced && metadataWrites == 3 -> restrict(requireNotNull(target.parentFile))
            }
        }
        try {
            var refused = false
            try { store.recoverMaintenance(request) } catch (failure: ErrnoException) {
                check(armed && fault.unlink == 0)
                val errno = if (fault == Fault.ArchiveCreateCollision) OsConstants.EEXIST else OsConstants.EACCES
                check(failure.errno == errno && failure.message!!.startsWith("${fault.syscall} failed:"))
                trace("MAINTENANCE_FS_DENIED fault=$fault errno=${failure.errno} syscall=${fault.syscall} uid=${Process.myUid()}")
                refused = true
            } catch (failure: IllegalStateException) {
                check(armed && fault.unlink > 0 && failure.message == "Archived maintenance record could not be removed")
                check(Os.lstat(root().path).st_mode and 511 == DENIED_MODE)
                trace("MAINTENANCE_FS_DENIED fault=$fault deleteReturnedFalse=true parentMode=0500 uid=${Process.myUid()}")
                refused = true
            }
            check(refused && armed) { "Expected real filesystem refusal" }
        } finally {
            UpgradeProbe.onStep = {}
            restricted?.let {
                Os.chmod(it.path, originalMode)
                check(Os.lstat(it.path).st_mode and 511 == originalMode)
            }
        }
    }

    private suspend fun recoveryRequired(block: suspend () -> Unit) {
        var refused = false
        try { block() } catch (_: DatabaseRecoveryRequired) { refused = true }
        check(refused) { "Expected explicit recovery requirement" }
    }

    private suspend fun discardReceiptTemporary(request: MaintenanceRecoveryRequest) {
        val inventory = store.inspectRecoveryMetadata()
        check(!inventory.truncated && inventory.unsafe.isEmpty() && inventory.unsafeGenerations.isEmpty())
        val pending = inventory.pending.single { it.slot == MetadataSlot(MetadataKind.Receipt, request.operationId) }
        check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.Removed)
        check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.AlreadyAbsent)
    }

    private suspend fun semantic(later: Boolean, rotations: Long): StoreSnapshot {
        val current = store.snapshot()
        val fields = baseline.fields.toMutableMap()
        if (later) fields[SettingKey.ReducedMotion] = FieldState(FieldValue.BooleanValue(true), LATER_REVISION)
        check(current.fields == fields && current.revision == if (later) LATER_REVISION else BASE_REVISION)
        check(current.generation != baseline.generation && current.epoch == baseline.epoch + rotations)
        check(store.undoHistory().map { it.operationId } == (if (later) listOf(laterOperation) else emptyList()) + baselineUndo)
        check(store.assets().protection(asset).references[AssetOwnerKind.Current] == 1L)
        val policy = current.writerPolicy
        check(policy.synchronous == 2L && policy.foreignKeys == 1L && policy.journal == "wal")
        protectedSource()
        return current
    }

    private suspend fun advance() {
        val current = semantic(later = false, rotations = 1)
        val command = EditCommand(current.generation, current.epoch, laterOperation, SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, BASE_REVISION, FieldValue.BooleanValue(true))))
        check(store.edit(command) == EditResult.Durable(command.operationId, LATER_REVISION))
    }

    private suspend fun verifyFailure(fault: Fault, request: MaintenanceRecoveryRequest) {
        check(store.edit(originalCommand) == EditResult.RecoveryRequired)
        protectedSource()
        val target = target(request.operationId)
        val receipt = beside(target, "recovery.record")
        if (fault.incomplete) {
            exact(selector(), damagedSelector)
            remaining(0)
            check(!receipt.exists())
            if (fault == Fault.ArchiveCreateCollision) exact(beside(target, "maintenance-archive.record.tmp"), collision)
            else archive(request, temporary = fault == Fault.ArchiveRename)
        } else {
            val manifest = DatabaseGenerations.readManifest(selector())
            check(manifest.active == request.operationId && manifest.fence == request.operationId)
            remaining(if (fault.cleared) rawRecords.size else fault.unlink - 1)
            archive(request)
            val prepared = DatabaseRecovery.readReceipt(receipt)
            check(!prepared.applied && prepared.revision == BASE_REVISION)
            check(prepared.request == DatabaseRecovery.requestDigest(request.choice.source, request.choice))
        }
    }

    private suspend fun complete(fault: Fault, originalRequest: MaintenanceRecoveryRequest): Pair<MaintenanceRecoveryRequest, RecoveryApplied> {
        var selected = originalRequest
        if (fault.incomplete) {
            recoveryRequired { store.recoverMaintenance(selected) }
            if (fault == Fault.PreparedReceiptRename) {
                discardReceiptTemporary(selected)
                recoveryRequired { store.recoverMaintenance(selected) }
            }
            remaining(0)
            exact(selector(), damagedSelector)
            selected = request()
        } else if (fault == Fault.AppliedReceiptRename) {
            val temporary = beside(target(selected.operationId), "recovery.record.tmp")
            val pendingBytes = temporary.readBytes()
            val pointer = selector().readBytes()
            val fingerprint = DatabaseGenerations.fingerprint(target(selected.operationId), DatabaseGenerations.VERSION)
            var refused = false
            try { store.recoverMaintenance(selected) } catch (failure: ErrnoException) {
                check(failure.errno == OsConstants.EEXIST)
                refused = true
            }
            check(refused)
            exact(temporary, pendingBytes)
            exact(selector(), pointer)
            check(DatabaseGenerations.fingerprint(target(selected.operationId), DatabaseGenerations.VERSION) == fingerprint)
            discardReceiptTemporary(selected)
        }
        return selected to store.recoverMaintenance(selected)
    }

    private suspend fun historical(request: MaintenanceRecoveryRequest, result: RecoveryApplied) {
        val kept = semantic(later = true, rotations = 1)
        store.inspectRecovery()
        val active = target(request.operationId)
        val fingerprint = DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION)
        val pointer = selector().readBytes()
        val laterFile = File(root(), "retirement.record")
        val laterBytes = "distinct later maintenance".toByteArray(Charsets.UTF_8)
        laterFile.writeBytes(laterBytes)
        check(store.recoverMaintenance(request) == result)
        exact(laterFile, laterBytes)
        exact(selector(), pointer)
        check(store.snapshot() == kept && DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION) == fingerprint)
        store.inspectRecovery()
        val next = request(request.operationId)
        val nextResult = store.recoverMaintenance(next)
        check(nextResult.revision == LATER_REVISION && nextResult.logicalGeneration != result.logicalGeneration)
        val latest = semantic(later = true, rotations = 2)
        check(latest.generation == nextResult.logicalGeneration)
        store.inspectRecovery()
        val latestPointer = selector().readBytes()
        val latestFingerprint = DatabaseGenerations.fingerprint(target(next.operationId), DatabaseGenerations.VERSION)
        check(store.recoverMaintenance(request) == result)
        exact(selector(), latestPointer)
        check(store.snapshot() == latest && !laterFile.exists())
        check(DatabaseGenerations.fingerprint(target(next.operationId), DatabaseGenerations.VERSION) == latestFingerprint)
        check(DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION) == fingerprint)
        archive(request)
        archive(next, records = mapOf(laterFile.name to laterBytes), prior = pointer)
    }

    private suspend fun scenario(fault: Fault) {
        val originalRequest = request()
        inject(fault, originalRequest)
        verifyFailure(fault, originalRequest)
        // Only known candidate files; no arbitrary traversal or cleanup of uncommitted evidence.
        val abandoned = if (fault.incomplete) listOf("database.db", "prior-selector.record",
            "maintenance-archive.record", "maintenance-archive.record.tmp")
            .map { beside(target(originalRequest.operationId), it) }.filter { it.isFile }.associateWith { hash(it.readBytes()) }
        else emptyMap()
        reopen()
        if (fault.incomplete) recoveryRequired { store.snapshot() }
        else semantic(later = false, rotations = 1)
        if (fault.cleared) advance() // Newer intent exists before the first lost-reply repair.
        store.inspectRecovery()
        if (!fault.incomplete) check(store.inspectMaintenanceRecovery().pending == originalRequest)
        val (request, result) = complete(fault, originalRequest)
        check(result.operationId == request.operationId && result.revision == BASE_REVISION)
        val recovered = semantic(later = fault.cleared, rotations = 1)
        check(recovered.generation == result.logicalGeneration)
        remaining(rawRecords.size)
        archive(request)
        check(DatabaseRecovery.readReceipt(beside(target(request.operationId), "recovery.record")).applied)
        if (!fault.cleared) advance()
        val kept = semantic(later = true, rotations = 1)
        store.inspectRecovery()
        check(store.recoverMaintenance(request) == result && store.snapshot() == kept)
        historical(request, result)
        abandoned.forEach { (file, fingerprint) -> check(file.isFile && hash(file.readBytes()) == fingerprint) }
        reopen()
        val finalState = semantic(later = true, rotations = 2)
        trace("MAINTENANCE_FS_VERIFIED fault=$fault sourcePreserved=true rawArchiveExact=true abandonedPreserved=true metadataPolicy=true laterEditPreserved=true historicalReplay=true writer=${finalState.writerPolicy}")
    }

    @Test fun existingArchiveTemporaryIsRetained() = runBlocking { scenario(Fault.ArchiveCreateCollision) }
    @Test fun deniedArchiveRename() = runBlocking { scenario(Fault.ArchiveRename) }
    @Test fun deniedPreparedReceiptCreation() = runBlocking { scenario(Fault.PreparedReceiptCreate) }
    @Test fun deniedPreparedReceiptRename() = runBlocking { scenario(Fault.PreparedReceiptRename) }
    @Test fun deniedFirstMaintenanceUnlink() = runBlocking { scenario(Fault.Unlink1) }
    @Test fun deniedSecondMaintenanceUnlink() = runBlocking { scenario(Fault.Unlink2) }
    @Test fun deniedThirdMaintenanceUnlink() = runBlocking { scenario(Fault.Unlink3) }
    @Test fun deniedFourthMaintenanceUnlink() = runBlocking { scenario(Fault.Unlink4) }
    @Test fun deniedAppliedReceiptCreation() = runBlocking { scenario(Fault.AppliedReceiptCreate) }
    @Test fun deniedAppliedReceiptRename() = runBlocking { scenario(Fault.AppliedReceiptRename) }
}
