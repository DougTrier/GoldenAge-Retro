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

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.goldenageretro.bbs.FileInbox
import com.goldenageretro.bbs.InboxFolder
import com.goldenageretro.bbs.Received
import com.goldenageretro.bbs.SafeName
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The Goldenage BBS folder the person picked once with Android's folder picker (baseline 90; BBS-REVIEW, decided
 * 2026-09-28), as [FileInbox]'s folder. Every name is read in one listing of the folder's children with only the columns
 * needed — never a lookup per name, which takes seconds in a big folder (INV-312). A partial file is a document of its own,
 * moved to its final name only after [FileInbox] has checked it; the move is to a name the listing showed free, and
 * Android's own file provider also never overwrites on rename.
 */
class DocumentFolder(private val resolver: ContentResolver, private val tree: Uri, dir: String? = null) : InboxFolder {
    private val folder: Uri = DocumentsContract.buildDocumentUriUsingTree(tree, dir ?: DocumentsContract.getTreeDocumentId(tree))

    private inner class Part(val uri: Uri, override val name: String, private val stamp: Long) : InboxFolder.Partial {
        override val modifiedAt: Long get() = stamp
        override fun output(): OutputStream = requireNotNull(resolver.openOutputStream(uri, "w"))
        override fun input(): InputStream = requireNotNull(resolver.openInputStream(uri))
        override fun delete() { try { DocumentsContract.deleteDocument(resolver, uri) } catch (_: Exception) { } }

        /**
         * Through the provider's own file, opened read-write so nothing is truncated (INV-596, INV-617). A provider
         * that gives no file to sync throws, so the file is refused rather than shown received before it is stored.
         */
        override fun sync() {
            val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("no file to sync")
            descriptor.use { it.fileDescriptor.sync() }
        }
    }

    private class Child(val id: String, val name: String, val modified: Long, val mime: String)

    private fun children(): List<Child> = try {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder))
        resolver.query(list, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) add(Child(c.getString(0), c.getString(1) ?: "", if (c.isNull(2)) 0L else c.getLong(2), c.getString(3) ?: ""))
            }
        }.orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    override fun names(): Set<String> = children().map { it.name }.toSet()

    /**
     * The sub-folder [name] (cleaned) of this folder, made when it is not there yet; found with one listing (INV-312).
     * Null when it cannot be found or made.
     */
    fun subfolder(name: String): DocumentFolder? {
        val clean = com.goldenageretro.bbs.SafeName.of(name) ?: return null
        val found = children().firstOrNull { it.name == clean && it.mime == Document.MIME_TYPE_DIR }?.id
        val id = found ?: try {
            DocumentsContract.createDocument(resolver, folder, Document.MIME_TYPE_DIR, clean)?.let { DocumentsContract.getDocumentId(it) }
        } catch (_: Exception) { null } ?: return null
        return DocumentFolder(resolver, tree, id)
    }

    override fun createPartial(name: String): InboxFolder.Partial? = try {
        DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name)
            ?.let { Part(it, name, System.currentTimeMillis()) }
    } catch (_: Exception) {
        null
    }

    override fun publish(partial: InboxFolder.Partial, name: String): Received? {
        val from = (partial as Part).uri
        val moved = try { DocumentsContract.renameDocument(resolver, from, name) } catch (_: Exception) { null } ?: return null
        // The provider may have adjusted the name (it never overwrites); the saved name is read back as it is.
        val rawSaved = try {
            resolver.query(moved, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) { null }
        val saved = rawSaved?.let(SafeName::of) ?: name
        return Received(saved, moved.toString()) { requireNotNull(resolver.openInputStream(moved)) }
    }

    /** What the folder's storage has free, from its root; -1 when the provider does not say. */
    override fun freeBytes(): Long = try {
        val roots = DocumentsContract.buildRootsUri(tree.authority)
        resolver.query(roots, arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES), null, null, null)?.use { c ->
            val treeId = DocumentsContract.getTreeDocumentId(tree)
            var free = -1L
            while (c.moveToNext()) {
                val rootDoc = c.getString(1) ?: continue
                if ((treeId == rootDoc || treeId.startsWith(rootDoc.trimEnd('/') + "/") || treeId.startsWith("$rootDoc:") ||
                        treeId.substringBefore(':') == rootDoc.substringBefore(':')) && !c.isNull(2)) { free = c.getLong(2); break }
            }
            free
        } ?: -1L
    } catch (_: Exception) {
        -1L
    }

    override fun partials(): List<InboxFolder.Partial> = children()
        .filter { FileInbox.isPartial(it.name) && it.mime != Document.MIME_TYPE_DIR }
        .map { Part(DocumentsContract.buildDocumentUriUsingTree(tree, it.id), it.name, it.modified) }
}
