/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.persistence.DescriptorMembers

/** Completion only inside active receiving operations; no scanner, polling service or second item map. */
internal class TransferCompletion1200(private val folders: TransferFolderAccess1200,
    private val files: TransferFolderFiles1200, private val items: () -> Collection<TransferItem>,
    private val get: (String) -> TransferItem?) {
    private var restored: TransferCompletionIndex1200? = null
    var problem: String? = null
        private set

    fun track(item: TransferItem, activity: () -> Unit): Boolean = access(activity) { index ->
        index.bind(item)
        if (TransferChunk1200.complete(item) && DescriptorMembers.handles(item.path)) {
            files.references(item)?.let { index.references(item, it) }
        }
    } != null

    fun writeProblem(item: TransferItem, activity: () -> Unit): String? =
        if (item.folderId != null && item.offset == item.size && !track(item, activity)) problem else null

    fun member(folder: String, path: String): TransferItem? = access({}) { index ->
        index.item(folder, path)?.let(get)?.takeIf { it.folderId == folder && it.path == path }
    }?.first

    fun beforePublish(item: TransferItem, activity: () -> Unit): Boolean =
        track(item, activity) && access(activity) { it.enqueue(item.id) } != null

    fun drain(activity: () -> Unit, publish: (String, () -> Unit) -> Boolean): Boolean = access(activity) { index ->
        var next = index.next()
        while (next != null) {
            active(activity)
            val id = next
            val item = get(id)
            if (item != null && item.state != ItemState.Published && TransferChunk1200.complete(item)) {
                if (DescriptorMembers.handles(item.path)) publish(id, activity)
            }
            active(activity)
            index.finish(id, get(id)?.takeIf { it.state == ItemState.Published })
            next = index.next()
        }
    } != null

    private fun <T> access(activity: () -> Unit, action: (TransferCompletionIndex1200) -> T): Pair<T, Unit>? {
        val (reply, failure) = folders.completion { index ->
            active(activity)
            if (restored !== index) {
                index.restore(items()) { active(activity) }
                restored = index
            }
            action(index) to Unit
        }
        problem = when (failure) {
            null -> null
            FolderRefusal1200.NoRoom -> "no_room"
            else -> "folder_unavailable"
        }
        return reply
    }

    private fun active(activity: () -> Unit) {
        intentRequires1200(folders.receiving && !Thread.currentThread().isInterrupted)
        activity()
    }
}
