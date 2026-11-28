/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.io.File

internal data class ImageNamespaceLocation1027(val group: String?, val kind: ImageArchiveKind1016?, val leaf: String) {
    val restorable get() = kind != ImageArchiveKind1016.Discarded

    fun read(parent: File, namespace: File): ImageJournalRecord1007 {
        val reader = ImageJournalFiles1007(parent)
        val bytes = if (group != null) imageNamespaceHeld1026(File(namespace, group)) {
            reader.readFile1007(File(it, leaf))
        } else if (leaf == "selected") imageNamespaceHeld1026(File(namespace, "active.json.recovery")) {
            reader.readFile1007(File(it, leaf))
        } else reader.readFile1007(File(namespace, leaf))
        return ImageJournalCodec1007.decode(bytes)
    }
}

internal fun imageNamespaceLocation1027(value: String): ImageNamespaceLocation1027? {
    val parts = value.split('/')
    return when (parts.size) {
        1 -> parts.single().takeIf { it in IMAGE_NAMESPACE_SLOTS1026 }
            ?.let { ImageNamespaceLocation1027(null, null, it) }
        2 -> imageNestedKind1027(parts[0])?.let { kind ->
            val valid = if (kind == ImageArchiveKind1016.Discarded) parts[1] == "record"
                else parts[1] in IMAGE_NAMESPACE_SLOTS1026
            if (valid) ImageNamespaceLocation1027(parts[0], kind, parts[1]) else null
        }
        else -> null
    }
}

internal fun imageNestedKind1027(name: String): ImageArchiveKind1016? {
    val prefix = when {
        name.startsWith("active.json.preserved-") -> "active.json.preserved-"
        name.startsWith("active.json.discarded-") -> "active.json.discarded-"
        else -> return null
    }
    val uuid = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    return if (!uuid.matches(name.removePrefix(prefix))) null else if (prefix == "active.json.discarded-")
        ImageArchiveKind1016.Discarded else ImageArchiveKind1016.Receipt
}
