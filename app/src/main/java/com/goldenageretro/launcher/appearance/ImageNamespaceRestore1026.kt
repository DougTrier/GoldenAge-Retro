/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.os.StatFs

internal data object ImageNamespaceRestored1026 : ImagePublication1008

internal class ImageNamespaceRestore1026(private val context: Context,
    private val available: () -> Long = { StatFs(context.noBackupFilesDir.path).availableBytes },
    private val checkpoint: (String) -> Unit = {}) {
    private val journal = ImageJournal1007(context)

    fun restore(name: String, slot: String, expected: ImageJournalRecord1007): ImagePublication1008 =
        ImagePublicationLane1008.run(journal) {
            synchronized(ImageJournal1007.lock1007) {
                if (journal.read() != ImageJournalMissing1007) ImageFailed1008 else {
                    val protocol = ImageNamespaceImport1026(context.noBackupFilesDir, context.packageName,
                        available, checkpoint)
                    if (protocol.begin(name, slot, expected) && journal.read() is ImageJournalLoaded1007)
                        ImageNamespaceRestored1026 else ImagePending1008(journal.read())
                }
            }
        }
}

internal object ImageNamespaceRestoreChecks1026 {
    fun admits(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016,
        slot: ImageNamespaceSlot1025): Boolean = ImageNamespaceChecks1025.admits(snapshot, entry) &&
        snapshot.read == ImageJournalMissing1007 && snapshot.recovery?.fenced != true && !snapshot.discardFence &&
        imageNamespaceKnownSlot1027(entry, slot) && slot.state == ImageNamespaceState1025.Loaded &&
        slot.record != null &&
        imageNamespaceLocation1027(slot.slot)?.restorable == true

    fun permits(snapshot: ImageOwnerSnapshot1013): Boolean = snapshot.archiveDetails?.entries?.any { entry ->
        imageNamespaceAllSlots1027(entry).any { admits(snapshot, entry, it) }
    } == true

    fun selected(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016?,
        slot: ImageNamespaceSlot1025?): Boolean =
        if (entry == null || slot == null) false else admits(snapshot, entry, slot)

    private fun selected(work: ImageWork1013): Boolean = work.operation == ImageOperation1013.RestoreNamespace &&
        work.snapshot?.let { selected(it, work.archive, work.namespaceSlot1026) } == true

    fun run(context: Context, work: ImageWork1013): ImagePublication1008 {
        return if (!selected(work)) ImageFailed1008 else {
            val entry = checkNotNull(work.archive)
            val slot = checkNotNull(work.namespaceSlot1026)
            ImageNamespaceRestore1026(context).restore(entry.name, slot.slot, checkNotNull(slot.record))
        }
    }
}
