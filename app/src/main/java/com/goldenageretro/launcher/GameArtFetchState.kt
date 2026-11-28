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
import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.FreeArtWords
import com.goldenageretro.launcher.art.KeyedArt

/**
 * What one game view's own art buttons came to (IMP-09.01 free box art, IMP-32.03 art with the person's keys; INV-657):
 * the free art's outcome, and the keyed source asked with its outcome. Memory only; the fetches themselves run in
 * ArtFetches past a rotation, and whether one is still asking is read from there.
 */
internal class GameArtFetchState {
    /** What the last free-art fetch came to, or null before one ends. */
    var free by mutableStateOf<FreeArtOutcome?>(null)
        private set

    /** The keyed source last asked, or null before any press. */
    var keyedSource by mutableStateOf<KeyedArt?>(null)
        private set

    /** What the last keyed fetch came to, or null while it asks or before any. */
    var keyedOutcome by mutableStateOf<FreeArtOutcome?>(null)
        private set

    /** A free-art fetch begins: the older outcome is forgotten. */
    fun freeStarted() {
        free = null
    }

    /** The free-art fetch left [taken]: its outcome, or Unavailable when it left anything else (a failure). */
    fun freeFinished(taken: Any?) {
        free = outcomeOf(taken)
    }

    /** A fetch from [source] begins: it is named on the line, and the older outcome is forgotten. */
    fun keyedStarted(source: KeyedArt) {
        keyedSource = source
        keyedOutcome = null
    }

    /** The keyed fetch left [taken]: its outcome, or Unavailable when it left anything else (a failure). */
    fun keyedFinished(taken: Any?) {
        keyedOutcome = outcomeOf(taken)
    }

    /** The free-art line's text while [asking] or after an outcome, from the Steam store's words when [steam]. */
    fun freeLine(asking: Boolean, steam: Boolean): Int? = FreeArtWords.line(asking, free, steam)

    /** The keyed line: asking, kept, none found or unreachable, for the source asked; null before any press. */
    fun keyedLine(asking: Boolean): KeyedArtLine? {
        val source = keyedSource ?: return null
        val outcome = keyedOutcome
        return when {
            asking -> KeyedArtLine(source, KeyedArtLine.Kind.Asking)
            outcome is FreeArtOutcome.Saved ->
                KeyedArtLine(source, if (outcome.kept > 0) KeyedArtLine.Kind.Saved else KeyedArtLine.Kind.NotFound)
            outcome == FreeArtOutcome.NotFound -> KeyedArtLine(source, KeyedArtLine.Kind.NotFound)
            outcome == FreeArtOutcome.CredentialsRejected -> KeyedArtLine(source, KeyedArtLine.Kind.CredentialsRejected)
            outcome is FreeArtOutcome.Blocked && outcome.reason == com.goldenageretro.launcher.art.FreeArtStop.RateLimited ->
                KeyedArtLine(source, KeyedArtLine.Kind.RateLimited)
            outcome == FreeArtOutcome.Unavailable || outcome is FreeArtOutcome.Blocked ->
                KeyedArtLine(source, KeyedArtLine.Kind.Unavailable)
            else -> null
        }
    }

    private fun outcomeOf(taken: Any?): FreeArtOutcome = taken as? FreeArtOutcome ?: FreeArtOutcome.Unavailable
}

/** The keyed-art line on the game view: what [kind] of line, for [source]. */
internal data class KeyedArtLine(val source: KeyedArt, val kind: Kind) {
    enum class Kind { Asking, Saved, NotFound, Unavailable, CredentialsRejected, RateLimited }
}
