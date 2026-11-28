/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Whether the shown set of switched-off systems is saved (baseline 682), as [CoverStyleStatus] is for the cover style. */
enum class ReelSystemsStatus { Kept, Pending, Failed }

/** Why the shown set is not saved; never a message, technical key or stored value. */
enum class ReelSystemsFailure { Unavailable, Conflict, Busy, Unknown, Closed, Invalid }

/**
 * What the Random game's Systems panel shows: the latest [off] set of switched-off systems and the last [durable] one
 * known. An unset stored value is no system switched off, without being written. [ReelSystemsStatus.Kept] is only ever
 * an exact durable read or the store's own receipt, never an optimistic display.
 */
data class ReelSystemsView(
    val off: Set<String>,
    val durable: Set<String>,
    val status: ReelSystemsStatus,
    val failure: ReelSystemsFailure?,
    /** Editor-local publication sequence; equal-valued saves still retire the old rendered occurrence. */
    val occurrence: Long = 0,
)

/** The result of opening a [ReelSystemsEditor]. */
sealed interface ReelSystemsOpen {
    /** The editor on the shared store. */
    data class Opened(val editor: ReelSystemsEditor) : ReelSystemsOpen

    /** No editor; nothing was read as a choice and nothing was changed. */
    data object Unavailable : ReelSystemsOpen
}
