/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

/** The arrangement in effect, or a new one being previewed against a deadline. */
sealed interface ArrangementState {
    /** [confirmed] is the arrangement in effect; [undo] the one it replaced, if any. */
    data class Settled(val confirmed: Arrangement?, val undo: Arrangement?) : ArrangementState
    data class Previewing(val candidate: Arrangement, val previous: Settled, val deadlineMs: Long, val extensions: Int) : ArrangementState
}

/** What one preview step did, and whether the caller must store anything. */
sealed interface PreviewOutcome {
    data object Previewing : PreviewOutcome
    /** A running game defers every arrangement change until the user returns. */
    data object Deferred : PreviewOutcome
    /** The only outcome that asks the caller to persist anything. */
    data class Confirmed(val arrangement: Arrangement, val replaced: Arrangement?) : PreviewOutcome
    data object Reverted : PreviewOutcome
    data object Ignored : PreviewOutcome
}

/** The state after one preview event, and what that event did. */
data class PreviewStep(val state: ArrangementState, val outcome: PreviewOutcome)

/**
 * Preview, confirm, cancel, timeout and Undo, docs/baselines/IMPLEMENTATION-BASELINE-12.md §5. Time is passed in
 * as a monotonic millisecond value, so every rule is testable without waiting. Elapsing is never consent.
 */
object ArrangementPreview {
    const val WINDOW_MS: Long = 15_000
    /** Interaction extends the window for users who need longer, up to this many times. */
    const val MAX_EXTENSIONS: Int = 4

    fun propose(state: ArrangementState, candidate: Arrangement, nowMs: Long, gameplayActive: Boolean): PreviewStep = when {
        gameplayActive -> PreviewStep(state, PreviewOutcome.Deferred)
        state is ArrangementState.Settled -> PreviewStep(ArrangementState.Previewing(candidate, state, nowMs + WINDOW_MS, 0), PreviewOutcome.Previewing)
        // A new proposal during a preview replaces the candidate but keeps the original restore point.
        state is ArrangementState.Previewing -> PreviewStep(state.copy(candidate = candidate, deadlineMs = nowMs + WINDOW_MS, extensions = 0), PreviewOutcome.Previewing)
        else -> PreviewStep(state, PreviewOutcome.Ignored)
    }

    fun interact(state: ArrangementState, nowMs: Long): PreviewStep {
        val preview = state as? ArrangementState.Previewing ?: return PreviewStep(state, PreviewOutcome.Ignored)
        if (nowMs >= preview.deadlineMs) return tick(state, nowMs)
        if (preview.extensions >= MAX_EXTENSIONS) return PreviewStep(state, PreviewOutcome.Previewing)
        return PreviewStep(preview.copy(deadlineMs = nowMs + WINDOW_MS, extensions = preview.extensions + 1), PreviewOutcome.Previewing)
    }

    fun confirm(state: ArrangementState, nowMs: Long): PreviewStep {
        val preview = state as? ArrangementState.Previewing ?: return PreviewStep(state, PreviewOutcome.Ignored)
        // A confirm that arrives after the deadline is too late: the revert already happened in effect.
        if (nowMs >= preview.deadlineMs) return tick(state, nowMs)
        val replaced = preview.previous.confirmed
        return PreviewStep(ArrangementState.Settled(preview.candidate, replaced), PreviewOutcome.Confirmed(preview.candidate, replaced))
    }

    fun cancel(state: ArrangementState): PreviewStep {
        val preview = state as? ArrangementState.Previewing ?: return PreviewStep(state, PreviewOutcome.Ignored)
        return PreviewStep(preview.previous, PreviewOutcome.Reverted)
    }

    fun tick(state: ArrangementState, nowMs: Long): PreviewStep {
        val preview = state as? ArrangementState.Previewing ?: return PreviewStep(state, PreviewOutcome.Ignored)
        return if (nowMs >= preview.deadlineMs) PreviewStep(preview.previous, PreviewOutcome.Reverted)
        else PreviewStep(state, PreviewOutcome.Previewing)
    }

    /** Undo is itself a preview that must be confirmed; it never silently swaps the screens back. */
    fun undo(state: ArrangementState, nowMs: Long, gameplayActive: Boolean): PreviewStep {
        val settled = state as? ArrangementState.Settled ?: return PreviewStep(state, PreviewOutcome.Ignored)
        val target = settled.undo ?: return PreviewStep(state, PreviewOutcome.Ignored)
        return propose(settled, target, nowMs, gameplayActive)
    }
}
