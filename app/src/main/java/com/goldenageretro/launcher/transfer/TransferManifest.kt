/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import java.text.Normalizer
import java.util.Collections
import java.util.Locale

internal data class TransferSource1200(val path: String, val size: Long, val modified: Long, val sha256: String)

internal enum class FolderRefusal1200 {
    Empty, TooMany, BadName, NameConflict, TooLarge, InvalidMetadata, UnverifiedSource,
    InvalidIntent, Ambiguous, NoRoom, Unwritable, HistoryUnavailable,
}

/** A complete source declaration, never authority to create files, reserve space or publish a game. */
internal class TransferManifest1200 private constructor(val id: String, val files: List<TransferSource1200>) {
    companion object {
        private val CHECKSUM = Regex("[0-9a-fA-F]{64}")

        fun validate(input: List<TransferSource1200>): Pair<TransferManifest1200?, FolderRefusal1200?> = when {
            input.isEmpty() -> null to FolderRefusal1200.Empty
            input.size > TransferStore.MAX_ITEMS -> null to FolderRefusal1200.TooMany
            else -> validateFiles(input.toList())
        }

        private fun validateFiles(files: List<TransferSource1200>): Pair<TransferManifest1200?, FolderRefusal1200?> {
            val refusal = files.firstNotNullOfOrNull(::sourceRefusal)
                ?: FolderRefusal1200.NameConflict.takeIf { conflictingNames(files) }
            return if (refusal != null) null to refusal else {
                val canonical = files.sortedBy { it.path }.map { it.copy(sha256 = it.sha256.lowercase(Locale.ROOT)) }
                TransferManifest1200(identity(canonical), Collections.unmodifiableList(canonical)) to null
            }
        }

        internal fun sourceRefusal(source: TransferSource1200): FolderRefusal1200? = when {
            TransferNames.clean(source.path) != source.path ||
                !Charsets.UTF_8.newEncoder().canEncode(source.path) -> FolderRefusal1200.BadName
            source.size !in 0..TransferStore.MAX_FILE -> FolderRefusal1200.TooLarge
            source.modified < 0 -> FolderRefusal1200.InvalidMetadata
            !CHECKSUM.matches(source.sha256) -> FolderRefusal1200.UnverifiedSource
            else -> null
        }

        internal fun nameKey(path: String): String =
            Normalizer.normalize(path, Normalizer.Form.NFC).lowercase(Locale.ROOT)

        private fun conflictingNames(files: List<TransferSource1200>): Boolean {
            val names = files.map { nameKey(it.path) }
            val unique = names.toHashSet()
            if (unique.size != names.size) return true
            return names.any { name ->
                var slash = name.indexOf('/')
                var conflict = false
                while (slash >= 0) {
                    if (name.substring(0, slash) in unique) conflict = true
                    slash = name.indexOf('/', slash + 1)
                }
                conflict
            }
        }

        private fun identity(files: List<TransferSource1200>): String {
            val hash = TransferIntentHash1200()
            files.forEach(hash::add)
            return hash.finish()
        }
    }
}
