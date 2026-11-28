/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.persistence.SharedStorageAccess
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File

/** Writable BBS files only. Game sources, the BBS state and credentials are outside every offered root. */
object OwnedBbsStorage {
    data class Location(val id: String, val directory: File, val removable: Boolean)
    private const val SCHEME = "goldenage-owned-bbs"
    private const val DIRECT = "goldenage-path-bbs"

    fun locations(context: Context): List<Location> = buildList {
        val internal = File(context.filesDir, "bbs-files")
        if ((internal.isDirectory || internal.mkdir()) && internal.canRead() && internal.canWrite()) {
            add(Location("internal", internal, false))
        }
        for (shared in SharedStorageAccess.locations(context)) {
            if (shared.directory.canWrite()) add(Location(shared.id, shared.directory, shared.removable))
        }
        val storage = context.getSystemService(StorageManager::class.java)
        for (directory in context.getExternalFilesDirs("bbs-files").filterNotNull().take(8)) {
            if (Environment.getExternalStorageState(directory) != Environment.MEDIA_MOUNTED ||
                !directory.isDirectory || !directory.canRead() || !directory.canWrite()) continue
            val volume = storage?.getStorageVolume(directory) ?: continue
            val id = if (volume.isPrimary) "primary" else volume.uuid ?: continue
            if (id.length > 128 || id.any { it == '/' || it == ':' || it == '\\' }) continue
            add(Location(id, directory, volume.isRemovable))
        }
    }

    fun isOwned(uri: Uri): Boolean = uri.scheme == SCHEME || uri.scheme == DIRECT

    fun uri(context: Context, location: String, relative: String): Uri = Uri.Builder()
        .scheme(if (location.startsWith(SharedStorageAccess.PREFIX)) DIRECT else SCHEME).authority(context.packageName).appendPath("$location:$relative").build()

    /** Opaque app-owned locator, never an arbitrary file path or a fabricated SAF grant. */
    fun directory(context: Context, uri: Uri): File? = try {
        if (!isOwned(uri) || uri.authority != context.packageName || uri.query != null || uri.fragment != null ||
            uri.pathSegments.size != 1) null
        else {
            val document = uri.pathSegments[0]
            val split = document.indexOf(':')
            val root = if (split < 1) null else locations(context).singleOrNull { it.id == document.substring(0, split) }?.directory
            val relative = if (split < 1) "" else document.substring(split + 1)
            if (uri.scheme != (if (document.startsWith(SharedStorageAccess.PREFIX)) DIRECT else SCHEME)) null
            else if (document.startsWith(SharedStorageAccess.PREFIX)) {
                SharedStorageAccess.file(context, document).takeIf { it.isDirectory && it.canWrite() }
            }
            else if (root == null || java.nio.file.Files.isSymbolicLink(root.toPath()) || relative.length > 4096 || relative.startsWith('/') || relative.contains('\\') ||
                relative.contains('\u0000') || relative.split('/').any { it == "." || it == ".." }) null
            else {
                val base = root.canonicalFile
                val file = if (relative.isEmpty()) base else File(base, relative)
                file.takeIf { it.absoluteFile == it.canonicalFile &&
                    (it == base || it.path.startsWith(base.path + File.separator)) &&
                    it.isDirectory && it.canRead() && it.canWrite() }
            }
        }
    } catch (_: Exception) { null }
}
