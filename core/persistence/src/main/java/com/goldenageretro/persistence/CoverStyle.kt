/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * The one global artwork style (IMPLEMENTATION-BASELINE-283): a presentation choice, never a performance promise,
 * device allowlist or proof that a game has that art. [wire] is the exact stored value; no other string is a style.
 */
enum class CoverStyle(val wire: String) {
    Flat("flat"),
    Box3d("box3d"),
    Physical("physical"),
    ;

    internal companion object {
        /** The style stored as exactly [wire]; any other string, including case or spacing variants, is refused. */
        fun fromWire(wire: String): CoverStyle? = entries.firstOrNull { it.wire == wire }
    }
}

/** Whether the shown choice is an exact durable read or receipt, waiting for the store, or not saved. */
enum class CoverStyleStatus { Kept, Pending, Failed }

/** Why the shown choice is not saved; never a message, technical key or stored value. */
enum class CoverStyleFailure { Unavailable, Conflict, Busy, Unknown, Closed, Invalid }

/**
 * What the cover-style setting shows: the latest [desired] choice and the last [durable] one known. An unset stored
 * value is presented as [CoverStyle.Flat], the bundled default, without being written. [CoverStyleStatus.Kept] is only
 * ever an exact durable read or the store's own receipt, never an optimistic display.
 */
data class CoverStyleView(
    val desired: CoverStyle,
    val durable: CoverStyle,
    val status: CoverStyleStatus,
    val failure: CoverStyleFailure?,
    /** Editor-local publication sequence; equal-valued saves still retire the old rendered occurrence. */
    val occurrence: Long = 0,
)

/** Opening the cover-style editor. */
sealed interface CoverStyleOpen {
    /** The editor on the shared store. */
    data class Opened(val editor: CoverStyleEditor) : CoverStyleOpen

    /** No editor; nothing was read as a choice and nothing was changed. */
    data object Unavailable : CoverStyleOpen
}
