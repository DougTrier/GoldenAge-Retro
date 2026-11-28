/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.io.IOException
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Groups may overlap: a canonical game can belong to a retro platform and several providers. */
data class UnifiedLibraryGroup(val selection: UnifiedLibrarySelection, val games: Long, val unavailable: Long)

/** Why the Library's groups could not be read. */
enum class UnifiedLibraryGroupsRefusal {
    NO_VIEW, LOCALE_CHANGED, INVALID_VIEW, STORE_CHANGED, UNAVAILABLE, CANCELLED, CHANGED,
}

/** The Library's groups with their game counts, or why they could not be read. */
sealed interface UnifiedLibraryGroupsView {
    class Ready internal constructor(val summary: UnifiedLibrarySummary, groups: List<UnifiedLibraryGroup>) :
        UnifiedLibraryGroupsView {
        val groups: List<UnifiedLibraryGroup> = Collections.unmodifiableList(ArrayList(groups))
    }
    data class Refused(val reason: UnifiedLibraryGroupsRefusal) : UnifiedLibraryGroupsView
}

/**
 * Bounded sidebar metadata read under the same authority as cards. The returned stamp must match a card page's
 * complete pin before a consumer combines them; matching titles or totals alone never proves the same view.
 * Reads perform no publication, provider discovery or mutation and retain distinct empty/refused outcomes.
 */
object UnifiedLibraryGroups {
    suspend fun read(context: Context, localeTag: String = Locale.getDefault().toLanguageTag(),
        scope: UnifiedLibraryScope = UnifiedLibraryScope.LIBRARY_VISIBLE,
        selection: UnifiedLibrarySelection = UnifiedLibrarySelection.All,
        collection: LibraryCollectionSelector? = null): UnifiedLibraryGroupsView =
        forStore(DurableStore.open(context.applicationContext, "goldenage-retro.db"), localeTag,
            scope, selection, collection)

    internal suspend fun forStore(store: DurableStore, localeTag: String, scope: UnifiedLibraryScope,
        selection: UnifiedLibrarySelection, collection: LibraryCollectionSelector?,
        beforeRead: suspend () -> Unit = {}): UnifiedLibraryGroupsView {
        fun refused(reason: UnifiedLibraryGroupsRefusal) = UnifiedLibraryGroupsView.Refused(reason)
        try {
            val generation = store.snapshot().generation
            val titles = LibraryBrowseTitles(localeTag)
            val caller = currentCoroutineContext()
            fun live() { caller.ensureActive() }
            live(); beforeRead(); live()
            return store.assetTransaction { meta ->
                live(); LibraryProjectionQueries.owner(this, generation)
                val changes = LibraryProjectionQueries.totalChanges(this)
                val pin = UnifiedLibraryViewAuthority.read(this, meta, titles, collection)
                    ?: return@assetTransaction refused(UnifiedLibraryGroupsRefusal.NO_VIEW)
                val groups = UnifiedLibraryBrowseGroupsReader.read(this, pin,
                    UnifiedLibraryPresentation.scope(scope), UnifiedLibraryPresentation.selector(selection),
                    collection, ::live)
                check(groups.groups.size <= 512) { "Unified Library groups exceeded bounded scope" }
                live(); LibraryProjectionQueries.owner(this, generation)
                UnifiedLibraryViewAuthority.verify(this, meta, titles, pin)
                check(LibraryProjectionQueries.totalChanges(this) == changes) { "Unified Library read mutated state" }
                live()
                UnifiedLibraryGroupsView.Ready(UnifiedLibrarySummary(UnifiedLibraryStamp(pin), selection, scope,
                    UnifiedLibraryPresentation.totals(groups.totals)), groups.groups.map {
                    UnifiedLibraryGroup(UnifiedLibraryPresentation.selection(it.selector), it.games, it.unavailable)
                })
            }
        } catch (_: UnifiedLibraryViewAuthority.StoreChanged) {
            return refused(UnifiedLibraryGroupsRefusal.STORE_CHANGED)
        } catch (_: UnifiedLibraryViewAuthority.LocaleChanged) {
            return refused(UnifiedLibraryGroupsRefusal.LOCALE_CHANGED)
        } catch (_: UnifiedLibraryViewAuthority.Changed) {
            return refused(UnifiedLibraryGroupsRefusal.CHANGED)
        } catch (failure: LibraryProjectionRejected) {
            return refused(if (failure.result == LibraryProjectionResult.StoreChanged)
                UnifiedLibraryGroupsRefusal.STORE_CHANGED else UnifiedLibraryGroupsRefusal.INVALID_VIEW)
        } catch (_: LibraryCollectionScopeQueries.Changed) {
            return refused(UnifiedLibraryGroupsRefusal.CHANGED)
        } catch (_: LibraryCollectionScopeQueries.Unavailable) {
            return refused(UnifiedLibraryGroupsRefusal.UNAVAILABLE)
        } catch (_: LibraryCollectionScopeQueries.Invalid) {
            return refused(UnifiedLibraryGroupsRefusal.INVALID_VIEW)
        } catch (_: ObservedOutcomeInvalid) {
            return refused(UnifiedLibraryGroupsRefusal.INVALID_VIEW)
        } catch (_: LibraryBrowseTitles.InvalidLocale) {
            return refused(UnifiedLibraryGroupsRefusal.LOCALE_CHANGED)
        } catch (_: CancellationException) {
            return refused(UnifiedLibraryGroupsRefusal.CANCELLED)
        } catch (_: android.database.SQLException) {
            return refused(UnifiedLibraryGroupsRefusal.UNAVAILABLE)
        } catch (_: IOException) {
            return refused(UnifiedLibraryGroupsRefusal.UNAVAILABLE)
        } catch (_: IllegalStateException) {
            return refused(UnifiedLibraryGroupsRefusal.INVALID_VIEW)
        }
    }
}
