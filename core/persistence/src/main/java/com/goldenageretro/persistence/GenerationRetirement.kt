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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class GenerationFile(val name: String, val identity: MetadataIdentity)
internal data class RetirementChoice(val namespace: String, val generation: UUID, val selector: String,
    val root: DirectoryIdentity, val directory: DirectoryIdentity, val files: List<GenerationFile>) {
    val bytes: Long get() = files.fold(0L) { total, file -> Math.addExact(total, file.identity.bytes) }
}
internal data class RetirementRequest(val operationId: UUID, val choice: RetirementChoice)
internal data class RetirementInventory(val choices: List<RetirementChoice>, val protected: Set<UUID>, val pending: RetirementRequest?)
internal data class RetirementApplied(val operationId: UUID, val generation: UUID, val bytes: Long)

/** One recovery-only retirement. Durable selector fencing precedes every generation unlink. */
internal object GenerationRetirement {
    private val names = setOf("database.db", "database.db-wal", "database.db-shm", "database.db-journal", "database.db.lck",
        "recovery.record", "prior-selector.record", "recovery.record.tmp", "prior-selector.record.tmp",
        "maintenance-archive.record", "maintenance-archive.record.tmp")
    private data class Record(val request: RetirementRequest, val active: UUID, val previous: UUID?, val complete: Boolean)
    private fun recordFile(root: File) = File(root, "retirement.record")
    private fun folder(root: File, id: UUID) = File(root, "g-$id")
    fun pendingGeneration(root: File): UUID? = read(root)?.takeUnless { it.complete }?.request?.choice?.generation

    fun requireIdle(root: File) {
        if (DatabaseGenerations.exists(root)) {
            directory(root)
            RetirementStop.requireIdle(root)
            check(!DatabaseGenerations.exists(File(root, "retirement.record.tmp"))) { "Reconcile temporary retirement metadata first" }
            check(read(root)?.complete != false) { "Finish the pending generation retirement before restoring or upgrading" }
        }
    }

    fun inspect(context: Context, name: String): RetirementInventory {
        val root = DatabaseGenerations.directory(context, name)
        directory(root)
        RetirementStop.requireIdle(root)
        val manifest = validActive(root)
        val record = read(root)
        if (record != null && !record.complete) return RetirementInventory(emptyList(),
            setOfNotNull(manifest.active, manifest.previous), record.request)
        val ids = generations(root)
        val dependencies = preparedDependencies(root, ids, manifest.active)
        val protected = setOfNotNull(manifest.active, manifest.previous) + dependencies.values
        val token = DatabaseRecovery.selectorToken(root)
        val choices = ids.filter { it !in protected }.map { id ->
            // Another operation's prepared snapshot is protected. Its own unfinished target may be abandoned explicitly.
            RetirementChoice(root.name, id, token, directory(root), directory(folder(root, id)), files(folder(root, id)))
        }
        return RetirementInventory(choices, protected, null)
    }

    /**
     * The superseded generations that are an unfinished recovery's own prepared target: a readable prepared (not
     * applied) receipt in a generation that is not active (baseline 195). Automatic cleanup keeps them within its
     * bound; explicit retirement may still choose them. An unreadable receipt refuses, as inspection does.
     */
    fun pendingTargets(context: Context, name: String): Set<UUID> {
        val root = DatabaseGenerations.directory(context, name)
        return preparedDependencies(root, generations(root), validActive(root).active).keys
    }

    /** How many generations the store holds now, within the inventory's own bound (baseline 195). */
    fun generationCount(context: Context, name: String): Int =
        generations(DatabaseGenerations.directory(context, name)).size

    fun apply(context: Context, name: String, request: RetirementRequest): RetirementApplied {
        val root = DatabaseGenerations.directory(context, name)
        val choice = request.choice
        check(choice.namespace == root.name && request.operationId != choice.generation)
        check(directory(root) == choice.root) { "Database namespace changed" }
        RetirementStop.requireIdle(root)
        val old = read(root)
        val record = if (old?.request?.operationId == request.operationId) {
            check(old.request == request) { "Retirement operation identity reused" }
            old
        } else {
            check(old == null || old.complete) { "Another retirement is unfinished" }
            val current = inspect(context, name)
            check(current.choices.any { it == choice }) { "Retirement selection is stale or protected" }
            val manifest = validActive(root)
            check(request.operationId != manifest.fence) { "Retirement requires a fresh fence identity" }
            Record(request, manifest.active, manifest.previous, false).also { write(root, it) }
        }
        val result = RetirementApplied(request.operationId, choice.generation, choice.bytes)
        if (record.complete) return result
        UpgradeProbe.reached(UpgradeStep.RetirementPrepared)
        val manifest = validActive(root)
        check(manifest.active == record.active && manifest.previous == record.previous) { "Active recovery path changed" }
        if (manifest.fence != request.operationId) {
            check(DatabaseRecovery.selectorToken(root) == choice.selector) { "Retirement fence is stale" }
            check(directory(folder(root, choice.generation)) == choice.directory)
            check(files(folder(root, choice.generation)) == choice.files) { "Generation changed before retirement" }
            val dependencies = preparedDependencies(root, generations(root), manifest.active)
            check(choice.generation !in setOfNotNull(manifest.active, manifest.previous) &&
                dependencies.filterKeys { it != choice.generation }.none { (id, previous) -> id == choice.generation || previous == choice.generation })
            DatabaseGenerations.writeManifest(root, DatabaseGenerations.Manifest(manifest.active, manifest.previous, request.operationId))
        }
        UpgradeProbe.reached(UpgradeStep.RetirementFenced)
        fun validateFence() {
            check(directory(root) == choice.root)
            check(DatabaseGenerations.readManifest(File(root, "active.record")) ==
                DatabaseGenerations.Manifest(record.active, record.previous, request.operationId)) { "Retirement fence changed" }
        }
        validateFence()
        val target = folder(root, choice.generation)
        if (DatabaseGenerations.exists(target)) {
            check(directory(target) == choice.directory) { "Generation directory was replaced" }
            val remaining = files(target)
            check(remaining.all { it in choice.files }) { "Generation files changed after retirement started" }
            for (entry in remaining) {
                validateFence()
                check(directory(target) == choice.directory)
                val file = File(target, entry.name)
                check(identity(file) == entry.identity)
                check(file.delete()) { "Generation file removal failed" }
                UpgradeProbe.reached(UpgradeStep.RetirementFileRemoved)
            }
            DatabaseGenerations.syncDirectory(target)
            check(target.delete()) { "Generation directory is not empty" }
        }
        DatabaseGenerations.syncDirectory(root)
        UpgradeProbe.reached(UpgradeStep.RetirementDirectoryRemoved)
        write(root, record.copy(complete = true))
        UpgradeProbe.reached(UpgradeStep.RetirementCompleted)
        return result
    }

    private fun validActive(root: File): DatabaseGenerations.Manifest {
        val manifest = DatabaseGenerations.readManifest(File(root, "active.record"))
        DatabaseGenerations.validateSqlite(DatabaseGenerations.database(root, manifest.active))
        manifest.previous?.let { DatabaseGenerations.regular(DatabaseGenerations.database(root, it)) }
        return manifest
    }
    private fun generations(root: File): List<UUID> = Files.newDirectoryStream(root.toPath()).use { entries ->
        val result = mutableListOf<UUID>()
        var seen = 0
        for (entry in entries) {
            check(++seen <= 32) { "Generation inventory is incomplete" }
            val text = entry.fileName.toString()
            if (!text.startsWith("g-")) continue
            val id = UUID.fromString(text.removePrefix("g-"))
            check(text == "g-$id" && result.size < 8) { "Generation inventory exceeds its bound" }
            directory(entry.toFile())
            result += id
        }
        result.sortedBy(UUID::toString)
    }
    private fun preparedDependencies(root: File, ids: List<UUID>, active: UUID): Map<UUID, UUID> = buildMap {
        for (id in ids) {
            val file = File(folder(root, id), "recovery.record")
            if (DatabaseGenerations.exists(file)) {
                val receipt = DatabaseRecovery.readReceipt(file)
                if (!receipt.applied && id != active) put(id, receipt.previous)
            }
        }
    }
    private fun files(directory: File): List<GenerationFile> = Files.newDirectoryStream(directory.toPath()).use { entries ->
        val result = mutableListOf<GenerationFile>()
        for (entry in entries) {
            val name = entry.fileName.toString()
            check(name in names && result.size < names.size) { "Unknown generation file; retained for inspection" }
            result += GenerationFile(name, identity(entry.toFile()))
        }
        result.sortedBy { it.name }
    }
    private fun directory(file: File): DirectoryIdentity = Os.lstat(file.path).let {
        check(OsConstants.S_ISDIR(it.st_mode))
        DirectoryIdentity(it.st_dev, it.st_ino)
    }
    private fun identity(file: File): MetadataIdentity {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return try {
            FileInputStream(fd).use { input ->
                val before = Os.fstat(fd)
                check(OsConstants.S_ISREG(before.st_mode) && before.st_size >= 0)
                val hash = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total = Math.addExact(total, count.toLong()); check(total <= before.st_size)
                    hash.update(buffer, 0, count)
                }
                val after = Os.fstat(fd)
                check(total == before.st_size && before.st_size == after.st_size && before.st_mtime == after.st_mtime &&
                    before.st_ctime == after.st_ctime && before.st_mode == after.st_mode)
                MetadataIdentity(before.st_dev, before.st_ino, total, before.st_mtime, before.st_ctime, before.st_mode,
                    hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
            }
        } finally {
            Os.close(fd)
        }
    }

    private fun write(root: File, record: Record) {
        val choice = record.request.choice
        fun dir(value: DirectoryIdentity) = JSONArray().put(value.device).put(value.inode)
        val entries = JSONArray()
        for (file in choice.files) {
            val i = file.identity
            entries.put(JSONArray().put(file.name).put(i.device).put(i.inode).put(i.bytes).put(i.modified).put(i.changed).put(i.mode).put(i.sha256))
        }
        val body = JSONObject().put("version", 1).put("operation", record.request.operationId.toString())
            .put("namespace", choice.namespace).put("generation", choice.generation.toString()).put("selector", choice.selector)
            .put("root", dir(choice.root)).put("directory", dir(choice.directory)).put("files", entries)
            .put("active", record.active.toString()).put("previous", record.previous?.toString() ?: "-")
            .put("complete", record.complete).toString()
        val bytes = (body + "\n" + digest(body.toByteArray()) + "\n").toByteArray()
        check(bytes.size <= 8192)
        val temporary = File(root, "retirement.record.tmp")
        val fd = Os.open(temporary.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY or OsConstants.O_NOFOLLOW, 384)
        try {
            FileOutputStream(fd).use { it.write(bytes); Os.fsync(fd) }
        } finally {
            Os.close(fd)
        }
        UpgradeProbe.reached(UpgradeStep.RetirementJournalSynced)
        Os.rename(temporary.path, recordFile(root).path)
        DatabaseGenerations.syncDirectory(root)
    }
    private fun read(root: File): Record? {
        val bytes = DatabaseRecovery.boundedRead(recordFile(root), 8192) ?: return null
        val lines = String(bytes).split('\n')
        check(lines.size == 3 && lines.last().isEmpty() && digest(lines[0].toByteArray()) == lines[1]) { "Invalid retirement journal" }
        val value = JSONObject(lines[0])
        check(value.getInt("version") == 1)
        fun uuid(key: String): UUID = UUID.fromString(value.getString(key)).also { check(it.toString() == value.getString(key)) }
        fun dir(key: String) = value.getJSONArray(key).let { check(it.length() == 2); DirectoryIdentity(it.getLong(0), it.getLong(1)) }
        val entries = value.getJSONArray("files")
        check(entries.length() <= names.size)
        val files = (0 until entries.length()).map { index ->
            val f = entries.getJSONArray(index)
            check(f.length() == 8 && f.getString(0) in names && f.getLong(3) >= 0 && f.getString(7).matches(Regex("[a-f0-9]{64}")))
            GenerationFile(f.getString(0), MetadataIdentity(f.getLong(1), f.getLong(2), f.getLong(3), f.getLong(4), f.getLong(5), f.getInt(6), f.getString(7)))
        }
        check(files.map { it.name } == files.map { it.name }.distinct().sorted())
        val choice = RetirementChoice(value.getString("namespace"), uuid("generation"), value.getString("selector"), dir("root"), dir("directory"), files)
        check(choice.namespace == root.name && choice.selector.matches(Regex("[a-f0-9]{64}")))
        val previous = value.getString("previous").let { if (it == "-") null else UUID.fromString(it).also { id -> check(id.toString() == it) } }
        return Record(RetirementRequest(uuid("operation"), choice), uuid("active"), previous, value.getBoolean("complete"))
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
