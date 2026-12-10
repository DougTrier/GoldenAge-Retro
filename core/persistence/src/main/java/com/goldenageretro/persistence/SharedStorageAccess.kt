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
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/** Access classes are distinct even when a document adapter transports filesystem reads. */
enum class StorageSourceKind { SafTree, AppOwned, DirectPath, NetworkShare }

/** Mounted shared volumes, authorized by Android special access; never a fabricated SAF grant. */
object SharedStorageAccess {
    data class Location(val id: String, val directory: File, val name: String, val removable: Boolean)
    const val PREFIX = "shared-"

    fun request(context: Context): Intent? {
        if (Environment.isExternalStorageManager()) return null
        val app = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))
        if (app.resolveActivity(context.packageManager) != null) return app
        val general = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        return general.takeIf { it.resolveActivity(context.packageManager) != null }
    }

    fun locations(context: Context): List<Location> {
        if (!Environment.isExternalStorageManager()) return emptyList()
        val manager = context.getSystemService(StorageManager::class.java) ?: return emptyList()
        return manager.storageVolumes.take(16).mapNotNull { volume ->
            if (volume.state !in setOf(Environment.MEDIA_MOUNTED, Environment.MEDIA_MOUNTED_READ_ONLY)) return@mapNotNull null
            val directory = volume.directory?.canonicalFile ?: return@mapNotNull null
            if (!directory.isDirectory || !directory.canRead()) return@mapNotNull null
            val key = if (volume.isPrimary) "primary" else volume.uuid ?: return@mapNotNull null
            if (key.length > 128 || key.any { it == '/' || it == ':' || it == '\\' }) return@mapNotNull null
            Location(PREFIX + key, directory, volume.getDescription(context), volume.isRemovable)
        }.distinctBy { it.directory.path }
    }

    fun file(context: Context, document: String): File = file(locations(context), document)

    /** As [file], against [locations] the caller read once for many documents (INV-436, baseline 523). */
    fun file(locations: List<Location>, document: String): File {
        val split = document.indexOf(':')
        if (split < 1) throw FileNotFoundException("Invalid shared location")
        val location = locations.singleOrNull { it.id == document.substring(0, split) }
            ?: throw FileNotFoundException("Shared storage access unavailable")
        return sharedStorageFile(location.directory, document.substring(split + 1))
    }

    /** Aliases resolve to one volume-relative identity; access is still checked on every use. */
    fun document(context: Context, path: File): String? = try {
        val canonical = path.canonicalFile
        locations(context).firstNotNullOfOrNull { root ->
            if (canonical != root.directory && !canonical.path.startsWith(root.directory.path + File.separator)) null
            else (root.id + ":" + canonical.relativeTo(root.directory).invariantSeparatorsPath)
                .takeIf { file(context, it) == canonical }
        }
    } catch (_: Exception) { null }
}

/** No traversal, symlink descendants or other apps' private external directories. */
internal fun sharedStorageFile(root: File, relative: String): File {
    val pieces = relative.split('/')
    if (relative.length > 4096 || relative.startsWith('/') || relative.contains('\\') || relative.contains('\u0000') ||
        pieces.any { it == "." || it == ".." } || (relative.isNotEmpty() && pieces.any { it.isEmpty() }) ||
        (pieces.firstOrNull().equals("Android", ignoreCase = true) &&
            (pieces.getOrNull(1).equals("data", ignoreCase = true) ||
                pieces.getOrNull(1).equals("obb", ignoreCase = true)))) {
        throw FileNotFoundException("Invalid shared folder")
    }
    val base = root.canonicalFile
    var current = base
    for (piece in pieces.filter { it.isNotEmpty() }) {
        current = File(current, piece)
        if (Files.isSymbolicLink(current.toPath())) throw FileNotFoundException("Symlink unavailable")
    }
    if (current.absoluteFile != current.canonicalFile ||
        (current != base && !current.path.startsWith(base.path + File.separator)) || !current.exists() || !current.canRead()) {
        throw FileNotFoundException("Shared folder unavailable")
    }
    return current
}
