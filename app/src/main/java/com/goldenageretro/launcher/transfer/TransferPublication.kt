/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

/** Whole-byte and final-name verification shared by direct and dependent publication. Caller owns the writer. */
internal class TransferPublication1200(private val hashes: TransferFileHashes,
    private val files: TransferFolderFiles1200, private val completion: TransferCompletion1200,
    private val get: (String) -> TransferItem?, private val record: (TransferItem) -> Boolean) {
    val problem: String? get() = completion.problem

    /**
     * A file already visible whose journal says it failed (its publication's acknowledgment was lost, or its bytes
     * could not be read for a moment): published in the journal once its bytes match what was sent and, in a folder,
     * it is in its place (Codex release re-audit 18, finding 18-05). Bytes that differ stay a refusal; bytes or a place
     * that cannot be read now stay as they are, to be tried again.
     */
    fun recoverVisible(id: String, activity: () -> Unit): Boolean {
        val item = get(id) ?: return false
        if (item.state == ItemState.Published) return true
        val expected = item.sourceSha256 ?: return false
        when (val read = hashes.wholeChecked(item, activity)) {
            is TransferFileHashes.Whole.Hash -> if (read.sha256 != expected) return integrityFailure(item)
            TransferFileHashes.Whole.Changed -> return integrityFailure(item)
            TransferFileHashes.Whole.Unreadable -> return false
        }
        if (item.folderId != null && files.placed(item, true) != true) return false
        val published = record(item.copy(state = ItemState.Published, reason = null))
        if (published && item.folderId != null) completion.drain(activity, ::one)
        return published
    }

    fun publish(id: String, activity: () -> Unit): Boolean {
        val item = get(id) ?: return false
        return if (item.folderId != null && !completion.beforePublish(item, activity)) {
            if (item.state != ItemState.Published) record(item.copy(reason = completion.problem))
            false
        } else {
            val published = one(id, activity)
            if (item.folderId != null) completion.drain(activity, ::one)
            published
        }
    }

    fun missing(id: String, activity: () -> Unit): List<String> =
        get(id)?.takeIf { it.reason == "members_pending" }
            ?.let { files.missing(it, completion::member, activity) }.orEmpty()

    private fun one(id: String, activity: () -> Unit): Boolean {
        val item = get(id)
        return when {
            item == null || !TransferChunk1200.complete(item) -> false
            files.blocked(item, completion::member, activity, record) -> false
            else -> verified(item, activity)
        }
    }

    private fun verified(item: TransferItem, activity: () -> Unit): Boolean {
        val expected = item.sourceSha256
        val read = if (expected == null) null else hashes.wholeChecked(item, activity)
        return when {
            expected == null || read == null -> false
            // Bytes that cannot be read now are not changed bytes: tried again, never a refusal (18-05); a file of
            // another length, or other bytes, is.
            read == TransferFileHashes.Whole.Unreadable -> false
            read == TransferFileHashes.Whole.Changed -> integrityFailure(item)
            (read as TransferFileHashes.Whole.Hash).sha256 != expected -> integrityFailure(item)
            item.state == ItemState.Published -> true
            Thread.currentThread().isInterrupted || !files.writable(item) -> false
            else -> files.publishReceipt(item)?.let { record(it) && it.state == ItemState.Published } == true
        }
    }

    private fun integrityFailure(item: TransferItem): Boolean {
        if (!Thread.currentThread().isInterrupted && item.state != ItemState.Published) {
            record(item.copy(state = ItemState.Failed, reason = "integrity"))
        }
        return false
    }
}
