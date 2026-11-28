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
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class StoredOwnIcon1001(val saved: Boolean?, val basis: String?, val draft: IconIntent1001?,
    val unreadable: Boolean, val epoch: IconOwnEpoch1001, val stamp: Any)

internal data class OwnIconAttempt1001(val stamp: Any, val operation: IconIntent1001? = null,
    val kept: Boolean = false, val retained: Boolean = false, val retired: Boolean = false,
    val conflict: Boolean = false, val unreadable: Boolean = false)

/** The journal and unchanged effective-setting writer share one monitor and runtime admission. */
internal class IconOwnStorage1001(private val root: File, private val component: ComponentName) {
    private val key = component.flattenToString()
    private val journal = IconIntentFiles1001(root, key)

    fun snapshot1001(context: Context): StoredOwnIcon1001 = IconOwnAccess1001.serialized1001 {
        root1001(context)
        val epoch = IconOwnAccess1001.epoch1001(context, component)
        val saved = IconOwnAccess1001.snapshot1001(context)
        var bad = false
        val draft = try { journal.read() } catch (_: IOException) { bad = true; null }
            catch (_: SecurityException) { bad = true; null }
        StoredOwnIcon1001(saved?.contains(key), IconIntentCodec1001.basis(saved), draft, bad, epoch, epoch.value)
    }

    fun attempt1001(context: Context, on: Boolean, expected: Any, current: () -> Boolean,
        retry: IconIntent1001? = null): OwnIconAttempt1001 = IconOwnAccess1001.serialized1001 {
        try {
            val epoch = IconOwnAccess1001.epoch1001(context, component)
            if (!current() || epoch.value !== expected) return@serialized1001 conflict1001(epoch.value, retry)
            val before = snapshot1001(context)
            if (before.unreadable) return@serialized1001 OwnIconAttempt1001(epoch.value, retry, unreadable = true)
            if (retry != null && !retryAllowed1001(before, retry)) {
                return@serialized1001 conflict1001(epoch.value, retry)
            }
            val operation = retry ?: IconIntent1001(key, UUID.randomUUID(), before.basis, on)
            publish1001(context, operation, epoch, expected, current)
        } catch (_: IOException) { OwnIconAttempt1001(expected, retry, unreadable = true) }
          catch (_: SecurityException) { OwnIconAttempt1001(expected, retry, unreadable = true) }
    }

    private fun publish1001(context: Context, operation: IconIntent1001, epoch: IconOwnEpoch1001,
        expected: Any, current: () -> Boolean): OwnIconAttempt1001 {
        val retained = journal.write(operation)
        if (!current() || epoch.value !== expected) return conflict1001(epoch.value, operation)
        val kept = IconPacks.keepOwn(context, component, operation.own)
        val stamp = epoch.value
        val retired = kept && current() && journal.write(null)
        return OwnIconAttempt1001(stamp, operation, kept, retained, retired)
    }

    private fun retryAllowed1001(before: StoredOwnIcon1001, operation: IconIntent1001): Boolean {
        if (operation.component != key || (before.draft != null && before.draft != operation)) return false
        val sameBasis = operation.basis == null || operation.basis == before.basis
        val ownPublished = before.draft == operation && before.saved == operation.own
        return sameBasis || ownPublished
    }

    /** Explicit discard affects this unfinished record only, preserving unreadable originals. */
    fun discard1001(context: Context, expected: Any, operation: IconIntent1001?,
        current: () -> Boolean): OwnIconAttempt1001 = IconOwnAccess1001.serialized1001 {
        try {
            val epoch = IconOwnAccess1001.epoch1001(context, component)
            if (!current() || epoch.value !== expected) return@serialized1001 conflict1001(epoch.value, operation)
            val before = snapshot1001(context)
            if (operation != null && before.draft != null && before.draft != operation) {
                return@serialized1001 conflict1001(epoch.value, operation)
            }
            retire1001(before, epoch, operation)
        } catch (_: IOException) { OwnIconAttempt1001(expected, operation, unreadable = true) }
          catch (_: SecurityException) { OwnIconAttempt1001(expected, operation, unreadable = true) }
    }

    private fun retire1001(before: StoredOwnIcon1001, epoch: IconOwnEpoch1001,
        operation: IconIntent1001?): OwnIconAttempt1001 {
        epoch.advance1001()
        val retired = if (before.unreadable) journal.preserve() else journal.write(null)
        return OwnIconAttempt1001(epoch.value, operation, retired = retired, unreadable = !retired && before.unreadable)
    }

    private fun root1001(context: Context) {
        if (context.applicationContext.filesDir.absoluteFile != root.absoluteFile) {
            throw IOException("Icon choice owner changed")
        }
    }

    private fun conflict1001(stamp: Any, operation: IconIntent1001?): OwnIconAttempt1001 =
        OwnIconAttempt1001(stamp, operation, conflict = true)
}
