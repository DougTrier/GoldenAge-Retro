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
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

internal enum class MetadataKind(val temporary: String, val committed: String, val limit: Int = 1024) {
    Selector("active.pending", "active.record"),
    Retirement("retirement.record.tmp", "retirement.record", 8192),
    RetirementStop("retirement-stop.record.tmp", "retirement-stop.record", 16384),
    Receipt("recovery.record.tmp", "recovery.record"),
    PriorSelector("prior-selector.record.tmp", "prior-selector.record"),
}
internal data class MetadataSlot(val kind: MetadataKind, val generation: UUID? = null) {
    init { require((kind in setOf(MetadataKind.Selector, MetadataKind.Retirement, MetadataKind.RetirementStop)) == (generation == null)) }
}
internal data class DirectoryIdentity(val device: Long, val inode: Long)
internal data class MetadataIdentity(val device: Long, val inode: Long, val bytes: Long,
    val modified: Long, val changed: Long, val mode: Int, val sha256: String)
internal data class PendingMetadata(
    val namespace: String, val slot: MetadataSlot, val root: DirectoryIdentity,
    val parent: DirectoryIdentity, val selectorToken: String, val committedToken: String,
    val identity: MetadataIdentity,
)
internal data class MetadataInventory(val pending: List<PendingMetadata>, val unsafe: List<MetadataSlot>,
    val unsafeGenerations: List<UUID>, val truncated: Boolean)
internal enum class MetadataDiscardResult { Removed, AlreadyAbsent }

/** Fixed uncommitted slots only. Caller holds the store's quiesced recovery ownership. */
internal object RecoveryMetadata {
    fun inspect(context: Context, name: String): MetadataInventory {
        val root = DatabaseGenerations.directory(context, name)
        if (!DatabaseGenerations.exists(root)) return MetadataInventory(emptyList(), emptyList(), emptyList(), false)
        val rootIdentity = directory(root)
        val selector = DatabaseRecovery.selectorToken(root)
        val pending = mutableListOf<PendingMetadata>()
        val unsafe = mutableListOf<MetadataSlot>()
        val unsafeGenerations = mutableListOf<UUID>()
        fun inspectSlot(slot: MetadataSlot) {
            val parent = parent(root, slot)
            val file = File(parent, slot.kind.temporary)
            if (!DatabaseGenerations.exists(file)) return
            try {
                val parentIdentity = directory(parent)
                pending += PendingMetadata(root.name, slot, rootIdentity, parentIdentity, selector,
                    recordToken(File(parent, slot.kind.committed), slot.kind.limit), identity(file, slot.kind.limit))
            } catch (_: Exception) { unsafe += slot }
        }
        inspectSlot(MetadataSlot(MetadataKind.Selector))
        inspectSlot(MetadataSlot(MetadataKind.Retirement))
        inspectSlot(MetadataSlot(MetadataKind.RetirementStop))
        var truncated = false
        Files.newDirectoryStream(root.toPath()).use { entries ->
            var count = 0
            var generations = 0
            for (entry in entries) {
                if (++count > 32) { truncated = true; break }
                val text = entry.fileName.toString()
                if (!text.startsWith("g-")) continue
                if (++generations > 8) { truncated = true; break }
                val id = try { UUID.fromString(text.removePrefix("g-")) } catch (_: IllegalArgumentException) { continue }
                if (text != "g-$id") continue
                try { directory(entry.toFile()) } catch (_: Exception) { unsafeGenerations += id; continue }
                inspectSlot(MetadataSlot(MetadataKind.Receipt, id))
                inspectSlot(MetadataSlot(MetadataKind.PriorSelector, id))
            }
        }
        return MetadataInventory(pending.toList(), unsafe.toList(), unsafeGenerations.toList(), truncated)
    }

    fun discard(context: Context, name: String, selected: PendingMetadata): MetadataDiscardResult {
        val root = DatabaseGenerations.directory(context, name)
        check(selected.namespace == root.name) { "Metadata belongs to another store" }
        val parent = parent(root, selected.slot)
        val file = File(parent, selected.slot.kind.temporary)
        fun validateContext() {
            check(directory(root) == selected.root && directory(parent) == selected.parent) { "Metadata directory changed" }
            check(DatabaseRecovery.selectorToken(root) == selected.selectorToken) { "Recovery selection is stale" }
            check(recordToken(File(parent, selected.slot.kind.committed), selected.slot.kind.limit) == selected.committedToken) { "Committed record changed" }
        }
        validateContext()
        if (!DatabaseGenerations.exists(file)) {
            // The unlink may have completed before a lost acknowledgment/directory sync.
            DatabaseGenerations.syncDirectory(parent)
            return MetadataDiscardResult.AlreadyAbsent
        }
        check(identity(file, selected.slot.kind.limit) == selected.identity) { "Temporary metadata changed; inspect again" }
        UpgradeProbe.reached(UpgradeStep.BeforeMetadataDiscard)
        validateContext()
        check(identity(file, selected.slot.kind.limit) == selected.identity) { "Temporary metadata changed before discard" }
        check(file.delete()) { "Temporary metadata could not be removed" }
        UpgradeProbe.reached(UpgradeStep.AfterMetadataUnlink)
        DatabaseGenerations.syncDirectory(parent)
        return MetadataDiscardResult.Removed
    }

    private fun parent(root: File, slot: MetadataSlot): File = slot.generation?.let { File(root, "g-$it") } ?: root
    internal fun directory(file: File): DirectoryIdentity = Os.lstat(file.path).let {
        check(OsConstants.S_ISDIR(it.st_mode)) { "Recovery directory is not a real directory" }
        DirectoryIdentity(it.st_dev, it.st_ino)
    }
    private fun recordToken(file: File, limit: Int): String = DatabaseRecovery.boundedRead(file, limit)?.let { "present:${digest(it)}" } ?: "absent"
    internal fun identity(file: File, limit: Int): MetadataIdentity {
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return try {
            FileInputStream(fd).use { input ->
                val before = Os.fstat(fd)
                check(OsConstants.S_ISREG(before.st_mode) && before.st_size in 0..limit.toLong()) { "Unsafe temporary metadata" }
                val buffer = ByteArray(limit + 1)
                var size = 0
                while (size < buffer.size) {
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    size += count
                }
                val after = Os.fstat(fd)
                check(size.toLong() == before.st_size && before.st_size == after.st_size &&
                    before.st_mtime == after.st_mtime && before.st_ctime == after.st_ctime && before.st_mode == after.st_mode)
                MetadataIdentity(before.st_dev, before.st_ino, before.st_size, before.st_mtime, before.st_ctime,
                    before.st_mode, digest(buffer.copyOf(size)))
            }
        } finally {
            Os.close(fd)
        }
    }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}
