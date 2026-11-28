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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class FileDeathFamily {
    AssetPublication, AssetDiscard, GenerationRecovery;
    fun cuts(): List<String> = when (this) {
        AssetPublication -> listOf("AssetAfterReservation", "AssetAfterStage", "AssetAfterStageJournal",
            "AssetAfterBundleMove", "AssetAfterPublicationRename", "AssetAfterPublication", "AssetAfterCatalogInsert",
            "AssetAfterRegistrationCommit", "AfterDurableReply")
        AssetDiscard -> listOf("AssetAfterDiscardDecision", "AssetAfterStageDiscard", "AssetAfterDiscardCommit", "AfterDurableReply")
        GenerationRecovery -> listOf("RecoveryBeforeManifest", "ManifestTemporarySynced", "RecoveryAfterManifest",
            "RecoveryAfterReceipt", "AfterDurableReply")
    }
}

/** Test-only physical file/journal boundaries, each invoked in a separately killed/restarted process. */
internal class FileProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    private val original = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val candidate = ByteArray(96 * 1024) { ((it + 17) % 239).toByte() }
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "persistence-test-filekill-$session.db"
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "persistence-filekill-$session.json")
    private fun root(session: UUID) = DatabaseGenerations.directory(context, name(session))
    private fun assetsRoot(session: UUID) = File(context.noBackupFilesDir, "assets-${root(session).name.removePrefix("database-")}")
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun published(session: UUID, bytes: ByteArray) = File(assetsRoot(session), "objects/${hash(bytes)}/original.blob")
    private fun checkBytes(file: File, bytes: ByteArray) { check(file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) }
    private fun policy(value: WriterPolicy) { check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal") }
    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.flush(); it.fd.sync() }
    }
    private fun request(session: UUID, snapshot: StoreSnapshot, bytes: ByteArray, role: String = "subject") =
        AssetImportRequest(snapshot.generation, id(session, role), bytes.size.toLong(), snapshot.epoch)
    private fun selection(session: UUID, snapshot: StoreSnapshot, role: String, revision: Long, asset: UUID, import: UUID? = null) =
        EditCommand(snapshot.generation, snapshot.epoch, id(session, role), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, revision, FieldValue.Asset(asset), import)))
    private fun noSource() = object : ByteArrayInputStream(byteArrayOf()) {
        override fun read(b: ByteArray, off: Int, len: Int): Int = error("Retry must not reread source")
        override fun read(): Int = error("Retry must not reread source")
    }
    private fun expectedSlot(session: UUID, secondary: Boolean) = NavigationSlot(id(session, "workspace"),
        if (secondary) NavigationSurface.Secondary else NavigationSurface.Primary, CheckpointKind.Manual)
    private fun pane(secondary: Boolean) = PaneNavigation(ManualLocation(NavigationToken("manual.home"), 1, if (secondary) "right" else "left"))

    suspend fun run(session: UUID, family: FileDeathFamily, cut: String, phase: String) {
        check(cut in family.cuts() && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, family, cut) else verify(session, family, cut)
    }

    private suspend fun prepare(session: UUID, store: DurableStore): UUID {
        val initial = store.snapshot(); check(initial.revision == 0L); policy(initial.writerPolicy)
        val imports = store.assets(); val old = request(session, initial, original, "original")
        imports.stage(old, ByteArrayInputStream(original))
        val asset = requireNotNull(imports.register(old).assetId)
        val command = selection(session, initial, "baseline", 0, asset, old.operationId)
        check(store.edit(command) == EditResult.Durable(command.operationId, 1))
        checkBytes(published(session, original), original)
        return asset
    }
    private suspend fun prepareRecovery(session: UUID, store: DurableStore): RecoveryCandidate {
        val before = store.snapshot()
        val manual = EditCommand(before.generation, before.epoch, id(session, "manual"), SettingKey.ManualFollow.owner,
            listOf(FieldEdit(SettingKey.ManualFollow, 0, false)))
        check(store.edit(manual) == EditResult.Durable(manual.operationId, 2))
        val reset = EditCommand(before.generation, before.epoch, id(session, "reset"), SettingKey.ReducedMotion.owner,
            listOf(FieldEdit(SettingKey.ReducedMotion, 0, null)))
        check(store.edit(reset) == EditResult.Durable(reset.operationId, 3))
        val preset = PresetCommand(before.generation, before.epoch, id(session, "preset"), id(session, "preset"), PresetAction.Create, 0, "Kept",
            listOf(PresetFieldExpectation(SettingKey.Wallpaper, 1), PresetFieldExpectation(SettingKey.ManualFollow, 2)))
        check(store.changePreset(preset) == PresetResult.Durable(preset.operationId, 4))
        val draft = StoreDraftCommand(before.generation, before.epoch, id(session, "draft"), id(session, "draft"), 0,
            DraftContent(id(session, "workspace"), DraftKind.IncompleteInput, listOf(DraftField(SettingKey.ManualFollow, 2, "incomplete", DraftProblem.Incomplete))))
        check(store.storeDraft(draft) == DraftResult.Durable(draft.operationId, 5))
        for (secondary in listOf(false, true)) {
            val nav = NavigationCommand(before.generation, 1, id(session, "nav-$secondary"), expectedSlot(session, secondary), 0,
                NavigationAction.Put, NavigationCodec.encode(pane(secondary)))
            check(store.checkpoint(nav) == NavigationResult.Durable(nav.operationId, if (secondary) 2 else 1))
        }
        return store.inspectRecovery().candidates.single().also { check(it.readability == RecoveryReadability.Readable && it.revision == 5L) }
    }
    private fun encode(selected: RecoveryCandidate) = JSONObject().put("physical", requireNotNull(selected.physicalGeneration).toString())
        .put("fingerprint", selected.fingerprint).put("selector", selected.selectorToken)
    private fun decode(session: UUID, data: JSONObject) = RecoveryCandidate(root(session).name,
        UUID.fromString(data.getJSONObject("selected").getString("physical")), DatabaseGenerations.VERSION, UUID.fromString(data.getString("generation")), 5,
        data.getJSONObject("selected").getString("fingerprint"), data.getJSONObject("selected").getString("selector"), RecoveryReadability.Readable)

    private suspend fun kill(session: UUID, family: FileDeathFamily, cut: String) {
        check(!marker(session).exists() && !root(session).exists()) { "Fixture already exists" }
        val store = DurableStore.open(context, name(session)); val originalAsset = prepare(session, store)
        val before = store.snapshot()
        val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION).put("session", session.toString()).put("family", family.name)
            .put("cut", cut).put("pid", Process.myPid()).put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("generation", before.generation.toString()).put("epoch", before.epoch).put("originalAsset", originalAsset.toString())
            .put("operation", id(session, "subject").toString()).put("originalHash", hash(original)).put("candidateHash", hash(candidate))
            .put("reached", false).put("acknowledged", false)
        val imports = if (family == FileDeathFamily.GenerationRecovery) null else store.assets()
        val selected = if (family == FileDeathFamily.GenerationRecovery) prepareRecovery(session, store).also { data.put("selected", encode(it)) } else null
        if (family == FileDeathFamily.AssetDiscard) imports!!.stage(request(session, before, original), ByteArrayInputStream(original))
        save(marker(session), data)
        val steps = mutableListOf<String>(); var actual: WriterPolicy? = null
        fun terminate() {
            val writer = requireNotNull(actual); policy(writer)
            check(steps.size <= 64)
            data.put("reached", true).put("steps", JSONArray(steps)).put("synchronous", writer.synchronous)
                .put("foreignKeys", writer.foreignKeys).put("journal", writer.journal).put("sqlite", writer.sqliteVersion)
            save(marker(session), data)
            trace("CUT_REACHED session=$session family=$family cut=$cut pid=${Process.myPid()} writer=$writer")
            Process.killProcess(Process.myPid()); error("Process.killProcess returned")
        }
        TransactionProbe.onStep = { _, writer -> if (writer != null) actual = writer }
        UpgradeProbe.onStep = { step -> steps += step.name; if (step.name == cut) terminate() }
        when (family) {
            FileDeathFamily.AssetPublication -> {
                val request = request(session, before, candidate)
                imports!!.stage(request, ByteArrayInputStream(candidate))
                check(imports.register(request).phase == AssetImportPhase.Registered)
            }
            FileDeathFamily.AssetDiscard -> check(imports!!.discard(request(session, before, original)).phase == AssetImportPhase.Discarded)
            FileDeathFamily.GenerationRecovery -> check(store.recover(requireNotNull(selected), id(session, "subject")).revision == 5L)
        }
        check(cut == "AfterDurableReply") { "Cut not reached" }
        data.put("acknowledged", true); steps += cut
        trace("ACKNOWLEDGED session=$session family=$family operation=${id(session, "subject")}")
        terminate()
    }

    private suspend fun verify(session: UUID, family: FileDeathFamily, cut: String) {
        val file = marker(session); check(file.isFile && file.length() in 1..8192)
        val data = JSONObject(file.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION && data.getString("session") == session.toString())
        check(data.getString("family") == family.name && data.getString("cut") == cut && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getInt("api") == Build.VERSION.SDK_INT && data.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(data.getString("operation") == id(session, "subject").toString() && data.getString("originalHash") == hash(original) && data.getString("candidateHash") == hash(candidate))
        check(data.getBoolean("acknowledged") == (cut == "AfterDurableReply"))
        val writer = WriterPolicy(data.getLong("synchronous"), data.getLong("foreignKeys"), data.getString("journal"), data.getString("sqlite")); policy(writer)
        val steps = data.getJSONArray("steps"); check(steps.length() in 1..64 && steps.getString(steps.length() - 1) == cut)
        check(DatabaseGenerations.activeFile(context, name(session)).isFile)
        val store = DurableStore.open(context, name(session))
        try {
            if (family == FileDeathFamily.GenerationRecovery) verifyRecovery(session, store, data, cut)
            else verifyAsset(session, store, data, family, cut)
            policy(store.snapshot().writerPolicy)
            trace("VERIFIED session=$session family=$family cut=$cut oldPid=${data.getInt("pid")} newPid=${Process.myPid()} originalsPreserved=true exactRetry=true laterIntentPreserved=true writer=$writer steps=$steps")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }

    private suspend fun verifyAsset(session: UUID, store: DurableStore, data: JSONObject, family: FileDeathFamily, cut: String) {
        val originalAsset = UUID.fromString(data.getString("originalAsset")); val before = store.snapshot()
        check(before.generation.toString() == data.getString("generation") && before.epoch == data.getLong("epoch") && before.revision == 1L)
        for (key in SettingKey.entries) check(before.fields[key] == if (key == SettingKey.Wallpaper) FieldState(FieldValue.Asset(originalAsset), 1) else FieldState(null, 0))
        checkBytes(published(session, original), original)
        val imports = store.assets(); val bytes = if (family == FileDeathFamily.AssetDiscard) original else candidate
        val request = request(session, before, bytes)
        val part = File(assetsRoot(session), "staging/${request.operationId}.part")
        val bundle = File(assetsRoot(session), "staging/${request.operationId}.bundle/original.blob")
        if (family == FileDeathFamily.AssetDiscard) {
            val terminal = cut in setOf("AssetAfterDiscardCommit", "AfterDurableReply")
            if (terminal) check(imports.inspect().isEmpty()) else check(imports.inspect().single().phase == AssetImportPhase.Discarding)
            check(part.exists() == (cut == "AssetAfterDiscardDecision"))
            val discarded = imports.discard(request); check(discarded.phase == AssetImportPhase.Discarded)
            check(imports.stage(request, noSource()) == discarded && imports.discard(request) == discarded)
            var refused = false
            try { imports.register(request) } catch (_: IllegalStateException) { refused = true }
            check(refused && !part.exists() && !bundle.exists() && store.snapshot() == before)
            check(imports.protection(originalAsset).references[AssetOwnerKind.Current] == 1L)
        } else {
            val state = imports.inspect().single(); check(state.request == request)
            val reserved = cut in setOf("AssetAfterReservation", "AssetAfterStage")
            val registered = cut in setOf("AssetAfterRegistrationCommit", "AfterDurableReply")
            check(state.phase == if (reserved) AssetImportPhase.Reserved else if (registered) AssetImportPhase.Registered else AssetImportPhase.Staged)
            check(state.content == if (reserved) null else ContentIdentity(hash(candidate), candidate.size.toLong()))
            check((state.assetId != null) == registered)
            val published = cut in setOf("AssetAfterPublicationRename", "AssetAfterPublication", "AssetAfterCatalogInsert", "AssetAfterRegistrationCommit", "AfterDurableReply")
            check(published(session, candidate).exists() == published)
            if (published) checkBytes(published(session, candidate), candidate)
            check(part.exists() == (cut in setOf("AssetAfterStage", "AssetAfterStageJournal")))
            check(bundle.exists() == (cut == "AssetAfterBundleMove"))
            if (part.exists()) checkBytes(part, candidate)
            if (bundle.exists()) checkBytes(bundle, candidate)
            store.assetTransaction { usePrepared("SELECT COUNT(*) FROM managed_asset") { check(it.step() && it.getLong(0) == if (registered) 2L else 1L) } }
            if (cut == "AssetAfterReservation") imports.stage(request, ByteArrayInputStream(candidate))
            else if (reserved) check(imports.recoverStaged(request).phase == AssetImportPhase.Staged)
            val completed = imports.register(request); check(completed.phase == AssetImportPhase.Registered)
            check(imports.stage(request, noSource()) == completed && imports.register(request) == completed)
            check(store.snapshot() == before)
            val select = selection(session, before, "selection", 1, requireNotNull(completed.assetId), request.operationId)
            check(store.edit(select) == EditResult.Durable(select.operationId, 2))
            val later = selection(session, before, "later", 2, originalAsset)
            check(store.edit(later) == EditResult.Durable(later.operationId, 3))
            check(store.edit(select) == EditResult.Durable(select.operationId, 2))
            check(store.snapshot().fields[SettingKey.Wallpaper] == FieldState(FieldValue.Asset(originalAsset), 3))
            check(store.undoHistory().map { it.operationId }.toSet() == setOf(id(session, "baseline"), select.operationId, later.operationId))
            checkBytes(published(session, candidate), candidate)
        }
        checkBytes(published(session, original), original)
    }

    private suspend fun verifyRecovery(session: UUID, store: DurableStore, data: JSONObject, cut: String) {
        val selected = decode(session, data); val operation = id(session, "subject")
        val source = DatabaseGenerations.database(root(session), requireNotNull(selected.physicalGeneration))
        val target = DatabaseGenerations.database(root(session), operation)
        val receipt = DatabaseRecovery.readReceipt(File(requireNotNull(target.parentFile), "recovery.record"))
        val after = cut in setOf("RecoveryAfterManifest", "RecoveryAfterReceipt", "AfterDurableReply")
        check(receipt.revision == 5L && receipt.applied == (cut in setOf("RecoveryAfterReceipt", "AfterDurableReply")))
        check(DatabaseGenerations.activeFile(context, name(session)) == if (after) target else source)
        check(DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION) == selected.fingerprint)
        check(DatabaseGenerations.fingerprint(DatabaseGenerations.database(root(session), receipt.previous), DatabaseGenerations.VERSION) == selected.fingerprint)
        val originalAsset = UUID.fromString(data.getString("originalAsset")); val oldEpoch = data.getLong("epoch")
        verifyRecoveredState(session, store, originalAsset, if (after) receipt.logical else requireNotNull(selected.logicalGeneration),
            oldEpoch + if (after) 1 else 0, false, if (after) 0 else 5)
        suspend fun laterEdit() {
            val now = store.snapshot()
            val later = EditCommand(now.generation, now.epoch, id(session, "later"), SettingKey.ManualFollow.owner,
                listOf(FieldEdit(SettingKey.ManualFollow, 2, true)))
            check(store.edit(later) == EditResult.Durable(later.operationId, 6))
        }
        if (after) laterEdit() // Exercise lost publication acknowledgment after a later real edit.
        store.inspectRecovery()
        if (cut == "ManifestTemporarySynced") {
            val pendingFile = File(root(session), "active.pending")
            val pendingBytes = pendingFile.readBytes()
            val pointer = File(root(session), "active.record").readBytes()
            val generations = root(session).list()!!.filter { it.startsWith("g-") }.toSet()
            var refused = false
            try { store.recover(selected, operation) } catch (error: android.system.ErrnoException) {
                check(error.errno == android.system.OsConstants.EEXIST); refused = true
            }
            check(refused && pendingFile.readBytes().contentEquals(pendingBytes))
            check(File(root(session), "active.record").readBytes().contentEquals(pointer))
            check(DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION) == selected.fingerprint)
            val inventory = store.inspectRecoveryMetadata()
            check(!inventory.truncated && inventory.unsafe.isEmpty() && inventory.unsafeGenerations.isEmpty())
            val proposal = inventory.pending.single(); check(proposal.slot == MetadataSlot(MetadataKind.Selector))
            check(store.discardRecoveryMetadata(proposal) == MetadataDiscardResult.Removed)
            check(store.discardRecoveryMetadata(proposal) == MetadataDiscardResult.AlreadyAbsent)
            check(root(session).list()!!.filter { it.startsWith("g-") }.toSet() == generations)
            check(File(root(session), "active.record").readBytes().contentEquals(pointer))
            trace("EXPLICIT_METADATA_RECOVERY session=$session refused=true selectorUnchanged=true generationsUnchanged=true discardIdempotent=true")
        }
        check(store.recover(selected, operation) == RecoveryApplied(operation, receipt.logical, 5))
        if (!after) laterEdit()
        verifyRecoveredState(session, store, originalAsset, receipt.logical, oldEpoch + 1, true, 1)
        val nextSource = store.inspectRecovery().candidates.single { it.physicalGeneration == operation }
        val nextId = id(session, "later-recovery")
        val newer = store.recover(nextSource, nextId)
        check(newer.revision == 6L && newer.logicalGeneration != receipt.logical)
        store.inspectRecovery()
        check(store.recover(selected, operation) == RecoveryApplied(operation, receipt.logical, 5))
        check(DatabaseGenerations.activeFile(context, name(session)) == DatabaseGenerations.database(root(session), nextId))
        verifyRecoveredState(session, store, originalAsset, newer.logicalGeneration, oldEpoch + 2, true, 0)
        check(DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION) == selected.fingerprint)
        check(DatabaseGenerations.fingerprint(target, DatabaseGenerations.VERSION) == nextSource.fingerprint)
        checkBytes(published(session, original), original)
    }

    private suspend fun verifyRecoveredState(session: UUID, store: DurableStore, originalAsset: UUID, generation: UUID,
        epoch: Long, later: Boolean, receipts: Long) {
        val now = store.snapshot(); policy(now.writerPolicy)
        check(now.generation == generation && now.epoch == epoch && now.revision == if (later) 6L else 5L)
        for (key in SettingKey.entries) check(now.fields[key] == when (key) {
            SettingKey.Wallpaper -> FieldState(FieldValue.Asset(originalAsset), 1)
            SettingKey.ManualFollow -> FieldState(later, if (later) 6 else 2)
            SettingKey.ReducedMotion -> FieldState(null, 3)
            else -> FieldState(null, 0)
        })
        val named = store.namedPreset(id(session, "preset"))!!
        check(named.name == "Kept" && named.revision == 4L && named.previous == null)
        check(named.current == NamedSnapshot(id(session, "preset"), 3,
            mapOf(SettingKey.Wallpaper to FieldState(FieldValue.Asset(originalAsset), 1), SettingKey.ManualFollow to FieldState(false, 2))))
        val draft = store.drafts().single()
        check(draft.id == id(session, "draft") && draft.revision == 5L && draft.inspectionOnly)
        check(draft.content == DraftContent(id(session, "workspace"), DraftKind.IncompleteInput,
            listOf(DraftField(SettingKey.ManualFollow, 2, "incomplete", DraftProblem.Incomplete))))
        check(draft.conflicts == if (later) setOf(SettingKey.ManualFollow) else emptySet<SettingKey>())
        check(store.navigationStatus() == NavigationStatus(generation, 2, epoch))
        check(store.navigationSlots().size == 2)
        for (secondary in listOf(false, true)) {
            val read = store.navigation(expectedSlot(session, secondary))
            check(read.revision == if (secondary) 2L else 1L)
            check(read.decoded == NavigationDecoded.State(pane(secondary)))
        }
        check(store.undoHistory().map { it.operationId }.toSet() ==
            (setOf(id(session, "baseline"), id(session, "manual"), id(session, "reset")) + if (later) setOf(id(session, "later")) else emptySet()))
        store.assetTransaction {
            usePrepared("SELECT COUNT(*) FROM operation_receipt") { check(it.step() && it.getLong(0) == receipts) }
            usePrepared("SELECT COUNT(*) FROM navigation_receipt") { check(it.step() && it.getLong(0) == if (epoch == 1L) 2L else 0L) }
        }
        check(store.assets().protection(originalAsset).references[AssetOwnerKind.Current] == 1L)
        checkBytes(published(session, original), original)
    }
}
