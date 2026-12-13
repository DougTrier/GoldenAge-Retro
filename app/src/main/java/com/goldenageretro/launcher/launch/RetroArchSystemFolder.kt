/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import com.goldenageretro.persistence.EmulatorDataTrees
import com.goldenageretro.persistence.TreeGrantChanges
import java.util.Locale

/**
 * RetroArch's system folder, as the person chose it once with Android's folder picker (baseline 1050, INV-630): read only,
 * through that grant, to see whether a BIOS file a core requires is there. Goldenage cannot read RetroArch's own settings,
 * so the folder is the person's choice; a missing grant or an unreadable folder means nothing is checked, never that a
 * file is missing.
 */
internal object RetroArchSystemFolder {
    private const val PREFS = "retroarch-system-folder"
    private const val TREE = "tree"
    private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"

    /** Where the picker opens: RetroArch's default system folder on the device's own storage. */
    val initialUri: Uri = DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE, "primary:RetroArch/system")

    /** A temporarily inaccessible BIOS folder still owns its grant. Keep it if the pointer is unreadable. */
    internal fun ownsReadGrant(context: Context, uri: Uri): Boolean = try {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TREE, null)?.toUri()
        saved != null && (saved == uri || saved.scheme != "content" || saved.authority.isNullOrBlank() ||
            saved.query != null || saved.fragment != null || saved.pathSegments.size != 2 ||
            saved.pathSegments[0] != "tree" || saved.pathSegments[1].isBlank())
    } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        true
    }

    fun folder(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TREE, null)?.takeIf {
            accepts(it.toUri()) && held(context, it)
        }

    /** Android may return its last core picker location. Custom BIOS folders need no particular leaf name. */
    internal fun accepts(tree: Uri): Boolean {
        val authority = tree.authority?.takeIf { it.isNotBlank() } ?: return false
        val parts = tree.pathSegments
        if (tree.scheme != "content" || tree.query != null || tree.fragment != null ||
            parts.size != 2 || parts[0] != "tree" || parts[1].isBlank() || EmulatorDataTrees.contains(tree)
        ) return false
        // Only RetroArch's provider gives its private tree IDs this path meaning.
        val provider = authority.substringAfterLast('@')
        val pkg = provider.removeSuffix(".documents")
        if (provider == pkg || RetroArchCoreContract.elfTarget(pkg) == null) return true
        val id = parts[1].trimEnd('/')
        val adoptedHome = id.startsWith("/mnt/expand/") && id.split('/').getOrNull(4) == "user"
        if (!id.startsWith("/data/") && !adoptedHome) return true
        if (id.drop(1).split('/').any { it.isBlank() || it == "." || it == ".." }) return false
        val parent = id.substringBefore("/$pkg/", "")
        val user = RetroArchCoreAccessContract.userOf(Process.myUid())
        return parent.isNotEmpty() && RetroArchCoreAccessContract.coresDirectory("$parent/$pkg", pkg, user) != null
    }

    /**
     * Keeps [tree] with read access only; false when Android gives no lasting read grant for it, or the choice could
     * not be written (it used to say kept whatever the write did: the pre-audit sweep before Codex's fourteenth
     * re-audit).
     */
    fun set(context: Context, tree: Uri): Boolean {
        if (!accepts(tree)) return false
        return try {
            TreeGrantChanges.change(tree) {
                context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                held(context, tree.toString()) && keep(context, tree.toString())
            }
        } catch (_: SecurityException) { false } catch (_: IllegalArgumentException) { false }
    }

    /** Writes the chosen folder; whether it was written. */
    private fun keep(context: Context, tree: String): Boolean {
        val written = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(TREE, tree).commit()
        return written
    }

    /** The folder's name as Android shows it ("primary:RetroArch/system"), for the settings line. */
    fun shown(tree: String): String? = runCatching { DocumentsContract.getTreeDocumentId(tree.toUri()) }.getOrNull()

    private fun held(context: Context, tree: String): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri.toString() == tree && it.isReadPermission }

    /**
     * Which of [wanted] (paths under the system folder) are there, in lower case; null when no folder is chosen or it
     * cannot be read, so the caller checks nothing.
     */
    fun present(context: Context, wanted: List<String>): Set<String>? {
        val tree = folder(context)?.toUri() ?: return null
        return try {
            val root = DocumentsContract.getTreeDocumentId(tree)
            val top = children(context, tree, root) ?: return null
            val found = HashSet<String>()
            for (path in wanted) {
                val parts = path.split('/')
                var level = top
                var ok = true
                for (part in parts.dropLast(1)) {
                    val dir = level[part.lowercase(Locale.ROOT)]
                    if (dir == null || !dir.second) { ok = false; break }
                    level = children(context, tree, dir.first) ?: return null
                }
                if (ok && level[parts.last().lowercase(Locale.ROOT)]?.second == false) found += path.lowercase(Locale.ROOT)
            }
            found
        } catch (_: RuntimeException) { null }
    }

    /** A folder's children by lower-case name: document ID and whether it is a folder; null when it cannot be listed. */
    private fun children(context: Context, tree: Uri, parent: String): Map<String, Pair<String, Boolean>>? {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        return context.contentResolver.query(list, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    put(name.lowercase(Locale.ROOT), c.getString(0) to (c.getString(2) == Document.MIME_TYPE_DIR))
                }
            }
        }
    }
}
