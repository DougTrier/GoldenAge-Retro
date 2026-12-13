/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Resources
import com.goldenageretro.hardware.NavigationHit
import com.goldenageretro.hardware.NavigationKind
import com.goldenageretro.hardware.NavigationQueryAdmission
import com.goldenageretro.hardware.NavigationRefusal
import com.goldenageretro.hardware.NavigationResult
import com.goldenageretro.hardware.NavigationRoute
import com.goldenageretro.hardware.NavigationSearch
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What a search looks through (baseline 248): everything, or only games, pages, settings or help. Games is the
 * existing game search alone; the three local scopes never search games, the library catalog or storage.
 */
internal enum class LocalSearchScope(val label: Int) {
    ALL(R.string.nav_scope_all), GAMES(R.string.nav_scope_games), PAGES(R.string.nav_scope_pages),
    SETTINGS(R.string.nav_scope_settings), HELP(R.string.nav_scope_help), PLATFORMS(R.string.nav_scope_platforms);

    /** True when games are searched in this scope. */
    val games: Boolean get() = this == ALL || this == GAMES

    /** True when bounded platform metadata is searched; independent of loading per-game input. */
    val platforms: Boolean get() = this == ALL || this == PLATFORMS

    /** True when the scope may read game-library data. */
    val library: Boolean get() = games || platforms

    /** True when pages, settings and help are looked up in this scope. */
    val local: Boolean get() = this != GAMES && this != PLATFORMS
}

/** Why words were not looked up; never any of the words. */
internal enum class LocalRefusal { TOO_LONG, TOO_MANY_WORDS, INVALID }

/** A typed core refusal, shown without any rejected words (baseline253). */
private fun localRefusal(reason: NavigationRefusal): LocalRefusal = when (reason) {
    NavigationRefusal.QUERY_TOO_MANY_WORDS -> LocalRefusal.TOO_MANY_WORDS
    NavigationRefusal.QUERY_TOO_LONG, NavigationRefusal.NORMALIZED_TOO_LONG, NavigationRefusal.TEXT_TOO_LONG ->
        LocalRefusal.TOO_LONG
    else -> LocalRefusal.INVALID
}

/** What admitting words for a local lookup gave: the words unchanged, nothing to look up, or why not. */
internal sealed interface LocalAdmission {
    data class Admitted(val text: String, val direct: Boolean) : LocalAdmission
    data object Blank : LocalAdmission
    data class Refused(val reason: LocalRefusal) : LocalAdmission
}

/**
 * App presentation of the shared scalar-query boundary (baseline253). The core admission and scalar matcher use
 * the same raw, normalized scalar and word limits. Accepted words keep their original text/provenance here;
 * refused words are never echoed. Legacy matcher callers retain their earlier UTF-16 contract.
 */
internal object LocalQueryAdmission {
    const val MAX_SCALARS = NavigationQueryAdmission.MAX_SCALARS
    const val MAX_WORDS = NavigationQueryAdmission.MAX_WORDS

    fun admit(raw: String): LocalAdmission = when (val admitted = NavigationQueryAdmission.admit(raw)) {
        NavigationQueryAdmission.Blank -> LocalAdmission.Blank
        is NavigationQueryAdmission.Refused -> LocalAdmission.Refused(localRefusal(admitted.reason))
        is NavigationQueryAdmission.Admitted -> LocalAdmission.Admitted(raw, NavigationSearch.isDirectRequest(admitted))
    }
}

/**
 * One place local navigation can open (baseline 248): a page or a Goldenage Settings tile of 128's closed set, or one
 * shipped Manual topic by its stable id. A place names where to go only; it carries no value, intent or action.
 */
internal sealed interface LocalPlace {
    /** A stable key, unique across all places, for lists. */
    val key: String

    data class Page(val destination: LocalNavigationDestination) : LocalPlace {
        override val key: String get() = destination.key
    }

    data class Setting(val destination: LocalNavigationDestination) : LocalPlace {
        override val key: String get() = destination.key
    }

    /** A shipped Manual topic: its stable id and its shipped title. */
    data class Help(val topicId: String, val title: String) : LocalPlace {
        override val key: String get() = topicId
    }
}

/** One row a lookup shows: the place and its shipped label. */
internal data class LocalRow(val place: LocalPlace, val label: String)

/** What a local lookup found for one occurrence; every case is data, nothing here acts. */
internal sealed interface LocalLookup {
    /** Ranked hits by group, at most [LocalLookups.MAX_ROWS] rows in all; [helpUnavailable]: help could not be searched. */
    data class Hits(val pages: List<LocalRow>, val settings: List<LocalRow>, val help: List<LocalRow>,
        val helpUnavailable: Boolean) : LocalLookup {
        val empty: Boolean get() = pages.isEmpty() && settings.isEmpty() && help.isEmpty() && !helpUnavailable
    }

    /** An explicit "go to" named exactly one exposed page or setting. */
    data class GoTo(val row: LocalRow) : LocalLookup

    /** An explicit "go to" named more than one: all of them, none chosen. */
    data class Ambiguous(val rows: List<LocalRow>) : LocalLookup

    /** An explicit "go to" named nothing exposed. */
    data object Missing : LocalLookup

    /** The words were refused before or by the matcher. */
    data class Refused(val reason: LocalRefusal) : LocalLookup

    /** The shipped pages and settings could not be made into a catalog: nothing can be looked up. */
    data object Unavailable : LocalLookup
}

/** Why the local projection could not be built. */
internal sealed interface LocalProjectionBuild {
    data class Ready(val projection: LocalProjection) : LocalProjectionBuild
    data object Unavailable : LocalProjectionBuild
}

/**
 * The immutable local search projection (baseline 248): 128's shipped page and setting catalog for one actual
 * availability, and the bundled Manual's literal and reviewed-phrase search over its shipped topics. Bundled text and
 * resources only: no setting value, package list, path, account or diagnostic. Each build has its own [generation]
 * and is its own object, so a request begun on an earlier build is never answered from this one.
 */
internal class LocalProjection private constructor(
    val generation: Long,
    val places: LocalNavigationCatalog,
    private val manualSnapshot: ManualSearch.Snapshot,
    private val labels: Map<String, String>,
) {
    private val help = lazy {
        (ManualSynonymTopics.fromLiteral(manualSnapshot.catalog()) as? ManualSynonymCatalog.Ready)?.search
    }
    internal val helpInitialized: Boolean get() = help.isInitialized()

    /** Index only this projection's immutable text. Concurrent Help requests wait on workers, never in the UI. */
    suspend fun searchHelp(text: String): ManualSearchResult? = withContext(Dispatchers.Default) {
        help.value?.search(text)
    }

    /** The shipped title of topic [id], or null when it is not a current shipped topic. */
    fun topicTitle(id: String): String? = manualSnapshot.topics.firstOrNull { it.id == id }?.title

    /** The shipped label of [destination], as this build read it. */
    fun label(destination: LocalNavigationDestination): String? = labels[destination.key]

    companion object {
        private val generations = AtomicLong(0)

        fun build(resources: Resources, availability: LocalNavigationAvailability): LocalProjectionBuild {
            val places = (LocalNavigationCatalog.build(resources, availability) as? LocalNavigationBuild.Ready)
                ?.snapshot ?: return LocalProjectionBuild.Unavailable
            // The same shipped labels 128's catalog froze; a missing one already refused the build above.
            val labels = LocalNavigationDestination.entries.associate { it.key to resources.getString(it.label) }
            val snapshot = ManualSearchTopics.snapshot(resources)
            return LocalProjectionBuild.Ready(LocalProjection(generations.incrementAndGet(), places,
                snapshot, Collections.unmodifiableMap(labels)))
        }
    }
}

/**
 * Turns 126's navigation result into what a screen shows (baseline 248): only routes 128's catalog resolves exactly
 * become rows; help comes from the Manual's own search; groups outside [scope] are left out. An explicit go-to stands
 * whatever the local scope, since the user named the place. At most [MAX_ROWS] rows.
 */
internal object LocalLookups {
    const val MAX_ROWS = 48

    suspend fun interpret(projection: LocalProjection, result: NavigationResult, text: String, scope: LocalSearchScope):
        LocalLookup = when (result) {
        is NavigationResult.Search -> hits(projection, result.hits, text, scope)
        is NavigationResult.GoTo -> row(projection, result.route)?.let { LocalLookup.GoTo(it) } ?: LocalLookup.Missing
        is NavigationResult.Ambiguous -> LocalLookup.Ambiguous(result.hits.mapNotNull { row(projection, it.route) })
        NavigationResult.Missing -> LocalLookup.Missing
        is NavigationResult.Unavailable -> LocalLookup.Refused(localRefusal(result.reason))
    }

    private suspend fun hits(
        projection: LocalProjection, found: List<NavigationHit>, text: String, scope: LocalSearchScope,
    ): LocalLookup.Hits {
        val rows = found.mapNotNull { row(projection, it.route) }
        val pagesWanted = scope == LocalSearchScope.ALL || scope == LocalSearchScope.PAGES
        val settingsWanted = scope == LocalSearchScope.ALL || scope == LocalSearchScope.SETTINGS
        val helpWanted = scope == LocalSearchScope.ALL || scope == LocalSearchScope.HELP
        val pages = if (pagesWanted) rows.filter { it.place is LocalPlace.Page } else emptyList()
        val settings = if (settingsWanted) rows.filter { it.place is LocalPlace.Setting } else emptyList()
        val answer = if (helpWanted) projection.searchHelp(text) else null
        val help = (answer as? ManualSearchResult.Matches)?.topics.orEmpty()
            .map { LocalRow(LocalPlace.Help(it.id, it.title), it.title) }
        val shownPages = pages.take(MAX_ROWS)
        val shownSettings = settings.take(MAX_ROWS - shownPages.size)
        val shownHelp = help.take(MAX_ROWS - shownPages.size - shownSettings.size)
        return LocalLookup.Hits(shownPages, shownSettings, shownHelp, helpUnavailable = helpWanted && answer == null)
    }

    /** The row for [route] when 128's catalog resolves it exactly to an exposed destination; otherwise null. */
    private fun row(projection: LocalProjection, route: NavigationRoute): LocalRow? {
        val destination = projection.places.resolve(route) ?: return null
        val label = projection.label(destination) ?: return null
        val place = if (route.kind == NavigationKind.PAGE) LocalPlace.Page(destination) else LocalPlace.Setting(destination)
        return LocalRow(place, label)
    }
}
