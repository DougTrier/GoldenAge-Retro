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
import java.io.File

internal enum class ImageArchiveKind1016 { Receipt, Discarded, Namespace }
internal data class ImageArchiveEntry1016(val name: String, val kind: ImageArchiveKind1016,
    val record: ImageJournalRecord1007? = null, val reclaimable: Boolean = false,
    val restorable1024: Boolean = false, val namespaceReview1025: ImageNamespaceReview1025? = null,
    val nestedHistory1027: ImageNestedHistory1027? = null, val kept1029: ImageKeptLocation1029? = null)
internal data class ImageArchiveDetails1016(val entries: List<ImageArchiveEntry1016>, val truncated: Boolean,
    val page: Int = 0, val pages: Int = 1)

/** Historical display data only. A readable receipt grants no recovery or deletion authority. */
internal fun imageArchiveDetails1016(context: Context, archives: ImageRecoveryArchives1009,
    page: Int = 0): ImageArchiveDetails1016 {
    val groups = archives.names.map { ImageArchiveEntry1016(it, ImageArchiveKind1016.Receipt) } +
        archives.discarded.map { ImageArchiveEntry1016(it, ImageArchiveKind1016.Discarded) } +
        archives.namespaces.map { ImageArchiveEntry1016(it, ImageArchiveKind1016.Namespace) }
    val last = (groups.size - 1).coerceAtLeast(0) / DETAIL_LIMIT1016
    val selected = page.coerceIn(0, last)
    return ImageArchiveDetails1016(groups.drop(selected * DETAIL_LIMIT1016).take(DETAIL_LIMIT1016).map { entry ->
        val hinted = imageArchiveKeptHint1029(context, entry)
        imageGuard1014(hinted) { imageArchiveRecord1016(context, hinted) }
    }, archives.truncated || groups.size > DETAIL_LIMIT1016, selected, last + 1)
}

private fun imageArchiveRecord1016(context: Context, entry: ImageArchiveEntry1016): ImageArchiveEntry1016 {
    if (entry.kind == ImageArchiveKind1016.Namespace) return entry
    val prefix = if (entry.kind == ImageArchiveKind1016.Discarded) "active.json.discarded-"
        else "active.json.preserved-"
    require(entry.name.startsWith(prefix) && UUID1016.matches(entry.name.removePrefix(prefix)))
    val parent = context.noBackupFilesDir
    val root = File(parent, "image-exports")
    val group = File(root, entry.name)
    imageRecoveryDirectory1009(parent)
    imageRecoveryDirectory1009(root)
    imageRecoveryDirectory1009(group)
    val slot = if (entry.kind == ImageArchiveKind1016.Discarded) "record" else "active.json"
    val reader = ImageJournalFiles1007(parent)
    val record = ImageJournalCodec1007.decode(reader.readFile1007(File(group, slot)))
    // Read-only eligibility hint, never deletion authority; the backend must revalidate on every explicit action.
    val eligible = imageGuard1014(false) {
        if (entry.kind == ImageArchiveKind1016.Discarded) {
            ImageDiscardFiles1011(context).readArchived1020(entry.name, record)
            true
        } else record.phase == ImageJournalPhase1007.Completed &&
            reader.readFile1007(File(group, "ready")).contentEquals("retire".toByteArray())
    }
    val restore = entry.kind == ImageArchiveKind1016.Receipt &&
        ImageArchiveRestore1024(context).eligible(entry.name, record)
    return entry.copy(record = record, reclaimable = eligible, restorable1024 = restore)
}

private const val DETAIL_LIMIT1016 = 8
private val UUID1016 = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
