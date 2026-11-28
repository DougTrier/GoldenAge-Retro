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
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files

internal data class ImageNestedEntry1027(val name: String, val kind: ImageArchiveKind1016,
    val slots: List<ImageNamespaceSlot1025> = emptyList(), val unreadable: Boolean = false,
    val reclaimable1028: Boolean = false, val kept1029: ImageKeptLocation1029? = null)
internal data class ImageNestedHistory1027(val namespace: String, val catalog: ImageRecoveryArchives1009,
    val entries: List<ImageNestedEntry1027>, val page: Int = 0, val pages: Int = 1, val failed: Boolean = false)

/** Direct receipt/discard names only. No arbitrary recursion and no action authority from decoded details. */
internal class ImageNestedRead1027(private val context: Context, private val checkpoint: () -> Unit = {}) {
    private val parent = context.noBackupFilesDir
    private val reader = ImageJournalFiles1007(parent)
    var peakRetained = 0
        private set

    fun read(name: String, request: ImageArchiveRequest1022, page: Int = 0,
        frozen: ImageNestedHistory1027? = null): ImageNestedHistory1027 = ImageHistoryLane1022.run {
        require(imageNamespaceName1025(name))
        require(listOfNotNull(request.after, request.before).none { it.startsWith("2:") })
        require(frozen == null || (frozen.namespace == name && !frozen.failed))
        peakRetained = 0
        checkpoint()
        imageRecoveryDirectory1009(parent)
        imageNamespaceHeld1026(File(parent, name)) { namespace ->
            checkpoint()
            val catalog = frozen?.catalog ?: scan1027(namespace, request)
            require(catalog.namespaces.isEmpty() && catalog.window?.failed != true)
            require(catalog.names.size.toLong() + catalog.discarded.size <= BATCH1027)
            require(frozen == null || catalog.window?.request == request)
            val groups = catalog.names.map { it to ImageArchiveKind1016.Receipt } +
                catalog.discarded.map { it to ImageArchiveKind1016.Discarded }
            val last = (groups.size - 1).coerceAtLeast(0) / DETAIL1027
            val selected = page.coerceIn(0, last)
            val details = groups.drop(selected * DETAIL1027).take(DETAIL1027).map { (group, kind) ->
                entry1027(namespace, group, kind, name)
            }
            checkpoint()
            ImageNestedHistory1027(name, catalog, details, selected, last + 1)
        }
    }

    private fun scan1027(namespace: File, request: ImageArchiveRequest1022): ImageRecoveryArchives1009 {
        val bounds = ImageHistoryBounds1022(request)
        try {
            Files.newDirectoryStream(namespace.toPath()).use { stream ->
                for (entry in stream) {
                    checkpoint()
                    bounds.offer(ImageHistoryKey1022.key(entry.fileName.toString(), false))
                    peakRetained = maxOf(peakRetained, bounds.size)
                }
            }
        } catch (error: DirectoryIteratorException) { throw IOException("Nested history listing unavailable", error) }
        return bounds.finish()
    }

    private fun entry1027(namespace: File, name: String, kind: ImageArchiveKind1016,
        namespaceName: String): ImageNestedEntry1027 {
        checkpoint()
        val failed = ImageNestedEntry1027(name, kind, unreadable = true)
        return imageGuard1014(failed) {
            require(imageNestedKind1027(name) == kind)
            imageNamespaceHeld1026(File(namespace, name)) { child ->
                val leaves = if (kind == ImageArchiveKind1016.Discarded) listOf("record") else IMAGE_NAMESPACE_SLOTS1026
                val slots = leaves.map { leaf -> slot1027(child, name, leaf) }
                ImageNestedEntry1027(name, kind, slots, reclaimable1028 = kind == ImageArchiveKind1016.Receipt &&
                    imageNamespaceCleanupHint1028(parent, child, slots.firstOrNull {
                        it.slot == name + "/active.json"
                    }?.record), kept1029 = imageNestedKeptHint1029(context, namespaceName, name, kind))
            }
        }
    }

    private fun slot1027(child: File, group: String, leaf: String): ImageNamespaceSlot1025 {
        checkpoint()
        val key = "$group/$leaf"
        val slot = imageGuard1014(ImageNamespaceSlot1025(key, ImageNamespaceState1025.Unreadable1025)) {
            val file = File(child, leaf)
            if (imageNamespaceAbsent1026(file)) ImageNamespaceSlot1025(key, ImageNamespaceState1025.Missing)
            else ImageNamespaceSlot1025(key, ImageNamespaceState1025.Loaded,
                ImageJournalCodec1007.decode(reader.readFile1007(file)))
        }
        checkpoint()
        return slot
    }

    companion object {
        private const val DETAIL1027 = 8
        private const val BATCH1027 = 128L
    }
}
