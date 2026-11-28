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

internal object ImageNamespaceCleanupChecks1028 {
    fun admits(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016,
        slot: ImageNamespaceSlot1025): Boolean = ImageNamespaceChecks1025.admits(snapshot, entry) &&
        snapshot.read != ImageJournalBlocked1007 && snapshot.recovery?.fenced != true && !snapshot.discardFence &&
        slot.state == ImageNamespaceState1025.Loaded && slot.record?.phase == ImageJournalPhase1007.Completed &&
        selected(entry, slot) &&
        (snapshot.read as? ImageJournalLoaded1007)?.record?.plan?.snapshot != slot.record.plan.snapshot

    private fun selected(entry: ImageArchiveEntry1016, slot: ImageNamespaceSlot1025): Boolean {
        val history = entry.nestedHistory1027
        return history?.failed == false && history.namespace == entry.name &&
            history.entries.any { group -> group.reclaimable1028 && group.kind == ImageArchiveKind1016.Receipt &&
                group.slots.any { it === slot && it.slot == group.name + "/active.json" } }
    }

    fun permits(snapshot: ImageOwnerSnapshot1013): Boolean = snapshot.archiveDetails?.entries?.any { entry ->
        entry.nestedHistory1027?.entries?.any { group -> group.slots.any { admits(snapshot, entry, it) } } == true
    } == true

    fun selected(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016?,
        slot: ImageNamespaceSlot1025?): Boolean =
        if (entry == null || slot == null) false else admits(snapshot, entry, slot)

    fun run(context: Context, work: ImageWork1013): ImagePublication1008 {
        val valid = work.operation == ImageOperation1013.ReclaimNamespace && work.snapshot?.let {
            selected(it, work.archive, work.namespaceSlot1026)
        } == true
        return if (!valid) ImageFailed1008 else {
            val entry = checkNotNull(work.archive)
            val slot = checkNotNull(work.namespaceSlot1026)
            val result = ImageNamespaceCleanup1028(context).reclaim(entry.name, slot.slot, checkNotNull(slot.record))
            if (result == ImageReclaimed1010 || result == ImageBusy1008) result else ImageReclaimUnfinished1018
        }
    }
}
