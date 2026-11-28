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

internal data object ImageReclaimUnfinished1018 : ImagePublication1008

/** Selection admission is transient. Separate backend receipt checks authorize every private removal. */
internal object ImageReclaimChecks1018 {
    fun admitsWork(work: ImageWork1013): Boolean = work.keptLocation1029 == null &&
        work.keptChoice1029 == null && legacyWork1029(work)

    private fun legacyWork1029(work: ImageWork1013): Boolean =
        (work.archive == null || work.operation == ImageOperation1013.Reclaim ||
            work.operation == ImageOperation1013.RestoreArchive ||
            work.operation == ImageOperation1013.ReviewNamespace ||
            work.operation == ImageOperation1013.RestoreNamespace ||
            work.operation == ImageOperation1013.ReclaimNamespace || ImageNestedOps1027.isOperation(work.operation)) &&
            (work.namespaceSlot1026 == null || work.operation in setOf(ImageOperation1013.RestoreNamespace,
                ImageOperation1013.ReclaimNamespace)) &&
            (work.operation == ImageOperation1013.Publish || work.snapshot?.permits(work.operation) == true)

    fun admits(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016): Boolean =
        entry.reclaimable && eligible1020(entry) && snapshot.archives?.window?.failed != true &&
            snapshot.read != ImageJournalBlocked1007 && snapshot.recovery?.fenced != true && !snapshot.discardFence &&
            snapshot.archiveDetails?.entries?.any { it === entry } == true &&
            (snapshot.read as? ImageJournalLoaded1007)?.record?.plan?.snapshot != entry.record?.plan?.snapshot

    private fun eligible1020(entry: ImageArchiveEntry1016): Boolean = entry.record?.let {
        when (entry.kind) {
            ImageArchiveKind1016.Receipt -> it.phase == ImageJournalPhase1007.Completed
            ImageArchiveKind1016.Discarded -> it.phase != ImageJournalPhase1007.Completed
            ImageArchiveKind1016.Namespace -> false
        }
    } == true

    fun run(context: Context, work: ImageWork1013): ImagePublication1008 {
        val snapshot = work.snapshot
        val entry = work.archive
        val selected = if (snapshot != null && entry != null) admits(snapshot, entry) else false
        return if (work.operation != ImageOperation1013.Reclaim || !selected) ImageFailed1008 else {
            val item = checkNotNull(entry)
            val action = ImageReclamation1010(context)
            val record = checkNotNull(item.record)
            val result = if (item.kind == ImageArchiveKind1016.Discarded) action.reclaimDiscarded1020(item.name, record)
                else action.reclaim(item.name, record)
            if (result == ImageReclaimed1010) result else ImageReclaimUnfinished1018
        }
    }
}
