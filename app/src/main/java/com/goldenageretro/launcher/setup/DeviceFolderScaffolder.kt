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
        desiredFolders: List<String> = DEFAULT_PLATFORM_FOLDERS,
    ): ScaffoldOutcome {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
        val existing = mutableSetOf<String>()
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: return ScaffoldOutcome(created = emptyList(), alreadyPresent = emptyList(), failed = desiredFolders)
        cursor.use {
            while (it.moveToNext()) {
                val name = it.getString(0)
                if (!name.isNullOrBlank()) existing += name
            }
        }
        val missing = planMissingFolders(existing, desiredFolders)
        val already = desiredFolders.filterNot { it in missing }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val created = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (folder in missing) {
            val uri = try {
                DocumentsContract.createDocument(
                    context.contentResolver,
                    parentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    folder,
                )
            } catch (_: Exception) {
                null
            }
            if (uri != null) created += folder else failed += folder
        }
        return ScaffoldOutcome(created = created, alreadyPresent = already, failed = failed)
    }
}
