/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.launcher.launch.PlatformLaunchProblem

/**
 * The Random game panel's state apart from its drawing and motion: the library the reels read, the machine, each
 * system's status, whether the Systems panel is open, the last launch message and the open Play with sheet, with the
 * decisions both cabinet layouts share. Its fields are Compose state, so reading them in composition recomposes.
 */
internal class RandomGamePanelState {
    /** The games the reels deal from; null while the library is read. */
    var pool by mutableStateOf<List<ReelGame>?>(null)
        private set

    /** The library as the reels see it; null while it is read. */
    var census by mutableStateOf<LibraryCensus?>(null)
        private set

    /** The machine, once the library is read. */
    var machine by mutableStateOf<SlotMachine?>(null)
        private set

    var exclusions by mutableStateOf<Map<String, PlatformLaunchProblem>>(emptyMap())
    val statuses: Map<String, ReelStatus>
        get() = census?.systems.orEmpty().mapValues { (system, _) -> ReelStatus.of(exclusions[system]) }

    private var displayingSystems by mutableStateOf(false)
    var systemsOpen: Boolean
        get() = displayingSystems
        set(open) {
            if (open && !displayingSystems) retirePlay()
            displayingSystems = open
        }

    /** A lost foreground/modal owner cannot be restored to an older Play press. */
    var playTurn by mutableIntStateOf(0)
        private set

    fun retirePlay() { playTurn++ }

    /** What the last launch said, or null. */
    var status by mutableStateOf<String?>(null)

    /** The emulator chooser open over the cabinet, or null. */
    var playWith by mutableStateOf<SlotPlayWith?>(null)
        private set

    /** True when the library could not be read whole (INV-887): said, and Spin reads it again. */
    var unreadable by mutableStateOf(false)
        private set

    /** Each read of the library; a new one starts it again. */
    var readAttempt by mutableIntStateOf(0)
        private set

    /** The library is read: the reels deal from its pool through [slot]. */
    fun ready(read: LibraryCensus, slot: SlotMachine) {
        unreadable = false
        census = read
        pool = read.pool
        machine = slot
    }

    /** The library could not be read whole: nothing is dealt from a part of it, and the notice says so (INV-887). */
    fun readFailed() { unreadable = true }

    /** Reads the library again after a failed read. */
    fun readAgain() {
        unreadable = false
        readAttempt++
    }

    /** The landed game Play would launch: the result once the reels stand still, never a value rolling past. */
    fun landed(): SpinResult.Landed? = machine?.takeIf { !it.spinning }?.result as? SpinResult.Landed

    /** Each spin begun, counted on the main thread at the press, before its pull starts anywhere else (INV-888). */
    var spins by mutableIntStateOf(0)
        private set

    /** A spin begins: any Play pressed before it and any open Play-with chooser are retired at once. */
    fun spinBegun() {
        closePlayWith()
        spins++
        retirePlay()
    }

    /**
     * Whether a Play press for [landed], captured in [turnAtPress], still owns its launch (INV-888): its
     * landing is still the one shown, no spin has begun since, none is turning, and neither the Systems panel nor a
     * chooser is open. A newer spin, even onto the same game, is another landing.
     */
    fun owns(landed: SpinResult.Landed, turnAtPress: Int): Boolean =
        playTurn == turnAtPress && machine?.let { !it.spinning && it.result === landed } == true && playWith == null &&
            !systemsOpen

    /**
     * The machine's own notice, the same in both cabinets: reading, an unreadable or empty library, nothing that can
     * start here, nothing found yet, or only switched-off systems; null when the reels have nothing to say.
     */
    @get:StringRes
    val notice: Int?
        get() {
            val games = pool
            val result = machine?.result
            return when {
                games == null -> if (unreadable) R.string.reel_unreadable else R.string.reel_reading
                games.isEmpty() -> R.string.reel_empty
                result == SpinResult.AllExcluded -> R.string.reel_all_excluded
                result == SpinResult.AllOff -> R.string.reel_all_off
                else -> null
            }
        }

    /** How many systems are on the reels, given the systems switched [off]; null until the library is read. */
    fun systemsOn(off: Set<String>): Int? =
        if (census == null) null else shown(statuses, off).values.count { it == ReelStatus.OnReels }

    /** What a pull does now, with the person's switches read ([switchesRead] true or false) or not yet (null). */
    fun spinGate(switchesRead: Boolean?): SpinGate {
        if (playWith != null) return SpinGate.Bounce
        if (unreadable) return SpinGate.ReadAgain
        val slot = machine
        val games = pool
        if (slot == null || games == null || switchesRead == null) return SpinGate.NotReady
        if (slot.spinning || games.isEmpty()) return SpinGate.Bounce
        return SpinGate.Go(slot)
    }

    /** Opens [sheet] over the cabinet and clears the last launch message. */
    fun showPlayWith(sheet: SlotPlayWith) {
        status = null
        retirePlay()
        playWith = sheet
    }

    /** Closes the open chooser and stops its launch, if any. */
    fun closePlayWith() {
        playWith?.job?.cancel()
        playWith = null
    }

    /** A launch from [sheet] finished: true, and the chooser closed, only while [sheet] is still the open one. */
    fun finishPlayWith(sheet: SlotPlayWith): Boolean {
        if (playWith !== sheet) return false
        playWith = null
        return true
    }
}

/**
 * A press's ownership that stays retired once lost (INV-909): [current] is asked each time until it first says no,
 * and from then on the answer is no, so closing a panel or coming back never revives an older press.
 */
internal fun stickyOwnership(current: () -> Boolean): () -> Boolean {
    var retired = false
    return {
        if (!retired && !current()) retired = true
        !retired
    }
}

/** What a pull of the handle or Spin does. */
internal sealed interface SpinGate {
    /** The library or the person's switches are still being read: nothing. */
    data object NotReady : SpinGate

    /** The library could not be read: the pull reads it again (INV-887). */
    data object ReadAgain : SpinGate

    /** A spin is turning or the library is empty: the handle only springs back. */
    data object Bounce : SpinGate

    /** A spin starts on [slot]. */
    data class Go(val slot: SlotMachine) : SpinGate
}
