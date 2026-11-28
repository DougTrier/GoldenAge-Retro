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

/**
 * Which canonical genres one game has, and on whose authority (GENRE-CONTRACT.md; baseline 120; INV-47/89/90/166/332).
 * Genres come only from the user's explicit choice or from an enabled, current source whose labels a separately
 * reviewed mapping has already turned into [GenreWords.IDS]. The user's choice wins, a deliberately empty one included.
 * Without it, the first source in the explicit authorization order that has a current observation is chosen; arrival
 * order, clocks and provider confidence never decide. Nothing is ever guessed from a title, file name or system.
 *
 * Pure policy: no clock, network, file, Android or storage access, and no raw provider label is mapped here. A result
 * is not durable and not the app's effective state; storing it, and deleting a signed-out source's data, are separate.
 * Any malformed or ambiguous input makes the whole answer [Resolution.Unavailable] rather than picking a winner.
 */
object GenreProvenance {
    /** The most source observations, and the most source authorizations, one resolution accepts. */
    const val MAX_SOURCES: Int = 8
    private const val MAX_SOURCE_ID = 64
    private val SOURCE_ID = Regex("[a-z0-9][a-z0-9-]{0,63}")

    /** One observation of a game's canonical genres, made against catalog [catalogVersion] ([GenreWords.VERSION]). */
    sealed interface Observation {
        val gameId: String
        val catalogVersion: Int
        val genreIds: Collection<String>
        val revision: Long
        val atMillis: Long
    }

    /** The user's own choice: an empty [genreIds] means "no genre", never "not chosen". Not chosen is null. */
    data class UserGenres(override val gameId: String, override val catalogVersion: Int,
        override val genreIds: Collection<String>, override val revision: Long, override val atMillis: Long) :
        Observation

    /** A source's already-mapped canonical genres, observed under that source's authorization [epoch]. */
    data class SourceGenres(val sourceId: String, val epoch: Long, override val gameId: String,
        override val catalogVersion: Int, override val genreIds: Collection<String>, override val revision: Long,
        override val atMillis: Long) : Observation

    /** One enabled source at its current authorization [epoch]; the list's order is the user's source preference. */
    data class SourceAuthorization(val sourceId: String, val epoch: Long)

    /** Whose observation a resolved set came from, exactly as it was given. */
    sealed interface Provenance {
        val revision: Long
        val atMillis: Long

        /** The user's own choice, at its revision and time. */
        data class User(override val revision: Long, override val atMillis: Long) : Provenance

        /** A source's observation, under the authorization [epoch] it was current for. */
        data class Source(val sourceId: String, val epoch: Long, override val revision: Long,
            override val atMillis: Long) : Provenance
    }

    /** Why no answer can be given; never the offending text itself. */
    enum class Reason {
        InvalidGame, WrongGame, CatalogMismatch, UnknownGenre, DuplicateGenre, InvalidRevision, InvalidTime,
        InvalidEpoch, InvalidSource, DuplicateSource, DuplicateAuthorization, TooManySources, TooManyAuthorizations,
        TooManyGenres
    }

    /** The answer for one game. */
    sealed interface Resolution {
        /** No user choice and no enabled, current source observation: genres are unknown, not empty. */
        data object None : Resolution

        /** [genreIds] is an unmodifiable snapshot iterating in canonical (sorted) order; it may be empty. */
        data class Resolved(val gameId: String, val genreIds: Set<String>, val provenance: Provenance) : Resolution

        /** Malformed, ambiguous or unbounded input: no answer at all. */
        data class Unavailable(val reason: Reason) : Resolution
    }

    private class Rejected(val reason: Reason) : Exception(null, null, false, false)

    /** The genres of [gameId] from [user], [sources] and [authorizations]; no argument is changed or retained. */
    fun resolve(gameId: String, user: UserGenres?, sources: Collection<SourceGenres>,
        authorizations: List<SourceAuthorization>): Resolution = try {
        decide(gameId, user, sources, authorizations)
    } catch (rejected: Rejected) {
        Resolution.Unavailable(rejected.reason)
    }

    /** Every input is checked before any is chosen, so a user choice never hides malformed source data. */
    private fun decide(gameId: String, user: UserGenres?, sources: Collection<SourceGenres>,
        authorizations: List<SourceAuthorization>): Resolution {
        if (!LibraryProjectionQueries.canonicalUuid(gameId)) reject(Reason.InvalidGame)
        val observed = capped(sources, MAX_SOURCES, Reason.TooManySources)
        val allowed = capped(authorizations, MAX_SOURCES, Reason.TooManyAuthorizations)
        val chosen = user?.let { genres(gameId, it) }
        val bySource = HashMap<String, Pair<SourceGenres, Set<String>>>()
        for (source in observed) {
            source(source.sourceId, source.epoch)
            val previous = bySource.put(source.sourceId, source to genres(gameId, source))
            if (previous != null) reject(Reason.DuplicateSource)
        }
        val seen = HashSet<String>()
        for (authorization in allowed) {
            source(authorization.sourceId, authorization.epoch)
            if (!seen.add(authorization.sourceId)) reject(Reason.DuplicateAuthorization)
        }
        return if (user != null && chosen != null) {
            Resolution.Resolved(gameId, chosen, Provenance.User(user.revision, user.atMillis))
        } else {
            allowed.firstNotNullOfOrNull { authorization ->
                val current = bySource[authorization.sourceId]?.takeIf { it.first.epoch == authorization.epoch }
                current?.let { (source, ids) ->
                    Resolution.Resolved(gameId, ids,
                        Provenance.Source(source.sourceId, source.epoch, source.revision, source.atMillis))
                }
            } ?: Resolution.None
        }
    }

    /**
     * A copy of at most [cap] of [items], refused with [reason] when it reports or offers more. The reported size is
     * not trusted: the cap is checked before each append, so at most cap + 1 items are ever visited and cap kept.
     */
    private fun <T> capped(items: Collection<T>, cap: Int, reason: Reason): List<T> {
        if (items.size > cap) reject(reason)
        val copy = ArrayList<T>(items.size.coerceIn(0, cap))
        for (item in items) {
            if (copy.size == cap) reject(reason)
            copy += item
        }
        return copy
    }

    private fun source(sourceId: String, epoch: Long) {
        if (sourceId.length > MAX_SOURCE_ID || !SOURCE_ID.matches(sourceId)) reject(Reason.InvalidSource)
        if (epoch < 1) reject(Reason.InvalidEpoch)
    }

    /** [observation]'s checks for [requested], giving its genres as an unmodifiable canonical snapshot. */
    private fun genres(requested: String, observation: Observation): Set<String> {
        if (!LibraryProjectionQueries.canonicalUuid(observation.gameId)) reject(Reason.InvalidGame)
        if (observation.gameId != requested) reject(Reason.WrongGame)
        if (observation.catalogVersion != GenreWords.VERSION) reject(Reason.CatalogMismatch)
        if (observation.revision < 1) reject(Reason.InvalidRevision)
        if (observation.atMillis < 0) reject(Reason.InvalidTime)
        val canonical = TreeSet<String>()
        for (id in capped(observation.genreIds, GenreWords.IDS.size, Reason.TooManyGenres)) {
            if (id !in GenreWords.IDS) reject(Reason.UnknownGenre)
            if (!canonical.add(id)) reject(Reason.DuplicateGenre)
        }
        return Collections.unmodifiableSortedSet(canonical)
    }

    private fun reject(reason: Reason): Nothing = throw Rejected(reason)
}
