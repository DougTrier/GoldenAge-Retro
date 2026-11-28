/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.persistence.LibraryChange
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Ready sources admitted under one committed stamp; later reads never repeat the game-list query. */
internal data class ThemeDetailsSourceProof(val candidates: List<ThemeDetailsCandidate>, val current: suspend () -> Boolean)

internal suspend fun proveThemeDetailsSources(candidates: List<ThemeDetailsCandidate>,
    ready: suspend (String) -> Boolean, stamp: suspend () -> LibraryChangeRead): ThemeDetailsSourceProof? = try {
    val bounded = candidates.asSequence().filter(ThemeDetailsCandidate::allowed).take(40).toList()
    val distinct = bounded.map { it.game.gameId }.distinct().size == bounded.size
    val before = (stamp() as? LibraryChangeRead.Current)?.stamp
    if (!distinct || before == null) null else {
        val admitted = bounded.filter { ready(it.game.gameId.toString()) }
        val proof: suspend () -> Boolean = {
            withContext(Dispatchers.IO) { detailsStampCurrent(before, stamp()) }
        }
        if (proof()) ThemeDetailsSourceProof(admitted, proof) else null
    }
} catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

private fun detailsStampCurrent(before: LibraryChangeStamp, read: LibraryChangeRead): Boolean =
    (read as? LibraryChangeRead.Current)?.stamp?.against(before)?.let { it != LibraryChange.Changed } == true

/** A native label bound counts UTF-16 without leaving half of a surrogate pair at its edge. */
internal fun detailsChoiceLabel(title: String): String = if (title.length <= 256) title else {
    title.take(255).let { prefix -> if (prefix.last().isHighSurrogate()) prefix.dropLast(1) else prefix } + "…"
}
