/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// The Library's alphabet order and jump owner, moved out of LibraryBrowser.kt unchanged so it can be tested on its own
// (baseline 515, IMP-07.05).

/**
 * The whole ready match list ordered Title A–Z for the alphabet (baseline 255), with its own loading and failure so a
 * still-preparing or unavailable order is never taken for empty groups. [Ready.matches] is Gemini's immutable
 * projection of the same exact game identities; the relevance ranking is kept by the caller and never rebuilt from it.
 */
internal sealed interface MatchOrder {
    val owner: OrderOccurrence
    data class Loading(override val owner: OrderOccurrence) : MatchOrder
    data class Ready(override val owner: OrderOccurrence, val matches: LibraryOrderedMatches) : MatchOrder
    data class Unavailable(override val owner: OrderOccurrence) : MatchOrder
}

/**
 * One occurrence of the Title A–Z ordering (baseline 255 C2): the search [query] occurrence, the exact ready [matches]
 * identities it ordered and the [localeTags] it ordered them for. Compared by identity, like [QueryOccurrence]; a new
 * one for any new source, so an older order can never answer a later one.
 */
internal class OrderOccurrence(val query: QueryOccurrence, val matches: List<LibraryGamePreview>, val localeTags: String)

/**
 * The exact live authorities a jump is admitted against (baseline 255 C3), read at the instant of an issue and again
 * after the scroll suspension, never from an older capture: whether the page is [started], the microphone's current
 * [capture] revision (it changes whenever a capture begins, even once its words have arrived), whether a capture is open
 * now ([capturing]), and whether any [modal] covers the cards. A jump acts only while [active].
 */
internal class JumpLive(val started: Boolean, val capture: Long, val capturing: Boolean, val modal: Boolean) {
    val active: Boolean get() = started && !capturing && !modal
}

/**
 * One alphabet jump request (baseline 255 C3): the target JUMP [group], the search [source] it was issued for, and the
 * capture [revision] live when it was issued. Compared by identity, so a replacement — even the same group again after
 * another — is a different request, and an older one, once cleared, can never scroll (A→B→A between frames included).
 */
internal class JumpRequest(val group: String, val source: QueryOccurrence, val revision: Long)

/**
 * The Library's single current Title A–Z order and jump request (baseline 255 C3), main thread only. One owned order job
 * and one owned jump job at a time. [bind] (called each composition) keeps the order job in step with the exact
 * [OrderOccurrence]: a replaced occurrence or a [stop] cancels the running job synchronously and it can never publish —
 * the outcome is admitted by occurrence identity, not effect cancellation alone — and a stop drops any pending jump so a
 * resume never replays one. [jump] issues a one-shot request bound to the search source; it scrolls only while it is
 * still the held request, its order is ready for its own source, and [JumpLive] admits it, re-checked across the scroll
 * suspension, and it clears only itself, so a newer press is never erased and a stale one never lands. [dropJump] retires
 * the pending jump synchronously at an event, capture or modal boundary. Retains only the current admitted order; saves nothing.
 */
internal class JumpOrderOwner(private val scope: CoroutineScope) {
    var order by mutableStateOf<MatchOrder?>(null)
        private set
    var request by mutableStateOf<JumpRequest?>(null)
        private set
    private var owner: OrderOccurrence? = null
    private var orderJob: Job? = null
    private var jumpJob: Job? = null
    private var epoch = Any()
    private var live: () -> JumpLive = { JumpLive(false, 0L, false, true) }
    private var awaitRendered: suspend (OrderOccurrence) -> Unit = {}
    private var scrollTo: suspend (Int) -> Unit = {}
    private var lead: () -> Int = { 0 }

    /** The newest live authorities and scroll surface for this composition; the owner always reads the latest. */
    fun configure(live: () -> JumpLive, awaitRendered: suspend (OrderOccurrence) -> Unit,
        scrollTo: suspend (Int) -> Unit, lead: () -> Int) {
        this.live = live; this.awaitRendered = awaitRendered; this.scrollTo = scrollTo; this.lead = lead
    }

    /**
     * Binds the order to [occurrence] (null: no order wanted). A new occurrence cancels the running order at once and
     * drops a jump bound to a different source; the outcome is published only while this is still the held occurrence.
     * The job starts only while [active]; a takeover retires unfinished work, and resuming never replays a jump.
     */
    fun bind(occurrence: OrderOccurrence?, active: Boolean, compute: suspend (OrderOccurrence) -> MatchOrder) {
        if (owner !== occurrence) {
            val previous = owner
            epoch = Any()
            owner = occurrence
            orderJob?.cancel(); orderJob = null
            if (previous != null || occurrence == null || request?.source !== occurrence.query) dropJump()
            order = occurrence?.let { MatchOrder.Loading(it) }
        }
        if (!active) { pause(); return }
        val current = owner
        if (current != null && orderJob == null && order is MatchOrder.Loading) {
            val issued = epoch
            orderJob = scope.launch {
                val outcome = compute(current)
                if (owner !== current || epoch !== issued || !live().active) return@launch
                order = outcome
                request?.let { tryScroll(it) }
            }
        }
    }

    /** Issues a one-shot jump to [group] for [source]; scrolls now if that order is ready, else waits for it. */
    fun jump(group: String, source: QueryOccurrence) {
        dropJump()
        val l = live()
        if (!l.active) return
        val req = JumpRequest(group, source, l.capture)
        request = req
        tryScroll(req)
    }

    private fun tryScroll(req: JumpRequest) {
        when (val ord = order) {
            is MatchOrder.Ready -> if (ord.owner.query === req.source) scroll(req)
            is MatchOrder.Unavailable -> if (ord.owner.query === req.source) clear(req)
            else -> Unit // Loading, or for another source: wait for the order job's completion to retry.
        }
    }

    private fun scroll(req: JumpRequest) {
        jumpJob?.cancel()
        jumpJob = scope.launch {
            // Before the suspension: this exact request must still hold, admit live, and own a ready order for its source.
            if (request !== req) return@launch
            val before = live()
            if (!before.active || before.capture != req.revision) { clear(req); return@launch }
            val ord = order
            if (ord !is MatchOrder.Ready || ord.owner.query !== req.source) return@launch // not ready yet: keep waiting
            val at = ord.matches.first(req.group) ?: run { clear(req); return@launch }     // empty/unknown group: no move
            awaitRendered(ord.owner)
            if (request !== req) return@launch
            val displayed = live()
            if (!displayed.active || displayed.capture != req.revision || owner !== ord.owner || order !== ord) {
                clear(req)
                return@launch
            }
            val leading = lead()
            scrollTo(leading + at)
            // A suspension may span capture, a new projection or a changed row prefix. Never acknowledge its replacement.
            if (request !== req) return@launch
            val after = live()
            if (!after.active || after.capture != req.revision || owner !== ord.owner || order !== ord || lead() != leading) {
                clear(req)
                return@launch
            }
            clear(req)
        }
    }

    /** Clears [req] when it is still the held request, without cancelling the coroutine that is finishing it. */
    private fun clear(req: JumpRequest) {
        if (request === req) { request = null; jumpJob = null }
    }

    /** Retires the pending jump synchronously (event, capture or modal boundary); a running scroll is cancelled. */
    fun dropJump() {
        jumpJob?.cancel(); jumpJob = null
        if (request != null) request = null
    }

    /** A capture/modal takes over immediately. Keep a resolved projection, never its pending work or jump. */
    fun pause() {
        epoch = Any()
        orderJob?.cancel(); orderJob = null
        dropJump()
    }

    /** A lifecycle stop or disposal: cancel the order so nothing publishes while stopped, and drop any pending jump. */
    fun stop() {
        pause()
        owner = null
        order = null
        dropJump()
    }
}
