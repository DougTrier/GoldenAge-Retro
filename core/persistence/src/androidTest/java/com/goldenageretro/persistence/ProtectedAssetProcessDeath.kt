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
import android.system.Os
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Process-death qualification of a duplicate publication whose original stage has a retained owner. */
internal class ProtectedAssetProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    companion object {
        val cuts = listOf("AssetDuringProtectedPublicationCopy", "AssetBeforeProtectedPublicationSeal", "AssetAfterBundleMove",
            "AssetAfterPublicationRename", "AssetAfterPublication", "AssetAfterCatalogInsert", "AssetAfterRegistrationCommit", "AfterDurableReply")
    }
    private class PreparedStage : RuntimeException()
    private val original = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val candidate = ByteArray(96 * 1024) { ((it + 17) % 239).toByte() }
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "persistence-test-protected-$session.db"
    private fun root(session: UUID) = DatabaseGenerations.directory(context, name(session))
    private fun namespace(session: UUID) = File(context.noBackupFilesDir, "assets-${root(session).name.removePrefix("database-")}")
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "protected-death-$session.json")
    private fun part(session: UUID) = File(namespace(session), "staging/${id(session, "subject")}.part")
    private fun duplicate(session: UUID) = File(namespace(session), "staging/${id(session, "subject")}.bundle/original.blob")
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun published(session: UUID, bytes: ByteArray) = File(namespace(session), "objects/${hash(bytes)}/original.blob")
    private fun exact(file: File, bytes: ByteArray) { check(file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) }
    private fun policy(value: WriterPolicy) { check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal") }
    private fun noSource() = object : ByteArrayInputStream(byteArrayOf()) {
        override fun read(): Int = error("No new source permitted")
        override fun read(b: ByteArray, off: Int, len: Int): Int = error("No new source permitted")
    }
    private fun request(session: UUID, snapshot: StoreSnapshot) = AssetImportRequest(snapshot.generation, id(session, "subject"), candidate.size.toLong(), snapshot.epoch)
    private fun selection(session: UUID, snapshot: StoreSnapshot, role: String, revision: Long, asset: UUID, import: UUID? = null) =
        EditCommand(snapshot.generation, snapshot.epoch, id(session, role), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, revision, FieldValue.Asset(asset), import)))
    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }

    suspend fun run(session: UUID, cut: String, phase: String) {
        check(cut in cuts && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, cut) else verify(session, cut)
    }

    private suspend fun prepare(session: UUID, store: DurableStore): UUID {
        val initial = store.snapshot(); policy(initial.writerPolicy)
        var assets = store.assets()
        val old = AssetImportRequest(initial.generation, id(session, "original"), original.size.toLong(), initial.epoch)
        assets.stage(old, ByteArrayInputStream(original))
        val oldAsset = requireNotNull(assets.register(old).assetId)
        val select = selection(session, initial, "baseline", 0, oldAsset, old.operationId)
        check(store.edit(select) == EditResult.Durable(select.operationId, 1))
        val subject = request(session, initial)
        var prepared = false
        UpgradeProbe.onStep = { if (it == UpgradeStep.AssetAfterStage) throw PreparedStage() }
        try { assets.stage(subject, ByteArrayInputStream(candidate)) } catch (_: PreparedStage) { prepared = true }
        finally { UpgradeProbe.onStep = {} }
        check(prepared && assets.inspect().single().phase == AssetImportPhase.Reserved)
        exact(part(session), candidate)
        store.inspectRecovery()
        DatabaseGenerations.vacuum(DatabaseGenerations.activeFile(context, name(session)), DatabaseGenerations.newDatabase(root(session), id(session, "pin")))
        store.cancelRecoveryInspection(); assets = store.assets()
        check(assets.recoverStaged(subject).phase == AssetImportPhase.Staged)
        val protection = assets.stagingProtection(subject.operationId)
        check(protection.required && !protection.uncertain && id(session, "pin").toString() in protection.generations)
        return oldAsset
    }

    private suspend fun kill(session: UUID, cut: String) {
        check(!root(session).exists() && !marker(session).exists())
        val store = DurableStore.open(context, name(session)); val oldAsset = prepare(session, store)
        val before = store.snapshot(); val subject = request(session, before)
        val pin = DatabaseGenerations.database(root(session), id(session, "pin"))
        val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION).put("family", "ProtectedPublication")
            .put("session", session.toString()).put("cut", cut).put("pid", Process.myPid())
            .put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("generation", before.generation.toString()).put("epoch", before.epoch).put("originalAsset", oldAsset.toString())
            .put("pin", id(session, "pin").toString()).put("fingerprint", DatabaseGenerations.fingerprint(pin, DatabaseGenerations.VERSION))
            .put("originalHash", hash(original)).put("candidateHash", hash(candidate)).put("reached", false).put("acknowledged", false)
        save(marker(session), data)
        var writer: WriterPolicy? = null; val steps = mutableListOf<String>()
        fun terminate() {
            val actual = requireNotNull(writer); policy(actual)
            check(steps.size in 1..32 && steps.last() == cut)
            data.put("reached", true).put("steps", JSONArray(steps)).put("sync", actual.synchronous)
                .put("fk", actual.foreignKeys).put("journal", actual.journal).put("sqlite", actual.sqliteVersion)
            save(marker(session), data)
            trace("PROTECTED_CUT_REACHED session=$session family=ProtectedPublication cut=$cut pid=${Process.myPid()} writer=$actual")
            Process.killProcess(Process.myPid()); error("Process.killProcess returned")
        }
        TransactionProbe.onStep = { _, actual -> if (actual != null) writer = actual }
        UpgradeProbe.onStep = { step -> check(steps.size < 32); steps += step.name; if (step.name == cut) terminate() }
        check(store.assets().register(subject).phase == AssetImportPhase.Registered)
        check(cut == "AfterDurableReply"); data.put("acknowledged", true); steps += cut
        terminate()
    }

    private suspend fun verify(session: UUID, cut: String) {
        val marker = marker(session); check(marker.isFile && marker.length() in 1..8192)
        val data = JSONObject(marker.readText(Charsets.UTF_8))
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION && data.getString("family") == "ProtectedPublication")
        check(data.getString("session") == session.toString() && data.getString("cut") == cut && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getInt("api") == Build.VERSION.SDK_INT && data.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(data.getBoolean("acknowledged") == (cut == "AfterDurableReply"))
        check(data.getString("pin") == id(session, "pin").toString() && data.getString("originalHash") == hash(original) && data.getString("candidateHash") == hash(candidate))
        val writer = WriterPolicy(data.getLong("sync"), data.getLong("fk"), data.getString("journal"), data.getString("sqlite")); policy(writer)
        val steps = data.getJSONArray("steps"); check(steps.length() in 1..32 && steps.getString(0) == cuts.first() && steps.getString(steps.length() - 1) == cut)
        val pin = DatabaseGenerations.database(root(session), id(session, "pin"))
        fun preserved() {
            exact(part(session), candidate); check(Os.stat(part(session).path).st_mode and 511 == 256)
            exact(published(session, original), original)
            check(DatabaseGenerations.fingerprint(pin, DatabaseGenerations.VERSION) == data.getString("fingerprint"))
        }
        preserved()
        val store = DurableStore.open(context, name(session))
        try {
            val before = store.snapshot(); policy(before.writerPolicy)
            check(before.generation.toString() == data.getString("generation") && before.epoch == data.getLong("epoch") && before.revision == 1L)
            val oldAsset = UUID.fromString(data.getString("originalAsset"))
            for (key in SettingKey.entries) check(before.fields[key] == if (key == SettingKey.Wallpaper) FieldState(FieldValue.Asset(oldAsset), 1) else FieldState(null, 0))
            check(store.undoHistory().map { it.operationId } == listOf(id(session, "baseline")))
            var assets = store.assets(); val subject = request(session, before)
            val state = assets.inspect().single(); val committed = cut in setOf("AssetAfterRegistrationCommit", "AfterDurableReply")
            check(state.request == subject && state.phase == if (committed) AssetImportPhase.Registered else AssetImportPhase.Staged)
            check(state.content == ContentIdentity(hash(candidate), candidate.size.toLong()) && (state.assetId != null) == committed)
            val publication = cuts.indexOf(cut) >= cuts.indexOf("AssetAfterPublicationRename")
            check(published(session, candidate).exists() == publication)
            if (publication) exact(published(session, candidate), candidate)
            val duplicate = duplicate(session)
            check(duplicate.exists() == (cuts.indexOf(cut) <= cuts.indexOf("AssetAfterBundleMove")))
            if (duplicate.exists()) {
                exact(duplicate, if (cut == "AssetDuringProtectedPublicationCopy") candidate.copyOf(64 * 1024) else candidate)
                check(Os.stat(duplicate.path).st_mode and 511 == if (cut == "AssetAfterBundleMove") 256 else 384)
            }
            val protection = assets.stagingProtection(subject.operationId)
            check(protection.required && !protection.uncertain && id(session, "pin").toString() in protection.generations)
            store.assetTransaction { usePrepared("SELECT COUNT(*) FROM managed_asset") { check(it.step() && it.getLong(0) == if (committed) 2L else 1L) } }
            val registered = assets.register(subject); check(registered.phase == AssetImportPhase.Registered)
            check(assets.stage(subject, noSource()) == registered && assets.register(subject) == registered)
            check(assets.reconcileStaging(subject) == StageCleanupResult.RetainedForRecovery)
            check(store.snapshot() == before && !duplicate.exists()); preserved(); exact(published(session, candidate), candidate)
            val select = selection(session, before, "selection", 1, requireNotNull(registered.assetId), subject.operationId)
            check(store.edit(select) == EditResult.Durable(select.operationId, 2))
            val later = selection(session, before, "later", 2, oldAsset)
            check(store.edit(later) == EditResult.Durable(later.operationId, 3))
            val kept = store.snapshot()
            check(store.edit(select) == EditResult.Durable(select.operationId, 2) && assets.register(subject).phase == AssetImportPhase.Consumed)
            check(store.snapshot() == kept && kept.fields[SettingKey.Wallpaper] == FieldState(FieldValue.Asset(oldAsset), 3))
            check(store.undoHistory().map { it.operationId }.toSet() == setOf(id(session, "baseline"), select.operationId, later.operationId))
            preserved()
            val selected = store.inspectRecovery().candidates.single { it.physicalGeneration == id(session, "pin") }
            check(selected.fingerprint == data.getString("fingerprint"))
            val recovered = store.recover(selected, id(session, "recover")); assets = store.assets()
            check(recovered.revision == 1L)
            val old = assets.inspect().single(); check(old.phase == AssetImportPhase.Reserved && old.request == subject && old.content == null)
            val restored = store.snapshot()
            check(restored.fields == before.fields && restored.generation != before.generation)
            val rebound = assets.adopt(ImportAdoptionRequest(id(session, "adopt"), restored.generation, restored.epoch, old, ImportAdoptionPurpose.Resume))
            check(assets.recoverStaged(rebound).phase == AssetImportPhase.Staged)
            check(assets.stage(rebound, noSource()).content == ContentIdentity(hash(candidate), candidate.size.toLong()))
            check(assets.register(rebound).phase == AssetImportPhase.Registered)
            check(store.snapshot().fields == before.fields); preserved(); exact(published(session, candidate), candidate)
            policy(store.snapshot().writerPolicy)
            trace("PROTECTED_VERIFIED session=$session family=ProtectedPublication cut=$cut oldPid=${data.getInt("pid")} newPid=${Process.myPid()} " +
                "stagePreserved=true retainedFingerprint=true originalsPreserved=true exactRetry=true laterIntentPreserved=true restoredStageUsable=true writer=$writer steps=$steps")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(marker.delete())
    }
}
