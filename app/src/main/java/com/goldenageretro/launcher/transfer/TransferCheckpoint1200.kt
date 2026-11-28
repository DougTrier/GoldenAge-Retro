/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

internal data class TransferReuse1200(val item: TransferItem? = null, val refusal: ItemRefusal? = null,
    val reason: String? = null)

/** Existing source/prefix proof and legacy adoption; failed declared checkpoints require an intact generation. */
internal class TransferCheckpoint1200(private val hashes: TransferFileHashes,
    private val folders: TransferFolderAccess1200, private val files: TransferFolderFiles1200) {
    fun inspect(existing: TransferItem?, source: String, activity: () -> Unit,
        pending: (TransferItem) -> Boolean): TransferReuse1200 = if (existing == null) TransferReuse1200() else {
        when {
            reusable(existing, source, activity, pending) -> {
                if (existing.folderId == null || files.checked(existing, existing.state == ItemState.Published)) {
                    TransferReuse1200(item = existing)
                } else TransferReuse1200(refusal = ItemRefusal.NameConflict)
            }
            legacy(existing, source, activity) -> TransferReuse1200(
                item = existing.copy(sourceSha256 = source, prefixSha256 = source))
            existing.folderId != null -> {
                folders.block(existing.folderId)
                TransferReuse1200(refusal = ItemRefusal.NameConflict)
            }
            else -> TransferReuse1200(reason = when {
                existing.sourceSha256 == null || existing.prefixSha256 == null -> "unverified_checkpoint"
                existing.sourceSha256 != source -> "source_changed"
                else -> "checkpoint_changed"
            })
        }
    }

    private fun reusable(item: TransferItem, source: String, activity: () -> Unit,
        pending: (TransferItem) -> Boolean): Boolean {
        val eligible = item.sourceSha256 == source && item.state != ItemState.Failed
        val verified = if (eligible) hashes.verify(item, activity) else null
        val wholeMatches = item.offset < item.size || item.prefixSha256 == source
        val available = item.offset == item.size || pending(item)
        val matches = verified != null && wholeMatches && available
        if (matches) hashes.remember(item, checkNotNull(verified))
        return matches
    }

    private fun legacy(item: TransferItem, source: String, activity: () -> Unit): Boolean =
        item.state == ItemState.Published && item.sourceSha256 == null && hashes.whole(item, activity) == source
}
