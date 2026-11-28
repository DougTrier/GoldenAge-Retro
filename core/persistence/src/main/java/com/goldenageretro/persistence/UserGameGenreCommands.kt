/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.TreeSet
import java.util.UUID

/**
 * A request to set one game's own genres (baseline 124). [genreIds] null resets the game to inherit; empty is an
 * explicit choice of no genre. [catalogVersion] must be [GenreWords.VERSION]; [expectedGenreRevision] is the
 * choice's current revision, 0 when it has none. [committedAtMillis] is the time the choice is recorded with.
 * The collection is the caller's and is read once, bounded, when the request is frozen.
 */
internal data class UserGenreRequest(val generation: UUID, val epoch: Long, val operationId: UUID, val gameId: UUID,
    val identityLinkRevision: Long, val expectedGenreRevision: Long, val catalogVersion: Int,
    val genreIds: Collection<String>?, val committedAtMillis: Long)

/** A validated request whose genres are a sorted, unmodifiable copy taken before any store admission. */
internal class FrozenUserGenres internal constructor(val generation: UUID, val epoch: Long, val operationId: UUID,
    val gameId: UUID, val identityLinkRevision: Long, val expectedGenreRevision: Long, val catalogVersion: Int,
    val genreIds: List<String>?, val committedAtMillis: Long) {

    /**
     * The canonical request digest: a format version and domain, length-prefixed UTF-8 UUIDs and IDs, typed numbers,
     * a presence marker and the sorted IDs. Null and empty differ; the order the IDs were given in does not.
     */
    fun digest(): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            fun text(value: String) = value.toByteArray(Charsets.UTF_8).let { out.writeInt(it.size); out.write(it) }
            out.writeInt(DIGEST_FORMAT)
            text(DOMAIN)
            listOf(generation, operationId, gameId).forEach { text(it.toString()) }
            out.writeLong(epoch)
            out.writeLong(identityLinkRevision)
            out.writeLong(expectedGenreRevision)
            out.writeInt(catalogVersion)
            out.writeLong(committedAtMillis)
            val ids = genreIds
            out.writeByte(if (ids == null) 0 else 1)
            if (ids != null) {
                out.writeInt(ids.size)
                ids.forEach(::text)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and BYTE) }
    }

    private companion object {
        const val DIGEST_FORMAT = 1
        const val DOMAIN = "metadata.genre.user"
        const val BYTE = 255
    }
}

/** What a set answers. Only [Durable] says the choice committed. */
internal sealed interface UserGenreWrite {
    /** Committed at shared store [revision], which is also the choice's genre revision. */
    data class Durable(val revision: Long) : UserGenreWrite

    /** The choice is at [actualGenreRevision], not the one the request expected. */
    data class Conflict(val actualGenreRevision: Long) : UserGenreWrite

    /** Malformed: a bad field, catalog, unknown or repeated genre, or too many genres. Nothing was admitted. */
    data object InvalidCommand : UserGenreWrite
    data object WrongGeneration : UserGenreWrite
    data object OutcomeExpired : UserGenreWrite
    data object OperationIdReused : UserGenreWrite
    data object IdentityChanged : UserGenreWrite
    data object NotPublished : UserGenreWrite

    /** The shared store revision cannot advance any further. */
    data object RevisionExhausted : UserGenreWrite
}

/** One game's own choice as stored. */
internal sealed interface UserGenreRead {
    /** The game has never had a choice of its own. */
    data object Absent : UserGenreRead

    /** [genreIds] null: reset to inherit, its revision kept; empty: explicitly no genre. Sorted canonical IDs. */
    data class Choice(val genreIds: List<String>?, val catalogVersion: Int, val identityLinkRevision: Long,
        val genreRevision: Long, val committedAtMillis: Long) : UserGenreRead

    /** The game's identity no longer matches the link the choice was made for. */
    data object IdentityChanged : UserGenreRead

    /** The stored choice is malformed: never guessed into an empty or absent one. */
    data object Unreadable : UserGenreRead
}

/** Freezing and validating requests, before they reach the store's writer. */
internal object UserGameGenreCommands {
    /** The version 1 catalog's size: a request may name each genre at most once. */
    val MAX_GENRES: Int get() = GenreWords.IDS.size

    /**
     * [request] validated and frozen, or null when it is malformed. The genres are read once: a reported size over
     * [MAX_GENRES] is refused before reading, and reading stops at the first ID past it, so at most one more is taken
     * whatever the collection claims. An unknown or repeated ID refuses the whole request. Nothing is kept from it.
     */
    fun freeze(request: UserGenreRequest): FrozenUserGenres? {
        val valid = request.epoch > 0 && request.identityLinkRevision > 0 && request.expectedGenreRevision >= 0 &&
            request.catalogVersion == GenreWords.VERSION && request.committedAtMillis > 0
        val ids = request.genreIds
        val frozen = if (!valid) null else if (ids == null) NO_GENRES else genres(ids)
        return frozen?.let {
            FrozenUserGenres(request.generation, request.epoch, request.operationId, request.gameId,
                request.identityLinkRevision, request.expectedGenreRevision, request.catalogVersion,
                if (ids == null) null else it, request.committedAtMillis)
        }
    }

    private val NO_GENRES: List<String> = emptyList()

    /** The sorted, unmodifiable genres of [ids], or null for too many, an unknown or a repeated one. */
    private fun genres(ids: Collection<String>): List<String>? {
        if (ids.size > MAX_GENRES) return null
        val sorted = TreeSet<String>()
        var ok = true
        val iterator = ids.iterator()
        while (ok && iterator.hasNext()) {
            val id = iterator.next()
            ok = sorted.size < MAX_GENRES && id in GenreWords.IDS && sorted.add(id)
        }
        return if (ok) Collections.unmodifiableList(ArrayList(sorted)) else null
    }
}
