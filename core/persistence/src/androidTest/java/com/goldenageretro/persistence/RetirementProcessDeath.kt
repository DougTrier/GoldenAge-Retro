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

internal enum class CleanupDeathFamily {
    GenerationRetirement, RetirementStopPrepared, RetirementStopPartial, RetirementStopMalformed;
    val stop get() = this != GenerationRetirement
    fun cuts() = if (stop) listOf("StopArchiveSynced", "StopPrepared", "ManifestTemporarySynced", "StopFenced",
        "StopJournalRemoved", "StopCompletionArchiveSynced", "StopCompleted", "AfterDurableReply")
    else listOf("RetirementJournalSynced", "RetirementPrepared", "ManifestTemporarySynced", "RetirementFenced",
        "RetirementFileRemoved", "RetirementDirectoryRemoved", "RetirementCompletionJournalSynced", "RetirementCompleted", "AfterDurableReply")
}

/** Filesystem retirement/Stop cuts, without production control surfaces or personal fixture inputs. */
internal class RetirementProcessDeath(private val context: Context, private val trace: (String) -> Unit) {
    private class SetupCut : RuntimeException()
    private val original = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val targetDb = ByteArray(256) { it.toByte() }
    private val targetWal = ByteArray(32) { (it + 9).toByte() }
    private fun id(session: UUID, role: String) = UUID.nameUUIDFromBytes("$session/$role".toByteArray(Charsets.UTF_8))
    private fun name(session: UUID) = "persistence-test-retirement-death-$session.db"
    private fun root(session: UUID) = DatabaseGenerations.directory(context, name(session))
    private fun marker(session: UUID) = File(context.noBackupFilesDir, "retirement-death-$session.json")
    private fun target(session: UUID) = File(root(session), "g-${id(session, "target")}")
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun original(session: UUID) = File(context.noBackupFilesDir,
        "assets-${root(session).name.removePrefix("database-")}/objects/${hash(original)}/original.blob")
    private fun exact(file: File, bytes: ByteArray) { check(file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) }
    private fun policy(value: WriterPolicy) { check(value.synchronous == 2L && value.foreignKeys == 1L && value.journal == "wal") }
    private fun dir(d: DirectoryIdentity) = JSONArray().put(d.device).put(d.inode)
    private fun dir(a: JSONArray) = DirectoryIdentity(a.getLong(0), a.getLong(1)).also { check(a.length() == 2) }
    private fun identity(i: MetadataIdentity) = JSONArray().put(i.device).put(i.inode).put(i.bytes).put(i.modified).put(i.changed).put(i.mode).put(i.sha256)
    private fun identity(a: JSONArray) = MetadataIdentity(a.getLong(0), a.getLong(1), a.getLong(2), a.getLong(3), a.getLong(4), a.getInt(5), a.getString(6)).also { check(a.length() == 7) }
    private fun encode(r: RetirementRequest): JSONObject {
        val c = r.choice; val files = JSONArray()
        for (f in c.files) files.put(JSONObject().put("name", f.name).put("identity", identity(f.identity)))
        return JSONObject().put("operation", r.operationId.toString()).put("namespace", c.namespace).put("generation", c.generation.toString())
            .put("selector", c.selector).put("root", dir(c.root)).put("directory", dir(c.directory)).put("files", files)
    }
    private fun retirement(j: JSONObject): RetirementRequest {
        val files = j.getJSONArray("files"); check(files.length() == 2)
        return RetirementRequest(UUID.fromString(j.getString("operation")), RetirementChoice(j.getString("namespace"), UUID.fromString(j.getString("generation")),
            j.getString("selector"), dir(j.getJSONArray("root")), dir(j.getJSONArray("directory")),
            (0 until files.length()).map { files.getJSONObject(it).let { f -> GenerationFile(f.getString("name"), identity(f.getJSONArray("identity"))) } }))
    }
    private fun encode(r: RetirementStopRequest): JSONObject = r.choice.let { c -> JSONObject().put("operation", r.operationId.toString())
        .put("namespace", c.namespace).put("root", dir(c.root)).put("selector", c.selector).put("journal", identity(c.journal)).put("previousArchive", c.previousArchive) }
    private fun stop(j: JSONObject) = RetirementStopRequest(UUID.fromString(j.getString("operation")), RetirementStopChoice(j.getString("namespace"),
        dir(j.getJSONArray("root")), j.getString("selector"), identity(j.getJSONArray("journal")), j.getString("previousArchive")))
    private fun save(file: File, data: JSONObject) {
        val bytes = data.toString().toByteArray(Charsets.UTF_8); check(bytes.size <= 8192)
        FileOutputStream(file).use { it.write(bytes); it.fd.sync() }
    }
    private suspend fun refused(block: suspend () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        check(failed) { "Expected refusal" }
    }
    private suspend fun setupCut(step: UpgradeStep, block: suspend () -> Unit) {
        var reached = false
        UpgradeProbe.onStep = { if (it == step) throw SetupCut() }
        try { block() } catch (_: SetupCut) { reached = true } finally { UpgradeProbe.onStep = {} }
        check(reached)
    }
    private fun createTarget(folder: File) {
        check(folder.mkdir()); File(folder, "database.db").writeBytes(targetDb); File(folder, "database.db-wal").writeBytes(targetWal)
    }
    private fun remnants(folder: File, names: Set<String>) {
        if (names.isEmpty()) { check(!folder.exists()); return }
        check(folder.isDirectory && folder.list()!!.toSet() == names)
        if ("database.db" in names) exact(File(folder, "database.db"), targetDb)
        if ("database.db-wal" in names) exact(File(folder, "database.db-wal"), targetWal)
    }
    suspend fun run(session: UUID, family: CleanupDeathFamily, cut: String, phase: String) {
        check(cut in family.cuts() && phase in setOf("kill", "verify"))
        if (phase == "kill") kill(session, family, cut) else verify(session, family, cut)
    }
    private suspend fun kill(session: UUID, family: CleanupDeathFamily, cut: String) {
        check(!root(session).exists() && !marker(session).exists())
        val store = DurableStore.open(context, name(session)); val initial = store.snapshot(); val assets = store.assets()
        val imported = AssetImportRequest(initial.generation, id(session, "import"), original.size.toLong(), initial.epoch)
        assets.stage(imported, ByteArrayInputStream(original)); val asset = requireNotNull(assets.register(imported).assetId)
        val edit = EditCommand(initial.generation, initial.epoch, id(session, "baseline"), SettingKey.Wallpaper.owner,
            listOf(FieldEdit(SettingKey.Wallpaper, 0, FieldValue.Asset(asset), imported.operationId)))
        check(store.edit(edit) == EditResult.Durable(edit.operationId, 1))
        val source = store.inspectRecovery().candidates.single(); store.recover(source, id(session, "recovery"))
        val before = store.snapshot(); policy(before.writerPolicy)
        val inventory = store.inspectRecovery()
        val manifest = DatabaseGenerations.readManifest(File(root(session), "active.record"))
        val staleSource = inventory.candidates.single { it.physicalGeneration == manifest.active }
        check(staleSource.logicalGeneration == before.generation && staleSource.revision == 1L && staleSource.schema == DatabaseGenerations.VERSION && staleSource.readability == RecoveryReadability.Readable)
        createTarget(target(session))
        val retirement = RetirementRequest(id(session, "retirement"), store.inspectRetirement().choices.single { it.generation == id(session, "target") })
        var stop: RetirementStopRequest? = null
        if (family.stop) {
            setupCut(if (family == CleanupDeathFamily.RetirementStopPartial) UpgradeStep.RetirementFileRemoved else UpgradeStep.RetirementPrepared) {
                store.retireGeneration(retirement)
            }
            if (family == CleanupDeathFamily.RetirementStopMalformed) File(root(session), "retirement.record").writeText("synthetic damaged retirement journal")
            stop = RetirementStopRequest(id(session, "stop"), requireNotNull(store.inspectRetirementStop().choice))
        }
        val data = JSONObject().put("format", 1).put("schema", DatabaseGenerations.VERSION).put("family", family.name).put("session", session.toString()).put("cut", cut)
            .put("pid", Process.myPid()).put("api", Build.VERSION.SDK_INT).put("abi", Build.SUPPORTED_ABIS.first())
            .put("generation", before.generation.toString()).put("epoch", before.epoch).put("asset", asset.toString())
            .put("active", manifest.active.toString()).put("previous", requireNotNull(manifest.previous).toString())
            .put("activeFingerprint", DatabaseGenerations.fingerprint(DatabaseGenerations.database(root(session), manifest.active), DatabaseGenerations.VERSION))
            .put("previousFingerprint", DatabaseGenerations.fingerprint(DatabaseGenerations.database(root(session), manifest.previous), DatabaseGenerations.VERSION))
            .put("priorSelector", DatabaseRecovery.selectorToken(root(session))).put("staleSelector", staleSource.selectorToken).put("retirement", encode(retirement))
            .put("sync", before.writerPolicy.synchronous).put("fk", before.writerPolicy.foreignKeys)
            .put("journal", before.writerPolicy.journal).put("sqlite", before.writerPolicy.sqliteVersion)
            .put("reached", false).put("acknowledged", false)
        if (stop != null) data.put("stop", encode(stop)).put("rawJournal", Base64.encodeToString(File(root(session), "retirement.record").readBytes(), Base64.NO_WRAP))
        save(marker(session), data)
        val steps = mutableListOf<String>(); var writes = 0
        fun terminate() {
            check(steps.size in 1..24 && steps.last() == cut)
            data.put("reached", true).put("steps", JSONArray(steps)); save(marker(session), data)
            trace("CLEANUP_CUT_REACHED session=$session family=$family cut=$cut pid=${Process.myPid()} sourceWriter=${before.writerPolicy}")
            Process.killProcess(Process.myPid()); error("Process.killProcess returned")
        }
        UpgradeProbe.onStep = { step ->
            val label = if (step == UpgradeStep.RetirementJournalSynced || step == UpgradeStep.StopArchiveSynced) {
                if (++writes == 2) { if (family.stop) "StopCompletionArchiveSynced" else "RetirementCompletionJournalSynced" } else step.name
            } else step.name
            steps += label; if (label == cut) terminate()
        }
        if (stop != null) check(store.stopRetirement(stop) == RetirementStopped(stop.operationId))
        else check(store.retireGeneration(retirement) == RetirementApplied(retirement.operationId, retirement.choice.generation, retirement.choice.bytes))
        check(cut == "AfterDurableReply"); data.put("acknowledged", true); steps += cut; terminate()
    }

    private suspend fun verify(session: UUID, family: CleanupDeathFamily, cut: String) {
        val file = marker(session); check(file.isFile && file.length() in 1..8192)
        val data = JSONObject(file.readText(Charsets.UTF_8)); val cuts = family.cuts()
        check(data.getInt("format") == 1 && data.getInt("schema") == DatabaseGenerations.VERSION && data.getString("family") == family.name)
        check(data.getString("session") == session.toString() && data.getString("cut") == cut && data.getBoolean("reached"))
        check(data.getInt("pid") != Process.myPid() && data.getInt("api") == Build.VERSION.SDK_INT && data.getString("abi") == Build.SUPPORTED_ABIS.first())
        check(data.getBoolean("acknowledged") == (cut == "AfterDurableReply"))
        val steps = data.getJSONArray("steps"); check(steps.length() in 1..24 && steps.getString(0) == cuts.first() && steps.getString(steps.length() - 1) == cut)
        val sourceWriter = WriterPolicy(data.getLong("sync"), data.getLong("fk"), data.getString("journal"), data.getString("sqlite")); policy(sourceWriter)
        val retirement = retirement(data.getJSONObject("retirement")); check(retirement.operationId == id(session, "retirement") && retirement.choice.generation == id(session, "target"))
        val stop = if (family.stop) stop(data.getJSONObject("stop")) else null
        val active = UUID.fromString(data.getString("active")); val previous = UUID.fromString(data.getString("previous"))
        val manifest = DatabaseGenerations.readManifest(File(root(session), "active.record"))
        check(manifest.active == active && manifest.previous == previous)
        val fenced = cuts.indexOf(cut) >= cuts.indexOf(if (family.stop) "StopFenced" else "RetirementFenced")
        if (fenced) check(manifest.fence == (stop?.operationId ?: retirement.operationId))
        else check(DatabaseRecovery.selectorToken(root(session)) == data.getString("priorSelector"))
        fun protectedDatabases(activeUnchanged: Boolean = true) {
            if (activeUnchanged) check(DatabaseGenerations.fingerprint(DatabaseGenerations.database(root(session), active), DatabaseGenerations.VERSION) == data.getString("activeFingerprint"))
            check(DatabaseGenerations.fingerprint(DatabaseGenerations.database(root(session), previous), DatabaseGenerations.VERSION) == data.getString("previousFingerprint"))
            exact(original(session), original)
        }
        protectedDatabases()
        val remaining = if (family == CleanupDeathFamily.RetirementStopPartial || cut == "RetirementFileRemoved") setOf("database.db-wal")
            else if (!family.stop && cuts.indexOf(cut) >= cuts.indexOf("RetirementDirectoryRemoved")) emptySet() else setOf("database.db", "database.db-wal")
        remnants(target(session), remaining)
        val store = DurableStore.open(context, name(session))
        try {
            store.inspectRecovery()
            val kind = when (cut) {
                "RetirementJournalSynced", "RetirementCompletionJournalSynced" -> MetadataKind.Retirement
                "StopArchiveSynced", "StopCompletionArchiveSynced" -> MetadataKind.RetirementStop
                "ManifestTemporarySynced" -> MetadataKind.Selector
                else -> null
            }
            if (kind != null) {
                val pending = store.inspectRecoveryMetadata().pending.single { it.slot.kind == kind }
                check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.Removed)
                check(store.discardRecoveryMetadata(pending) == MetadataDiscardResult.AlreadyAbsent)
                remnants(target(session), remaining); protectedDatabases()
            }
            val completed = cut in setOf("RetirementCompleted", "StopCompleted", "AfterDurableReply")
            if (!completed) {
                if (stop != null) check(store.stopRetirement(stop) == RetirementStopped(stop.operationId))
                else check(store.retireGeneration(retirement) == RetirementApplied(retirement.operationId, retirement.choice.generation, retirement.choice.bytes))
            }
            val fence = stop?.operationId ?: retirement.operationId
            check(DatabaseGenerations.readManifest(File(root(session), "active.record")).fence == fence)
            if (stop != null) {
                remnants(target(session), remaining); check(!File(root(session), "retirement.record").exists())
                val archive = JSONObject(File(root(session), "retirement-stop.record").readLines().first())
                check(archive.getBoolean("complete") && archive.getString("operation") == stop.operationId.toString())
                check(archive.getString("original") == data.getString("rawJournal"))
                refused { store.retireGeneration(retirement) }
            } else {
                remnants(target(session), emptySet())
                val receipt = JSONObject(File(root(session), "retirement.record").readLines().first())
                check(receipt.getBoolean("complete") && receipt.getString("operation") == retirement.operationId.toString())
            }
            val staleSource = RecoveryCandidate(root(session).name, active, DatabaseGenerations.VERSION, UUID.fromString(data.getString("generation")), 1,
                data.getString("activeFingerprint"), data.getString("staleSelector"), RecoveryReadability.Readable)
            refused { store.recover(staleSource, id(session, "stale-recovery")) }
            check(!File(root(session), "g-${id(session, "stale-recovery")}").exists())
            protectedDatabases()
            store.cancelRecoveryInspection(); val before = store.snapshot(); policy(before.writerPolicy)
            check(before.generation.toString() == data.getString("generation") && before.epoch == data.getLong("epoch") && before.revision == 1L)
            val asset = UUID.fromString(data.getString("asset"))
            for (key in SettingKey.entries) check(before.fields[key] == if (key == SettingKey.Wallpaper) FieldState(FieldValue.Asset(asset), 1) else FieldState(null, 0))
            check(store.undoHistory().map { it.operationId } == listOf(id(session, "baseline")))
            check(store.assets().protection(asset).references[AssetOwnerKind.Current] == 1L)
            val later = EditCommand(before.generation, before.epoch, id(session, "later"), SettingKey.ReducedMotion.owner,
                listOf(FieldEdit(SettingKey.ReducedMotion, 0, FieldValue.BooleanValue(false))))
            check(store.edit(later) == EditResult.Durable(later.operationId, 2))
            val kept = store.snapshot(); val keptUndo = store.undoHistory(); store.inspectRecovery()
            if (stop != null) {
                val next = RetirementRequest(id(session, "next"), store.inspectRetirement().choices.single { it.generation == retirement.choice.generation })
                setupCut(UpgradeStep.RetirementPrepared) { store.retireGeneration(next) }
                val journal = File(root(session), "retirement.record").readBytes()
                check(store.stopRetirement(stop) == RetirementStopped(stop.operationId))
                exact(File(root(session), "retirement.record"), journal); remnants(target(session), remaining)
                refused { store.retireGeneration(retirement) }
            } else {
                check(store.retireGeneration(retirement) == RetirementApplied(retirement.operationId, retirement.choice.generation, retirement.choice.bytes))
                val nextId = id(session, "next-target"); createTarget(File(root(session), "g-$nextId"))
                val next = RetirementRequest(id(session, "next"), store.inspectRetirement().choices.single { it.generation == nextId })
                store.retireGeneration(next)
                val selector = File(root(session), "active.record").readBytes(); val receipt = File(root(session), "retirement.record").readBytes()
                refused { store.retireGeneration(retirement) }
                exact(File(root(session), "active.record"), selector); exact(File(root(session), "retirement.record"), receipt)
            }
            protectedDatabases(activeUnchanged = false)
            store.cancelRecoveryInspection(); check(store.snapshot() == kept && store.undoHistory() == keptUndo)
            trace("CLEANUP_VERIFIED session=$session family=$family cut=$cut oldPid=${data.getInt("pid")} newPid=${Process.myPid()} protectedGenerations=true originalsPreserved=true explicitMetadata=${kind != null} exactRetry=true laterIntentPreserved=true expiredRequestRefused=true sourceWriter=$sourceWriter reopenedWriter=${before.writerPolicy} steps=$steps")
        } finally { store.close() }
        deleteTestDatabase(context, name(session)); check(file.delete())
    }
}
