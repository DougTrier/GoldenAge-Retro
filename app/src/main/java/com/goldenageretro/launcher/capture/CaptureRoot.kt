/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/** Validate root authority before AtomicFile can repair or remove any receipt sidecar. */
internal fun checkedCaptureRoot(context: Context): File = CaptureRecoveryFiles.root(context).also {
    try {
        check(OsConstants.S_ISDIR(Os.lstat(it.path).st_mode))
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
    }
}
