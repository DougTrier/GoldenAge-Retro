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
import java.lang.ref.WeakReference

/** Runtime-only admission; never serialized, restored or interpreted as user authorization. */
internal class IconOwnEpoch1001 {
    @Volatile var value: Any = Any()
        private set
    fun advance1001() { value = Any() }
}

/** Caller holds IconPacks' monitor. Values never retain their weak identity key. */
internal object IconOwnEpochs1001 {
    private class Entry(context: Context) {
        val key = WeakReference(context)
        val cells = mutableMapOf<ComponentName, IconOwnEpoch1001>()
    }
    private val entries = mutableListOf<Entry>()

    fun cell1001(context: Context, component: ComponentName): IconOwnEpoch1001 {
        val application = context.applicationContext
        entries.removeAll { it.key.get() == null }
        val entry = entries.firstOrNull { it.key.get() === application }
            ?: Entry(application).also { entries.add(it) }
        return entry.cells.getOrPut(component) { IconOwnEpoch1001() }
    }
}
