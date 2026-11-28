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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One game read for a voice search, begun in one run of the screen: it publishes only in that run. */
internal class VoiceGameRead internal constructor(val stops: Int, val rereads: Int)

/**
 * The voice screen's runs (baseline 248 C2): whether it is visible, how often it has stopped, and the game read under
 * way. A game read begun before a stop never publishes after it; such an interrupted read, or one that could not begin
 * because the screen was hidden, is made once more when the screen starts again ([rereads]), so the search still shows.
 * Memory only.
 */
internal class VoiceScreenRun(visible: Boolean) {
    /** The screen is started and shown. */
    var visible by mutableStateOf(visible)
        private set

    /** How many times the screen has stopped. */
    var stops by mutableIntStateOf(0)
        private set

    /** How many interrupted reads have been made again. */
    var rereads by mutableIntStateOf(0)
        private set

    /** A read was interrupted or could not begin, and is owed when the screen starts again. */
    var interrupted by mutableStateOf(false)
        private set

    private var reading: VoiceGameRead? = null

    /** The screen stopped: a read under way is owed again, and none begun before now may publish. */
    fun stopped() {
        visible = false
        if (reading != null) interrupted = true
        stops++
    }

    /** The screen started: an owed read is made again. */
    fun started() {
        visible = true
        if (interrupted) {
            interrupted = false
            rereads++
        }
    }

    /** The screen went away. */
    fun disposed() {
        visible = false
    }

    /** The screen moved to another lifecycle owner, [started] or not: only its visibility follows; the counts stay. */
    fun rehosted(started: Boolean) {
        visible = started
    }

    /** A game read is about to begin: it, or null when the screen is hidden (the read is then owed). */
    fun readBegins(): VoiceGameRead? {
        if (!visible) {
            interrupted = true
            return null
        }
        return VoiceGameRead(stops, rereads).also { reading = it }
    }

    /** True while [read] may still publish: the screen visible in the same run, and no interrupted read redone. */
    fun owns(read: VoiceGameRead): Boolean = visible && stops == read.stops && rereads == read.rereads

    /** [read] is over, whatever came of it. */
    fun readEnds(read: VoiceGameRead) {
        if (reading === read) reading = null
    }
}
