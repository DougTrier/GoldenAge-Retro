/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Collections
import java.util.TreeSet
import java.util.UUID

/** One listed game and the identity link revision its browse card shows. */
internal data class UserGenreLookup(val gameId: UUID, val identityLinkRevision: Long,
    val genreHint: VerifiedGenreHint? = null)

internal data class VerifiedGenreHint(val platform: String? = null, val title: String? = null,
    val resolveSource: Boolean = false)

internal fun LibraryGamePreview.effectiveGenreLookup(includeOffline: Boolean = true): UserGenreLookup =
    UserGenreLookup(gameId, identityLinkRevision,
        if (includeOffline && hasCurrentLocalSource && !unavailable) VerifiedGenreHint(platformId, title) else null)

/** How many member rows one batch visited and kept: observation only, for bounded-read evidence. */
internal data class UserGenreMemberCounts(val visited: Int, val retained: Int)

/** The store generation and shared revision a whole search read is fenced to. */
internal data class UserGenreStamp(val generation: String, val revision: Long)

/** One page's user genres, or why there are none to give. */
internal sealed interface UserGenreBatch {
    /** Each requested game's canonical genres (empty when it has no usable choice), as unmodifiable snapshots. */
    data class Ready(val genres: Map<UUID, Set<String>>) : UserGenreBatch

    /** The store's generation or revision is no longer the stamp's: the read must start again. */
    data object Changed : UserGenreBatch

    /** A requested game's stored choice is malformed: never read as empty, reset or absent. */
    data object Malformed : UserGenreBatch

    /** The request itself is unusable: too many games, a repeated game or a link below one. Nothing was read. */
    data object Invalid : UserGenreBatch
}

/**
 * The user's own genres for search (baseline 125; INV-90/117–119/164/166/332), one browse page at a time: at most
 * [MAX_GAMES] games in one read-only transaction that first checks the stamp, then runs two parameterized,
 * key-bounded data SELECTs, the choices with their current identities and their members. Provider identities also
 * receive bounded addressed retained-ownership verification; local batches retain their original query work. A choice
 * gives genres only when it is present, well formed as baseline 124 stores it, and made for the link the game has
 * now and the page shows; absent, reset, explicitly empty and other-link choices give none, as stored. Read only.
 */
internal object UserGenreSearch {
    /** The most games one batch reads: one browse page. */
    const val MAX_GAMES = LibraryBrowseReader.PAGE_SIZE

    /** The most member rows one batch reads: every game's whole catalog and one more. */
    private val MAX_MEMBER_ROWS: Long get() = MAX_GAMES * (UserGameGenreCommands.MAX_GENRES + 1L)

    /** The production default: no query observation. */
    val NO_RECORDER: (String, List<Any>) -> Unit = { _, _ -> }

    /** Baseline 124's raw-type and domain checks, done in SQL before any value is interpreted. */
    private const val TYPED = "typeof(g.present)='integer' AND g.present IN (0,1) AND " +
        "typeof(g.catalogVersion)='integer' AND typeof(g.identityLinkRevision)='integer' AND " +
        "g.identityLinkRevision>0 AND typeof(g.genreRevision)='integer' AND g.genreRevision>0 AND " +
        "typeof(g.committedAtMillis)='integer' AND g.committedAtMillis>0"

    /** Column positions of the choice query after gameId, present and catalogVersion. */
    private const val LINK_COLUMN = 3
    private const val REVISION_COLUMN = 4
    private const val TIME_COLUMN = 5
    private const val TYPED_COLUMN = 6
    private const val CURRENT_LINK_COLUMN = 7
    private const val PROVIDER_KIND_COLUMN = 8

    /** Column position of the member query's raw TEXT check, after gameId and genreId. */
    private const val TEXT_COLUMN = 2

    private data class Choice(val stored: StoredUserGenres, val currentLink: Long?)

    /** The stamp a search read is fenced to, taken before its first page. */
    suspend fun stamp(store: DurableStore): UserGenreStamp =
        store.assetTransaction { meta -> UserGenreStamp(meta.generation, meta.revision) }

    /**
     * The genres of [lookups], frozen first and refused before any SQL when unusable, read only if the store is still
     * at [stamp]. [record] sees each SQL text and its bound values just before it runs; [observeMembers] sees, once,
     * how many member rows were visited and kept. Both observe only and default to nothing.
     */
    suspend fun batch(store: DurableStore, stamp: UserGenreStamp, lookups: Collection<UserGenreLookup>,
        observeMembers: (UserGenreMemberCounts) -> Unit = {},
        record: (String, List<Any>) -> Unit = NO_RECORDER): UserGenreBatch {
        val frozen = freeze(lookups) ?: return UserGenreBatch.Invalid
        return store.assetTransaction { meta ->
            when {
                meta.generation != stamp.generation || meta.revision != stamp.revision -> UserGenreBatch.Changed
                frozen.isEmpty() -> UserGenreBatch.Ready(emptyMap())
                else -> read(this, frozen, record, observeMembers)
            }
        }
    }

    /** Capture already owns a fixed reader; keep its connection and the same bounded/type/link checks. */
    suspend fun batch(db: androidx.room.PooledConnection, lookups: Collection<UserGenreLookup>): UserGenreBatch {
        val frozen = freeze(lookups) ?: return UserGenreBatch.Invalid
        return if (frozen.isEmpty()) UserGenreBatch.Ready(emptyMap())
            else read(db, frozen, NO_RECORDER) { }
    }

    /**
     * At most [MAX_GAMES] distinct lookups with positive links, copied in order. The reported size is not trusted: at
     * most one lookup past the limit is visited, and a repeated game or a bad link refuses the whole request.
     */
    private fun freeze(lookups: Collection<UserGenreLookup>): List<UserGenreLookup>? {
        if (lookups.size > MAX_GAMES) return null
        val kept = ArrayList<UserGenreLookup>(lookups.size.coerceIn(0, MAX_GAMES))
        val seen = HashSet<UUID>()
        var ok = true
        val iterator = lookups.iterator()
        while (ok && iterator.hasNext()) {
            val lookup = iterator.next()
            ok = kept.size < MAX_GAMES && lookup.identityLinkRevision > 0 && seen.add(lookup.gameId)
            if (ok) kept += lookup
        }
        return if (ok) Collections.unmodifiableList(kept) else null
    }

    private suspend fun read(db: androidx.room.PooledConnection, lookups: List<UserGenreLookup>,
        record: (String, List<Any>) -> Unit, observeMembers: (UserGenreMemberCounts) -> Unit): UserGenreBatch {
        val ids = lookups.map { it.gameId.toString() }
        val choices = choices(db, ids, record)
        val read = members(db, ids, record, observeMembers)
        val members = read.byGame
        val wellFormed = read.wellFormed && members.keys.all { it in choices } &&
            choices.all { (id, choice) -> UserGameGenreStored.wellFormed(choice.stored, members[id].orEmpty()) }
        return if (!wellFormed) UserGenreBatch.Malformed
        else UserGenreBatch.Ready(Collections.unmodifiableMap(lookups.associate { lookup ->
            val choice = choices[lookup.gameId.toString()]
            val usable = choice != null && choice.stored.present &&
                choice.stored.link == lookup.identityLinkRevision && choice.currentLink == lookup.identityLinkRevision
            lookup.gameId to Collections.unmodifiableSortedSet(
                TreeSet(if (usable) members[lookup.gameId.toString()].orEmpty() else emptyList()))
        }))
    }

    /** Each requested game's stored choice and its current canonical identity link, one row per game at most. */
    private suspend fun choices(db: androidx.room.PooledConnection, ids: List<String>,
        record: (String, List<Any>) -> Unit): Map<String, Choice> {
        val sql = "SELECT g.gameId,g.present,g.catalogVersion,g.identityLinkRevision,g.genreRevision," +
            "g.committedAtMillis,$TYPED,i.linkRevision,i.kind FROM user_game_genre g LEFT JOIN game_identity i " +
            "ON i.gameId=g.gameId AND i.kind IN ('local_library','provider_library') " +
            "AND i.canonicalGameId IS NULL AND i.tombstoned=0 " +
            "WHERE g.gameId IN (${ids.joinToString(",") { "?" }}) LIMIT ?"
        val args: List<Any> = ids + (MAX_GAMES + 1L)
        record(sql, args)
        val providers = HashSet<String>()
        val found = db.usePrepared(sql) { s ->
            s.bindUserGenreValues(*args.toTypedArray())
            buildMap {
                while (s.step()) {
                    val game = s.getText(0)
                    if (!s.isNull(PROVIDER_KIND_COLUMN) && s.getText(PROVIDER_KIND_COLUMN) == "provider_library") {
                        check(GameProviderCommands.canonicalUuid(game)) { "Provider genre identity corrupt" }
                        providers += game
                    }
                    put(game, Choice(StoredUserGenres(s.getLong(1) == 1L, s.getLong(2),
                        s.getLong(LINK_COLUMN), s.getLong(REVISION_COLUMN), s.getLong(TIME_COLUMN),
                        s.getLong(TYPED_COLUMN) == 1L),
                        if (s.isNull(CURRENT_LINK_COLUMN)) null else s.getLong(CURRENT_LINK_COLUMN)))
                }
            }
        }
        // Local-only batches retain their original two data queries. Provider ownership has additional bounded
        // addressed checks after closing the choice statement; malformed protected birth/binding never grants genres.
        if (providers.isEmpty()) return found
        check(providers.size <= MAX_GAMES) { "Provider genre validation exceeds batch bound" }
        return found.toMutableMap().also { verified ->
            for (game in providers) {
                val link = GameProviderStored.canonicalLink(db, UUID.fromString(game))
                val before = checkNotNull(found[game])
                if (link != null) check(link == before.currentLink) { "Provider genre link changed in pinned read" }
                verified[game] = before.copy(currentLink = link)
            }
        }
    }

    /** Member rows as read: [wellFormed] false when reading stopped at a non-text ID or a game's excess row. */
    private class MemberRows(val byGame: Map<String, List<String>>, val wellFormed: Boolean)

    /**
     * The members of the requested games in key order, at most [MAX_MEMBER_ROWS] rows in all (C1). Each ID's raw
     * type is checked before it is read, and a game's row past the catalog's size ends the read before it is kept:
     * at most [UserGameGenreCommands.MAX_GENRES] are kept per game, whatever the store holds.
     */
    private suspend fun members(db: androidx.room.PooledConnection, ids: List<String>,
        record: (String, List<Any>) -> Unit, observe: (UserGenreMemberCounts) -> Unit): MemberRows {
        val sql = "SELECT m.gameId,m.genreId,typeof(m.genreId)='text' FROM user_game_genre_member m " +
            "WHERE m.gameId IN (${ids.joinToString(",") { "?" }}) ORDER BY m.gameId,m.genreId LIMIT ?"
        val args: List<Any> = ids + MAX_MEMBER_ROWS
        record(sql, args)
        return db.usePrepared(sql) { s ->
            s.bindUserGenreValues(*args.toTypedArray())
            val rows = HashMap<String, MutableList<String>>()
            var visited = 0
            var retained = 0
            var ok = true
            while (ok && s.step()) {
                visited++
                val game = rows.getOrPut(s.getText(0)) { ArrayList() }
                ok = s.getLong(TEXT_COLUMN) == 1L && game.size < UserGameGenreCommands.MAX_GENRES
                if (ok) {
                    game += s.getText(1)
                    retained++
                }
            }
            observe(UserGenreMemberCounts(visited, retained))
            MemberRows(rows, ok)
        }
    }
}
