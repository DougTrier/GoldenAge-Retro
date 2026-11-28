/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** Where a navigation request's words come from: typed on the screen or heard by the recognizer. */
enum class NavigationOrigin { TYPED, HEARD }

/**
 * One navigation request, opaque and compared only by identity (IMP-28.08, baseline 127): another owner's ticket with
 * the same [requestId] is never this one. It keeps the catalog [generation] and the frozen [catalog] object it began
 * with, never the words searched.
 */
class NavigationTicket internal constructor(
    /** This request's number in its owner, from 1. */
    val requestId: Long,
    /** The catalog generation the request began on, positive. */
    val generation: Long,
    /** The frozen catalog the request began with. */
    val catalog: NavigationCatalog,
    /** Typed or heard. */
    val origin: NavigationOrigin,
    /** The recognizer session a heard request came from; null when typed. */
    val heardSession: Long?,
)

/**
 * One input owner's request state: how many requests it has issued, the newest heard session it took, whether it is
 * shown, and at most one [active] request. Immutable; only [NavigationRequests] makes a new one.
 */
class NavigationRequestState internal constructor(
    /** The number of the newest request issued. */
    val issuedThrough: Long,
    /** The newest recognizer session a heard request took. */
    val voiceThrough: Long,
    /** False while the owner is hidden: nothing is issued or delivered. */
    val visible: Boolean,
    /** The one request whose completion may still deliver, if any. */
    val active: NavigationTicket?,
)

/** Why no new request was issued; the state is unchanged. */
enum class NavigationRequestRefusal {
    /** The owner is hidden. */
    HIDDEN,

    /** Every request number has been used. */
    EXHAUSTED,

    /** The catalog generation is not positive. */
    INVALID_GENERATION,

    /** The heard session is not positive. */
    INVALID_SESSION,

    /** The heard session is not newer than one already taken. */
    STALE_SESSION,
}

/** What asking for a new request gave. */
sealed interface NavigationIssuance {
    /** The state after asking. */
    val state: NavigationRequestState

    /** A new request, now the only active one. */
    data class Issued(override val state: NavigationRequestState, val ticket: NavigationTicket) : NavigationIssuance

    /** Nothing issued; [state] is the state asked with, unchanged. */
    data class Refused(override val state: NavigationRequestState, val reason: NavigationRequestRefusal) :
        NavigationIssuance
}

/** What completing a request gave. */
sealed interface NavigationCompletion {
    /** The state after completing. */
    val state: NavigationRequestState

    /** The current request's one result, from the shared navigation policy. */
    data class Delivered(override val state: NavigationRequestState, val result: NavigationResult) :
        NavigationCompletion

    /** Not the current request, or its catalog changed: nothing is delivered. */
    data class Ignored(override val state: NavigationRequestState) : NavigationCompletion
}
