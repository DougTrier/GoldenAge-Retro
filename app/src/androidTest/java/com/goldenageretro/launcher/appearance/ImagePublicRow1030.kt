/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.net.Uri
import java.io.File

internal data class ImagePublicRow1030(val uri: Uri, val name: String, val mime: String,
    val owner: String, val folder: String, val pending: Int, val bytes: Long, val path: String)

/** Test-only authority: one new receipt-bound item, never an arbitrary DATA path or collection. */
internal fun imagePublicPath1030(row: ImagePublicRow1030, expected: Uri,
    artifact: ImageJournalArtifact1007, primary: File, owner: String): File {
    require(row.uri == expected && imageItem1008(expected.toString()))
    require(expected.pathSegments.take(2) == listOf("external_primary", "downloads"))
    require(row.owner == owner && owner == "com.goldenageretro.launcher.proof")
    require(row.name == artifact.name && row.mime == artifact.mime)
    require(row.folder == IMAGE_FOLDER1008 && row.pending == 0 && row.bytes == artifact.bytes)
    require(artifact.bytes in 1..IMAGE_PUBLIC_BOUND1030)
    require(artifact.name.matches(Regex("GAR1030-[0-9a-f]{24}-[0-9a-f]{32}\\.(png|credits\\.json)")))
    val folder = File(primary.canonicalFile, IMAGE_FOLDER1008)
    val file = File(folder, artifact.name)
    require(row.path == file.path && File(row.path).canonicalFile == file)
    require(file.canonicalFile.parentFile == folder)
    return file
}

internal const val IMAGE_PUBLIC_BOUND1030 = 65_536L
