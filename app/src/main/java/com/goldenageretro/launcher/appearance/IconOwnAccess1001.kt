/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.content.Context
import java.io.IOException

/** Narrow field-owner adapter to the existing native monitor and unchanged exception reader. */
internal object IconOwnAccess1001 {
    fun <T> serialized1001(action: () -> T): T = synchronized(IconPacks.ownMonitor1001, action)

    fun epoch1001(context: Context, component: ComponentName): IconOwnEpoch1001 =
        serialized1001 { IconOwnEpochs1001.cell1001(context, component) }

    /** Unavailable remains distinct from a valid empty set. */
    fun snapshot1001(context: Context): Set<String>? = serialized1001 {
        try { IconPacks.readOwn(context) } catch (_: IOException) { null } catch (_: SecurityException) { null }
    }
}
