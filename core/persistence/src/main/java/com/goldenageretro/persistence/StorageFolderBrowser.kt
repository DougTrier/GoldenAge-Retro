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
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Opaque scoped identity; display names never select a different location or document. */
data class StorageBrowserFolder(val location: String, val document: String, val name: String, val canChoose: Boolean,
    val sourceKind: StorageSourceKind = StorageSourceKind.SafTree)
/** One page of folders, and where the next page starts if there is one. */
data class StorageBrowserPage(val folders: List<StorageBrowserFolder>, val nextOffset: Int?)

/** Small authorized-folder boundary; later storage adapters can supply this same navigation contract. */
interface StorageFolderBrowser {
    fun accessRequest(): Intent? = null
    suspend fun locations(): List<StorageBrowserFolder>
    suspend fun children(folder: StorageBrowserFolder, offset: Int = 0): StorageBrowserPage
    suspend fun selection(folder: StorageBrowserFolder): Intent?
}

/** App-owned, explicitly authorized shared filesystems, and real persisted SAF grants. */
class AndroidStorageFolderBrowser(context: Context) : StorageFolderBrowser {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val roots = linkedMapOf<String, Uri>()

    override fun accessRequest(): Intent? = SharedStorageAccess.request(app)

    /** The added shares, by ID and label; none while the app has not registered its client. */
    private fun shares(): List<Pair<String, String>> {
        val backend = NetworkShares.backend ?: return emptyList()
        return (backend as? NetworkShareListing)?.shares()?.filter { backend.known(it.first) }.orEmpty()
    }

    override suspend fun locations(): List<StorageBrowserFolder> = withContext(Dispatchers.IO) {
        val next = linkedMapOf<String, Uri>()
        val result = mutableListOf<StorageBrowserFolder>()
        for (owned in OwnedGameStorage.locations(app)) {
            currentCoroutineContext().ensureActive()
            val tree = DocumentsContract.buildTreeDocumentUri(OwnedGameStorage.authority(app), owned.id + ":")
            next[tree.toString()] = tree
            val label = when { owned.id == "internal" -> "GoldenAge games · internal"
                owned.removable -> "GoldenAge games · removable ${owned.id}"
                else -> "GoldenAge games · device storage" }
            result.add(StorageBrowserFolder(tree.toString(), owned.id + ":", label, true, StorageSourceKind.AppOwned))
        }
        for (shared in SharedStorageAccess.locations(app)) {
            val tree = DocumentsContract.buildTreeDocumentUri(OwnedGameStorage.authority(app), shared.id + ":")
            next[tree.toString()] = tree
            result.add(StorageBrowserFolder(tree.toString(), shared.id + ":", shared.name, true, StorageSourceKind.DirectPath))
        }
        // Shares the person added (IMP-31.05): each share's root, named by its server and share.
        for (share in shares()) {
            val tree = DocumentsContract.buildTreeDocumentUri(OwnedGameStorage.authority(app), NetworkShares.rootId(share.first))
            next[tree.toString()] = tree
            result.add(StorageBrowserFolder(tree.toString(), NetworkShares.rootId(share.first), share.second, true,
                StorageSourceKind.NetworkShare))
        }
        for (grant in resolver.persistedUriPermissions.filter { it.isReadPermission }.take(128)) {
            currentCoroutineContext().ensureActive()
            val tree = grant.uri
            if (tree.pathSegments.size != 2 || tree.pathSegments.first() != "tree") continue
            val id = DocumentsContract.getTreeDocumentId(tree)
            if (id.isBlank() || id.length > 4096) continue
            val name = try {
                resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, id), arrayOf(Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE), null, null, null)?.use {
                    if (!it.moveToFirst() || it.getString(1) != Document.MIME_TYPE_DIR) null else it.getString(0)
                }
            } catch (_: RuntimeException) { null }
            if (name.isNullOrBlank()) continue
            next[tree.toString()] = tree
            result.add(StorageBrowserFolder(tree.toString(), id, name, true))
        }
        roots.clear(); roots.putAll(next)
        result.distinctBy { it.location }
    }

    override suspend fun children(folder: StorageBrowserFolder, offset: Int): StorageBrowserPage = withContext(Dispatchers.IO) {
        require(offset in 0..100_000)
        val tree = roots[folder.location] ?: error("Location changed")
        check(rootReadAccess(resolver, tree)) { "Access unavailable" }
        val signal = CancellationSignal()
        val cancellation = currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { signal.cancel() }
        try {
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder.document)
            val result = mutableListOf<StorageBrowserFolder>()
            var visited = 0
            var more = false
            resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
                null, null, null, signal)?.use { cursor ->
                check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) && !cursor.extras.containsKey(DocumentsContract.EXTRA_ERROR)) {
                    "Folder listing incomplete"
                }
                while (cursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    check(++visited <= 100_000) { "Folder listing too large" }
                    if (visited <= offset || cursor.getString(2) != Document.MIME_TYPE_DIR) continue
                    val id = cursor.getString(0); val name = cursor.getString(1)
                    check(!id.isNullOrBlank() && id.length <= 4096 && !name.isNullOrBlank() && name.length <= 4096)
                    if (result.size == 48) { more = true; break }
                    result.add(StorageBrowserFolder(folder.location, id, name, OwnedGameStorage.isOwn(tree), folder.sourceKind))
                }
            } ?: error("Folder unavailable")
            check(rootReadAccess(resolver, tree)) { "Access changed" }
            StorageBrowserPage(result, if (more) visited - 1 else null)
        } finally { cancellation?.dispose(); signal.cancel() }
    }

    override suspend fun selection(folder: StorageBrowserFolder): Intent? = withContext(Dispatchers.IO) {
        val root = roots[folder.location] ?: return@withContext null
        if (!rootReadAccess(resolver, root)) return@withContext null
        val rootId = DocumentsContract.getTreeDocumentId(root)
        if (folder.document != rootId) {
            if (!OwnedGameStorage.isOwn(root)) return@withContext null // Descendants do not fabricate a new persisted tree grant.
            if (NetworkShares.isShare(rootId)) {
                if (!NetworkShares.contains(rootId, folder.document)) return@withContext null
            } else {
            val base = OwnedGameStorage.file(app, rootId)
            val selected = OwnedGameStorage.file(app, folder.document)
            if (!selected.isDirectory || !selected.path.startsWith(base.path + java.io.File.separator)) return@withContext null
            }
        }
        val selected = if (OwnedGameStorage.isOwn(root)) DocumentsContract.buildTreeDocumentUri(root.authority, folder.document) else root
        Intent().setData(selected).apply {
            if (folder.sourceKind == StorageSourceKind.SafTree) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
    }
}
