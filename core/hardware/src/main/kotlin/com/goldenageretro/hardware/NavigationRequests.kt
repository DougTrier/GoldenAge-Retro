/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/**
 * The current-request fence for navigation search (IMP-28.08, baseline 127). Each owner has one immutable
 * [NavigationRequestState]; a new request replaces the last, and only that request, still shown and on the same catalog
 * generation and catalog object, delivers [NavigationSearch]'s result, once. Old, cancelled, hidden, replaced, repeated
 * and foreign completions deliver nothing and never disturb the newer request. Pure transitions for one serialized
 * caller: no words are kept, and nothing here acts on a result.
 */
object NavigationRequests {
    /** A new owner's state, shown and with nothing active; the counters are trusted seeds, never stored input. */
    fun initial(issuedThrough: Long = 0, voiceThrough: Long = 0): NavigationRequestState {
        require(issuedThrough >= 0 && voiceThrough >= 0) { "negative request counter" }
        return NavigationRequestState(issuedThrough, voiceThrough, visible = true, active = null)
    }

    /** A request for words typed on the screen, searched in [catalog] of [generation]. */
    fun beginTyped(state: NavigationRequestState, generation: Long, catalog: NavigationCatalog): NavigationIssuance =
        issue(state, generation, catalog, null)

    /** A request for words heard in recognizer [session], which must be newer than any already taken. */
    fun beginHeard(state: NavigationRequestState, generation: Long, catalog: NavigationCatalog, session: Long):
        NavigationIssuance = issue(state, generation, catalog, session)

    /**
     * Completes [ticket] with [text]: delivered once if it is [state]'s active request, the owner is shown, and
     * [currentGeneration] and [currentCatalog] are still the ones it began with. A changed catalog clears it
     * unanswered; any other ticket leaves [state] exactly as it is.
     */
    fun complete(
        state: NavigationRequestState,
        ticket: NavigationTicket,
        currentGeneration: Long,
        currentCatalog: NavigationCatalog,
        text: String,
        strongGameTitle: Boolean = false,
    ): NavigationCompletion = completeUsing(state, ticket, currentGeneration, currentCatalog) {
        NavigationSearch.find(ticket.catalog, text, strongGameTitle)
    }

    /** Scalar-query completion for app consumers, with exactly [complete]'s ticket fence (baseline253). */
    fun completeScalars(
        state: NavigationRequestState,
        ticket: NavigationTicket,
        currentGeneration: Long,
        currentCatalog: NavigationCatalog,
        text: String,
        strongGameTitle: Boolean = false,
    ): NavigationCompletion = completeUsing(state, ticket, currentGeneration, currentCatalog) {
        NavigationSearch.findScalars(ticket.catalog, text, strongGameTitle)
    }

    /** Matching is evaluated only after this exact active ticket and current catalog have been admitted. */
    private fun completeUsing(state: NavigationRequestState, ticket: NavigationTicket, currentGeneration: Long,
        currentCatalog: NavigationCatalog, match: () -> NavigationResult): NavigationCompletion {
        val cleared = { NavigationRequestState(state.issuedThrough, state.voiceThrough, state.visible, null) }
        val current = currentGeneration > 0 && currentGeneration == ticket.generation &&
            currentCatalog === ticket.catalog
        return when {
            !state.visible || state.active !== ticket -> NavigationCompletion.Ignored(state)
            !current -> NavigationCompletion.Ignored(cleared())
            else -> NavigationCompletion.Delivered(cleared(), match())
        }
    }

    /** No request active; shown and counted as before. */
    fun cancel(state: NavigationRequestState): NavigationRequestState =
        NavigationRequestState(state.issuedThrough, state.voiceThrough, state.visible, active = null)

    /** Hidden, with no request active. */
    fun hide(state: NavigationRequestState): NavigationRequestState =
        NavigationRequestState(state.issuedThrough, state.voiceThrough, visible = false, active = null)

    /** Shown: an owner already shown is returned as it is, request and all; a hidden one gets no request back. */
    fun show(state: NavigationRequestState): NavigationRequestState =
        if (state.visible) state
        else NavigationRequestState(state.issuedThrough, state.voiceThrough, visible = true, active = null)

    private fun issue(state: NavigationRequestState, generation: Long, catalog: NavigationCatalog, session: Long?):
        NavigationIssuance = refusal(state, generation, session)?.let { NavigationIssuance.Refused(state, it) } ?: run {
            val ticket = NavigationTicket(state.issuedThrough + 1, generation, catalog,
                if (session == null) NavigationOrigin.TYPED else NavigationOrigin.HEARD, session)
            val next = NavigationRequestState(ticket.requestId, session ?: state.voiceThrough, visible = true, ticket)
            NavigationIssuance.Issued(next, ticket)
        }

    private fun refusal(state: NavigationRequestState, generation: Long, session: Long?): NavigationRequestRefusal? =
        when {
            !state.visible -> NavigationRequestRefusal.HIDDEN
            state.issuedThrough == Long.MAX_VALUE -> NavigationRequestRefusal.EXHAUSTED
            generation <= 0 -> NavigationRequestRefusal.INVALID_GENERATION
            session != null && session <= 0 -> NavigationRequestRefusal.INVALID_SESSION
            session != null && session <= state.voiceThrough -> NavigationRequestRefusal.STALE_SESSION
            else -> null
        }
}
