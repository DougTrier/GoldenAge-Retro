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
import java.util.UUID
import java.io.File
import java.nio.file.Files

/** Debug-only isolated folder admission; never opens or changes the owner's library database. */
object LibraryFolderTestAccess {
    suspend fun isolated(context: Context, block: suspend (LibraryFolderSelection) -> Unit) {
        val name = "shared-folder-test-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { block(LibraryFolderSelection.open(context, store)) }
        finally {
            store.close()
            context.deleteDatabase(name)
            val databaseRoot = DatabaseGenerations.directory(context, name)
            val assets = File(context.noBackupFilesDir, "assets-${databaseRoot.name.removePrefix("database-")}")
            for (directory in listOf(databaseRoot, assets)) {
                check(directory.parentFile?.canonicalFile == context.noBackupFilesDir.canonicalFile)
                if (directory.exists()) Files.walk(directory.toPath()).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
                }
            }
        }
    }
}
