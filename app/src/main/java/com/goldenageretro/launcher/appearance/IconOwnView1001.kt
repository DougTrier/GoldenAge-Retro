/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

internal data class IconOwnView1001(val id: Any = Any(), val loaded: Boolean = false,
    val available: Boolean = false, val saved: Boolean? = null, val desired: Boolean = true,
    val hasIntent: Boolean = false, val operation: IconIntent1001? = null, val pending: Boolean = false,
    val failed: Boolean = false, val recovered: Boolean = false, val retained: Boolean = false,
    val retirementFailed: Boolean = false, val unreadable: Boolean = false, val conflict: Boolean = false,
    val busy: Boolean = false, val epoch: IconOwnEpoch1001? = null, val stamp: Any = Any())

/** The visible group owns this lease; accepted application work does not depend on its lifetime. */
internal class IconOwnLease1001 {
    var active: Boolean = true
        private set
    fun close1001() { active = false }
}

/** Preserve a known live failure; cold stored requests are inspection-only. */
internal fun mergeOwnView1001(before: IconOwnView1001, stored: StoredOwnIcon1001,
    available: Boolean): IconOwnView1001 {
    val sameRequest = before.operation == null || stored.draft == null || before.operation == stored.draft
    if (before.hasIntent && before.failed && sameRequest) {
        val changed = before.epoch !== stored.epoch || before.stamp !== stored.stamp
        return before.copy(id = Any(), loaded = true, available = available,
            saved = if (changed || before.recovered) stored.saved else before.saved,
            unreadable = stored.unreadable, epoch = stored.epoch, stamp = stored.stamp,
            recovered = before.recovered || changed, conflict = before.conflict || changed)
    }
    return IconOwnView1001(loaded = true, available = available, saved = stored.saved,
        desired = stored.draft?.own ?: (stored.saved != true), hasIntent = stored.draft != null,
        operation = stored.draft, failed = stored.draft != null || stored.unreadable,
        recovered = stored.draft != null, unreadable = stored.unreadable, epoch = stored.epoch, stamp = stored.stamp)
}

/** An old native completion cannot replace a newer field epoch. Kept and request retirement stay distinct. */
internal fun finishOwnView1001(before: IconOwnView1001, desired: Boolean, discard: Boolean,
    result: OwnIconAttempt1001): IconOwnView1001 {
    val stale = result.conflict || before.epoch?.value !== result.stamp
    val published = discard || result.kept
    val complete = result.retired && published && !stale
    val keptCurrent = result.kept && !stale
    val saved = if (keptCurrent) desired else before.saved
    val hasIntent = if (discard) before.hasIntent && !complete else !complete
    val retirementFailed = result.kept && !result.retired
    return before.copy(id = Any(), pending = false,
        saved = saved, desired = if (complete) saved != true else desired,
        hasIntent = hasIntent, operation = result.operation.takeUnless { complete }, failed = !complete,
        recovered = stale, conflict = stale, retained = result.retained && !complete,
        retirementFailed = retirementFailed, unreadable = result.unreadable, stamp = result.stamp)
}
