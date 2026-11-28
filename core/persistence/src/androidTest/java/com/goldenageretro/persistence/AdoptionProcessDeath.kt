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

internal enum class AdoptionDeathFamily(val purpose: ImportAdoptionPurpose, val phase: AssetImportPhase) {
    AdoptionResumeReserved(ImportAdoptionPurpose.Resume, AssetImportPhase.Reserved),
    AdoptionResumeStaged(ImportAdoptionPurpose.Resume, AssetImportPhase.Staged),
    AdoptionResumeRegistered(ImportAdoptionPurpose.Resume, AssetImportPhase.Registered),
    AdoptionDiscardReserved(ImportAdoptionPurpose.Discard, AssetImportPhase.Reserved),
    AdoptionDiscardStaged(ImportAdoptionPurpose.Discard, AssetImportPhase.Staged),
    AdoptionDiscardRegistered(ImportAdoptionPurpose.Discard, AssetImportPhase.Registered),
    AdoptionDiscardDiscarding(ImportAdoptionPurpose.Discard, AssetImportPhase.Discarding),
}

/** Exact adoption transaction boundaries; synthetic fixtures and dispatch exist only in androidTest. */
internal class AdoptionProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object {
        val cuts = listOf("AssetBeforeAdoptionJournal", "AssetAfterAdoptionJournal", "AssetAfterAdoptionReceipt",
            "AssetAfterAdoptionCommit", "AfterDurableReply")
    }
    private class SetupCut : RuntimeException()
    private val original = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val candidate = ByteArray(96 * 1024) { ((it + 17) % 239).toByte() }
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "persistence-test-adoption-$session.db"
    private fun root(session: UUID) = DatabaseGenerations.directory(context, name(session))
    private fun namespace(session: UUID) = File(context.noBackupFilesDir, "assets-${root(session).name.removePrefix("database-")}")
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "adoption-death-$session.json")
    private fun part(session: UUID) = File(namespace(session), "staging/${id(session, "import")}.part")
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun published(session: UUID, bytes: ByteArray) = File(namespace(session), "objects/${hash(bytes)}/original.blob")
    private fun exact(file: File, bytes: ByteArray) { check(file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) }
    private fun policy(value: WriterPolicy) { check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal") }
    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }
    private fun expected(session: UUID, family: AdoptionDeathFamily, data: JSONObject): AssetImportState = AssetImportState(
        AssetImportRequest(UUID.fromString(data.getString("oldGeneration")), id(session, "import"), candidate.size.toLong(), data.getLong("oldEpoch")),
        family.phase,
        if (family.phase == AssetImportPhase.Reserved) null else ContentIdentity(hash(candidate), candidate.size.toLong()),
        if (family.phase == AssetImportPhase.Registered) UUID.fromString(data.getString("candidateAsset")) else null,
    )
    private fun choice(session: UUID, family: AdoptionDeathFamily, data: JSONObject) = ImportAdoptionRequest(
        id(session, "adoption"), UUID.fromString(data.getString("generation")), data.getLong("epoch"), expected(session, family, data), family.purpose,
    )
    private fun select(session: UUID, snapshot: StoreSnapshot, role: String, fieldRevision: Long, asset: UUID, import: UUID? = null) =
        EditCommand(snapshot.generation, snapshot.epoch, id(session, role), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, fieldRevision, FieldValue.Asset(asset), import)))
    private suspend fun setupCut(step: UpgradeStep, block: suspend () -> Unit) {
        var reached = false
        UpgradeProbe.onStep = { if (it == step) throw SetupCut() }
        try { block() } catch (_: SetupCut) { reached = true } finally { UpgradeProbe.onStep = {} }
        check(reached)
    }

    suspend fun run(session: UUID, family: AdoptionDeathFamily, cut: String, phase: String) {
        check(cut in cuts && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, family, cut) else verify(session, family, cut)
    }

    private suspend fun kill(session: UUID, family: AdoptionDeathFamily, cut: String) {
        check(!root(session).exists() && !marker(session).exists())
        val store = DurableStore.open(context, name(session)); val initial = store.snapshot()
        var assets = store.assets()
        val old = AssetImportRequest(initial.generation, id(session, "original"), original.size.toLong(), initial.epoch)
        assets.stage(old, ByteArrayInputStream(original)); val oldAsset = requireNotNull(assets.register(old).assetId)
        val baseline = select(session, initial, "baseline", 0, oldAsset, old.operationId)
        check(store.edit(baseline) == EditResult.Durable(baseline.operationId, 1))
        val import = AssetImportRequest(initial.generation, id(session, "import"), candidate.size.toLong(), initial.epoch)
        if (family.phase == AssetImportPhase.Reserved) setupCut(UpgradeStep.AssetAfterStage) { assets.stage(import, ByteArrayInputStream(candidate)) }
        else assets.stage(import, ByteArrayInputStream(candidate))
        if (family.phase == AssetImportPhase.Registered) assets.register(import)
        if (family.phase == AssetImportPhase.Discarding) setupCut(UpgradeStep.AssetAfterDiscardDecision) { assets.discard(import) }
        val prior = assets.inspect().single(); check(prior.phase == family.phase)
        val source = store.inspectRecovery().candidates.single()
        store.recover(source, id(session, "recovery")); assets = store.assets()
        val before = store.snapshot(); policy(before.writerPolicy)
        check(before.revision == 1L && before.generation != initial.generation && before.epoch > initial.epoch)
        check(assets.inspect().single() == prior)
        val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION).put("family", family.name)
            .put("session", session.toString()).put("cut", cut).put("pid", Process.myPid())
            .put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("oldGeneration", initial.generation.toString()).put("oldEpoch", initial.epoch)
            .put("generation", before.generation.toString()).put("epoch", before.epoch)
            .put("source", source.physicalGeneration.toString()).put("fingerprint", source.fingerprint)
            .put("originalAsset", oldAsset.toString()).put("candidateAsset", prior.assetId?.toString() ?: "")
            .put("reached", false).put("acknowledged", false)
        val subject = choice(session, family, data); check(subject.expected == prior)
        data.put("digest", subject.digest()); save(marker(session), data)
        var writer: WriterPolicy? = null; val steps = mutableListOf<String>()
        fun terminate() {
            val actual = requireNotNull(writer); policy(actual)
            check(steps == cuts.take(cuts.indexOf(cut) + 1))
            data.put("reached", true).put("steps", JSONArray(steps)).put("sync", actual.synchronous)
                .put("fk", actual.foreignKeys).put("journal", actual.journal).put("sqlite", actual.sqliteVersion)
            save(marker(session), data)
            trace("ADOPTION_CUT_REACHED session=$session family=$family cut=$cut pid=${Process.myPid()} writer=$actual")
            Process.killProcess(Process.myPid()); error("Process.killProcess returned")
        }
        TransactionProbe.onStep = { _, actual -> if (actual != null) writer = actual }
        UpgradeProbe.onStep = { step -> check(steps.size < 5); steps += step.name; if (step.name == cut) terminate() }
        check(assets.adopt(subject) == prior.request.copy(generation = before.generation, epoch = before.epoch))
        check(cut == "AfterDurableReply"); data.put("acknowledged", true); steps += cut; terminate()
    }

    private suspend fun verify(session: UUID, family: AdoptionDeathFamily, cut: String) {
        val file = marker(session); check(file.isFile && file.length() in 1..8192)
        val data = JSONObject(file.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION && data.getString("family") == family.name)
        check(data.getString("session") == session.toString() && data.getString("cut") == cut && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getInt("api") == Build.VERSION.SDK_INT && data.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(data.getBoolean("acknowledged") == (cut == "AfterDurableReply"))
        val steps = data.getJSONArray("steps"); check((0 until steps.length()).map { steps.getString(it) } == cuts.take(cuts.indexOf(cut) + 1))
        policy(WriterPolicy(data.getLong("sync"), data.getLong("fk"), data.getString("journal"), data.getString("sqlite")))
        val subject = choice(session, family, data); check(subject.digest() == data.getString("digest"))
        val rebound = subject.expected.request.copy(generation = subject.generation, epoch = subject.epoch)
        val committed = cut in setOf("AssetAfterAdoptionCommit", "AfterDurableReply")
        val source = DatabaseGenerations.database(root(session), UUID.fromString(data.getString("source")))
        fun preserved(completed: Boolean = false) {
            exact(published(session, original), original)
            if (family.phase == AssetImportPhase.Registered) exact(published(session, candidate), candidate)
            else if (completed && family.phase == AssetImportPhase.Discarding) check(!part(session).exists())
            else exact(part(session), candidate)
            check(DatabaseGenerations.fingerprint(source, DatabaseGenerations.VERSION) == data.getString("fingerprint"))
        }
        preserved()
        val store = DurableStore.open(context, name(session))
        try {
            val before = store.snapshot(); policy(before.writerPolicy)
            check(before.generation == subject.generation && before.epoch == subject.epoch && before.revision == if (committed) 2L else 1L)
            val oldAsset = UUID.fromString(data.getString("originalAsset"))
            for (key in SettingKey.entries) check(before.fields[key] == if (key == SettingKey.Wallpaper) FieldState(FieldValue.Asset(oldAsset), 1) else FieldState(null, 0))
            val undo = store.undoHistory(); check(undo.map { it.operationId } == listOf(id(session, "baseline")))
            val assets = store.assets()
            val adoptedState = subject.expected.copy(request = rebound,
                phase = if (family.purpose == ImportAdoptionPurpose.Discard) AssetImportPhase.Discarding else family.phase)
            check(assets.inspect().single() == if (committed) adoptedState else subject.expected)
            suspend fun receipt(present: Boolean, revision: Long, count: Long) = store.assetTransaction { meta ->
                val known = OperationReceipts.find(this, subject.operationId)
                check(known == if (present) KnownReceipt(subject.digest(), subject.epoch, 2) else null)
                check(meta.revision == revision && meta.receiptCount == count && meta.receiptBytes == count * 124)
            }
            receipt(committed, if (committed) 2 else 1, if (committed) 1 else 0)
            if (!committed) check(assets.adopt(subject) == rebound)
            check(assets.inspect().single() == adoptedState); receipt(true, 2, 1)
            check(store.snapshot().fields == before.fields && store.undoHistory() == undo); preserved()
            // Advance before the first reconciliation of a postcommit lost reply.
            if (family.purpose == ImportAdoptionPurpose.Resume) {
                if (family.phase == AssetImportPhase.Reserved) check(assets.recoverStaged(rebound).phase == AssetImportPhase.Staged)
                val registered = assets.register(rebound); check(registered.phase == AssetImportPhase.Registered)
                exact(published(session, candidate), candidate)
                val selection = select(session, before, "select", 1, requireNotNull(registered.assetId), rebound.operationId)
                check(store.edit(selection) == EditResult.Durable(selection.operationId, 3))
                val later = select(session, before, "later", 3, oldAsset)
                check(store.edit(later) == EditResult.Durable(later.operationId, 4))
            } else {
                check(assets.discard(rebound).phase == AssetImportPhase.Discarded)
                val later = EditCommand(before.generation, before.epoch, id(session, "later"), SettingKey.ReducedMotion.owner,
                    listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(false))))
                check(store.edit(later) == EditResult.Durable(later.operationId, 3))
            }
            val kept = store.snapshot(); val keptUndo = store.undoHistory()
            check(assets.adopt(subject) == rebound && assets.adopt(subject) == rebound)
            check(store.snapshot() == kept && store.undoHistory() == keptUndo && assets.inspect().isEmpty())
            if (family.purpose == ImportAdoptionPurpose.Resume) {
                check(assets.register(rebound).phase == AssetImportPhase.Consumed); receipt(true, 4, 3)
                check(kept.fields.getValue(SettingKey.Wallpaper) == FieldState(FieldValue.Asset(oldAsset), 4))
            } else {
                check(assets.discard(rebound).phase == AssetImportPhase.Discarded); receipt(true, 3, 2)
                check(kept.fields.getValue(SettingKey.ReducedMotion) == FieldState(FieldValue.BooleanValue(false), 3))
            }
            preserved(completed = true)
            trace("ADOPTION_VERIFIED session=$session family=$family cut=$cut oldPid=${data.getInt("pid")} newPid=${Process.myPid()} committed=$committed journalReceiptAtomic=true originalsPreserved=true retainedFingerprint=true exactRetry=true laterIntentPreserved=true writer=${before.writerPolicy} steps=$steps")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }
}
