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

internal fun imageKeptInspect1029(context: Context, service: ImageService1014, work: ImageWork1013,
    checkpoint: () -> Unit): ImageOwnerSnapshot1013 {
    val old = work.snapshot
    if (!ImageKeptOps1029.admits(work)) return service.inspect(ImageHistoryPage1019.target(work), old?.archives)
    val location = requireNotNull(work.keptLocation1029)
    val previous = old?.keptReview1029?.takeIf { it.location == location }
    val failed = previous?.copy(failed = true) ?: ImageKeptReview1029(location,
        ImageKeptWindow1029(ImageKeptRequest1029(), emptyList(), null, null, false, false), emptyList(), failed = true)
    val frozen = if (work.operation in setOf(ImageOperation1013.PreviousKept, ImageOperation1013.NextKept))
        previous else null
    val review = imageGuard1014(failed) {
        ImageKeptRead1029(context, checkpoint).read(location, ImageKeptOps1029.request(work),
            ImageKeptOps1029.page(work), frozen)
    }
    checkpoint()
    return service.inspect(ImageHistoryPage1019.target(work), old?.archives).copy(keptReview1029 = review)
}
