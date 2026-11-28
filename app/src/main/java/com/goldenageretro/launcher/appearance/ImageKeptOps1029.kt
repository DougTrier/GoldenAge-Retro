/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

/** Fresh view identities admit callbacks; file mutation separately rechecks durable authority. */
internal object ImageKeptOps1029 {
    private val reads = setOf(ImageOperation1013.BrowseKept, ImageOperation1013.RefreshKept,
        ImageOperation1013.PreviousKept, ImageOperation1013.NextKept,
        ImageOperation1013.EarlierKept, ImageOperation1013.LaterKept)
    fun readOnly(operation: ImageOperation1013) = operation in reads
    fun isOperation(operation: ImageOperation1013) = readOnly(operation) || operation == ImageOperation1013.DiscardKept

    fun admits(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013,
        entry: ImageArchiveEntry1016?, location: ImageKeptLocation1029?, choice: ImageKeptChoice1029?): Boolean =
        isOperation(operation) && snapshot.archives?.window?.failed != true && location != null &&
            if (operation == ImageOperation1013.BrowseKept) choice == null && entry != null &&
                snapshot.archiveDetails?.entries?.any { it === entry } == true && known(entry, location)
            else entry == null && continuing(snapshot, operation, location, choice)

    private fun continuing(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013,
        location: ImageKeptLocation1029, choice: ImageKeptChoice1029?): Boolean {
        val review = snapshot.keptReview1029
        return review != null && review.location === location && when (operation) {
            ImageOperation1013.RefreshKept -> choice == null
            ImageOperation1013.DiscardKept -> !review.failed && choice != null &&
                review.entries.any { it.choice === choice } && clear(snapshot)
            else -> !review.failed && choice == null && navigable(review, operation)
        }
    }

    private fun clear(snapshot: ImageOwnerSnapshot1013): Boolean = snapshot.read != ImageJournalBlocked1007 &&
        snapshot.recovery?.fenced != true && !snapshot.discardFence

    private fun known(entry: ImageArchiveEntry1016, location: ImageKeptLocation1029): Boolean =
        entry.kept1029 === location || (entry.nestedHistory1027?.failed == false &&
            entry.nestedHistory1027.entries.any { it.kept1029 === location })

    private fun navigable(review: ImageKeptReview1029, operation: ImageOperation1013): Boolean = when (operation) {
        ImageOperation1013.PreviousKept -> review.page > 0
        ImageOperation1013.NextKept -> review.page < review.pages - 1
        ImageOperation1013.EarlierKept -> review.window.earlier && review.window.first != null
        ImageOperation1013.LaterKept -> review.window.later && review.window.last != null
        else -> false
    }

    fun permits(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013): Boolean = when (operation) {
        ImageOperation1013.BrowseKept -> snapshot.archiveDetails?.entries?.any { entry ->
            val locations = listOfNotNull(entry.kept1029) +
                entry.nestedHistory1027?.entries.orEmpty().mapNotNull { it.kept1029 }
            locations.any { admits(snapshot, operation, entry, it, null) }
        } == true
        ImageOperation1013.DiscardKept -> snapshot.keptReview1029?.let { review -> review.entries.any {
            admits(snapshot, operation, null, review.location, it.choice)
        } } == true
        else -> snapshot.keptReview1029?.let { admits(snapshot, operation, null, it.location, null) } == true
    }

    fun admits(work: ImageWork1013): Boolean = work.prepared == null && work.namespaceSlot1026 == null &&
        work.snapshot?.let {
        admits(it, work.operation, work.archive, work.keptLocation1029, work.keptChoice1029)
    } == true

    fun request(work: ImageWork1013): ImageKeptRequest1029 {
        val window = work.snapshot?.keptReview1029?.window
        return when (work.operation) {
            ImageOperation1013.BrowseKept -> ImageKeptRequest1029()
            ImageOperation1013.EarlierKept -> ImageKeptRequest1029(before = requireNotNull(window?.first),
                inclusive = window.names.isEmpty())
            ImageOperation1013.LaterKept -> ImageKeptRequest1029(after = requireNotNull(window?.last),
                inclusive = window.names.isEmpty())
            else -> window?.request ?: ImageKeptRequest1029()
        }
    }

    fun page(work: ImageWork1013): Int {
        val page = work.snapshot?.keptReview1029?.page ?: 0
        return when (work.operation) {
            ImageOperation1013.PreviousKept -> (page - 1).coerceAtLeast(0)
            ImageOperation1013.NextKept -> page + 1
            ImageOperation1013.RefreshKept, ImageOperation1013.DiscardKept -> page
            else -> 0
        }
    }
}
