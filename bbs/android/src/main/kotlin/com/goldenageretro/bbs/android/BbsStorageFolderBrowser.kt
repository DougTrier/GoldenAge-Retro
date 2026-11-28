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

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.goldenageretro.persistence.SharedStorageAccess
import com.goldenageretro.persistence.StorageSourceKind
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.persistence.StorageBrowserPage
import com.goldenageretro.persistence.StorageFolderBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.file.Files

/** Writable BBS storage is disjoint from read-only games, state and credentials. */
class BbsStorageFolderBrowser(context: Context) : StorageFolderBrowser {
    private val app = context.applicationContext
    private val authorized = AndroidStorageFolderBrowser(app)
    private val roots = linkedMapOf<String, StorageBrowserFolder>()

    override fun accessRequest(): Intent? = authorized.accessRequest()

    override suspend fun locations(): List<StorageBrowserFolder> = withContext(Dispatchers.IO) {
        val own = OwnedBbsStorage.locations(app).map {
            val uri = OwnedBbsStorage.uri(app, it.id, "").toString()
            val name = when { it.id.startsWith(SharedStorageAccess.PREFIX) -> SharedStorageAccess.locations(app).single { root -> root.id == it.id }.name
                it.id == "internal" -> "GoldenAge BBS files · internal"
                it.removable -> "GoldenAge BBS files · removable ${it.id}"
                else -> "GoldenAge BBS files · device storage" }
            StorageBrowserFolder(uri, "", name, true,
                if (it.id.startsWith(SharedStorageAccess.PREFIX)) StorageSourceKind.DirectPath else StorageSourceKind.AppOwned)
        }
        val grants = app.contentResolver.persistedUriPermissions.filter { it.isReadPermission && it.isWritePermission }
            .map { it.uri.toString() }.toSet()
        val prior = authorized.locations().filter { it.location in grants }
        roots.clear(); (own + prior).forEach { roots[it.location] = it }
        roots.values.toList()
    }

    override suspend fun children(folder: StorageBrowserFolder, offset: Int): StorageBrowserPage = withContext(Dispatchers.IO) {
        check(roots.containsKey(folder.location)) { "Location changed" }
        val root = folder.location.toUri()
        if (!OwnedBbsStorage.isOwned(root)) return@withContext authorized.children(folder, offset)
        require(offset in 0..100_000)
        val base = OwnedBbsStorage.directory(app, root) ?: error("Storage unavailable")
        val selected = OwnedBbsStorage.uri(app, root.pathSegments.single().substringBefore(':'), folder.document)
        val directory = OwnedBbsStorage.directory(app, selected) ?: error("Folder unavailable")
        check(directory == base || directory.path.startsWith(base.path + java.io.File.separator))
        val stamp = directory.lastModified()
        val deadline = System.nanoTime() + 5_000_000_000L
        val result = mutableListOf<StorageBrowserFolder>()
        var visited = 0
        var next: Int? = null
        Files.newDirectoryStream(directory.toPath()).use { stream ->
            for (entry in stream) {
                currentCoroutineContext().ensureActive()
                check(++visited <= 100_000 && System.nanoTime() <= deadline) { "Folder listing too large" }
                if (visited <= offset) continue
                val file = entry.toFile()
                if (!file.isDirectory || file.absoluteFile != file.canonicalFile || !file.canRead() || !file.canWrite()) continue
                if (result.size == 48) { next = visited - 1; break }
                result.add(StorageBrowserFolder(folder.location, file.relativeTo(base).invariantSeparatorsPath, file.name, true, folder.sourceKind))
            }
        }
        check(directory.lastModified() == stamp && OwnedBbsStorage.directory(app, selected) != null) { "Folder changed" }
        StorageBrowserPage(result, next)
    }

    override suspend fun selection(folder: StorageBrowserFolder): Intent? = withContext(Dispatchers.IO) {
        if (!folder.canChoose || !roots.containsKey(folder.location)) return@withContext null
        val root = folder.location.toUri()
        if (!OwnedBbsStorage.isOwned(root)) return@withContext authorized.selection(folder)?.takeIf {
            app.contentResolver.persistedUriPermissions.any { grant -> grant.uri == it.data && grant.isReadPermission && grant.isWritePermission }
        }?.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val selected = OwnedBbsStorage.uri(app, root.pathSegments.single().substringBefore(':'), folder.document)
        if (OwnedBbsStorage.directory(app, selected) == null) null else Intent().setData(selected)
    }
}
