/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.persistence

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File
import java.io.FileNotFoundException

/** Dedicated game directories only; database, settings and credentials never enter this catalog. */
internal data class OwnedGameLocation(val id: String, val directory: File, val removable: Boolean)

internal object OwnedGameStorage {
    const val PROOF = "goldenage.owned.read.v1"
    const val READABLE = "readable"
    private val authorities = setOf(
        "com.goldenageretro.launcher.ownedfolders",
        "com.goldenageretro.launcher.debug.ownedfolders",
        "com.goldenageretro.launcher.proof.ownedfolders",
        "com.goldenageretro.launcher.themeproof.ownedfolders",
    )

    fun authority(context: Context): String = context.packageName + ".ownedfolders"

    fun locations(context: Context): List<OwnedGameLocation> = buildList {
        val internal = File(context.filesDir, "games")
        if ((internal.isDirectory || internal.mkdir()) && internal.canRead()) add(OwnedGameLocation("internal", internal, false))
        val storage = context.getSystemService(StorageManager::class.java)
        for (dir in context.getExternalFilesDirs("games").filterNotNull().take(8)) {
            val state = Environment.getExternalStorageState(dir)
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
            if (!dir.isDirectory || !dir.canRead()) continue
            val volume = storage?.getStorageVolume(dir) ?: continue
            val id = if (volume.isPrimary) "primary" else volume.uuid ?: continue
            if (id.length > 128 || id.contains('/') || id.contains(':')) continue
            add(OwnedGameLocation(id, dir, volume.isRemovable))
        }
    }

    /** IDs are scoped relative names, not user-supplied absolute paths; symlinks are refused. */
    fun file(context: Context, documentId: String): File = Resolver(context).file(documentId)

    /**
     * Resolves document IDs exactly as [file] does, reading the storage locations once for many IDs (INV-436, baseline
     * 523): read for every entry, those lookups cost a folder of 20,000 games its 5-second listing on the Odin. Every
     * ID still passes its own containment and link check.
     */
    class Resolver(private val context: Context) {
        private val owned by lazy { locations(context) }
        private val shared by lazy { SharedStorageAccess.locations(context) }

        fun file(documentId: String): File {
            if (documentId.length > 4096) throw FileNotFoundException("Invalid game folder")
            if (documentId.startsWith(SharedStorageAccess.PREFIX)) return SharedStorageAccess.file(shared, documentId)
            val split = documentId.indexOf(':')
            if (split < 1) throw FileNotFoundException("Invalid game folder")
            val location = owned.singleOrNull { it.id == documentId.substring(0, split) }
                ?: throw FileNotFoundException("Storage unavailable")
            return ownedGameFile(location.directory, documentId.substring(split + 1))
        }
    }

    fun isOwn(uri: Uri): Boolean = uri.scheme == "content" && uri.authority in authorities

    /** Whether [authority] is one of Goldenage's own folders providers. */
    fun isOwnAuthority(authority: String): Boolean = authority in authorities

    /** Only the non-exported own-UID provider can answer this live capability proof. */
    fun readable(resolver: ContentResolver, uri: Uri): Boolean {
        if (!isOwn(uri) || uri.pathSegments.size != 2 || uri.pathSegments.first() != "tree") return false
        return try { resolver.call(uri, PROOF, DocumentsContract.getTreeDocumentId(uri), null)?.getBoolean(READABLE) == true }
        catch (_: Exception) { false }
    }
}

/** Shared exact-root access predicate: real Android grants OR proven own-UID game storage, never inferred grants. */
fun rootReadAccess(resolver: ContentResolver, uri: Uri): Boolean =
    resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission } || OwnedGameStorage.readable(resolver, uri)

/** Pure containment guard, also exercised by JVM tests. Existing bytes are never changed. */
internal fun ownedGameFile(root: File, relative: String): File {
    if (java.nio.file.Files.isSymbolicLink(root.toPath()) || relative.startsWith('/') || relative.contains('\\') || relative.split('/').any { it == "." || it == ".." } ||
        relative.contains('\u0000')) throw FileNotFoundException("Invalid game folder")
    val base = root.canonicalFile
    val candidate = if (relative.isEmpty()) base else File(base, relative)
    if (candidate.absoluteFile != candidate.canonicalFile ||
        (candidate != base && !candidate.path.startsWith(base.path + File.separator)) || !candidate.exists() || !candidate.canRead()) {
        throw FileNotFoundException("Game folder unavailable")
    }
    return candidate
}
