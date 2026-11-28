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

internal object ImageNamespaceChecks1025 {
    fun admits(snapshot: ImageOwnerSnapshot1013, entry: ImageArchiveEntry1016): Boolean =
        entry.kind == ImageArchiveKind1016.Namespace && imageNamespaceName1025(entry.name) &&
            snapshot.archives?.window?.failed != true && snapshot.archiveDetails?.entries?.any { it === entry } == true

    fun admits(work: ImageWork1013): Boolean = work.operation == ImageOperation1013.ReviewNamespace &&
        work.snapshot?.let { snapshot -> work.archive?.let { admits(snapshot, it) } } == true

    fun result(work: ImageWork1013): ImagePublication1008 =
        if (admits(work)) ImageInspected1015 else ImageFailed1008
}

internal fun imageNamespaceInspect1025(context: Context, service: ImageService1014, work: ImageWork1013,
    checkpoint: () -> Unit): ImageOwnerSnapshot1013 {
    val old = work.snapshot
    val freshPage = ImageHistoryPage1019.target(work)
    if (!ImageNamespaceChecks1025.admits(work)) return service.inspect(freshPage, old?.archives)
    val entry = checkNotNull(work.archive)
    val failed = entry.namespaceReview1025?.copy(failed = true) ?: ImageNamespaceReview1025(emptyList(), failed = true)
    val review = imageGuard1014(failed) { ImageNamespaceRead1025(context, checkpoint).read(entry.name) }
    checkpoint()
    val fresh = service.inspect(freshPage, old?.archives)
    return fresh.copy(archiveDetails = fresh.archiveDetails?.let { details ->
        details.copy(entries = details.entries.map {
            if (it.name == entry.name && it.kind == ImageArchiveKind1016.Namespace)
                it.copy(namespaceReview1025 = review, nestedHistory1027 = entry.nestedHistory1027)
            else it
        })
    })
}
