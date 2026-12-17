/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import java.util.Locale

/** Relative to one saved connection. No server credentials or display labels in the identity. */
internal data class HopFolderChoice(val share: String, val subfolder: String = "") {
    val path = if (subfolder.isEmpty()) share else "$share/$subfolder"
    val key = path.lowercase(Locale.ROOT)

    fun child(name: String): HopFolderChoice? =
        HopNetworkPaths.joinRelative(subfolder, name)?.let { HopFolderChoice(share, it) }

    fun contains(other: HopFolderChoice): Boolean = other.key == key || other.key.startsWith("$key/")

    fun valid(): Boolean = HopNetworkPaths.sanitizeShareName(share) == share &&
        HopNetworkPaths.sanitizeSubfolder(subfolder) == subfolder
}

/** A recursive parent covers its children. Never silently expand a selection to a parent. */
internal class HopFolderSelection private constructor(val folders: List<HopFolderChoice>) {
    constructor() : this(emptyList())

    fun selected(item: HopFolderChoice): Boolean = folders.any { it.key == item.key }
    fun covered(item: HopFolderChoice): Boolean = folders.any { it.key != item.key && it.contains(item) }

    fun toggle(item: HopFolderChoice): HopFolderSelection = when {
        !item.valid() || covered(item) -> this
        selected(item) -> HopFolderSelection(folders.filterNot { it.key == item.key })
        else -> HopFolderSelection(folders.filterNot(item::contains) + item)
    }
}

internal data class HopFolderBatch(
    val added: List<HopNetworkFolderRoot>,
    val existing: List<HopNetworkFolderRoot>,
) {
    fun message(queued: Int): String = buildString {
        if (added.isNotEmpty()) {
            append("Added ${added.size} ").append(if (added.size == 1) "folder." else "folders.")
            if (queued == added.size) append(" Scanning now.")
            else append(" Queued $queued of ${added.size}. Use Rescan for the rest.")
        }
        if (existing.isNotEmpty()) {
            if (isNotEmpty()) append(" ")
            append("${existing.size} already saved.")
        }
    }
}
