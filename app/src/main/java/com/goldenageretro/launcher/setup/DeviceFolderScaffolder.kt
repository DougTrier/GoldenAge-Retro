/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** Outcome of an opt-in additive platform folder creation pass (Design Rule #1 safe). */
data class ScaffoldOutcome(
    val created: List<String>,
    val alreadyPresent: List<String>,
    val failed: List<String>,
)

/**
 * Opt-in, strictly additive platform subfolder helper for empty ROM directories.
 *
 * Design Rule #1 guarantee: NEVER renames, moves, merges, or deletes any existing user folder.
 * Case-insensitive matching ensures an existing `SNES`, `Snes`, or `snes` folder is treated as
 * already present and left completely untouched.
 */
internal object DeviceFolderScaffolder {

    val DEFAULT_PLATFORM_FOLDERS: List<String> = listOf(
        "nes", "snes", "n64", "gc", "wii", "gb", "gbc", "gba", "nds", "3ds",
        "psx", "ps2", "psp", "genesis", "saturn", "dreamcast", "arcade",
    )

    /** Pure planner: returns only platform folders missing from [existingNames] (case-insensitive). */
    fun planMissingFolders(
        existingNames: Collection<String>,
        desiredFolders: List<String> = DEFAULT_PLATFORM_FOLDERS,
    ): List<String> {
        val normalizedExisting = existingNames.map { it.trim().lowercase() }.toSet()
        return desiredFolders.filter { it.trim().lowercase() !in normalizedExisting }
    }

    /** Creates only missing empty subfolders under a user-granted SAF tree; existing folders stay untouched. */
    fun createMissingInSafTree(
        context: Context,
        treeUri: Uri,
    ): ScaffoldOutcome {
        val desiredFolders = DEFAULT_PLATFORM_FOLDERS
        val resolver = context.contentResolver
        val unavailable = ScaffoldOutcome(emptyList(), emptyList(), desiredFolders)
        if (treeUri.scheme != "content" || !DocumentsContract.isTreeUri(treeUri)) return unavailable
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
        val existing = mutableSetOf<String>()
        val projection = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val folders = mutableSetOf<String>()
        val cursor = resolver.query(childrenUri, projection, null, null, null) ?: return unavailable
        cursor.use {
            if (it.extras.getBoolean(DocumentsContract.EXTRA_LOADING) ||
                it.extras.containsKey(DocumentsContract.EXTRA_ERROR)
            ) return unavailable
            while (it.moveToNext()) {
                val name = it.getString(0)?.trim()?.lowercase() ?: continue
                existing += name
                if (it.getString(1) == Document.MIME_TYPE_DIR) folders += name
            }
        }
        val missing = planMissingFolders(existing, desiredFolders)
        val already = desiredFolders.filter { it in folders }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val created = mutableListOf<String>()
        val failed = desiredFolders.filterTo(mutableListOf()) { it in existing && it !in folders }
        for (folder in missing) {
            val uri = try {
                DocumentsContract.createDocument(resolver, parentUri, Document.MIME_TYPE_DIR, folder)
            } catch (_: Exception) {
                null
            }
            if (uri != null) created += folder else failed += folder
        }
        return ScaffoldOutcome(created = created, alreadyPresent = already, failed = failed)
    }
}
