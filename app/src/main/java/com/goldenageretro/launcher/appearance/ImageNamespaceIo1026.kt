/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

internal fun imageNamespaceAbsent1026(file: File): Boolean = Files.notExists(file.toPath(), NOFOLLOW_LINKS)

internal fun <T> imageNamespaceHeld1026(directory: File, action: (File) -> T): T {
    val fd = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or
        OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
    try {
        val stat = Os.fstat(fd)
        require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
        return ParcelFileDescriptor.dup(fd).use { action(File("/proc/self/fd/" + it.fd)) }
    } finally { Os.close(fd) }
}

internal fun imageNamespaceArtifacts1026(plan: ImageJournalPlan1007,
    owner: String): Map<String, ImageJournalArtifact1007> {
    val result = linkedMapOf("payload" to plan.image, "credits.json" to plan.credits)
    for (artifact in listOf(plan.image, plan.credits)) {
        val intent = imageInsertion1008(plan, owner, artifact)
        result[intent.slot] = intent.artifact
    }
    return result
}

internal fun imageNamespaceBlob1026(file: File, artifact: ImageJournalArtifact1007): ImageBlob1006 {
    val stat = Os.lstat(file.path)
    return ImageBlob1006(ImageSnapshot1006(file, artifact.bytes, artifact.sha256, stat.st_dev, stat.st_ino),
        artifact.name, artifact.mime)
}

internal fun imageNamespaceVerified1026(file: File, artifact: ImageJournalArtifact1007): Boolean =
    imageGuard1014(false) {
        imageNamespaceBlob1026(file, artifact).copyVerifiedTo(imageNamespaceDiscard1026)
        true
    }

internal fun imageNamespaceSeal1026(file: File) {
    val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
        OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC, 0)
    try {
        val stat = Os.fstat(fd)
        require(stat.st_uid == Process.myUid() && stat.st_nlink == 1L && OsConstants.S_ISREG(stat.st_mode))
        Os.fsync(fd)
    } finally { Os.close(fd) }
}

internal fun imageNamespaceWrite1026(file: File, created: () -> Unit = {}, body: (OutputStream) -> Unit) {
    val fd = Os.open(file.path, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or
        OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0x180)
    try {
        FileOutputStream(fd).use { output -> created(); body(output); output.fd.sync() }
    } finally { if (fd.valid()) Os.close(fd) }
}

internal fun imageNamespaceNames1026(directory: File, allowed: Set<String>) {
    try {
        Files.newDirectoryStream(directory.toPath()).use { entries ->
            for (entry in entries) require(entry.fileName.toString() in allowed)
        }
    } catch (error: DirectoryIteratorException) { throw IOException("Namespace copy listing unavailable", error) }
}

internal val imageNamespaceDiscard1026 = object : OutputStream() {
    override fun write(value: Int) = Unit
    override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
}
