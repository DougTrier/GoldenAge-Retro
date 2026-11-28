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

internal const val IMAGE_NAMESPACE_BINDING1026 = "namespace-import-v1.source"
private const val MAX_MASK1026 = 15
private const val BINDING_BYTES1026 = 512
private const val BINDING_FIELDS1026 = 6
internal data class ImageNamespaceIntent1026(val name: String, val slot: String, val target: String,
    val mask: Int, val source: ImageJournalRecord1007) {
    val derived get() = source.copy(plan = source.plan.copy(snapshot = target))
    val keys get() = IMAGE_NAMESPACE_FILES1026.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()

    fun encode(): ByteArray {
        require(imageNamespaceName1025(name) && imageNamespaceLocation1027(slot)?.restorable == true)
        require(Regex("[0-9a-f]{32}").matches(target) && target != source.plan.snapshot && mask in 0..MAX_MASK1026)
        return listOf("namespace-image-import-1", name, slot, target, mask.toString(),
            imageRecoveryHash1009(ImageJournalCodec1007.encode(source)))
            .joinToString("\n").toByteArray(Charsets.US_ASCII)
    }
}

internal fun imageNamespaceIntent1026(parent: File, marker: File): ImageNamespaceIntent1026 {
    imageRecoveryDirectory1009(marker)
    val reader = ImageJournalFiles1007(parent)
    val bytes = reader.readFile1007(File(marker, IMAGE_NAMESPACE_BINDING1026))
    require(bytes.size <= BINDING_BYTES1026)
    val fields = bytes.toString(Charsets.US_ASCII).split('\n')
    require(fields.size == BINDING_FIELDS1026 && fields[0] == "namespace-image-import-1")
    val source = ImageJournalCodec1007.decode(reader.readFile1007(File(marker, "namespace-source.json")))
    val mask = checkNotNull(fields[4].toIntOrNull())
    val intent = ImageNamespaceIntent1026(fields[1], fields[2], fields[3], mask, source)
    require(intent.encode().contentEquals(bytes))
    return intent
}
