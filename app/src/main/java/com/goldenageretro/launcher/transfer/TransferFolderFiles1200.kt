/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.ContentResolver
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import androidx.core.net.toUri
import com.goldenageretro.launcher.storage.OwnedDownloads
import com.goldenageretro.persistence.DescriptorMembers
import java.io.File
import java.io.IOException

/** Exact provider observations for declared folders. Never delete, rename or adopt an existing external file. */
internal class TransferFolderFiles1200(private val resolver: ContentResolver,
    private val folders: TransferFolderAccess1200, private val hashes: TransferFileHashes) {

    fun writable(item: TransferItem): Boolean = item.folderId == null || bound(item) && checked(item, false)

    fun blocked(item: TransferItem, member: (String, String) -> TransferItem?, activity: () -> Unit,
        record: (TransferItem) -> Boolean): Boolean {
        val problem = problem(item, member, activity)
        if (problem != null && item.state != ItemState.Published) record(item.copy(reason = problem))
        return problem != null
    }

    /**
     * Publishes [item]'s file and says how: published, failed, or (the inventory sweep after Codex's seventeenth
     * re-audit) still verified with "publish_unconfirmed" when it is visible but its folder place could not be read
     * back now, never a name conflict that blocks the folder over a file that is in place. A file already visible from
     * an earlier attempt (stopped before its receipt) publishes again here.
     */
    fun publishReceipt(item: TransferItem): TransferItem? = item.uri?.let { uri ->
        // Visible by Android's acknowledgment or, when that is lost, by the row itself (Codex release re-audit 18,
        // finding 18-05).
        val ok = OwnedDownloads.publish(resolver, uri.toUri())
        if (!ok) return@let item.copy(state = ItemState.Failed, reason = "publish")
        if (item.folderId == null) return@let item.copy(state = ItemState.Published, reason = item.reason)
        when (try { exact(item, true) } catch (_: Exception) { null }) {
            true -> item.copy(state = ItemState.Published, reason = null)
            false -> item.also { failed -> failed.folderId?.let(folders::block) }
                .copy(state = ItemState.Failed, reason = "name_conflict")
            null -> item.copy(reason = "publish_unconfirmed")
        }
    }

    fun problem(item: TransferItem, member: (String, String) -> TransferItem?, activity: () -> Unit): String? = when {
        item.folderId == null -> null
        !bound(item) -> "folder_unavailable"
        else -> when (placed(item, item.state == ItemState.Published)) {
            true -> descriptorProblem(item, member, activity)
            false -> "name_conflict".also { folders.block(item.folderId) }
            // Not read now: never a name conflict that blocks the folder over a file that may be in place.
            null -> "check_unavailable"
        }
    }

    private fun bound(item: TransferItem): Boolean {
        val declared = item.folderId?.let { folders.source(it, item.path).first }
        val identity = declared?.source
        val sameSource = identity?.let { it.size == item.size && it.sha256 == item.sourceSha256 } == true
        return sameSource && declared.folder.destination == item.destination
    }

    fun exact(item: TransferItem, published: Boolean): Boolean = item.destination?.let { destination ->
        val uri = item.uri?.toUri()
        val requested = "$BASE/$destination/${item.path}"
        val metadata = uri?.let { value ->
            resolver.query(value, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == item.path.substringAfterLast('/') &&
                    cursor.getString(1).trimEnd('/') == requested.substringBeforeLast('/')
            } ?: throw IOException("the folder's files cannot be read now")
        } == true
        metadata && (!published || uri.let { value ->
            resolver.openFileDescriptor(value, "r")?.use { descriptor ->
                val actual = Os.readlink("/proc/self/fd/${descriptor.fd}")
                actual.endsWith("/$requested") && File(actual).name == item.path.substringAfterLast('/')
            } ?: throw IOException("the file cannot be opened now")
        } == true)
    } ?: false

    /**
     * [exact], three ways (the inventory sweep after Codex's seventeenth re-audit): true or false as the place reads,
     * and null when it cannot be read now.
     */
    fun placed(item: TransferItem, published: Boolean): Boolean? = try {
        exact(item, published)
    } catch (_: Exception) {
        null
    }

    /** Whether [item] is in its place; one read elsewhere blocks its folder, one that cannot be read now does not. */
    fun checked(item: TransferItem, published: Boolean): Boolean {
        val matches = placed(item, published)
        if (matches == false) item.folderId?.let(folders::block)
        return matches == true
    }

    /** Missing declared members may arrive later; a descriptor stays pending until every reference is verified. */
    fun descriptorProblem(item: TransferItem, member: (String, String) -> TransferItem?,
        activity: () -> Unit): String? =
        if (!DescriptorMembers.handles(item.path)) null else {
            val references = references(item)
            when {
                references == null -> "descriptor_invalid"
                references.any { it == item.path } -> "descriptor_invalid"
                references.any { path -> !memberReady(item, path, member, activity) } -> "members_pending"
                else -> null
            }
        }

    fun references(item: TransferItem): List<String>? {
        var result: List<String>? = null
        if (item.size <= DESCRIPTOR_BYTES && item.folderId != null) {
            try {
                val bytes = item.uri?.let { resolver.openInputStream(it.toUri()) }?.use { input ->
                    input.readBytesBounded1200(DESCRIPTOR_BYTES)
                }
                result = bytes?.takeIf { data ->
                    data.size.toLong() == item.size && TransferStore.sha256(data) == item.sourceSha256
                }
                    ?.let { DescriptorMembers.of(item.path, it) }?.map { segments ->
                    item.path.substringBeforeLast('/', "").let { parent ->
                        (if (parent.isEmpty()) "" else "$parent/") + segments.joinToString("/")
                    }
                }
            } catch (_: IOException) { /* Unsupported or changing bytes never establish a relationship. */ }
                catch (_: SecurityException) { /* Preserve inaccessible media. */ }
                catch (_: IllegalArgumentException) { /* Unsupported provider. */ }
        }
        return result
    }

    fun missing(item: TransferItem, member: (String, String) -> TransferItem?, activity: () -> Unit): List<String> =
        references(item)?.filter { !memberReady(item, it, member, activity) }.orEmpty()

    private fun memberReady(descriptor: TransferItem, path: String, member: (String, String) -> TransferItem?,
        activity: () -> Unit): Boolean {
        val folder = checkNotNull(descriptor.folderId)
        val declared = folders.source(folder, path).first?.source
        val found = member(folder, path)?.takeIf { it.state == ItemState.Published }
        return declared != null && found != null && declared.size == found.size &&
            declared.sha256 == found.sourceSha256 && checked(found, true) &&
            hashes.whole(found, activity) == declared.sha256
    }

    companion object {
        val BASE = "${Environment.DIRECTORY_DOWNLOADS}/Goldenage/Received"
        private const val DESCRIPTOR_BYTES = 1_048_576
    }
}

private fun java.io.InputStream.readBytesBounded1200(limit: Int): ByteArray? {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var count = read(buffer)
    while (count >= 0 && output.size() + count <= limit) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Transfer stopped")
        output.write(buffer, 0, count)
        count = read(buffer)
    }
    return if (count == -1) output.toByteArray() else null
}
