/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.Process
import android.system.Os
import android.system.ErrnoException
import com.goldenageretro.peer.relay.JsonException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.UUID

internal data class ImageRecoveryEntry1009(val slot: String, val identity: String, val record: ImageJournalRecord1007?)
internal data class ImageRecoveryArchives1009(val names: List<String>, val truncated: Boolean,
    val namespaces: List<String> = emptyList(), val discarded: List<String> = emptyList(),
    val window: ImageArchiveWindow1022? = null)
internal data class ImageRecoveryView1009(val token: String, val entries: List<ImageRecoveryEntry1009>,
    val fenced: Boolean) {
    fun candidate(): ImageJournalRecord1007? {
        val records = entries.mapNotNull { it.record }
        val selected = records.maxByOrNull { it.phase.ordinal } ?: return null
        val compatible = records.all { old -> old.plan == selected.plan &&
            (old.imageUri == null || old.imageUri == selected.imageUri) &&
            (old.creditsUri == null || old.creditsUri == selected.creditsUri) }
        return selected.takeIf { compatible }
    }
}

/** Read-only fixed slots. Unreadable entries retain an identity but are never followed or interpreted. */
internal class ImageRecoverySlots1009(private val parent: File) {
    val root = File(parent, "image-exports")
    val marker = File(root, "active.json.recovery")
    private val reader = ImageJournalFiles1007(parent)

    fun view(): ImageRecoveryView1009 {
        imageRecoveryDirectory1009(parent)
        val entries = if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) emptyList()
            else {
                imageRecoveryDirectory1009(root)
                IMAGE_RECOVERY_SLOTS1009.map { entry1009(File(root, it), it) }
            }
        val fences = listOf(marker, File(root, "active.json.discard"))
        val fence = fences.map { if (Files.notExists(it.toPath(), NOFOLLOW_LINKS)) "absent" else identity1009(it) }
        val fenced = fence.any { it != "absent" }
        val token = imageRecoveryHash1009((entries.joinToString("\n") { it.slot + ":" + it.identity } +
            "\nfence:" + fence).toByteArray(Charsets.UTF_8))
        return ImageRecoveryView1009(token, entries, fenced)
    }

    fun bytes(file: File): ByteArray = reader.readFile1007(file)

    fun archives(): ImageRecoveryArchives1009 {
        imageRecoveryDirectory1009(parent)
        val namespaces = list1009(parent, "image-exports.preserved-")
        val local = if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) emptyList<String>() to false
            else { imageRecoveryDirectory1009(root); list1009(root, "active.json.preserved-") }
        val discarded = if (Files.notExists(root.toPath(), NOFOLLOW_LINKS)) emptyList<String>() to false
            else list1009(root, "active.json.discarded-")
        return ImageRecoveryArchives1009(local.first, local.second || namespaces.second || discarded.second,
            namespaces.first, discarded.first)
    }

    fun preserveNamespace(expectedToken: String): Boolean {
        val view = view()
        if (!view.fenced || view.token != expectedToken) return false
        imageRecoveryDirectory1009(parent)
        imageRecoveryDirectory1009(root)
        sync1001(root)
        sync1001(parent)
        Files.move(root.toPath(), File(parent, "image-exports.preserved-" + UUID.randomUUID()).toPath())
        sync1001(parent)
        return true
    }

    private fun list1009(directory: File, prefix: String): Pair<List<String>, Boolean> {
        val names = ArrayList<String>()
        var visited = 0
        var truncated = false
        Files.newDirectoryStream(directory.toPath()).use { stream ->
            for (entry in stream) {
                visited++
                if (visited > MAX_VISITED1009 || names.size >= MAX_ARCHIVES1009) { truncated = true; break }
                val name = entry.fileName.toString()
                if (name.startsWith(prefix) && name.removePrefix(prefix).matches(Regex("[0-9a-f-]{36}"))) names += name
            }
        }
        return names.sorted() to truncated
    }

    private fun entry1009(file: File, slot: String): ImageRecoveryEntry1009 {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return ImageRecoveryEntry1009(slot, "absent", null)
        val identity = identity1009(file)
        val bytes = try { reader.readFile1007(file) }
            catch (_: IOException) { null }
            catch (_: ErrnoException) { null }
        val record = bytes?.let {
            try { ImageJournalCodec1007.decode(it) }
            catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
            catch (_: JsonException) { null }
        }
        return ImageRecoveryEntry1009(slot, identity + ":" + (bytes?.let(::imageRecoveryHash1009) ?: "opaque"), record)
    }

    private fun identity1009(file: File): String {
        val stat = Os.lstat(file.path)
        return listOf(stat.st_dev, stat.st_ino, stat.st_mode, stat.st_uid, stat.st_nlink, stat.st_size,
            Files.getLastModifiedTime(file.toPath(), NOFOLLOW_LINKS).toMillis()).joinToString(":")
    }

    companion object {
        private const val MAX_VISITED1009 = 1_024
        private const val MAX_ARCHIVES1009 = 128
    }
}

internal val IMAGE_RECOVERY_SLOTS1009 = listOf("active.json", "active.json.new", "active.json.bak")
internal fun imageRecoveryHash1009(bytes: ByteArray): String =
    imageHex1006(MessageDigest.getInstance("SHA-256").digest(bytes))
internal fun imageRecoveryDirectory1009(file: File) {
    if (!Files.isDirectory(file.toPath(), NOFOLLOW_LINKS) || Os.lstat(file.path).st_uid != Process.myUid())
        imageFailure1008("Unsafe image recovery directory")
}
