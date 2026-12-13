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
import java.util.Base64
import java.util.Collections
import java.util.UUID

/**
 * The exact interpreted Library game scope. It contains neither a heard transcript nor a launch intent. At most one
 * genre authority binds it: the user-only [genres] (query3) or the effective [effectiveGenres] (query4, 438).
 */
class LibraryGameQuery private constructor(val scope: LibraryBrowseScope, val filter: LibraryPlatformFilter?,
    val localeTag: String, val collationVersion: String, val order: Order, private val parsed: SearchQuery?,
    val collection: LibraryCollectionSelector?, val specification: String, val genres: LibraryGenreAuthority?,
    val effectiveGenres: LibraryEffectiveGenreAuthority? = null, val unified: Boolean = false,
    internal val displayedTitles: Map<String, String> = emptyMap(),
    private val sourceSpecification: String = specification) {
    /** Ordering identifies the displayed query even though capture enumerates membership by UUID. */
    enum class Order { Title, Ranking }

    /** The exact bytes, rather than this context's UUID alone, authorize selection/capture comparisons. */
    fun context(id: UUID): LibrarySelectionContext = LibrarySelectionContext(id, specification)

    internal val hasSearch: Boolean get() = parsed != null
    internal val categoryTitleFallback: Boolean get() = effectiveGenres != null && parsed?.genreIds?.isEmpty() == true
    internal fun matchesInterpretation(displayed: SearchQuery): Boolean = parsed == interpreted(displayed)
    private val withoutGenres = parsed?.copy(genreIds = emptySet())

    /** Genre membership was resolved by the Library preview. Recheck all other predicates on the pinned reader. */
    internal fun matchesPreview(id: UUID, title: String?, platform: String?, hidden: Boolean): Boolean =
        withoutGenres != null && SearchMatcher.matchScore(withoutGenres,
            SearchGame(id.toString(), title.orEmpty(), platform.orEmpty(), hidden = hidden,
                alternateTitles = listOfNotNull(displayedTitles[id.toString()])),
            includeHidden = true, key = SearchMatcher.titleKey(title.orEmpty())) > 0

    internal fun matches(id: UUID, title: String?, platform: String?, hidden: Boolean,
        genreIds: Set<String> = emptySet()): Boolean = parsed == null ||
        SearchMatcher.matchScore(parsed, SearchGame(id.toString(), title.orEmpty(), platform.orEmpty(),
            genreIds = if (genres == null && effectiveGenres == null) emptySet() else genreIds,
            // Membership is already filtered by the exact Library scope. Its typed search includes Hidden-view rows.
            hidden = hidden, alternateTitles = listOfNotNull(displayedTitles[id.toString()])),
            includeHidden = true, key = SearchMatcher.titleKey(title.orEmpty())) > 0

    /** A title edit changes search membership, so it must also change the durable selection's identity. */
    fun withDisplayedTitles(titles: Map<String, String>): LibraryGameQuery {
        require(unified)
        val frozen = LibraryDisplayedTitles.freeze(titles)
        val wrapped = unifiedSpecification(sourceSpecification, frozen)
        return LibraryGameQuery(scope, filter, localeTag, collationVersion, order, parsed, collection,
            wrapped, genres, effectiveGenres, unified = true, displayedTitles = frozen,
            sourceSpecification = sourceSpecification)
    }

    /** New membership domain; historical query1–4 bytes and their retained drafts remain untouched. */
    fun forUnified(): LibraryGameQuery {
        if (unified) return this
        val wrapped = unifiedSpecification(specification)
        return LibraryGameQuery(scope, filter, localeTag, collationVersion, order, parsed, collection,
            wrapped, genres, effectiveGenres, unified = true, displayedTitles = displayedTitles,
            sourceSpecification = specification)
    }

    companion object {
        internal fun isUnifiedSpecification(value: String): Boolean =
            value.startsWith("library-game-query5:") || value.startsWith("library-game-query6:")

        /** Historical callers retain query5. Every title-aware snapshot, including empty, has its own query6. */
        private fun unifiedSpecification(source: String, titles: Map<String, String>? = null): String {
            val version = if (titles == null) 5 else 6
            val bytes = ByteArrayOutputStream().also { buffer -> DataOutputStream(buffer).use { output ->
                output.writeInt(version)
                output.writeUTF(source)
                if (titles != null) output.writeUTF(LibraryDisplayedTitles.fingerprint(titles))
            } }.toByteArray()
            return ("library-game-query$version:" + Base64.getEncoder().encodeToString(bytes)).also {
                LibrarySelectionContext(UUID(0, 0), it).encoded()
            }
        }

        /**
         * Freeze the query already interpreted against the complete displayed Library input. Re-parsing words per
         * page would change the strong-title policy. Supplying [genres] binds the new genre-aware route to that
         * exact durable marker. Omitting it preserves historical empty-genre specifications byte for byte.
         */
        fun freeze(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, localeTag: String,
            order: Order, parsed: SearchQuery? = null, collection: LibraryCollectionSelector? = null,
            genres: LibraryGenreAuthority? = null): LibraryGameQuery {
            val titles = LibraryBrowseTitles(localeTag)
            filter?.platformId?.let(::key)
            val frozen = parsed?.let(::interpreted)
            val encoded = ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).use { out ->
                    if (genres != null) {
                        require(frozen != null && frozen.genreIds.isNotEmpty())
                        require(genres.revision >= 0 && UUID.fromString(genres.generation).toString() == genres.generation)
                        out.writeInt(3)
                        out.writeUTF("Library/Game/title-key1/matcher1/user-genres1/scope-filtered-hidden1")
                        out.writeUTF(scope.name)
                        out.writeBoolean(filter != null)
                        out.writeBoolean(filter?.platformId != null)
                        if (filter?.platformId != null) out.writeUTF(filter.platformId)
                        out.writeUTF(titles.locale.toLanguageTag())
                        out.writeUTF(titles.sortVersion)
                        out.writeLong(titles.normalizerVersion)
                        out.writeUTF(order.name)
                        out.writeUTF(frozen.title)
                        out.writeInt(frozen.platformIds.size)
                        frozen.platformIds.forEach(out::writeUTF)
                        out.writeInt(frozen.genreIds.size)
                        frozen.genreIds.forEach(out::writeUTF)
                        out.writeBoolean(collection != null)
                        if (collection != null) {
                            out.writeLong(collection.collectionId.mostSignificantBits)
                            out.writeLong(collection.collectionId.leastSignificantBits)
                        }
                        out.writeUTF(genres.generation)
                        out.writeLong(genres.revision)
                    } else if (collection == null) {
                        out.writeInt(1)
                        out.writeUTF("Library/Game/title-key1/matcher1/empty-game-genres1/scope-filtered-hidden1")
                        out.writeUTF(scope.name)
                        out.writeBoolean(filter != null)
                        out.writeBoolean(filter?.platformId != null)
                        if (filter?.platformId != null) out.writeUTF(filter.platformId)
                        out.writeUTF(titles.locale.toLanguageTag())
                        out.writeUTF(titles.sortVersion)
                        out.writeLong(titles.normalizerVersion)
                        out.writeUTF(order.name)
                        out.writeBoolean(frozen != null)
                        if (frozen != null) {
                            out.writeUTF(frozen.title)
                            out.writeInt(frozen.platformIds.size)
                            frozen.platformIds.forEach(out::writeUTF)
                            out.writeInt(frozen.genreIds.size)
                            frozen.genreIds.forEach(out::writeUTF)
                        }
                    } else {
                        out.writeInt(2)
                        out.writeUTF("Library/Game/title-key1/matcher1/empty-game-genres1/scope-filtered-hidden1/collection1")
                        out.writeUTF(scope.name)
                        out.writeBoolean(filter != null)
                        out.writeBoolean(filter?.platformId != null)
                        if (filter?.platformId != null) out.writeUTF(filter.platformId)
                        out.writeUTF(titles.locale.toLanguageTag())
                        out.writeUTF(titles.sortVersion)
                        out.writeLong(titles.normalizerVersion)
                        out.writeUTF(order.name)
                        out.writeBoolean(frozen != null)
                        if (frozen != null) {
                            out.writeUTF(frozen.title)
                            out.writeInt(frozen.platformIds.size)
                            frozen.platformIds.forEach(out::writeUTF)
                            out.writeInt(frozen.genreIds.size)
                            frozen.genreIds.forEach(out::writeUTF)
                        }
                        out.writeLong(collection.collectionId.mostSignificantBits)
                        out.writeLong(collection.collectionId.leastSignificantBits)
                    }
                }
            }.toByteArray()
            val specification = if (genres != null) {
                "library-game-query3:" + Base64.getEncoder().encodeToString(encoded)
            } else if (collection == null) {
                "library-game-query1:" + Base64.getEncoder().encodeToString(encoded)
            } else {
                "library-game-query2:" + Base64.getEncoder().encodeToString(encoded)
            }
            LibrarySelectionContext(UUID(0, 0), specification).encoded()
            return LibraryGameQuery(scope, filter, titles.locale.toLanguageTag(), titles.sortVersion, order,
                frozen, collection, specification, genres)
        }

        /**
         * Freeze an effective-genre query (query4, baseline 437/438): the same interpreted title/platform/genre query,
         * scope, filter, collection, order, locale and collation as [freeze], bound to every field of the exact
         * effective [authority]. It requires a nonempty interpreted genre query, a canonical generation, nonnegative
         * markers and an authorized source only when enabled. It never stores a transcript and never aliases
         * query1/2/3; the user-only [genres] stays null, so the two authorities cannot be combined.
         */
        fun freezeEffective(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, localeTag: String,
            order: Order, parsed: SearchQuery, collection: LibraryCollectionSelector? = null,
            authority: LibraryEffectiveGenreAuthority): LibraryGameQuery =
            freezeBound(scope, filter, localeTag, order, parsed, collection, authority, categoryTitle = false)

        /** The empty genre list in query4 is exclusive to this title lookup after a verified category miss. */
        internal fun freezeCategoryTitle(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, localeTag: String,
            order: Order, parsed: SearchQuery, collection: LibraryCollectionSelector?,
            authority: LibraryEffectiveGenreAuthority): LibraryGameQuery =
            freezeBound(scope, filter, localeTag, order, parsed, collection, authority, categoryTitle = true)

        private fun freezeBound(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, localeTag: String,
            order: Order, parsed: SearchQuery, collection: LibraryCollectionSelector?,
            authority: LibraryEffectiveGenreAuthority, categoryTitle: Boolean): LibraryGameQuery {
            val titles = LibraryBrowseTitles(localeTag)
            filter?.platformId?.let(::key)
            val frozen = interpreted(parsed)
            if (categoryTitle) {
                require(parsed.intent == SearchIntent.Find && parsed.heard == frozen.title)
                require(frozen.genreIds.isEmpty() && frozen.platformIds.isEmpty())
                require(' ' !in frozen.title && frozen.title in GenreWords.WORDS)
            } else require(frozen.genreIds.isNotEmpty())
            require(UUID.fromString(authority.generation).toString() == authority.generation)
            require(authority.userRevision >= 0 && authority.sourceRevision >= 0 && authority.sourceEpoch >= 0 &&
                authority.providerRevision >= 0 && (!authority.authorized || authority.enabled))
            val encoded = ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).use { out ->
                    out.writeInt(4)
                    out.writeUTF("Library/Game/title-key1/matcher1/effective-genres1/scope-filtered-hidden1")
                    out.writeUTF(scope.name)
                    out.writeBoolean(filter != null)
                    out.writeBoolean(filter?.platformId != null)
                    if (filter?.platformId != null) out.writeUTF(filter.platformId)
                    out.writeUTF(titles.locale.toLanguageTag())
                    out.writeUTF(titles.sortVersion)
                    out.writeLong(titles.normalizerVersion)
                    out.writeUTF(order.name)
                    out.writeUTF(frozen.title)
                    out.writeInt(frozen.platformIds.size)
                    frozen.platformIds.forEach(out::writeUTF)
                    out.writeInt(frozen.genreIds.size)
                    frozen.genreIds.forEach(out::writeUTF)
                    out.writeBoolean(collection != null)
                    if (collection != null) {
                        out.writeLong(collection.collectionId.mostSignificantBits)
                        out.writeLong(collection.collectionId.leastSignificantBits)
                    }
                    out.writeUTF(authority.generation)
                    out.writeLong(authority.userRevision)
                    out.writeLong(authority.sourceRevision)
                    out.writeLong(authority.sourceEpoch)
                    out.writeLong(authority.providerRevision)
                    out.writeBoolean(authority.enabled)
                    out.writeBoolean(authority.authorized)
                }
            }.toByteArray()
            val specification = "library-game-query4:" + Base64.getEncoder().encodeToString(encoded)
            LibrarySelectionContext(UUID(0, 0), specification).encoded()
            return LibraryGameQuery(scope, filter, titles.locale.toLanguageTag(), titles.sortVersion, order,
                frozen, collection, specification, null, authority)
        }

        /** One platform/genre key: 1–256 characters and UTF-8 bytes, no control characters. */
        private fun key(value: String): String {
            require(value.length in 1..256 && value.none { it.isISOControl() } &&
                value.toByteArray(Charsets.UTF_8).size <= 256)
            return value
        }

        /** The interpreted query as bounded, sorted, unmodifiable copies; the heard transcript is never kept. */
        private fun interpreted(query: SearchQuery): SearchQuery {
            require(query.title.length <= 1024 && query.title.toByteArray(Charsets.UTF_8).size <= 2048)
            require(SearchInterpreter.normalise(query.title) == query.title)
            fun keys(values: Set<String>): Set<String> {
                require(values.size <= 64)
                val found = sortedSetOf<String>()
                val iterator = values.iterator()
                var visited = 0
                while (iterator.hasNext()) {
                    require(visited++ < 64)
                    require(found.add(key(iterator.next())))
                }
                require(found.size == values.size)
                return Collections.unmodifiableSet(found)
            }
            return SearchQuery(SearchIntent.Find, query.title, keys(query.platformIds), keys(query.genreIds), "")
        }
    }
}
