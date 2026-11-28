/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleInitial
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.text.Collator
import java.util.Collections
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * An immutable title-order projection of one admitted game-match set.
 * Preserves all original identities and metadata.
 */
internal class LibraryOrderedMatches(
    games: List<LibraryGamePreview>,
    initials: Set<String>,
    groups: Map<String, Int>
) {
    val games: List<LibraryGamePreview> = Collections.unmodifiableList(ArrayList(games))
    val initials: Set<String> = Collections.unmodifiableSet(HashSet(initials))
    private val groups: Map<String, Int> = Collections.unmodifiableMap(HashMap(groups))
    /** Returns the index of the first game in the given group, or null if unknown/empty. */
    fun first(key: String): Int? = groups[key]
}

/** The letter key a cleaned title is found under: A to Z by the Library's one rule (INV-421), # for anything else. */
internal fun jumpKey(cleanTitle: String): String = LibraryTitleInitial.latin(cleanTitle)?.toString() ?: "#"

/** The letter keys that start at least one of [titles]: each non-empty cleaned title's [jumpKey] (INV-421). */
internal fun jumpKeys(titles: List<String?>): Set<String> =
    titles.mapNotNull { GameTitles.clean(it ?: "").takeIf(String::isNotEmpty)?.let(::jumpKey) }.toSet()

/** Pure/cooperative ordering projection. */
internal object LibraryMatchOrder {

    /**
     * Projects [games] into a sorted alphabetical order.
     * The caller retains relevance order and ownership of the original query/locale fencing.
     */
    suspend fun title(games: List<LibraryGamePreview>, localeTag: String): LibraryOrderedMatches {
        coroutineContext.ensureActive()

        // Validate unique stable game IDs, bounding allocations by the admitted input.
        val seenIds = mutableSetOf<UUID>()
        for ((index, game) in games.withIndex()) {
            if (index % 100 == 0) coroutineContext.ensureActive()
            require(seenIds.add(game.gameId)) { "Duplicate game ID found: ${game.gameId}" }
        }

        val locale = Locale.forLanguageTag(localeTag)

        class PreparedKey(
            val game: LibraryGamePreview,
            val cleanTitle: String,
            val initial: String,
            val exactTitle: String
        )

        val prepared = ArrayList<PreparedKey>(games.size)
        val initialsSet = mutableSetOf<String>()

        for ((index, game) in games.withIndex()) {
            if (index % 100 == 0) coroutineContext.ensureActive()

            val rawTitle = game.title ?: ""
            val clean = GameTitles.clean(rawTitle)

            // The browse's own A-Z rule, whatever the phone's language or the name's Unicode form (INV-421).
            val initial = jumpKey(clean)

            initialsSet.add(initial)
            prepared.add(PreparedKey(game, clean, initial, rawTitle))
        }

        coroutineContext.ensureActive()
        val job = coroutineContext[Job]
        var comparisons = 0

        // No retained mutable Collator across suspension points or calls.
        val collator = Collator.getInstance(locale)

        // Compare keys separately: # then A-Z, cleaned title, exact title, UUID.
        prepared.sortWith(Comparator { a, b ->
            // Cooperative cancellation during comparison
            if (++comparisons % 100 == 0) {
                job?.ensureActive()
            }

            val groupCmp = if (a.initial == b.initial) {
                0
            } else if (a.initial == "#") {
                -1
            } else if (b.initial == "#") {
                1
            } else {
                a.initial.compareTo(b.initial)
            }
            if (groupCmp != 0) return@Comparator groupCmp

            val cleanCmp = collator.compare(a.cleanTitle, b.cleanTitle)
            if (cleanCmp != 0) return@Comparator cleanCmp

            val exactCmp = a.exactTitle.compareTo(b.exactTitle)
            if (exactCmp != 0) return@Comparator exactCmp

            a.game.gameId.compareTo(b.game.gameId)
        })

        coroutineContext.ensureActive()

        val orderedGames = ArrayList<LibraryGamePreview>(prepared.size)
        val groups = mutableMapOf<String, Int>()

        for ((index, prep) in prepared.withIndex()) {
            if (index % 100 == 0) coroutineContext.ensureActive()
            orderedGames.add(prep.game)
            if (!groups.containsKey(prep.initial)) {
                groups[prep.initial] = index
            }
        }

        coroutineContext.ensureActive()
        return LibraryOrderedMatches(orderedGames, initialsSet, groups)
    }
}
