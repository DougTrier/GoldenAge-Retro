/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The person's own order of the Library's platform list, and the platforms taken off it (Doug, 2026-11-05: "We should
 * also be able to re-order the platform list we scroll or even hide item we dont use often"; INV-826). A platform taken
 * off the list keeps every game: they stay in All platforms, search and collections, and the platform is listed under
 * Hidden from list, from which it is shown again. Each change is written at once, with no Save (INV-55); a write that
 * fails changes nothing on screen and says so.
 */
internal object PlatformArrangement {
    /** The order chosen so far (platform keys, first first) and the platforms off the list. */
    data class State(val order: List<String> = emptyList(), val hidden: Set<String> = emptySet())

    /** What the list shows: the platforms in the chosen order, then those taken off it. */
    data class Arranged<T>(val shown: List<T>, val hidden: List<T>)

    private const val PREFS = "platform-arrangement"
    private const val ORDER = "order"
    private const val HIDDEN = "hidden"
    private const val MAX = 512

    /** The kept state, read once and then held, so every list that draws it agrees and recomposes on a change. */
    var state by mutableStateOf<State?>(null)
        private set

    /** The kept state as written; it does not touch [state], so a list may call it while it is drawn. */
    fun load(context: Context): State = state ?: prefs(context).let { p ->
        State(p.getString(ORDER, "").orEmpty().split('\n').filter { it.isNotEmpty() }.take(MAX),
            p.getString(HIDDEN, "").orEmpty().split('\n').filter { it.isNotEmpty() }.take(MAX).toSet())
    }

    private fun read(context: Context): State = load(context)

    /**
     * [items] as the list shows them: those named in the chosen order first, in that order, then the rest in their own
     * order; any taken off the list apart. An item without a key (games with no system yet) keeps its place at the end.
     */
    fun <T> arrange(items: List<T>, key: (T) -> String?, state: State): Arranged<T> {
        val rank = state.order.withIndex().associate { (i, k) -> k to i }
        val keyed = items.filter { key(it) != null }
        val ordered = keyed.withIndex().sortedWith(compareBy({ rank[key(it.value)] ?: Int.MAX_VALUE }, { it.index })).map { it.value }
        val shown = ordered.filter { key(it) !in state.hidden } + items.filter { key(it) == null }
        return Arranged(shown, ordered.filter { key(it) in state.hidden })
    }

    /** How [key] moves among the [shown] keys: one place up or down, or to the top. */
    enum class Move { Up, Down, Top }

    /** The order after [move]; the whole shown order is kept, so later new platforms join below it. */
    fun moved(shown: List<String>, key: String, move: Move): List<String> {
        val at = shown.indexOf(key)
        if (at < 0) return shown
        val list = shown.toMutableList()
        when (move) {
            Move.Up -> if (at > 0) { list.removeAt(at); list.add(at - 1, key) }
            Move.Down -> if (at < list.size - 1) { list.removeAt(at); list.add(at + 1, key) }
            Move.Top -> { list.removeAt(at); list.add(0, key) }
        }
        return list
    }

    /**
     * Merges a reordered [shown] slice back into [existing], preserving the relative slots of temporarily absent or
     * hidden keys so they return to their saved positions when re-enabled.
     */
    internal fun mergeOrder(existing: List<String>, reorderedShown: List<String>): List<String> {
        if (existing.isEmpty()) return reorderedShown
        val shownSet = reorderedShown.toSet()
        val merged = ArrayList<String>(existing.size + reorderedShown.size)
        val queue = ArrayDeque(reorderedShown)
        for (item in existing) {
            if (item in shownSet) {
                if (queue.isNotEmpty()) merged.add(queue.removeFirst())
            } else {
                merged.add(item)
            }
        }
        while (queue.isNotEmpty()) merged.add(queue.removeFirst())
        return merged.distinct()
    }

    /** Moves [key]; false when it could not be kept, and then nothing changed. */
    fun move(context: Context, shown: List<String>, key: String, move: Move): Boolean {
        val current = read(context)
        val nextShown = moved(shown, key, move)
        return write(context, current.copy(order = mergeOrder(current.order, nextShown)))
    }

    /** Takes [key] off the list, or puts it back. */
    fun setHidden(context: Context, key: String, hidden: Boolean): Boolean {
        val current = read(context)
        return write(context, current.copy(hidden = if (hidden) current.hidden + key else current.hidden - key))
    }

    private fun write(context: Context, next: State): Boolean {
        if (next.order.size > MAX || next.hidden.size > MAX || (next.order + next.hidden).any { it.isEmpty() || '\n' in it }) return false
        prefs(context).edit {
            putString(ORDER, next.order.joinToString("\n"))
            putString(HIDDEN, next.hidden.sorted().joinToString("\n"))
        }
        state = next
        return true
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * Canonical [PlatformArrangement] keys for non-platform sidebar entries so every scrolling button on the
 * left menu (All platforms, Random game, Android, Native Ports, PC & Steam, Collections, Discover, etc.)
 * can move up, down, or to the top alongside console platforms without colliding with platform IDs.
 */
internal object SidebarMenuKeys {
    const val PREFIX = "menu:"
    const val HIDDEN = "menu:hidden"
    const val ALL = "menu:all"
    const val THE_HOP = "menu:the-hop"
    const val DEVICE_SETUP = "menu:device-setup"
    const val RANDOM = "menu:random"
    const val ANDROID = "menu:android"
    const val NATIVE_PORTS = "menu:native-ports"
    const val PC_STEAM = "menu:pc-steam"
    const val COLLECTIONS = "menu:collections"
    const val DISCOVER = "menu:discover"

    fun isMenuKey(id: String): Boolean = id.startsWith(PREFIX) || id.startsWith("provider:")

    fun canHide(key: String): Boolean = key != ALL && key != HIDDEN
}
