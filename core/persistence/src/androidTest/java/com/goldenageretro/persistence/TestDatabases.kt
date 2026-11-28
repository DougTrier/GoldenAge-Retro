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
import java.nio.file.Files

internal fun deleteTestDatabase(context: Context, name: String) {
    check(name.startsWith("persistence-test-") || name.startsWith("migration-test-"))
    context.deleteDatabase(name)
    val databaseRoot = DatabaseGenerations.directory(context, name)
    val assetRoot = java.io.File(context.noBackupFilesDir, "assets-${databaseRoot.name.removePrefix("database-")}")
    for (root in listOf(databaseRoot, assetRoot)) {
        check(requireNotNull(root.parentFile).canonicalFile == context.noBackupFilesDir.canonicalFile)
        if (root.exists()) Files.walk(root.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }
}
