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

/** Identity keys are weak; holder/entry callbacks never capture their Context. No registry I/O. */
internal object IconOwnHolders1001 {
    private val lock = Any()
    private class ContextEntry(context: Context) {
        val key = WeakReference(context)
        val holders = mutableMapOf<ComponentName, HolderEntry>()
    }
    private class HolderEntry(private val component: ComponentName) {
        private var weak = WeakReference<IconOwnHolder1001>(null)
        private var unfinished: IconOwnHolder1001? = null
        fun holder1001(): IconOwnHolder1001 = weak.get() ?: IconOwnHolder1001(component) { holder, keep ->
            synchronized(lock) { unfinished = holder.takeIf { keep } }
        }.also { weak = WeakReference(it) }
        fun alive1001(): Boolean = weak.get() != null || unfinished != null
    }
    private val entries = mutableListOf<ContextEntry>()

    fun holder1001(context: Context, component: ComponentName): IconOwnHolder1001 = synchronized(lock) {
        val application = context.applicationContext
        entries.removeAll { it.key.get() == null }
        val entry = entries.firstOrNull { it.key.get() === application }
            ?: ContextEntry(application).also { entries.add(it) }
        entry.holders.entries.removeAll { !it.value.alive1001() }
        entry.holders.getOrPut(component) { HolderEntry(component) }.holder1001()
    }
}
