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
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class MaintenanceRecoveryChoice(val source: RecoveryCandidate, val root: DirectoryIdentity,
    val records: List<GenerationFile>)
internal data class MaintenanceRecoveryRequest(val operationId: UUID, val choice: MaintenanceRecoveryChoice)
internal data class MaintenanceRecoveryInventory(val choices: List<MaintenanceRecoveryChoice>,
    val pending: MaintenanceRecoveryRequest?)

/** Explicit recovery archives broken maintenance before publishing a selected validated copy. */
internal object MaintenanceRecovery {
    const val ARCHIVE_LIMIT = 73728
    private val slots = linkedMapOf("retirement.record" to 8192, "retirement.record.tmp" to 8192,
        "retirement-stop.record" to 16384, "retirement-stop.record.tmp" to 16384)
    private fun archive(target: File) = File(requireNotNull(target.parentFile), "maintenance-archive.record")

    suspend fun inspect(context: Context, name: String): MaintenanceRecoveryInventory {
        val root = DatabaseGenerations.directory(context, name)
        val identity = RecoveryMetadata.directory(root)
        val active = try { DatabaseGenerations.readManifest(File(root, "active.record")).active } catch (_: Exception) { null }
        if (active != null) {
            val target = DatabaseGenerations.database(root, active)
            if (DatabaseGenerations.exists(archive(target))) {
                val request = read(target).first
                val receipt = DatabaseRecovery.readReceipt(File(requireNotNull(target.parentFile), "recovery.record"))
                check(request.operationId == active && request.choice.root == identity)
                check(receipt.request == DatabaseRecovery.requestDigest(request.choice.source, request.choice))
                if (!receipt.applied) return MaintenanceRecoveryInventory(emptyList(), request)
            }
        }
        check(!DatabaseGenerations.exists(File(root, "active.pending"))) { "Reconcile the temporary selector first" }
        val records = records(root)
        check(records.isNotEmpty()) { "No maintenance metadata requires compound recovery" }
        val inventory = DatabaseRecovery.inspect(context, name, reviewMaintenance = true)
        check(!inventory.truncated) { "Recovery inventory is incomplete" }
        return MaintenanceRecoveryInventory(inventory.candidates.filter { it.readability == RecoveryReadability.Readable }
            .map { MaintenanceRecoveryChoice(it, identity, records) }, null)
    }

    fun validate(root: File, choice: MaintenanceRecoveryChoice) {
        check(choice.source.namespace == root.name && RecoveryMetadata.directory(root) == choice.root)
        check(choice.source.selectorToken == DatabaseRecovery.selectorToken(root)) { "Maintenance selection is stale" }
        check(!DatabaseGenerations.exists(File(root, "active.pending"))) { "Reconcile the temporary selector first" }
        check(choice.records.isNotEmpty() && records(root) == choice.records) { "Maintenance metadata changed" }
    }

    fun prepare(root: File, target: File, request: MaintenanceRecoveryRequest) {
        validate(root, request.choice)
        val originals = JSONObject()
        for (entry in request.choice.records) {
            val bytes = requireNotNull(DatabaseRecovery.boundedRead(File(root, entry.name), slots.getValue(entry.name)))
            check(bytes.size.toLong() == entry.identity.bytes && digest(bytes) == entry.identity.sha256)
            originals.put(entry.name, Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
        validate(root, request.choice)
        val body = JSONObject().put("version", 1).put("operation", request.operationId.toString())
            .put("choice", encode(request.choice)).put("originals", originals).toString()
        val bytes = (body + "\n" + digest(body.toByteArray()) + "\n").toByteArray()
        check(bytes.size <= ARCHIVE_LIMIT)
        val file = archive(target)
        check(!DatabaseGenerations.exists(file))
        val temporary = File(requireNotNull(file.parentFile), "${file.name}.tmp")
        val fd = Os.open(temporary.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        try {
            FileOutputStream(fd).use { it.write(bytes); Os.fsync(fd) }
        } finally {
            Os.close(fd)
        }
        UpgradeProbe.reached(UpgradeStep.MaintenanceArchiveSynced)
        Os.rename(temporary.path, file.path)
        DatabaseGenerations.syncDirectory(requireNotNull(file.parentFile))
        UpgradeProbe.reached(UpgradeStep.MaintenanceArchived)
    }

    fun finish(root: File, target: File, request: MaintenanceRecoveryRequest) {
        check(read(target).first == request) { "Maintenance archive does not match recovery" }
        fun fence() {
            check(RecoveryMetadata.directory(root) == request.choice.root)
            val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
            check(manifest.active == request.operationId && manifest.fence == request.operationId) {
                "Recovery is no longer active; maintenance retained"
            }
        }
        fence()
        val expected = request.choice.records.associateBy { it.name }
        for ((name, limit) in slots) {
            fence()
            val file = File(root, name)
            if (!DatabaseGenerations.exists(file)) continue
            val entry = requireNotNull(expected[name]) { "New maintenance record appeared" }
            check(RecoveryMetadata.identity(file, limit) == entry.identity) { "Maintenance record changed after publication" }
            UpgradeProbe.reached(UpgradeStep.BeforeMaintenanceUnlink)
            fence()
            check(RecoveryMetadata.identity(file, limit) == entry.identity)
            check(file.delete()) { "Archived maintenance record could not be removed" }
            UpgradeProbe.reached(UpgradeStep.AfterMaintenanceUnlink)
        }
        DatabaseGenerations.syncDirectory(root)
        UpgradeProbe.reached(UpgradeStep.MaintenanceCleared)
        fence()
        check(slots.keys.none { DatabaseGenerations.exists(File(root, it)) }) { "Maintenance appeared during cleanup" }
    }

    fun token(choice: MaintenanceRecoveryChoice): String {
        // Versioned, fixed-order canonical binding; independent of JSON object ordering.
        val s = choice.source
        val body = "GARMAINT1\n${s.namespace}\n${s.physicalGeneration ?: "legacy"}\n${s.schema}\n${s.logicalGeneration}\n${s.revision}\n${s.fingerprint}\n${s.selectorToken}\n${s.readability}\n${choice.root.device}\n${choice.root.inode}\n" +
            choice.records.joinToString("") { r ->
                val i = r.identity
                "${r.name}\n${i.device}\n${i.inode}\n${i.bytes}\n${i.modified}\n${i.changed}\n${i.mode}\n${i.sha256}\n"
            }
        return digest(body.toByteArray())
    }

    private fun records(root: File): List<GenerationFile> = slots.mapNotNull { (name, limit) ->
        File(root, name).takeIf { DatabaseGenerations.exists(it) }?.let { GenerationFile(name, RecoveryMetadata.identity(it, limit)) }
    }

    private fun encode(choice: MaintenanceRecoveryChoice): JSONObject {
        val source = choice.source
        val entries = JSONArray()
        for (r in choice.records) {
            val i = r.identity
            entries.put(JSONArray().put(r.name).put(i.device).put(i.inode).put(i.bytes).put(i.modified).put(i.changed).put(i.mode).put(i.sha256))
        }
        return JSONObject().put("namespace", source.namespace).put("generation", source.physicalGeneration?.toString() ?: "legacy")
            .put("schema", requireNotNull(source.schema)).put("logical", source.logicalGeneration?.toString() ?: "-")
            .put("revision", source.revision ?: -1L).put("fingerprint", requireNotNull(source.fingerprint))
            .put("selector", source.selectorToken).put("root", JSONArray().put(choice.root.device).put(choice.root.inode))
            .put("records", entries)
    }

    private fun read(target: File): Pair<MaintenanceRecoveryRequest, Map<String, ByteArray>> {
        RecoveryMetadata.directory(requireNotNull(target.parentFile))
        val bytes = requireNotNull(DatabaseRecovery.boundedRead(archive(target), ARCHIVE_LIMIT))
        val lines = String(bytes).split('\n')
        check(lines.size == 3 && lines.last().isEmpty() && digest(lines[0].toByteArray()) == lines[1])
        val json = JSONObject(lines[0]); check(json.getInt("version") == 1)
        fun uuid(value: String) = UUID.fromString(value).also { check(it.toString() == value) }
        val c = json.getJSONObject("choice")
        val source = RecoveryCandidate(c.getString("namespace"), c.getString("generation").let { if (it == "legacy") null else uuid(it) },
            c.getInt("schema"), c.getString("logical").let { if (it == "-") null else uuid(it) },
            c.getLong("revision").let { if (it == -1L) null else it }, c.getString("fingerprint"), c.getString("selector"), RecoveryReadability.Readable)
        check(source.schema in 1..DatabaseGenerations.VERSION && (source.revision == null || source.revision >= 0))
        check(requireNotNull(source.fingerprint).matches(Regex("[a-f0-9]{64}")) && source.selectorToken.matches(Regex("[a-f0-9]{64}")))
        val d = c.getJSONArray("root").also { check(it.length() == 2) }
        val values = c.getJSONArray("records").also { check(it.length() in 1..4) }
        val records = (0 until values.length()).map { index ->
            val r = values.getJSONArray(index).also { check(it.length() == 8) }
            val name = r.getString(0); val limit = slots.getValue(name)
            val identity = MetadataIdentity(r.getLong(1), r.getLong(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getInt(6), r.getString(7))
            check(identity.bytes in 0..limit.toLong() && identity.sha256.matches(Regex("[a-f0-9]{64}")))
            GenerationFile(name, identity)
        }
        check(records.map { it.name } == slots.keys.filter { key -> records.any { it.name == key } })
        val originals = json.getJSONObject("originals"); check(originals.length() == records.size)
        val raw = records.associate { r ->
            val original = Base64.decode(originals.getString(r.name), Base64.NO_WRAP)
            check(original.size.toLong() == r.identity.bytes && digest(original) == r.identity.sha256)
            r.name to original
        }
        return MaintenanceRecoveryRequest(uuid(json.getString("operation")),
            MaintenanceRecoveryChoice(source, DirectoryIdentity(d.getLong(0), d.getLong(1)), records)) to raw
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
