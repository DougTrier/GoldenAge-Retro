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
import android.system.ErrnoException
import android.system.Os
import java.io.File

/** Counts only directory leases for the generated context; never reads descriptor contents. */
internal fun imageHistoryDescriptors1022(context: Context): Int {
    val parent = context.noBackupFilesDir.canonicalPath
    val root = File(context.noBackupFilesDir, "image-exports").canonicalPath
    return File("/proc/self/fd").listFiles()!!.count { fd ->
        val target = try { Os.readlink(fd.path) } catch (_: ErrnoException) { "" }
        target == root || target == parent
    }
}
