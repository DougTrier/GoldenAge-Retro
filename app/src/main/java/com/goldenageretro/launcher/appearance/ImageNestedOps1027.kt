/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

internal object ImageNestedOps1027 {
    private val operations = setOf(ImageOperation1013.BrowseNestedHistory, ImageOperation1013.RefreshNestedHistory,
        ImageOperation1013.EarlierNestedBatch, ImageOperation1013.LaterNestedBatch,
        ImageOperation1013.EarlierNestedPage, ImageOperation1013.LaterNestedPage)

    fun isOperation(operation: ImageOperation1013) = operation in operations

    fun admits(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016,
        operation: ImageOperation1013): Boolean {
        val history = entry.nestedHistory1027
        return isOperation(operation) && ImageNamespaceChecks1025.admits(snapshot, entry) &&
            (operation == ImageOperation1013.BrowseNestedHistory ||
                (history != null && history.namespace == entry.name && admits(history, operation)))
    }

    private fun admits(history: ImageNestedHistory1027, operation: ImageOperation1013): Boolean =
        operation == ImageOperation1013.RefreshNestedHistory || (!history.failed && when (operation) {
            ImageOperation1013.EarlierNestedPage -> history.page > 0
            ImageOperation1013.LaterNestedPage -> history.page < history.pages - 1
            ImageOperation1013.EarlierNestedBatch -> history.catalog.window?.earlier == true
            ImageOperation1013.LaterNestedBatch -> history.catalog.window?.later == true
            else -> false
        })

    fun permits(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013): Boolean =
        snapshot.archiveDetails?.entries?.any { admits(snapshot, it, operation) } == true

    fun admits(work: ImageWork1013): Boolean = work.snapshot?.let { snapshot -> work.archive?.let {
        admits(snapshot, it, work.operation)
    } } == true && work.namespaceSlot1026 == null

    fun result(work: ImageWork1013): ImagePublication1008 = if (admits(work)) ImageInspected1015 else ImageFailed1008

    fun request(work: ImageWork1013): ImageArchiveRequest1022 {
        val window = work.archive?.nestedHistory1027?.catalog?.window
        return when (work.operation) {
            ImageOperation1013.BrowseNestedHistory -> ImageArchiveRequest1022()
            ImageOperation1013.EarlierNestedBatch -> checkNotNull(window).let {
                ImageArchiveRequest1022(before = checkNotNull(it.first), inclusive = it.empty)
            }
            ImageOperation1013.LaterNestedBatch -> checkNotNull(window).let {
                ImageArchiveRequest1022(after = checkNotNull(it.last), inclusive = it.empty)
            }
            else -> window?.request ?: ImageArchiveRequest1022()
        }
    }

    fun page(work: ImageWork1013): Int {
        val page = work.archive?.nestedHistory1027?.page ?: 0
        return when (work.operation) {
            ImageOperation1013.EarlierNestedPage -> (page - 1).coerceAtLeast(0)
            ImageOperation1013.LaterNestedPage -> page + 1
            ImageOperation1013.RefreshNestedHistory -> page
            else -> 0
        }
    }

    fun frozen(work: ImageWork1013): ImageNestedHistory1027? = when (work.operation) {
        ImageOperation1013.EarlierNestedPage, ImageOperation1013.LaterNestedPage -> work.archive?.nestedHistory1027
        else -> null
    }
}
