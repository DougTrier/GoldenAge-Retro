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

/** Constant retained state: direct protocol metadata only, no recursive traversal or result collection. */
internal class ImageNamespaceReferences1028(context: Context, private val snapshot: String) {
    private val parent = context.noBackupFilesDir
    private val root = File(parent, "image-exports")
    private val reader = ImageJournalFiles1007(parent)
    private val journal = ImageJournal1007(context)

    fun requireClear(namespace: File) {
        require(journal.read() != ImageJournalBlocked1007)
        if (!imageNamespaceAbsent1026(root)) imageNamespaceHeld1026(root) { current ->
            require(imageNamespaceAbsent1026(File(current, "active.json.recovery")))
            require(imageNamespaceAbsent1026(File(current, "active.json.discard")))
            records(current, listOf("active.json", "active.json.new", "active.json.bak"), true)
        }
        records(namespace, listOf("active.json", "active.json.new", "active.json.bak"))
        marker(namespace, "active.json.recovery", listOf("selected", "namespace-source.json"))
        marker(namespace, "active.json.discard", listOf("record", "active.json"))
        groups(namespace)
    }

    private fun marker(namespace: File, name: String, slots: List<String>) {
        val directory = File(namespace, name)
        if (!imageNamespaceAbsent1026(directory)) imageNamespaceHeld1026(directory) { records(it, slots) }
    }

    private fun groups(namespace: File) {
        try {
            Files.newDirectoryStream(namespace.toPath()).use { entries ->
                for (entry in entries) group(namespace, entry.fileName.toString())
            }
        } catch (error: DirectoryIteratorException) { throw IOException("Source references unavailable", error) }
    }

    private fun group(namespace: File, name: String) {
        if (name.startsWith("active.json.preserved-") || name.startsWith("active.json.discarded-")) {
            val kind = requireNotNull(imageNestedKind1027(name))
            imageNamespaceHeld1026(File(namespace, name)) { child ->
                val slots = if (kind == ImageArchiveKind1016.Receipt) IMAGE_NAMESPACE_SLOTS1026
                    else listOf("record", "active.json")
                require(records(child, slots) > 0)
            }
        }
    }

    private fun records(directory: File, slots: List<String>, current: Boolean = false): Int {
        var found = 0
        for (slot in slots) {
            val file = File(directory, slot)
            if (!imageNamespaceAbsent1026(file)) {
                val record = ImageJournalCodec1007.decode(reader.readFile1007(file))
                require(record.plan.snapshot != snapshot ||
                    (!current && record.phase == ImageJournalPhase1007.Completed))
                found++
            }
        }
        return found
    }
}
