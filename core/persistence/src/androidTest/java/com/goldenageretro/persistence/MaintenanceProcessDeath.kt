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
import android.os.Build
import android.os.Process
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Owned-emulator, synthetic maintenance recovery cuts for INV-37/90/91/95.
 * The kill phase deliberately has no close/finally: a fresh process must reconcile the exact
 * inspected request. Verification closes on failure but removes fixtures only after success.
 * Database policy checks do not imply SQLite atomicity for this filesystem protocol.
 */
internal class MaintenanceProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object {
        private const val MARKER_LIMIT = 8192
        private const val ARCHIVE_LIMIT = 73728
        private const val ORIGINAL_SIZE = 64 * 1024
        private const val BASE_REVISION = 2L
        private const val LATER_REVISION = 3L
        private val metadataCuts = listOf(
            "PriorSelectorTemporarySynced", "PreparedReceiptTemporarySynced", "AppliedReceiptTemporarySynced",
        )
        val cuts = listOf(
            metadataCuts[0], "MaintenanceArchiveSynced", "MaintenanceArchived", metadataCuts[1],
            "RecoveryBeforeManifest", "ManifestTemporarySynced", "RecoveryAfterManifest",
            "BeforeMaintenanceUnlink1", "AfterMaintenanceUnlink1", "AfterMaintenanceUnlink2",
            "AfterMaintenanceUnlink3", "AfterMaintenanceUnlink4", "MaintenanceCleared", metadataCuts[2],
            "RecoveryAfterReceipt", "AfterDurableReply",
        )
        // Independent oracle for every observed hook, including the three unselected before-unlinks.
        private val hookOrder = cuts.flatMap { cut ->
            if (cut in listOf("AfterMaintenanceUnlink2", "AfterMaintenanceUnlink3", "AfterMaintenanceUnlink4")) {
                listOf(cut.replace("After", "Before"), cut)
            } else listOf(cut)
        }
    }

    private val original = ByteArray(ORIGINAL_SIZE) { (it % 251).toByte() }
    private val damagedSelector = "synthetic damaged maintenance selector".toByteArray(Charsets.UTF_8)
    private val rawRecords = linkedMapOf(
        "retirement.record" to ByteArray(8192) { 2 },
        "retirement.record.tmp" to ByteArray(8192) { 3 },
        "retirement-stop.record" to ByteArray(16384) { 4 },
        "retirement-stop.record.tmp" to ByteArray(16384) { 5 },
    )

    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "persistence-test-maintenance-death-$session.db"
    private fun root(session: UUID) = DatabaseGenerations.directory(context, name(session))
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "maintenance-death-$session.json")
    private fun target(session: UUID, operation: UUID) = DatabaseGenerations.database(root(session), operation)
    private fun beside(target: File, name: String) = File(requireNotNull(target.parentFile), name)
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun exact(file: File, bytes: ByteArray) {
        check(file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) {
            "Unexpected fixture bytes: ${file.name}"
        }
    }

    private fun policy(value: WriterPolicy) {
        check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal")
    }

    private fun save(session: UUID, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8)
        check(bytes.size <= MARKER_LIMIT)
        FileOutputStream(marker(session)).use { it.write(bytes); it.fd.sync() }
    }

    // The marker captures the inspected identity; verification never substitutes a fresh choice.
    private fun encode(request: MaintenanceRecoveryRequest): JSONObject {
        val choice = request.choice
        val source = choice.source
        val records = JSONArray()
        for (record in choice.records) {
            val i = record.identity
            records.put(JSONArray().put(record.name).put(i.device).put(i.inode).put(i.bytes)
                .put(i.modified).put(i.changed).put(i.mode).put(i.sha256))
        }
        return JSONObject().put("operation", request.operationId.toString()).put("namespace", source.namespace)
            .put("physical", requireNotNull(source.physicalGeneration).toString()).put("schema", source.schema)
            .put("logical", requireNotNull(source.logicalGeneration).toString()).put("revision", source.revision)
            .put("fingerprint", source.fingerprint).put("selector", source.selectorToken)
            .put("root", JSONArray().put(choice.root.device).put(choice.root.inode)).put("records", records)
    }

    private fun decode(data: JSONObject): MaintenanceRecoveryRequest {
        val directory = data.getJSONArray("root")
        check(directory.length() == 2)
        val records = data.getJSONArray("records")
        check(records.length() == rawRecords.size)
        val source = RecoveryCandidate(data.getString("namespace"), UUID.fromString(data.getString("physical")),
            data.getInt("schema"), UUID.fromString(data.getString("logical")), data.getLong("revision"),
            data.getString("fingerprint"), data.getString("selector"), RecoveryReadability.Readable)
        val choice = MaintenanceRecoveryChoice(source, DirectoryIdentity(directory.getLong(0), directory.getLong(1)),
            (0 until records.length()).map { index ->
                val r = records.getJSONArray(index)
                check(r.length() == 8 && r.getString(0) == rawRecords.keys.elementAt(index))
                GenerationFile(r.getString(0), MetadataIdentity(r.getLong(1), r.getLong(2), r.getLong(3),
                    r.getLong(4), r.getLong(5), r.getInt(6), r.getString(7)))
            })
        return MaintenanceRecoveryRequest(UUID.fromString(data.getString("operation")), choice)
    }

    /** Validates dispatch before touching a namespace; the host independently checks owned AVD identity. */
    suspend fun run(session: UUID, cut: String, phase: String) {
        check(cut in cuts && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, cut) else verify(session, cut)
    }

    private suspend fun prepare(session: UUID, store: DurableStore): UUID {
        val initial = store.snapshot()
        val assets = store.assets()
        val imported = AssetImportRequest(initial.generation, id(session, "import"), original.size.toLong(), initial.epoch)
        assets.stage(imported, ByteArrayInputStream(original))
        val asset = requireNotNull(assets.register(imported).assetId)
        val art = EditCommand(initial.generation, initial.epoch, id(session, "art"), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(asset), imported.operationId),
                FieldEdit(SettingKey.ManualCover, 0, FieldValue.Unset)))
        check(store.edit(art) == EditResult.Durable(art.operationId, 1))
        val preference = EditCommand(initial.generation, initial.epoch, id(session, "preference"), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(false))))
        check(store.edit(preference) == EditResult.Durable(preference.operationId, BASE_REVISION))
        return asset
    }

    private suspend fun kill(session: UUID, cut: String) {
        check(!root(session).exists() && !marker(session).exists())
        val store = DurableStore.open(context, name(session))
        val asset = prepare(session, store)
        val before = store.snapshot()
        policy(before.writerPolicy)
        val source = store.inspectRecovery().candidates.single()
        check(source.schema == DatabaseGenerations.VERSION && source.revision == BASE_REVISION && source.readability == RecoveryReadability.Readable)
        File(root(session), "active.record").writeBytes(damagedSelector)
        rawRecords.forEach { (name, bytes) -> File(root(session), name).writeBytes(bytes) }
        val choice = store.inspectMaintenanceRecovery().choices.single { it.source.physicalGeneration == source.physicalGeneration }
        check(choice.source.fingerprint == source.fingerprint)
        val request = MaintenanceRecoveryRequest(id(session, "recovery"), choice)
        val data = JSONObject().put("format", 1).put("family", "MaintenanceRecovery").put("session", session.toString())
            .put("cut", cut).put("pid", Process.myPid()).put("api", Build.VERSION.SDK_INT)
            .put("abi", Build.SUPPORTED_ABIS.first()).put("asset", asset.toString()).put("epoch", before.epoch)
            .put("request", encode(request)).put("sync", before.writerPolicy.synchronous).put("fk", before.writerPolicy.foreignKeys)
            .put("journal", before.writerPolicy.journal).put("sqlite", before.writerPolicy.sqliteVersion)
            .put("reached", false).put("acknowledged", false)
        save(session, data)
        val steps = mutableListOf<String>()
        var metadataWrites = 0
        var unlinks = 0
        fun terminate() {
            check(steps == hookOrder.take(hookOrder.indexOf(cut) + 1))
            data.put("reached", true).put("steps", JSONArray(steps))
            save(session, data)
            trace("MAINTENANCE_CUT_REACHED session=$session family=MaintenanceRecovery cut=$cut pid=${Process.myPid()} sourceWriter=${before.writerPolicy}")
            Process.killProcess(Process.myPid())
            error("Process.killProcess returned")
        }
        UpgradeProbe.onStep = { step ->
            val label = when (step) {
                UpgradeStep.RecoveryMetadataTemporarySynced -> metadataCuts[metadataWrites++]
                UpgradeStep.BeforeMaintenanceUnlink -> "BeforeMaintenanceUnlink${unlinks + 1}"
                UpgradeStep.AfterMaintenanceUnlink -> "AfterMaintenanceUnlink${++unlinks}"
                else -> step.name
            }
            steps += label
            if (label == cut) terminate()
        }
        val result = store.recoverMaintenance(request)
        check(result.operationId == request.operationId && result.revision == BASE_REVISION)
        check(cut == "AfterDurableReply")
        data.put("acknowledged", true)
        steps += cut
        terminate()
    }

    private fun remaining(session: UUID, removed: Int) {
        rawRecords.entries.forEachIndexed { index, entry ->
            val file = File(root(session), entry.key)
            if (index < removed) check(!file.exists()) else exact(file, entry.value)
        }
    }

    private fun protectedSource(session: UUID, request: MaintenanceRecoveryRequest) {
        val source = request.choice.source
        check(DatabaseGenerations.fingerprint(target(session, requireNotNull(source.physicalGeneration)), DatabaseGenerations.VERSION) == source.fingerprint)
        exact(File(context.noBackupFilesDir,
            "assets-${root(session).name.removePrefix("database-")}/objects/${hash(original)}/original.blob"), original)
    }

    private fun archive(target: File, request: MaintenanceRecoveryRequest, temporary: Boolean = false,
        records: Map<String, ByteArray> = rawRecords, priorSelector: ByteArray = damagedSelector) {
        val file = beside(target, "maintenance-archive.record" + if (temporary) ".tmp" else "")
        check(file.isFile && file.length() in 1..ARCHIVE_LIMIT)
        val lines = file.readText(Charsets.UTF_8).split('\n')
        check(lines.size == 3 && lines.last().isEmpty() && hash(lines[0].toByteArray(Charsets.UTF_8)) == lines[1])
        val body = JSONObject(lines[0])
        check(body.getInt("version") == 1 && body.getString("operation") == request.operationId.toString())
        val saved = body.getJSONObject("originals")
        check(saved.length() == records.size)
        records.forEach { (name, bytes) -> check(Base64.decode(saved.getString(name), Base64.NO_WRAP).contentEquals(bytes)) }
        exact(beside(target, "prior-selector.record"), priorSelector)
    }

    private fun reachedState(session: UUID, cut: String, request: MaintenanceRecoveryRequest) {
        val index = cuts.indexOf(cut)
        val published = index >= cuts.indexOf("RecoveryAfterManifest")
        if (published) {
            val manifest = DatabaseGenerations.readManifest(File(root(session), "active.record"))
            check(manifest.active == request.operationId && manifest.fence == request.operationId)
        } else exact(File(root(session), "active.record"), damagedSelector)
        val removed = when {
            cut.startsWith("AfterMaintenanceUnlink") -> cut.last().digitToInt()
            index >= cuts.indexOf("MaintenanceCleared") -> rawRecords.size
            else -> 0
        }
        remaining(session, removed)
        protectedSource(session, request)
        val target = target(session, request.operationId)
        if (cut == "PriorSelectorTemporarySynced") exact(beside(target, "prior-selector.record.tmp"), damagedSelector)
        else archive(target, request, cut == "MaintenanceArchiveSynced")
        val receiptFile = beside(target, "recovery.record")
        if (index < cuts.indexOf("RecoveryBeforeManifest")) check(!receiptFile.exists())
        else {
            val receipt = DatabaseRecovery.readReceipt(receiptFile)
            check(receipt.request == DatabaseRecovery.requestDigest(request.choice.source, request.choice))
            check(receipt.revision == BASE_REVISION && receipt.applied == (index >= cuts.indexOf("RecoveryAfterReceipt")))
        }
    }

    private suspend fun reconcile(store: DurableStore, operation: UUID, cut: String) {
        val slot = when (cut) {
            "PriorSelectorTemporarySynced" -> MetadataSlot(MetadataKind.PriorSelector, operation)
            "PreparedReceiptTemporarySynced", "AppliedReceiptTemporarySynced" -> MetadataSlot(MetadataKind.Receipt, operation)
            "ManifestTemporarySynced" -> MetadataSlot(MetadataKind.Selector)
            else -> return
        }
        val inventory = store.inspectRecoveryMetadata()
        check(!inventory.truncated && inventory.unsafe.isEmpty() && inventory.unsafeGenerations.isEmpty())
        val pending = inventory.pending.single { it.slot == slot }
        // Root retirement temporary slots are the original evidence, never reconciliation targets.
        check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.Removed)
        check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.AlreadyAbsent)
    }

    private suspend fun restored(store: DurableStore, session: UUID, asset: UUID, later: Boolean): StoreSnapshot {
        val state = store.snapshot()
        policy(state.writerPolicy)
        check(state.revision == if (later) LATER_REVISION else BASE_REVISION)
        for (key in SettingKey.entries) {
            val expected = when (key) {
                SettingKey.Wallpaper -> FieldState(FieldValue.Asset(asset), 1)
                SettingKey.ManualCover -> FieldState(null, 1)
                SettingKey.ReducedMotion -> FieldState(FieldValue.BooleanValue(later), if (later) LATER_REVISION else BASE_REVISION)
                else -> FieldState(null, 0)
            }
            check(state.fields[key] == expected) { "Recovered field differs: $key" }
        }
        val history = listOfNotNull(if (later) id(session, "later") else null, id(session, "preference"), id(session, "art"))
        check(store.undoHistory().map { it.operationId } == history)
        check(store.assets().protection(asset).references[AssetOwnerKind.Current] == 1L)
        return state
    }

    private suspend fun advance(store: DurableStore, session: UUID, asset: UUID) {
        val state = restored(store, session, asset, later = false)
        val command = EditCommand(state.generation, state.epoch, id(session, "later"), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, BASE_REVISION, FieldValue.BooleanValue(true))))
        check(store.edit(command) == EditResult.Durable(command.operationId, LATER_REVISION))
    }

    private fun retainedCandidate(target: File): Map<File, String> = listOf(
        "database.db", "prior-selector.record", "maintenance-archive.record", "maintenance-archive.record.tmp",
    ).map { beside(target, it) }.filter { it.isFile }.associateWith { hash(it.readBytes()) }

    private suspend fun recoveryRequired(block: suspend () -> Unit) {
        var refused = false
        try { block() } catch (_: DatabaseRecoveryRequired) { refused = true }
        check(refused) { "Expected explicit recovery requirement" }
    }

    private suspend fun verify(session: UUID, cut: String) {
        val marker = marker(session)
        check(marker.isFile && marker.length() in 1..MARKER_LIMIT)
        val data = JSONObject(marker.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getString("family") == "MaintenanceRecovery")
        check(data.getString("session") == session.toString() && data.getString("cut") == cut && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getInt("api") == Build.VERSION.SDK_INT)
        check(data.getString("abi") == Build.SUPPORTED_ABIS.first() && data.getBoolean("acknowledged") == (cut == "AfterDurableReply"))
        val steps = data.getJSONArray("steps")
        check(steps.length() <= hookOrder.size)
        check((0 until steps.length()).map { steps.getString(it) } == hookOrder.take(hookOrder.indexOf(cut) + 1))
        policy(WriterPolicy(data.getLong("sync"), data.getLong("fk"), data.getString("journal"), data.getString("sqlite")))
        val originalRequest = decode(data.getJSONObject("request"))
        check(originalRequest.operationId == id(session, "recovery") && originalRequest.choice.source.namespace == root(session).name)
        check(originalRequest.choice.source.schema == DatabaseGenerations.VERSION && originalRequest.choice.source.revision == BASE_REVISION)
        reachedState(session, cut, originalRequest)
        val store = DurableStore.open(context, name(session))
        try {
            if (cuts.indexOf(cut) < cuts.indexOf("RecoveryAfterManifest")) {
                recoveryRequired { store.snapshot() }
                reachedState(session, cut, originalRequest)
            }
            verifyRecovery(store, session, cut, data, originalRequest)
            trace("MAINTENANCE_VERIFIED session=$session family=MaintenanceRecovery cut=$cut oldPid=${data.getInt("pid")} newPid=${Process.myPid()} sourcePreserved=true archiveExact=true unlinkOrder=true metadataPolicy=true exactRetry=true laterIntentPreserved=true historicalReplay=true steps=$steps")
        } finally { store.close() }
        deleteTestDatabase(context, name(session))
        check(marker.delete())
    }

    private suspend fun verifyRecovery(store: DurableStore, session: UUID, cut: String, data: JSONObject,
        originalRequest: MaintenanceRecoveryRequest) {
        store.inspectRecovery()
        val index = cuts.indexOf(cut)
        if (index in cuts.indexOf("RecoveryAfterManifest") until cuts.indexOf("RecoveryAfterReceipt")) {
            check(store.inspectMaintenanceRecovery().pending == originalRequest)
        }
        reconcile(store, originalRequest.operationId, cut)
        var request = originalRequest
        val incomplete = index < cuts.indexOf("RecoveryBeforeManifest")
        var abandoned = emptyMap<File, String>()
        if (incomplete) {
            recoveryRequired { store.recoverMaintenance(request) }
            remaining(session, 0)
            protectedSource(session, originalRequest)
            abandoned = retainedCandidate(target(session, request.operationId))
            val source = request.choice.source.physicalGeneration
            request = MaintenanceRecoveryRequest(id(session, "fresh-recovery"),
                store.inspectMaintenanceRecovery().choices.single { it.source.physicalGeneration == source })
        }
        val asset = UUID.fromString(data.getString("asset"))
        // Once all original slots are gone, normal edits are safe before lost-reply repair.
        val advancedBeforeRetry = index >= cuts.indexOf("AfterMaintenanceUnlink4")
        if (advancedBeforeRetry) {
            store.cancelRecoveryInspection()
            advance(store, session, asset)
            store.inspectRecovery()
        }
        val result = store.recoverMaintenance(request)
        check(result.operationId == request.operationId && result.revision == BASE_REVISION)
        val state = restored(store, session, asset, advancedBeforeRetry)
        check(state.generation == result.logicalGeneration && state.generation != request.choice.source.logicalGeneration)
        check(state.epoch == data.getLong("epoch") + 1)
        remaining(session, rawRecords.size)
        archive(target(session, request.operationId), request)
        check(DatabaseRecovery.readReceipt(beside(target(session, request.operationId), "recovery.record")).applied)
        if (!advancedBeforeRetry) advance(store, session, asset)
        val kept = restored(store, session, asset, later = true)
        store.inspectRecovery()
        check(store.recoverMaintenance(request) == result)
        check(store.snapshot() == kept)
        verifyLaterMaintenance(store, session, asset, request, result)
        protectedSource(session, originalRequest)
        abandoned.forEach { (file, fingerprint) -> check(file.isFile && hash(file.readBytes()) == fingerprint) }
        trace("MAINTENANCE_POLICY cut=$cut reopenedWriter=${state.writerPolicy} advancedBeforeRetry=$advancedBeforeRetry incompleteRetained=$incomplete")
    }

    private suspend fun verifyLaterMaintenance(store: DurableStore, session: UUID, asset: UUID,
        request: MaintenanceRecoveryRequest, result: RecoveryApplied) {
        store.inspectRecovery()
        val active = target(session, request.operationId)
        val fingerprint = DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION)
        val selector = File(root(session), "active.record").readBytes()
        val laterFile = File(root(session), "retirement.record")
        val laterBytes = "distinct later maintenance".toByteArray(Charsets.UTF_8)
        laterFile.writeBytes(laterBytes)
        check(store.recoverMaintenance(request) == result)
        exact(laterFile, laterBytes)
        exact(File(root(session), "active.record"), selector)
        check(DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION) == fingerprint)
        store.inspectRecovery()
        val laterRequest = MaintenanceRecoveryRequest(id(session, "later-recovery"),
            store.inspectMaintenanceRecovery().choices.single { it.source.physicalGeneration == request.operationId })
        val laterResult = store.recoverMaintenance(laterRequest)
        check(laterResult.revision == LATER_REVISION && laterResult.logicalGeneration != result.logicalGeneration)
        val latest = restored(store, session, asset, later = true)
        check(latest.generation == laterResult.logicalGeneration)
        store.inspectRecovery()
        val latestSelector = File(root(session), "active.record").readBytes()
        val latestFingerprint = DatabaseGenerations.fingerprint(target(session, laterRequest.operationId), DatabaseGenerations.VERSION)
        check(store.recoverMaintenance(request) == result)
        exact(File(root(session), "active.record"), latestSelector)
        check(DatabaseGenerations.fingerprint(target(session, laterRequest.operationId), DatabaseGenerations.VERSION) == latestFingerprint)
        check(DatabaseGenerations.fingerprint(active, DatabaseGenerations.VERSION) == fingerprint && !laterFile.exists())
        check(store.snapshot() == latest)
        archive(active, request)
        archive(target(session, laterRequest.operationId), laterRequest,
            records = mapOf(laterFile.name to laterBytes), priorSelector = selector)
    }
}
