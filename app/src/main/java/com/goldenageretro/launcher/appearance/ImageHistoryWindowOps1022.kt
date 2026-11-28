/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

/** Immutable batches remain hints; this object never authorizes file mutation. */
internal object ImageHistoryWindowOps1022 {
    fun permits(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013): Boolean {
        val archives = snapshot.archives
        val window = archives?.window
        return when (operation) {
            ImageOperation1013.BrowseHistory -> archives?.truncated == true || window != null
            ImageOperation1013.LaterHistory -> window?.failed == false && window.later &&
                window.last?.let { ImageHistoryKey1022.valid(it) } == true
            ImageOperation1013.EarlierHistory -> window?.failed == false && window.earlier &&
                window.first?.let { ImageHistoryKey1022.valid(it) } == true
            else -> false
        }
    }

    fun failedPermits(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013): Boolean = when (operation) {
        ImageOperation1013.Refresh, ImageOperation1013.BrowseHistory -> true
        ImageOperation1013.PreviousHistory, ImageOperation1013.NextHistory ->
            ImageHistoryPage1019.permits(snapshot.archiveDetails, operation)
        else -> false
    }

    fun request(work: ImageWork1013): ImageArchiveRequest1022? {
        val window = work.snapshot?.archives?.window
        return when (work.operation) {
            ImageOperation1013.BrowseHistory -> ImageArchiveRequest1022()
            ImageOperation1013.LaterHistory -> checkNotNull(window).let {
                ImageArchiveRequest1022(after = checkNotNull(it.last), inclusive = it.empty)
            }
            ImageOperation1013.EarlierHistory -> checkNotNull(window).let {
                ImageArchiveRequest1022(before = checkNotNull(it.first), inclusive = it.empty)
            }
            ImageOperation1013.PreviousHistory, ImageOperation1013.NextHistory -> null
            else -> window?.request
        }
    }

    fun readOnly(work: ImageWork1013): Boolean = if (ImageKeptOps1029.readOnly(work.operation)) true else
        when (work.operation) {
        ImageOperation1013.BrowseNestedHistory, ImageOperation1013.RefreshNestedHistory,
        ImageOperation1013.EarlierNestedBatch, ImageOperation1013.LaterNestedBatch,
        ImageOperation1013.EarlierNestedPage, ImageOperation1013.LaterNestedPage -> true
        ImageOperation1013.ReviewNamespace -> true
        ImageOperation1013.BrowseHistory, ImageOperation1013.LaterHistory, ImageOperation1013.EarlierHistory -> true
        ImageOperation1013.Refresh -> work.snapshot?.archives?.window != null
        else -> false
    }
}
