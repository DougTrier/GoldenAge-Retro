/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import java.security.MessageDigest

/** A saved selection can only match entries in the current authorized library. Never persist
 * a URI, a grant, an open player or a request to start audio in Android's instance state. */
internal object HopRotation {
    fun key(identity: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray())

    fun <T> find(key: ByteArray, entries: List<T>, identity: (T) -> String): Int {
        if (key.size != 32) return -1
        val digest = MessageDigest.getInstance("SHA-256")
        return entries.indexOfFirst { digest.digest(identity(it).toByteArray()).contentEquals(key) }
    }
}

/** One session. Retain identifiers and pixel offsets only, never a previous library or its art. */
internal class HopShelfMemory {
    var filter by androidx.compose.runtime.mutableStateOf("ALL")
    var limit by androidx.compose.runtime.mutableIntStateOf(HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW)
    var mode: CrateViewMode? = null
    var deck: HopDeckMode? = null
    var physicalKey: String? = null
    var physicalPlaying: String? = null

    data class Anchor(val key: String, val index: Int, val offset: Int, val playing: String?)
    private val slots = mutableMapOf<CrateViewMode, Anchor>()

    fun selectSource(source: String) {
        if (source == filter) return
        filter = source
        limit = HopNetworkIndexDb.DEFAULT_UI_TRACK_WINDOW
        slots.clear()
        physicalKey = null
        physicalPlaying = null
    }

    // A newly loaded album takes precedence. Browsing away from that album must also stick.
    fun restore(mode: CrateViewMode, keys: List<String>, playing: String?): Pair<Int, Int> {
        if (keys.isEmpty()) return 0 to 0
        val last = slots[mode]
        if (playing != null && playing != last?.playing) {
            val active = keys.indexOf(playing)
            if (active >= 0) return active to 0
        }
        if (last == null) return 0 to 0
        val index = keys.indexOf(last.key)
        return if (index < 0) last.index.coerceIn(keys.indices) to 0 else index to last.offset
    }

    fun save(mode: CrateViewMode, anchor: Anchor) { slots[mode] = anchor }
}

@Composable
internal fun rememberHopShelf(
    memory: HopShelfMemory,
    mode: CrateViewMode,
    keys: List<String>,
    playing: String?,
): LazyListState {
    val source = memory.filter
    val state = remember(memory, mode, source, keys.isEmpty()) {
        val (index, offset) = memory.restore(mode, keys, playing)
        LazyListState(index, offset)
    }
    // Don't follow playback or move a user's finger while they browse. Save at dismissal.
    DisposableEffect(state, keys) {
        onDispose {
            val index = state.firstVisibleItemIndex
            val key = keys.getOrNull(index)
            if (source == memory.filter && key != null && state.layoutInfo.totalItemsCount > 0) {
                memory.save(mode, HopShelfMemory.Anchor(key, index, state.firstVisibleItemScrollOffset, playing))
            }
        }
    }
    return state
}
