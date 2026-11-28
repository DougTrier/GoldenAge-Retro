/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import com.goldenageretro.persistence.CoverStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read-only observation; an inaccessible source cannot establish a cached negative result. */
internal data class CoverMediaRead(val media: GameMedia?, val cacheable: Boolean)

/** Result-affecting request inputs, bounded before decoding or cache admission. */
internal data class CoverCardKey(val gameId: String, val width: Int, val style: CoverStyle)

/** The selected role remains separate from fallback art; it never changes the desired preference. */
internal object CoverArtSelection {
    fun candidates(media: GameMedia?, style: CoverStyle): List<Pair<MediaKind?, Uri>> {
        if (media == null) return emptyList()
        val choices = mutableListOf<Pair<MediaKind?, Uri>>()
        fun add(kind: MediaKind?, uri: Uri?) {
            if (uri != null && choices.none { it.second == uri }) choices += kind to uri
        }
        // The person's own cover first, whatever the style (INV-684).
        add(MediaKind.BOX, media.ownCover)
        when (style) {
            CoverStyle.Flat -> Unit
            CoverStyle.Box3d -> add(MediaKind.BOX3D, media.kinds[MediaKind.BOX3D])
            CoverStyle.Physical -> add(MediaKind.PHYSICAL, media.kinds[MediaKind.PHYSICAL])
        }
        add(MediaKind.BOX, media.kinds[MediaKind.BOX])
        add(media.kinds.entries.firstOrNull { it.value == media.image }?.key, media.image)
        return choices
    }
}

/**
 * Six cards across all consumers/styles/sizes. A changed game retires every request made before that change;
 * cancellation and unreadable images never create a persistent empty/fallback cache entry (INV-203).
 */
internal class CoverCardCache(private val load: suspend (String) -> CoverMediaRead,
    private val decode: suspend (Uri, Int) -> ImageBitmap?) {
    private val lock = Any()
    private val cards = LruCache<CoverCardKey, GameCardArt>(CAPACITY)
    private val revisions = mutableStateMapOf<String, Long>()

    fun version(gameId: String): Long = synchronized(lock) { revisions[gameId] ?: 0L }

    /** Compatibility observation for scrape admission; no requested style can imply a missing picture. */
    fun media(gameId: String): GameMedia? = synchronized(lock) {
        cards.snapshot().entries.firstOrNull { it.key.gameId == gameId }?.value?.media
    }

    fun changed(gameId: String) = synchronized(lock) {
        val current = revisions[gameId] ?: 0L
        check(current < Long.MAX_VALUE)
        revisions[gameId] = current + 1L
        cards.snapshot().keys.filter { it.gameId == gameId }.forEach(cards::remove)
    }

    suspend fun card(gameId: String, widthPx: Int, style: CoverStyle): GameCardArt {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val key = CoverCardKey(gameId, widthPx.coerceIn(1, MAX_WIDTH), style)
        val revision = synchronized(lock) {
            cards.get(key)?.let { return it }
            revisions[gameId] ?: 0L
        }
        val read = load(gameId)
        caller.ensureActive()
        val choices = CoverArtSelection.candidates(read.media, style)
        var picture: ImageBitmap? = null
        var kind: MediaKind? = null
        var unreadable = false
        for ((candidateKind, uri) in choices) {
            caller.ensureActive()
            val decoded = decode(uri, key.width)
            caller.ensureActive()
            if (decoded != null) {
                picture = decoded
                kind = candidateKind
                break
            }
            unreadable = true
        }
        val result = GameCardArt(read.media, picture, kind)
        synchronized(lock) {
            caller.ensureActive()
            if ((revisions[gameId] ?: 0L) != revision) throw CancellationException("Artwork revision changed")
            if (read.cacheable && !unreadable && (choices.isEmpty() || picture != null)) cards.put(key, result)
        }
        return result
    }

    companion object {
        private const val CAPACITY = 6
        private const val MAX_WIDTH = 1600
    }
}
