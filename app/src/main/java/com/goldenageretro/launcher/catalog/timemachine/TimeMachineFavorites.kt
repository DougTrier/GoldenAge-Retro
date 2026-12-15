/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog.timemachine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.ShelfWrite
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Serialize rapid presses with the initial read. Publish only confirmed storage state. */
internal class TimeMachineFavorites(
    private val readCatalog: suspend () -> Set<String>?,
    private val toggleCatalog: suspend (String) -> Set<String>?,
    private val saveLibrary: suspend (LibraryGamePreview, Boolean) -> ShelfChange,
    private val readLibrary: suspend (LibraryGamePreview) -> LibraryGamePreview?,
) {
    private val edits = Mutex()
    var catalog by mutableStateOf<Set<String>>(emptySet())
        private set
    var saved by mutableStateOf<Map<UUID, LibraryGamePreview>>(emptyMap())
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    suspend fun load() = edits.withLock {
        checked { readCatalog() }?.let { catalog = it } ?: run { notice = "Could not read saved discoveries." }
    }

    suspend fun toggle(qid: String) = edits.withLock {
        val updated = checked { toggleCatalog(qid) }
        (updated ?: checked { readCatalog() })?.let { catalog = it }
        notice = if (updated == null) "Could not confirm the change to saved discoveries." else null
    }

    fun current(game: LibraryGamePreview): LibraryGamePreview {
        val latest = saved[game.gameId] ?: return game
        if (latest.identityLinkRevision != game.identityLinkRevision ||
            latest.favoriteRevision <= game.favoriteRevision) return game
        return game.copy(favorite = latest.favorite, favoriteRevision = latest.favoriteRevision)
    }

    suspend fun change(game: LibraryGamePreview, addOnly: Boolean = false) = edits.withLock {
        val base = current(game)
        if (addOnly && base.favorite == true) return@withLock
        val want = base.favorite != true
        val receipt = checked { saveLibrary(base, want) }
        val revision = receipt?.fieldRevision
        if (receipt?.write == ShelfWrite.Saved && revision != null) {
            saved = saved + (base.gameId to base.copy(favorite = want, favoriteRevision = revision))
            notice = null
        } else {
            // Never retry a refused edit against a different identity or a concurrent writer.
            val fresh = checked { readLibrary(base) }
            if (fresh != null && fresh.gameId == base.gameId &&
                fresh.identityLinkRevision == base.identityLinkRevision &&
                fresh.favoriteRevision >= base.favoriteRevision
            ) {
                saved = saved + (fresh.gameId to fresh)
            }
            notice = if (receipt?.write == ShelfWrite.ChangedElsewhere) {
                "Library changed elsewhere. Check Favorites before trying again."
            } else "Could not confirm the Library favorite change."
        }
    }

    private suspend fun <T> checked(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
