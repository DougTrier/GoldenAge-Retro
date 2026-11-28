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

internal fun imageNestedInspect1027(context: Context, service: ImageService1014, work: ImageWork1013,
    checkpoint: () -> Unit): ImageOwnerSnapshot1013 {
    val old = work.snapshot
    val page = ImageHistoryPage1019.target(work)
    if (!ImageNestedOps1027.admits(work)) return service.inspect(page, old?.archives)
    val entry = checkNotNull(work.archive)
    val failed = entry.nestedHistory1027?.copy(failed = true) ?: ImageNestedHistory1027(entry.name,
        ImageRecoveryArchives1009(emptyList(), false), emptyList(), failed = true)
    val history = imageGuard1014(failed) {
        ImageNestedRead1027(context, checkpoint).read(entry.name, ImageNestedOps1027.request(work),
            ImageNestedOps1027.page(work), ImageNestedOps1027.frozen(work))
    }
    checkpoint()
    val fresh = service.inspect(page, old?.archives)
    return fresh.copy(archiveDetails = fresh.archiveDetails?.let { details ->
        details.copy(entries = details.entries.map {
            if (it.name == entry.name && it.kind == ImageArchiveKind1016.Namespace)
                it.copy(namespaceReview1025 = entry.namespaceReview1025, nestedHistory1027 = history)
            else it
        })
    })
}

internal fun imageNamespaceKnownSlot1027(entry: ImageArchiveEntry1016, slot: ImageNamespaceSlot1025): Boolean {
    val top = entry.namespaceReview1025
    val nested = entry.nestedHistory1027
    val current = top?.failed == false && top.slots.any { it === slot }
    val historic = nested?.failed == false && nested.namespace == entry.name &&
        nested.entries.any { group -> group.slots.any { it === slot } }
    return current || historic
}

internal fun imageNamespaceAllSlots1027(entry: ImageArchiveEntry1016): List<ImageNamespaceSlot1025> =
    entry.namespaceReview1025?.slots.orEmpty() + entry.nestedHistory1027?.entries.orEmpty().flatMap { it.slots }
