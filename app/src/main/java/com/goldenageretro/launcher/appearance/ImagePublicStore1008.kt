/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import java.io.IOException

internal const val IMAGE_FOLDER1008 = "Download/Goldenage/Images/"
internal data class ImagePublicRow1008(val uri: String, val name: String, val mime: String,
    val folder: String, val owner: String, val pending: Boolean)

/** Boundary is injectable for failure evidence; the Android implementation independently rechecks ownership. */
internal interface ImagePublicStore1008 {
    val owner: String
    fun find(name: String): List<ImagePublicRow1008>
    fun insert(artifact: ImageJournalArtifact1007): String?
    fun row(uri: String): ImagePublicRow1008?
    fun write(uri: String, artifact: ImageJournalArtifact1007, blob: ImageBlob1006)
    fun verified(uri: String, artifact: ImageJournalArtifact1007): Boolean
    fun publish(uri: String, artifact: ImageJournalArtifact1007): Boolean
    fun removePending1011(uri: String, artifact: ImageJournalArtifact1007): Boolean
}

internal fun imageItem1008(uri: String): Boolean =
    Regex("content://media/external_primary/downloads/[1-9][0-9]{0,18}").matches(uri) &&
        (uri.substringAfterLast('/').toLongOrNull() ?: 0L) > 0L

internal fun imageOwned1008(row: ImagePublicRow1008?, artifact: ImageJournalArtifact1007,
    owner: String): Boolean = row != null && imageItem1008(row.uri) && row.name == artifact.name &&
        row.mime == artifact.mime && row.folder == IMAGE_FOLDER1008 && row.owner == owner

internal fun imageFailure1008(message: String): Nothing = throw IOException(message)
