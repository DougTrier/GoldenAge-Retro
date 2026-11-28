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
import java.io.File
import java.nio.file.Files
import java.util.UUID

internal data class StageRetention(val generations: Set<String>, val uncertain: Boolean) {
    val required: Boolean get() = generations.isNotEmpty() || uncertain
}
internal enum class StageCleanupResult { RemovedOrAbsent, RetainedForRecovery, RetainedUncertain }

/** Import work ownership prevents generation mutation while this uncached inspection runs. */
internal object StageReferences {
    fun inspect(context: Context, name: String, operationId: UUID): StageRetention {
        val owners = mutableSetOf<String>()
        var uncertain = false
        return try {
            val root = DatabaseGenerations.directory(context, name)
            val rootIdentity = RecoveryMetadata.directory(root)
            val selector = DatabaseRecovery.selectorToken(root)
            val active = DatabaseGenerations.readManifest(File(root, "active.record")).active
            GenerationRetirement.requireIdle(root) // Never inspect potentially half-retired SQLite files.
            fun inspectFile(file: File, identity: String) {
                try {
                    val version = DatabaseGenerations.version(file)
                    check(version in 1..DatabaseGenerations.VERSION)
                    DatabaseGenerations.validateSqlite(file)
                    if (version >= 3) DatabaseGenerations.readOnly(file).use { db ->
                        db.prepare("SELECT phase FROM asset_import WHERE operationId = ?").use { row ->
                            row.bindText(1, operationId.toString())
                            if (row.step()) {
                                val phase = AssetImportPhase.valueOf(row.getText(0))
                                if (phase in setOf(AssetImportPhase.Reserved, AssetImportPhase.Staged)) owners += identity
                                check(!row.step())
                            }
                        }
                    }
                } catch (_: Exception) { uncertain = true }
            }
            val legacy = context.getDatabasePath(name)
            if (DatabaseGenerations.exists(legacy)) inspectFile(legacy, "legacy")
            Files.newDirectoryStream(root.toPath()).use { entries ->
                var count = 0
                var generations = 0
                for (entry in entries) {
                    check(++count <= 32)
                    val text = entry.fileName.toString()
                    if (!text.startsWith("g-")) continue
                    check(++generations <= 8)
                    val id = UUID.fromString(text.removePrefix("g-"))
                    check(text == "g-$id")
                    RecoveryMetadata.directory(entry.toFile())
                    if (id != active) inspectFile(DatabaseGenerations.database(root, id), id.toString())
                }
            }
            check(RecoveryMetadata.directory(root) == rootIdentity && DatabaseRecovery.selectorToken(root) == selector)
            StageRetention(owners.toSet(), uncertain)
        } catch (_: Exception) { StageRetention(owners.toSet(), true) }
    }
}
