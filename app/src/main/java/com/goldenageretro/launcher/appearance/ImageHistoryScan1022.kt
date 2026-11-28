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
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.atomic.AtomicBoolean

/** Independent nonqueued read lane; never acquires the publication lane or journal lock. */
internal object ImageHistoryLane1022 {
    private val active = AtomicBoolean()
    fun <T> run(block: () -> T): T {
        if (!active.compareAndSet(false, true)) throw IOException("1022 history read busy")
        try { return block() } finally { active.set(false) }
    }
}

/** Names only, no child traversal; every directory resource closes before returning or propagating a stop. */
internal class ImageHistoryScan1022(context: Context, private val checkpoint: () -> Unit = {}) {
    private val parent = context.noBackupFilesDir
    private val root = File(parent, "image-exports")
    var peakRetained: Int = 0
        private set

    fun read(request: ImageArchiveRequest1022): ImageRecoveryArchives1009 = ImageHistoryLane1022.run {
        peakRetained = 0
        val bounds = ImageHistoryBounds1022(request)
        checkpoint()
        imageRecoveryDirectory1009(parent)
        scan(parent, true, bounds)
        if (!Files.notExists(root.toPath(), NOFOLLOW_LINKS)) {
            imageRecoveryDirectory1009(root)
            scan(root, false, bounds)
        }
        checkpoint()
        bounds.finish()
    }

    private fun scan(directory: File, namespace: Boolean, bounds: ImageHistoryBounds1022) {
        checkpoint()
        val fd = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or
            OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
        try {
            val stat = Os.fstat(fd)
            require(OsConstants.S_ISDIR(stat.st_mode) && stat.st_uid == Process.myUid())
            ParcelFileDescriptor.dup(fd).use { held ->
                Files.newDirectoryStream(File("/proc/self/fd/" + held.fd).toPath()).use { stream ->
                    for (entry in stream) {
                        checkpoint()
                        bounds.offer(ImageHistoryKey1022.key(entry.fileName.toString(), namespace))
                        peakRetained = maxOf(peakRetained, bounds.size)
                    }
                }
            }
        } finally { Os.close(fd) }
        checkpoint()
    }
}
