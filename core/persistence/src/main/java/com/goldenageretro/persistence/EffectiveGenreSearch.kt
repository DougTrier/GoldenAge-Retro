/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One page's effective genres, or why there are none to give (436). */
internal sealed interface EffectiveGenreBatch {
    /**
     * Each requested game's resolution as an unmodifiable map in request order: [GenreProvenance.Resolution.Resolved]
     * (possibly a deliberate empty set) or [GenreProvenance.Resolution.None] (unknown). Never Unavailable.
     */
    data class Ready(val resolutions: Map<UUID, GenreProvenance.Resolution>) : EffectiveGenreBatch

    /** The shared stamp or the effective authority is no longer the stamp's: the read must start again. */
    data object Changed : EffectiveGenreBatch

    /** A requested game's user or source data, or the source namespace/authority, is malformed. Never empty. */
    data object Malformed : EffectiveGenreBatch

    /** The request itself is unusable: too many games, a repeated game or a link below one. Nothing was read. */
    data object Invalid : EffectiveGenreBatch
}

/**
 * Effective canonical genres for search (baseline 436; INV-47/89/90/117–119/152/159/166/332), one browse page at a
 * time. At most [MAX_GAMES] distinct positive-link requests are admitted, bounded before any SQL. All user and source
 * rows and both authorities are read in one transaction with addressed, bounded reads through the existing typed
 * validators ([UserGameGenreStored], [SourceGenreRows]); the winner is decided only by [GenreProvenance.resolve].
 *
 * A requested game's raw user and source data are validated even when the user's choice or a disabled preference would
 * conceal them. Only a current, published canonical identity at the requested link can resolve; a stale link or an
 * unpublished game is [GenreProvenance.Resolution.None]. A present user choice at that link wins, explicit empty
 * included; absence or reset inherits the enabled, authorized source observation for that link and source epoch.
 * Read only: no source-namespace initialization, title guessing, network, vault or whole-library enumeration.
 */
internal object EffectiveGenreSearch {
    /** The most games one batch reads: one browse page. */
    const val MAX_GAMES = LibraryBrowseReader.PAGE_SIZE

    /** The stamp a search read is fenced to: the full shared stamp and the effective authority, read together. */
    suspend fun stamp(store: DurableStore): EffectiveGenreStamp? = LibraryEffectiveGenreAuthorities.stamp(store)

    /**
     * The effective genres of [lookups], frozen first and refused before any SQL when unusable, read only while the
     * store is still at [stamp]'s shared revision and effective authority. [entered] observes, once, that the data
     * transaction began; it is a test observation only.
     */
    suspend fun batch(store: DurableStore, stamp: EffectiveGenreStamp, lookups: Collection<UserGenreLookup>,
        offline: Map<UUID, GenreProvenance.SourceGenres> = emptyMap(),
        entered: () -> Unit = {}): EffectiveGenreBatch {
        val frozen = freeze(lookups) ?: return EffectiveGenreBatch.Invalid
        return store.assetTransaction { meta ->
            entered()
            if (meta.generation != stamp.user.generation || meta.revision != stamp.user.revision) EffectiveGenreBatch.Changed
            else current(this, meta, stamp.authority, frozen, offline)
        }
    }

    /**
     * Same-connection entry for an existing transaction, such as a future fixed capture reader: the same bounds,
     * validation and policy, checked against [expected]. It never initializes the source namespace or writes.
     */
    suspend fun batch(db: PooledConnection, meta: StoreMeta, expected: LibraryEffectiveGenreAuthority,
        lookups: Collection<UserGenreLookup>): EffectiveGenreBatch {
        val frozen = freeze(lookups) ?: return EffectiveGenreBatch.Invalid
        return current(db, meta, expected, frozen, emptyMap())
    }

    /**
     * Used only from the strict browse transaction after it has admitted every card under this connection and pin.
     * The card's canonical link and membership have already been proved by the same [UnifiedLibraryGameAdmission].
     * Genre rows and the full effective stamp are still checked here; the proof never leaves this transaction.
     */
    suspend fun admittedBrowseBatch(db: PooledConnection, meta: StoreMeta, stamp: EffectiveGenreStamp,
        cards: List<UnifiedLibraryBrowseCard>, live: () -> Unit): EffectiveGenreBatch {
        if (meta.generation != stamp.user.generation || meta.revision != stamp.user.revision)
            return EffectiveGenreBatch.Changed
        val lookups = freeze(cards.map {
            UserGenreLookup(UUID.fromString(it.entry.gameId), it.entry.identityLinkRevision)
        }) ?: return EffectiveGenreBatch.Invalid
        return current(db, meta, stamp.authority, lookups, emptyMap(), browseLiveness = live)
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

    private suspend fun current(db: PooledConnection, meta: StoreMeta, expected: LibraryEffectiveGenreAuthority,
        frozen: List<UserGenreLookup>, offline: Map<UUID, GenreProvenance.SourceGenres>,
        browseLiveness: (() -> Unit)? = null): EffectiveGenreBatch =
        when (LibraryEffectiveGenreAuthorities.read(db, meta)) {
            null -> EffectiveGenreBatch.Malformed
            expected -> read(db, meta, frozen, offline, browseLiveness)
            else -> EffectiveGenreBatch.Changed
        }

    private suspend fun read(db: PooledConnection, meta: StoreMeta, frozen: List<UserGenreLookup>,
        offline: Map<UUID, GenreProvenance.SourceGenres>, browseLiveness: (() -> Unit)?): EffectiveGenreBatch {
        if (frozen.isEmpty()) return EffectiveGenreBatch.Ready(emptyMap())
        val state = try { SourceGenreRows.observedState(db, meta) } catch (_: SourceGenreCorrupt) {
            return EffectiveGenreBatch.Malformed
        }
        val authorizations = buildList {
            if (offline.isNotEmpty()) add(GenreProvenance.SourceAuthorization(VerifiedGenrePack.SOURCE_ID, VerifiedGenrePack.RELEASE))
            if (state.authorized) add(GenreProvenance.SourceAuthorization(ScreenScraperGenreAdmission.SOURCE_ID, state.sourceEpoch))
        }
        val ids = frozen.map { it.gameId.toString() }
        val storedById = UserGameGenreStored.currentBatch(db, ids)
        val membersById = if (storedById.isEmpty()) emptyMap()
        else UserGameGenreStored.membersBatch(db, storedById.keys.toList())
        val sourceRowsById = try {
            SourceGenreRows.currentBatch(db, ids, state.sourceRevision)
        } catch (_: SourceGenreCorrupt) {
            return EffectiveGenreBatch.Malformed
        }
        val observedById = try {
            SourceGenreRows.observationsBatch(db, sourceRowsById.values)
        } catch (_: SourceGenreCorrupt) {
            return EffectiveGenreBatch.Malformed
        }
        val resolved = LinkedHashMap<UUID, GenreProvenance.Resolution>(frozen.size)
        // Baseline449: one non-querying admission context per read call, owned by this transaction and dropped with it.
        val admission = if (browseLiveness == null) UnifiedLibraryGameAdmission.Batch(db, meta) else null
        for (lookup in frozen) {
            if (browseLiveness == null) currentCoroutineContext().ensureActive() else browseLiveness()
            val id = lookup.gameId.toString()
            val stored = storedById[id]
            val members = if (stored == null) emptyList() else membersById[id].orEmpty()
            if (stored != null && !UserGameGenreStored.wellFormed(stored, members)) {
                return EffectiveGenreBatch.Malformed
            }
            val row = sourceRowsById[id]
            val observed = observedById[id]
            val link = lookup.identityLinkRevision
            val one = if (admission != null && (UnifiedLibraryGameAdmission.canonicalLink(db, lookup.gameId) != link ||
                    !admission.published(lookup.gameId))
            ) {
                GenreProvenance.Resolution.None
            } else {
                val user = stored?.takeIf { it.present && it.link == link }?.let {
                    GenreProvenance.UserGenres(id, GenreWords.VERSION, members, it.revision, it.committedAtMillis)
                }
                val sources = buildList {
                    offline[lookup.gameId]?.let { add(it) }
                    if (row != null && observed != null && row.identityLinkRevision == link &&
                        row.sourceEpoch == state.sourceEpoch
                    ) {
                        add(observed)
                    }
                }
                GenreProvenance.resolve(id, user, sources, authorizations)
            }
            if (one is GenreProvenance.Resolution.Unavailable) return EffectiveGenreBatch.Malformed
            resolved[lookup.gameId] = one
        }
        return EffectiveGenreBatch.Ready(Collections.unmodifiableMap(resolved))
    }
}
