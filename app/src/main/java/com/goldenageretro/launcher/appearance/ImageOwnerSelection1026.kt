/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

/** New selection fields never enter an unrelated legacy operation. */
internal fun imageOwnerSelection1026(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013,
    entry: ImageArchiveEntry1016?, slot: ImageNamespaceSlot1025?,
    keptLocation1029: ImageKeptLocation1029? = null, keptChoice1029: ImageKeptChoice1029? = null): Boolean =
    if (ImageKeptOps1029.isOperation(operation)) slot == null &&
        ImageKeptOps1029.admits(snapshot, operation, entry, keptLocation1029, keptChoice1029)
    else keptLocation1029 == null && keptChoice1029 == null &&
        imageOwnerLegacySelection1029(snapshot, operation, entry, slot)

private fun imageOwnerLegacySelection1029(snapshot: ImageOwnerSnapshot1013, operation: ImageOperation1013,
    entry: ImageArchiveEntry1016?, slot: ImageNamespaceSlot1025?): Boolean {
    if (slot != null && operation !in setOf(ImageOperation1013.RestoreNamespace,
            ImageOperation1013.ReclaimNamespace)) return false
    return if (ImageNestedOps1027.isOperation(operation)) entry != null &&
        ImageNestedOps1027.admits(snapshot, entry, operation) else when (operation) {
        ImageOperation1013.Reclaim -> entry != null && ImageReclaimChecks1018.admits(snapshot, entry)
        ImageOperation1013.RestoreArchive -> entry != null && ImageArchiveRestoreChecks1024.admits(snapshot, entry)
        ImageOperation1013.ReviewNamespace -> entry != null && ImageNamespaceChecks1025.admits(snapshot, entry)
        ImageOperation1013.RestoreNamespace -> ImageNamespaceRestoreChecks1026.selected(snapshot, entry, slot)
        ImageOperation1013.ReclaimNamespace -> ImageNamespaceCleanupChecks1028.selected(snapshot, entry, slot)
        else -> entry == null
    }
}
