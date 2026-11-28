/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.ProviderPauses
import java.io.File

/**
 * The app's one record of hosts that asked it to slow down (baseline 519, INV-434), in private no-backup storage: it
 * belongs to this device's requests, so it is never backed up or restored elsewhere.
 */
internal object AppProviderPauses {
    private const val FOLDER = "provider-pauses"

    /** The folder that holds the records. */
    fun folder(context: Context): File = File(context.applicationContext.noBackupFilesDir, FOLDER)

    fun of(context: Context): ProviderPauses = ProviderPauses.shared(folder(context))

    /** A shared client that keeps every host's pause across restarts. */
    fun client(context: Context): BoundedHttps = BoundedHttps(pauses = of(context))
}
