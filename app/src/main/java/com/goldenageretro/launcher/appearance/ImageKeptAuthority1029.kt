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

internal data class ImageKeptAuthority1029(val namespaceIntent: ImageNamespaceIntent1026, val ready: String?,
    val lineage: List<Pair<Long, Long>>, val selected: Boolean)

/** Canonical import controls bind partial-copy roles without claiming a partial is a complete artifact. */
internal fun imageKeptAuthority1029(parent: File, directory: File, location: ImageKeptLocation1029,
    lineage: List<Pair<Long, Long>>): ImageKeptAuthority1029 {
    location.validate()
    val reader = ImageJournalFiles1007(parent)
    val binding = reader.readFile1007(File(directory, IMAGE_NAMESPACE_BINDING1026))
    val fields = binding.toString(Charsets.US_ASCII).split('\n')
    require(fields.size == FIELD_COUNT1029)
    val mask = requireNotNull(fields[MASK_FIELD1029].toIntOrNull())
    val sourceBytes = reader.readFile1007(File(directory, "namespace-source.json"))
    val source = ImageJournalCodec1007.decode(sourceBytes)
    val intent = ImageNamespaceIntent1026(fields[1], fields[2], fields[TARGET_FIELD1029], mask, source)
    require(intent.encode().contentEquals(binding))
    require(sourceBytes.contentEquals(ImageJournalCodec1007.encode(source)))
    val readyFile = File(directory, "ready")
    val ready = if (imageNamespaceAbsent1026(readyFile)) null
        else reader.readFile1007(readyFile).toString(Charsets.US_ASCII)
    require(ready == null || ready == "restore:" + imageRecoveryHash1009(ImageJournalCodec1007.encode(intent.derived)))
    val selected = File(directory, "selected")
    val selectedPresent = !imageNamespaceAbsent1026(selected)
    require(ready != null || selectedPresent)
    if (selectedPresent) require(reader.readFile1007(selected)
        .contentEquals(ImageJournalCodec1007.encode(intent.derived)))
    return ImageKeptAuthority1029(intent, ready, lineage, selectedPresent)
}

private const val FIELD_COUNT1029 = 6
private const val MASK_FIELD1029 = 4
private const val TARGET_FIELD1029 = 3
