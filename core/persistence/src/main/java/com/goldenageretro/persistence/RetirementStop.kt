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

internal data class RetirementStopChoice(val namespace: String, val root: DirectoryIdentity, val selector: String,
    val journal: MetadataIdentity, val previousArchive: String)
internal data class RetirementStopRequest(val operationId: UUID, val choice: RetirementStopChoice)
internal data class RetirementStopInventory(val choice: RetirementStopChoice?, val pending: RetirementStopRequest?)
internal data class RetirementStopped(val operationId: UUID)

/** Explicit stop preserves the raw journal and every remaining generation file. */
internal object RetirementStop {
    private data class Archive(val request: RetirementStopRequest, val manifest: DatabaseGenerations.Manifest,
        val original: ByteArray, val complete: Boolean)
    private fun archive(root: File) = File(root, "retirement-stop.record")
    private fun temporary(root: File) = File(root, "retirement-stop.record.tmp")
    private fun journal(root: File) = File(root, "retirement.record")

    fun blocksInspection(root: File): Boolean = try {
        DatabaseGenerations.exists(temporary(root)) || read(root)?.complete == false
    } catch (_: Exception) { true }

    fun requireIdle(root: File) {
        check(!blocksInspection(root)) { "Reconcile the pending retirement stop before other maintenance" }
    }

    fun inspect(context: Context, name: String): RetirementStopInventory {
        val root = DatabaseGenerations.directory(context, name)
        RecoveryMetadata.directory(root)
        val known = read(root)
        if (known != null && !known.complete) return RetirementStopInventory(null, known.request)
        validActive(root)
        if (!DatabaseGenerations.exists(journal(root))) return RetirementStopInventory(null, null)
        val finished = try { GenerationRetirement.pendingGeneration(root) == null } catch (_: Exception) { false }
        if (finished) return RetirementStopInventory(null, null)
        val choice = RetirementStopChoice(root.name, RecoveryMetadata.directory(root), DatabaseRecovery.selectorToken(root),
            RecoveryMetadata.identity(journal(root), 8192), archiveToken(root))
        return RetirementStopInventory(choice, null)
    }

    fun apply(context: Context, name: String, request: RetirementStopRequest): RetirementStopped {
        val root = DatabaseGenerations.directory(context, name)
        check(root.name == request.choice.namespace && RecoveryMetadata.directory(root) == request.choice.root)
        val known = read(root)
        val record = if (known?.request?.operationId == request.operationId) {
            check(known.request == request) { "Stop operation identity reused" }
            known
        } else {
            check(known == null || known.complete) { "Another stop is unfinished" }
            check(inspect(context, name).choice == request.choice) { "Stop selection changed; inspect again" }
            val manifest = validActive(root)
            check(manifest.fence != request.operationId) { "Stop requires a fresh fence identity" }
            val original = requireNotNull(DatabaseRecovery.boundedRead(journal(root), 8192))
            check(original.size.toLong() == request.choice.journal.bytes && digest(original) == request.choice.journal.sha256)
            check(RecoveryMetadata.identity(journal(root), 8192) == request.choice.journal)
            Archive(request, manifest, original, false).also { write(root, it) }
        }
        val result = RetirementStopped(request.operationId)
        if (record.complete) return result
        UpgradeProbe.reached(UpgradeStep.StopPrepared)
        val current = validActive(root)
        check(current.active == record.manifest.active && current.previous == record.manifest.previous) { "Active recovery path changed" }
        if (current.fence != request.operationId) {
            check(DatabaseRecovery.selectorToken(root) == request.choice.selector) { "Stop selection is stale" }
            check(RecoveryMetadata.identity(journal(root), 8192) == request.choice.journal)
            DatabaseGenerations.writeManifest(root, current.copy(fence = request.operationId))
        }
        UpgradeProbe.reached(UpgradeStep.StopFenced)
        check(RecoveryMetadata.directory(root) == request.choice.root)
        check(DatabaseGenerations.readManifest(File(root, "active.record")) == record.manifest.copy(fence = request.operationId))
        if (DatabaseGenerations.exists(journal(root))) {
            check(RecoveryMetadata.identity(journal(root), 8192) == request.choice.journal) { "Retirement journal changed after stop began" }
            check(journal(root).delete()) { "Retirement journal could not be unlinked" }
        }
        DatabaseGenerations.syncDirectory(root)
        UpgradeProbe.reached(UpgradeStep.StopJournalRemoved)
        write(root, record.copy(complete = true))
        UpgradeProbe.reached(UpgradeStep.StopCompleted)
        return result
    }

    private fun validActive(root: File): DatabaseGenerations.Manifest =
        DatabaseGenerations.readManifest(File(root, "active.record")).also {
            DatabaseGenerations.validateSqlite(DatabaseGenerations.database(root, it.active))
        }
    private fun archiveToken(root: File): String = DatabaseRecovery.boundedRead(archive(root), 16384)
        ?.let { "present:${digest(it)}" } ?: "absent"
    private fun write(root: File, archive: Archive) {
        val choice = archive.request.choice
        val i = choice.journal
        val identity = JSONArray().put(i.device).put(i.inode).put(i.bytes).put(i.modified).put(i.changed).put(i.mode).put(i.sha256)
        val manifest = archive.manifest
        val body = JSONObject().put("version", 1).put("operation", archive.request.operationId.toString())
            .put("namespace", choice.namespace).put("root", JSONArray().put(choice.root.device).put(choice.root.inode))
            .put("selector", choice.selector).put("journal", identity).put("previousArchive", choice.previousArchive)
            .put("active", manifest.active.toString()).put("previous", manifest.previous?.toString() ?: "-")
            .put("fence", manifest.fence?.toString() ?: "-")
            .put("original", Base64.encodeToString(archive.original, Base64.NO_WRAP)).put("complete", archive.complete).toString()
        val bytes = (body + "\n" + digest(body.toByteArray()) + "\n").toByteArray()
        check(bytes.size <= 16384)
        val fd = Os.open(temporary(root).path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        try {
            FileOutputStream(fd).use { it.write(bytes); Os.fsync(fd) }
        } finally {
            Os.close(fd)
        }
        UpgradeProbe.reached(UpgradeStep.StopArchiveSynced)
        Os.rename(temporary(root).path, archive(root).path)
        DatabaseGenerations.syncDirectory(root)
    }
    private fun read(root: File): Archive? {
        val bytes = DatabaseRecovery.boundedRead(archive(root), 16384) ?: return null
        val lines = String(bytes).split('\n')
        check(lines.size == 3 && lines.last().isEmpty() && digest(lines[0].toByteArray()) == lines[1]) { "Invalid stop archive" }
        val value = JSONObject(lines[0])
        check(value.getInt("version") == 1)
        fun uuid(key: String): UUID = UUID.fromString(value.getString(key)).also { check(it.toString() == value.getString(key)) }
        fun optional(key: String): UUID? = if (value.getString(key) == "-") null else uuid(key)
        val dir = value.getJSONArray("root").also { check(it.length() == 2) }
        val i = value.getJSONArray("journal").also { check(it.length() == 7) }
        val identity = MetadataIdentity(i.getLong(0), i.getLong(1), i.getLong(2), i.getLong(3), i.getLong(4), i.getInt(5), i.getString(6))
        check(identity.bytes in 0..8192 && identity.sha256.matches(Regex("[a-f0-9]{64}")))
        val choice = RetirementStopChoice(value.getString("namespace"), DirectoryIdentity(dir.getLong(0), dir.getLong(1)),
            value.getString("selector"), identity, value.getString("previousArchive"))
        check(choice.namespace == root.name && choice.selector.matches(Regex("[a-f0-9]{64}")))
        check(choice.previousArchive == "absent" || choice.previousArchive.matches(Regex("present:[a-f0-9]{64}")))
        val original = Base64.decode(value.getString("original"), Base64.NO_WRAP)
        check(original.size.toLong() == identity.bytes && digest(original) == identity.sha256)
        return Archive(RetirementStopRequest(uuid("operation"), choice),
            DatabaseGenerations.Manifest(uuid("active"), optional("previous"), optional("fence")), original, value.getBoolean("complete"))
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
