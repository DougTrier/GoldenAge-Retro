/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

/** Bounded transient navigation; only explicit Refresh discovers a fresh catalog during page browsing. */
internal object ImageHistoryPage1019 {
    fun permits(details: ImageArchiveDetails1016?, operation: ImageOperation1013): Boolean {
        val valid = details != null && details.pages > 0 && details.page in 0 until details.pages
        return if (!valid) false else when (operation) {
            ImageOperation1013.PreviousHistory -> checkNotNull(details).page > 0
            ImageOperation1013.NextHistory -> checkNotNull(details).page < details.pages - 1
            else -> false
        }
    }

    fun target(work: ImageWork1013): Int {
        val details = work.snapshot?.archiveDetails
        val last = (details?.pages ?: 1).coerceAtLeast(1) - 1
        val page = (details?.page ?: 0).coerceIn(0, last)
        return when (work.operation) {
            ImageOperation1013.PreviousHistory -> if (page > 0) page - 1 else page
            ImageOperation1013.NextHistory -> if (page < last) page + 1 else page
            else -> page
        }
    }

    fun catalog(work: ImageWork1013): ImageRecoveryArchives1009? = when (work.operation) {
        ImageOperation1013.PreviousHistory, ImageOperation1013.NextHistory -> work.snapshot?.archives
        else -> null
    }
}
