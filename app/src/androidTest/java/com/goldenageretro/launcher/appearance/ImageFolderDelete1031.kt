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
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes

/** Held-parent deletion; unsupported providers refuse, never fall back to general file deletion. */
internal fun removeEmptyImageFolder1031(file: File, recheck: () -> Unit) {
    val parent = checkNotNull(file.parentFile).toPath()
    val name = file.toPath().fileName
    val parentKey = folderKey1031(parent)
    val childKey = folderKey1031(file.toPath())
    Files.newDirectoryStream(parent).use { stream ->
        val held = checkNotNull(stream as? SecureDirectoryStream<Path>) {
            "prerequisite: Image1031 held directory operations unavailable"
        }
        check(heldKey1031(held) == parentKey)
        recheck()
        check(checkNotNull(held.getFileAttributeView(name, BasicFileAttributeView::class.java,
            NOFOLLOW_LINKS)).readAttributes().fileKey() == childKey)
        held.newDirectoryStream(name, NOFOLLOW_LINKS).use { child ->
            check(heldKey1031(child) == childKey)
            check(!child.iterator().hasNext())
            recheck()
            check(checkNotNull(held.getFileAttributeView(name, BasicFileAttributeView::class.java,
                NOFOLLOW_LINKS)).readAttributes().fileKey() == childKey)
            held.deleteDirectory(name)
        }
    }
}

private fun folderKey1031(path: Path): Any {
    val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    check(attrs.isDirectory && !attrs.isSymbolicLink)
    return checkNotNull(attrs.fileKey())
}

private fun heldKey1031(stream: SecureDirectoryStream<Path>): Any = checkNotNull(
    checkNotNull(stream.getFileAttributeView(BasicFileAttributeView::class.java)).readAttributes().fileKey())
