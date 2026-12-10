/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Context
import com.goldenageretro.launcher.art.GameEditWrites
import com.goldenageretro.launcher.art.GameEdits
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.ShelfWrite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * Atomic listed-game snapshot + bounded offset/limit pagination helper for [TransferLibrary].
 *
 * Replaces `listed.clear()` + in-place mutation with an immutable map swap so concurrent edits
 * never observe a half-cleared map and return spurious 404s (GA-IND-008), while bounding retained
 * entries across paginated requests so large libraries cannot cause unbounded memory growth.
 */
internal class TransferLibrarySnapshot(private val maxRetained: Int = MAX_RETAINED) {
    private val snapshot = AtomicReference<Map<String, LibraryGamePreview>>(emptyMap())

    data class PageRequest(val offset: Int, val limit: Int)
    data class PageSlice(val games: List<LibraryGamePreview>, val more: Boolean, val offset: Int)

    fun lookup(id: String): LibraryGamePreview? = snapshot.get()[id]

    fun publish(games: List<LibraryGamePreview>, offset: Int): Map<String, LibraryGamePreview> {
        val next = LinkedHashMap<String, LibraryGamePreview>(games.size)
        for (game in games) next[game.gameId.toString()] = game
        if (offset == 0) {
            val published = bounded(next)
            snapshot.set(published)
            return published
        }
        return snapshot.updateAndGet { prior ->
            val merged = LinkedHashMap<String, LibraryGamePreview>(prior.size + next.size)
            merged.putAll(prior)
            merged.putAll(next)
            bounded(merged)
        }
    }

    private fun bounded(entries: LinkedHashMap<String, LibraryGamePreview>): Map<String, LibraryGamePreview> {
        if (entries.size <= maxRetained) return entries.toMap()
        val drop = entries.size - maxRetained
        val out = LinkedHashMap<String, LibraryGamePreview>(maxRetained)
        var skipped = 0
        for ((k, v) in entries) {
            if (skipped < drop) {
                skipped++
            } else {
                out[k] = v
            }
        }
        return out
    }

    companion object {
        const val MAX_OFFSET = 500_000
        const val MAX_RETAINED = 10_000

        /** Parses optional `offset` / `limit` query parameters; null means invalid (HTTP 400). */
        fun parsePaging(offsetText: String?, limitText: String?, maxLimit: Int = TransferLibrary.MAX): PageRequest? {
            val offset = if (offsetText == null) 0 else offsetText.toIntOrNull()?.takeIf { it in 0..MAX_OFFSET } ?: return null
            val limit = if (limitText == null) maxLimit else limitText.toIntOrNull()?.takeIf { it in 1..maxLimit } ?: return null
            return PageRequest(offset, limit)
        }

        /** Slices an arbitrary paged stream at [request] without materializing skipped entries. */
        suspend fun <Token : Any> slice(request: PageRequest, firstPage: suspend () -> Pair<List<LibraryGamePreview>, Token?>?,
            nextPage: suspend (Token) -> Pair<List<LibraryGamePreview>, Token?>?): PageSlice {
            val out = ArrayList<LibraryGamePreview>(minOf(request.limit, 256))
            var skipped = 0
            var more = false
            var current = firstPage()
            while (current != null) {
                val (pageGames, token) = current
                for (game in pageGames) {
                    if (skipped < request.offset) {
                        skipped++
                    } else if (out.size < request.limit) {
                        out += game
                    } else {
                        more = true
                        break
                    }
                }
                if (more) break
                if (token == null) break
                current = nextPage(token)
            }
            return PageSlice(out, more, request.offset)
        }
    }
}

/**
 * Library management from a computer's browser (IMP-32.11, baseline 1089), inside File Transfer's receiving mode: only a
 * paired session with its CSRF header reaches it, through the receiver's own host, origin and bounds (INV-709). It reads
 * the visible library's titles, systems and favorites and changes only what the Library itself lets a person change on
 * the handheld: a game's own title, its favorite and whether it is hidden, each through the same stores and checks. It
 * never lists, reads or sends a file, a path or a picture, and a game is changed only when this session listed it.
 */
internal class TransferLibrary(context: Context) {
    private val app = context.applicationContext
    /** The games this session was shown, by id, published atomically per page (INV-709, GA-IND-008). */
    private val snapshot = TransferLibrarySnapshot()

    /** The visible library as the Library pages it, with optional offset/limit pagination (at most [MAX] per page). */
    fun list(offsetText: String? = null, limitText: String? = null): Response {
        val pageRequest = TransferLibrarySnapshot.parsePaging(offsetText, limitText, MAX)
            ?: return Response.text(400, "Bad paging")
        // A blocking bridge: File Transfer's server runs each request on its own pool thread, never in a coroutine.
        val slice = try { runBlocking { read(pageRequest) } } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return Response.text(503, "Library unavailable") }
        snapshot.publish(slice.games, pageRequest.offset)
        val edits = GameEdits(app)
        val array = JSONArray()
        for (game in slice.games) {
            val id = game.gameId.toString()
            val own = edits.media(id)?.title
            array.put(JSONObject().put("id", id).put("title", own ?: game.title.orEmpty())
                .put("system", game.platformId?.let(SearchLibrary::systemName).orEmpty())
                .put("favorite", game.favorite == true).put("ownTitle", own != null))
        }
        val response = JSONObject().put("games", array).put("more", slice.more).put("offset", slice.offset)
        if (slice.more) response.put("nextOffset", slice.offset + slice.games.size)
        return Response.json(response)
    }

    private suspend fun read(request: TransferLibrarySnapshot.PageRequest): TransferLibrarySnapshot.PageSlice {
        val catalog = LibraryBrowseCatalog.open(app)
        try {
            return TransferLibrarySnapshot.slice(
                request = request,
                firstPage = {
                    (catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE) as? LibraryBrowseView.Page)
                        ?.let { it.games to it.nextToken }
                },
                nextPage = { token ->
                    (catalog.next(token) as? LibraryBrowseView.Page)
                        ?.let { it.games to it.nextToken }
                },
            )
        } finally {
            catalog.close()
        }
    }

    /**
     * One change from the browser: `{"id": …, "title": "…" | null}` sets or takes away the game's own title,
     * `"favorite": true|false` and `"hidden": true|false` set those. Refused when the game was not listed here, the title
     * is not one a person could type on the handheld, or the store says it changed elsewhere.
     */
    fun edit(body: JSONObject?): Response =
        // A store fault answers this request, never ends the launcher (baseline 1095).
        try { change(body) } catch (_: Exception) { Response.text(500, "Not kept") }

    private fun change(body: JSONObject?): Response {
        val request = body ?: return Response.text(400, "Bad request")
        val id = request.optString("id")
        val game = snapshot.lookup(id) ?: return Response.text(404, "Unknown game")
        if (request.has("title")) {
            val title = if (request.isNull("title")) null else request.optString("title")
            if (title != null && GameEdits.cleanTitle(title) == null) return Response.text(422, "Not a title")
            // In order with the handheld's own edits; the description is read where it is written (baseline 1095).
            // A blocking bridge: File Transfer's server runs each request on its own pool thread, never in a coroutine.
            if (!runBlocking { GameEditWrites.saveTitle(app, id, title).await() }) return Response.text(500, "Not kept")
        }
        val shelf = LibraryShelf.open(app)
        val writes = ArrayList<ShelfWrite>()
        // A blocking bridge: File Transfer's server runs each request on its own pool thread, never in a coroutine.
        if (request.has("favorite")) writes += runBlocking { shelf.favorite(game, request.optBoolean("favorite")) }
        if (request.has("hidden")) writes += runBlocking { shelf.hide(game, request.optBoolean("hidden")) }
        return when {
            writes.any { it == ShelfWrite.ChangedElsewhere } -> Response.text(409, "Changed on the handheld; list again")
            writes.any { it == ShelfWrite.NotSaved } -> Response.text(500, "Not kept")
            else -> Response.json(JSONObject().put("saved", true))
        }
    }

    companion object {
        const val MAX = 2_000
    }
}
