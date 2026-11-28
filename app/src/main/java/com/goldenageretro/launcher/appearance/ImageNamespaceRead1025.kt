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
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal enum class ImageNamespaceState1025 { Missing, Unreadable1025, Loaded }
internal data class ImageNamespaceSlot1025(val slot: String, val state: ImageNamespaceState1025,
    val record: ImageJournalRecord1007? = null)
internal data class ImageNamespaceReview1025(val slots: List<ImageNamespaceSlot1025>, val failed: Boolean = false) {
    val conflicting: Boolean get() {
        val records = slots.mapNotNull { it.record }
        return records.any { a -> records.any { b -> a.plan != b.plan ||
            (a.imageUri != null && b.imageUri != null && a.imageUri != b.imageUri) ||
            (a.creditsUri != null && b.creditsUri != null && a.creditsUri != b.creditsUri) } }
    }
}

internal fun imageNamespaceName1025(name: String): Boolean =
    Regex("image-exports\\.preserved-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}").matches(name)

/** Four fixed status observations, never a selected receipt or permission to modify the preserved group. */
internal class ImageNamespaceRead1025(context: Context, private val checkpoint: () -> Unit = {}) {
    private val parent = context.noBackupFilesDir
    private val reader = ImageJournalFiles1007(parent)

    fun read(name: String): ImageNamespaceReview1025 = ImageHistoryLane1022.run {
        require(imageNamespaceName1025(name))
        checkpoint()
        imageRecoveryDirectory1009(parent)
        held1025(File(parent, name)) { group ->
            val slots = listOf("active.json", "active.json.new", "active.json.bak").map { slot1025(group, it) }
            val selected = imageGuard1014(ImageNamespaceSlot1025("selected", ImageNamespaceState1025.Unreadable1025)) {
                val marker = File(group, "active.json.recovery")
                if (Files.notExists(marker.toPath(), NOFOLLOW_LINKS))
                    ImageNamespaceSlot1025("selected", ImageNamespaceState1025.Missing)
                else held1025(marker) { slot1025(it, "selected") }
            }
            checkpoint()
            ImageNamespaceReview1025(slots + selected)
        }
    }

    private fun slot1025(directory: File, slot: String): ImageNamespaceSlot1025 {
        checkpoint()
        val observed = imageGuard1014(ImageNamespaceSlot1025(slot, ImageNamespaceState1025.Unreadable1025)) {
            val file = File(directory, slot)
            if (Files.notExists(file.toPath(), NOFOLLOW_LINKS))
                ImageNamespaceSlot1025(slot, ImageNamespaceState1025.Missing)
            else ImageNamespaceSlot1025(slot, ImageNamespaceState1025.Loaded,
                ImageJournalCodec1007.decode(reader.readFile1007(file)))
        }
        checkpoint()
        return observed
    }

    private fun <T> held1025(directory: File, action: (File) -> T): T {
        checkpoint()
        val fd = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(fd)
            require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
            return ParcelFileDescriptor.dup(fd).use { held -> action(File("/proc/self/fd/" + held.fd)) }
        } finally { Os.close(fd) }
    }
}
