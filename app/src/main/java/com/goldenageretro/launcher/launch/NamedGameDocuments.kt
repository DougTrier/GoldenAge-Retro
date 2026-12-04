/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import androidx.core.net.toUri
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Base64
import com.goldenageretro.persistence.rootReadAccess
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * A stable ordinary filename for a selected Android document. No file copy, writable path, private-file alias or
 * mutable mapping is created. Android's non-exported provider and exact URI read grant authorize each recipient.
 */
internal object NamedGameDocuments {
    private const val MAX_URI = 16_384
    private const val MAX_TOKEN = 24_576
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    private val TOKEN = Regex("[A-Za-z0-9_-]+")
    data class Source(val document: Uri, val tree: Uri, val name: String)

    fun authority(applicationId: String): String = "$applicationId.launchdocument"

    private fun source(applicationId: String, document: Uri): Source? = try {
        val parts = document.pathSegments
        if (document.toString().length > MAX_URI || document.scheme != "content" || document.query != null ||
            document.fragment != null || document.authority !in setOf("com.android.externalstorage.documents",
                "$applicationId.ownedfolders") || parts.size != 4 || parts[0] != "tree" || parts[2] != "document" ||
            !EmulatorRoutes.documentInsideTree(parts[1], parts[3])) null else {
            val tree = DocumentsContract.buildTreeDocumentUri(document.authority, parts[1])
            val canonical = DocumentsContract.buildDocumentUriUsingTree(tree, parts[3])
            if (canonical != document) null else Source(document, tree,
                parts[3].substringAfter(':').substringAfterLast('/'))
        }
    } catch (_: IllegalArgumentException) { null }

    fun wrap(applicationId: String, document: Uri): Uri? = source(applicationId, document)?.let {
        val token = Base64.encodeToString(document.toString().toByteArray(Charsets.UTF_8), FLAGS)
        if (token.length > MAX_TOKEN) null else Uri.Builder().scheme("content").authority(authority(applicationId))
            .appendPath("file").appendPath(token).appendPath(it.name).build()
    }

    fun resolve(applicationId: String, uri: Uri): Source? = try {
        val parts = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != authority(applicationId) || uri.query != null ||
            uri.fragment != null || parts.size != 3 || parts[0] != "file" || parts[1].length > MAX_TOKEN ||
            !TOKEN.matches(parts[1])) null else {
            val bytes = Base64.decode(parts[1], FLAGS)
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            val document = text.toUri()
            source(applicationId, document)?.takeIf { wrap(applicationId, document) == uri }
        }
    } catch (_: IllegalArgumentException) { null } catch (_: java.nio.charset.CharacterCodingException) { null }
}

/** Read-only, non-exported bridge. Each URI resolves to one still-authorized document, never a directory listing. */
internal class NamedGameDocumentProvider : ContentProvider() {
    override fun onCreate(): Boolean = true
    private fun app(): Context = requireNotNull(context)

    private fun selected(uri: Uri): NamedGameDocuments.Source {
        val context = app()
        if (Binder.getCallingUid() != Process.myUid() && context.checkUriPermission(uri, Binder.getCallingPid(),
                Binder.getCallingUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("A selected game read grant is required")
        }
        return NamedGameDocuments.resolve(context.packageName, uri) ?: throw FileNotFoundException("Invalid game URI")
    }

    // Constant even for a nonexistent URI; anonymous type lookup cannot reveal file existence or source metadata.
    override fun getType(uri: Uri): String = "application/octet-stream"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
        sortOrder: String?): Cursor {
        val source = selected(uri)
        require(selection == null && selectionArgs == null && sortOrder == null)
        val columns = projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        // Legacy clients query MediaStore's _data, then use the URI filename when it is null. Never expose a raw path.
        require(columns.size <= 3 && columns.distinct().size == columns.size && columns.all {
            it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE || it == "_data" })
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) source.name else null })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = openFile(uri, mode, null)

    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Selected games are read-only")
        val source = selected(uri)
        signal?.throwIfCanceled()
        // The exact recipient grant was checked above. Resolve only the selected source under this app's own grant,
        // and restore Binder identity even when access was revoked or the backing provider fails.
        val identity = Binder.clearCallingIdentity()
        return try {
            if (!rootReadAccess(app().contentResolver, source.tree)) {
                throw FileNotFoundException("Game folder unavailable")
            }
            app().contentResolver.openFileDescriptor(source.document, "r", signal)
                ?: throw FileNotFoundException("Game unavailable")
        } finally { Binder.restoreCallingIdentity(identity) }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("No external provider commands")
        return null
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only game")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only game")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only game")
}
