/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.persistence

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/**
 * Non-exported, read-only document-format adapter for owned game folders (baseline270).
 * It is deliberately a ContentProvider: framework DocumentsProvider requires an exported privileged surface.
 * Existing scanner queries keep their tree/content IDs; emulators receive exact file read grants only.
 */
class OwnedGameDocumentsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    private fun app() = requireNotNull(context)
    private fun owner() { if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Owned storage call") }
    private fun file(id: String) = OwnedGameStorage.file(app(), id)

    private fun document(uri: Uri): Pair<String, File> {
        val id = documentId(uri)
        if (NetworkShares.isShare(id)) throw FileNotFoundException("Network share document")
        return id to file(id)
    }

    /** The document ID [uri] names, checked to lie inside its tree; share IDs are never resolved to files here. */
    private fun documentId(uri: Uri): String {
        if (uri.authority != OwnedGameStorage.authority(app())) throw FileNotFoundException("Wrong provider")
        val parts = uri.pathSegments
        val id = when {
            parts.size == 2 && parts[0] == "document" -> parts[1]
            parts.size in 4..5 && parts[0] == "tree" && parts[2] == "document" -> {
                if (parts.size == 5 && parts[4] != "children") throw FileNotFoundException("Invalid URI")
                if (!child(parts[1], parts[3])) throw SecurityException("Outside selected tree")
                parts[3]
            }
            else -> throw FileNotFoundException("Invalid URI")
        }
        return id
    }

    private fun child(parent: String, child: String): Boolean {
        if (NetworkShares.isShare(parent) || NetworkShares.isShare(child)) return NetworkShares.contains(parent, child)
        val root = file(parent); val target = file(child)
        return root.isDirectory && (root == target || target.path.startsWith(root.path + File.separator))
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        query(uri, projection, selection, selectionArgs, sortOrder, null)

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?, signal: CancellationSignal?): Cursor {
        signal?.throwIfCanceled()
        val columns = projection?.toList()?.toTypedArray() ?: COLUMNS
        require(columns.size <= 16 && columns.all { it in COLUMNS })
        val shareId = documentId(uri)
        if (NetworkShares.isShare(shareId)) return shareQuery(shareId, columns, uri.pathSegments.last() == "children", signal)
        val (id, target) = document(uri)
        val result = MatrixCursor(columns)
        if (uri.pathSegments.last() != "children") { row(result, id, target); return result }
        owner()
        if (!target.isDirectory) throw FileNotFoundException("Not a folder")
        val before = target.lastModified()
        return try {
            // The storage locations are read once for the whole listing, never per entry (INV-436, baseline 523).
            val resolve = OwnedGameStorage.Resolver(app())
            var failedName: String? = null
            Files.newDirectoryStream(target.toPath()).use { paths ->
                var count = 0
                var characters = 0
                val deadline = SystemClock.elapsedRealtime() + 5_000
                for (path in paths) {
                    signal?.throwIfCanceled()
                    if (SystemClock.elapsedRealtime() > deadline) throw FileNotFoundException("Folder listing timed out")
                    if (++count > 100_000) throw FileNotFoundException("Folder exceeds supported enumeration")
                    val name = path.fileName.toString()
                    val next = if (id.endsWith(':')) id + name else "$id/$name"
                    characters += next.length + name.length
                    if (characters > 2_000_000) throw FileNotFoundException("Folder listing exceeds memory bound")
                    // Android explicitly excludes other applications' private external folders.
                    // Unexpected lookup failures still abort the complete listing rather than hiding games.
                    if (!addEntry(result, next, resolve)) { failedName = name; break }
                }
            }
            if (failedName != null) entryFailure(result, columns, failedName)
            else {
                if (before != target.lastModified()) throw FileNotFoundException("Folder changed during enumeration")
                result
            }
        } catch (failure: Exception) { result.close(); throw failure }
    }

    /** Refuse the whole listing; extras cross the public cursor boundary without exception/path disclosure. */
    private fun entryFailure(previous: MatrixCursor, columns: Array<String>, name: String): Cursor {
        previous.close()
        return MatrixCursor(columns).apply {
            extras = Bundle().apply {
                putString(DocumentsContract.EXTRA_ERROR, OwnedEntryFailure.ERROR)
                putString(OwnedEntryFailure.LABEL, name)
            }
        }
    }

    /** Keep the existing private-folder exclusion; lookup failure aborts this listing, never hides an entry. */
    private fun addEntry(cursor: MatrixCursor, next: String, resolve: OwnedGameStorage.Resolver): Boolean {
        val relative = next.substringAfter(':')
        if (next.startsWith(SharedStorageAccess.PREFIX) &&
            (relative.equals("Android/data", ignoreCase = true) ||
                relative.equals("Android/obb", ignoreCase = true))) return true
        val child = try { resolve.file(next) }
        catch (_: java.io.IOException) { null }
        catch (_: SecurityException) { null }
        return if (child == null) false else { row(cursor, next, child); true }
    }

    /**
     * A share's document or folder listing, through the app's SMB client (INV-824). A listing that fails is refused
     * whole, as a local one is; an entry with a name that is not one plain name never reaches here (the client refuses
     * the whole listing).
     */
    private fun shareQuery(id: String, columns: Array<String>, children: Boolean, signal: CancellationSignal?): Cursor {
        val (share, path) = NetworkShares.parse(id) ?: throw FileNotFoundException("Invalid share document")
        val backend = NetworkShares.backend?.takeIf { it.known(share) } ?: throw FileNotFoundException("Share unavailable")
        val result = MatrixCursor(columns)
        // A share's top folder is known without asking the server: its name is the share's label (INV-824).
        if (!children && path.isEmpty()) {
            shareRow(result, id, backend.label(share) ?: id, NetworkShareBackend.Entry("", true, 0, 0))
            return result
        }
        // Anything else goes over the network, which Android refuses on the main thread; refused plainly, not hung.
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            result.close(); throw FileNotFoundException("Share documents are read off the main thread")
        }
        try {
            if (!children) {
                val entry = backend.stat(share, path)
                shareRow(result, id, path.substringAfterLast('/'), entry)
                return result
            }
            owner()
            val entries = backend.list(share, path, signal)
            if (entries.size > 100_000) throw FileNotFoundException("Folder exceeds supported enumeration")
            for (entry in entries) {
                signal?.throwIfCanceled()
                shareRow(result, NetworkShares.childId(id, entry.name), entry.name, entry)
            }
            return result
        } catch (cancelled: android.os.OperationCanceledException) {
            result.close()
            throw cancelled
        } catch (failure: java.io.IOException) {
            result.close()
            throw FileNotFoundException("Share unavailable").apply { initCause(failure) }
        }
    }

    private fun shareRow(cursor: MatrixCursor, id: String, name: String, entry: NetworkShareBackend.Entry) {
        cursor.addRow(cursor.columnNames.map<String, Any?> { column -> when (column) {
            Document.COLUMN_DOCUMENT_ID -> id
            Document.COLUMN_DISPLAY_NAME -> name
            Document.COLUMN_MIME_TYPE -> if (entry.directory) Document.MIME_TYPE_DIR else "application/octet-stream"
            Document.COLUMN_SIZE -> if (entry.directory) null else entry.size
            Document.COLUMN_LAST_MODIFIED -> entry.modifiedMillis
            Document.COLUMN_FLAGS -> 0
            else -> null
        } }.toTypedArray())
    }

    private fun row(cursor: MatrixCursor, id: String, file: File) {
        cursor.addRow(cursor.columnNames.map<String, Any?> { column -> when (column) {
            Document.COLUMN_DOCUMENT_ID -> id
            Document.COLUMN_DISPLAY_NAME -> file.name
            Document.COLUMN_MIME_TYPE -> if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream"
            Document.COLUMN_SIZE -> if (file.isFile) file.length() else null
            Document.COLUMN_LAST_MODIFIED -> file.lastModified()
            Document.COLUMN_FLAGS -> 0
            else -> null
        } }.toTypedArray())
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        owner()
        return when (method) {
            OwnedGameStorage.PROOF -> Bundle().apply { putBoolean(OwnedGameStorage.READABLE, arg != null && readableRoot(arg)) }
            "android:isChildDocument" -> {
                // Wire keys of public DocumentsContract.isChildDocument (AOSP DocumentsContract.java).
                val parent = parcelUri(extras, "uri") ?: return null
                val target = parcelUri(extras, "android.content.extra.TARGET_URI") ?: return null
                Bundle().apply { putBoolean("result", child(documentId(parent), documentId(target))) }
            }
            else -> null
        }
    }

    /** A local folder that exists, or a share the person added (its reachability is learned when it is read). */
    private fun readableRoot(id: String): Boolean = if (NetworkShares.isShare(id)) {
        NetworkShares.parse(id)?.first?.let { NetworkShares.backend?.known(it) } == true
    } else try { file(id).isDirectory } catch (_: FileNotFoundException) { false }

    // The typed form only from Android 14: on 13 it has a platform bug that AndroidX avoids too (INV-865). Below 14 the
    // untyped form, its type checked here; never a reflective or private API.
    @Suppress("DEPRECATION")
    private fun parcelUri(bundle: Bundle?, key: String): Uri? = if (Build.VERSION.SDK_INT >= 34)
        bundle?.getParcelable(key, Uri::class.java) else bundle?.getParcelable<android.os.Parcelable>(key) as? Uri

    override fun getType(uri: Uri): String? = try {
        val id = documentId(uri)
        val directory = NetworkShares.parse(id)?.let { (share, path) ->
            val backend = NetworkShares.backend?.takeIf { it.known(share) } ?: return null
            path.isEmpty() || (android.os.Looper.myLooper() != android.os.Looper.getMainLooper() && backend.stat(share, path).directory)
        } ?: document(uri).second.isDirectory
        if (directory) Document.MIME_TYPE_DIR else "application/octet-stream"
    } catch (_: Exception) {
        null
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = openFile(uri, mode, null)
    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Game sources are read-only")
        signal?.throwIfCanceled()
        val id = documentId(uri)
        NetworkShares.parse(id)?.let { (share, path) ->
            val backend = NetworkShares.backend?.takeIf { it.known(share) } ?: throw FileNotFoundException("Share unavailable")
            return try { backend.open(share, path) }
            catch (failure: java.io.IOException) { throw FileNotFoundException("Share file unavailable").apply { initCause(failure) } }
        }
        val target = document(uri).second
        if (!target.isFile) throw FileNotFoundException("Not a game file")
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw SecurityException("Read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Read-only")

    private companion object {
        val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
    }
}
