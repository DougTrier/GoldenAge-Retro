/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

internal enum class RestoreIssue {
    FirstUse, InvalidCheckpoint, UnsupportedCheckpoint, ArticleMissing, ArticleUpdated, AnchorMissing,
    LinkMissing, ScopeUnavailable, SectionUnavailable, ControlUnavailable, PlatformUnavailable,
    RatingSourceUnavailable, QueryUnavailable, SelectionMissing, HistoryFallback, PaneUnavailable,
    SourceChanged, InvalidEvidence, LookupFailed, TimedOut,
}
internal enum class LocalRecoveryPage { ManualContents, SettingsOverview, BrowseRecovery }
internal sealed interface RestoredDestination {
    data class Pane(val location: NavigationLocation, val unresolvedHistory: List<NavigationLocation>) : RestoredDestination
    data class Workspace(val activePane: NavigationPane) : RestoredDestination
    data class Recovery(val page: LocalRecoveryPage, val query: String) : RestoredDestination
}
internal data class NavigationRestoration(val requestId: UUID, val stored: NavigationRead,
    val destination: RestoredDestination, val issues: Set<RestoreIssue>)
internal data class RestorationObservation(val requestId: UUID? = null, val pending: Boolean = false,
    val lastResolved: NavigationRestoration? = null, val retired: Boolean = false,
    internal val checkpoint: NavigationRead? = null)
internal sealed interface RestorationOutcome {
    data class Published(val value: NavigationRestoration) : RestorationOutcome
    data object Superseded : RestorationOutcome
}

/** One per registered logical pane/workspace. Publication is fenced independently of other panes. */
internal data class RestorationRequest(val id: UUID, val checkpoint: NavigationRead)
internal class NavigationRestoreCursor(val slot: NavigationSlot, private val bound: Boolean = false) {
    private val observation = MutableStateFlow(RestorationObservation())
    val current: StateFlow<RestorationObservation> = observation.asStateFlow()
    // Source capture, invalidation and publication use this one atomic state. No owner/scheduler lock.
    internal fun bind(checkpoint: NavigationRead): Boolean {
        check(bound)
        val frozen = freezeNavigationRead(checkpoint)
        while (true) {
            val before = observation.value
            if (before.retired) return false
            val old = before.checkpoint
            val changed = old == null || old.status.generation != frozen.status.generation ||
                old.revision != frozen.revision || old.decoded != frozen.decoded
            val after = if (changed) RestorationObservation(checkpoint = frozen)
                else before.copy(checkpoint = frozen)
            if (observation.compareAndSet(before, after)) return true
        }
    }
    internal fun begin(checkpoint: NavigationRead? = null): RestorationRequest? {
        require(bound == (checkpoint == null))
        val id = UUID.randomUUID()
        while (true) {
            val before = observation.value
            if (before.retired) return null
            val source = if (bound) before.checkpoint ?: return null else requireNotNull(checkpoint)
            if (observation.compareAndSet(before, before.copy(requestId = id, pending = true)))
                return RestorationRequest(id, source)
        }
    }
    /** A confirmed newer write makes the old source obsolete even if the following reread fails. */
    internal fun committed(revision: Long) {
        while (true) {
            val before = observation.value
            val source = before.checkpoint ?: return
            if (before.retired || revision <= source.status.revision) return
            if (observation.compareAndSet(before, RestorationObservation())) return
        }
    }
    /** Navigation/entry changes make earlier output obsolete; cancellation does not. */
    fun invalidate() { clear(retire = false) }
    internal fun retire() { clear(retire = true) }
    private fun clear(retire: Boolean) {
        while (true) {
            val before = observation.value
            if (before.retired) return
            if (observation.compareAndSet(before, before.copy(requestId = null, pending = false,
                    lastResolved = null, retired = retire))) return
        }
    }
    internal fun isCurrent(id: UUID): Boolean = observation.value.let { !it.retired && it.pending && it.requestId == id }
    internal fun cancel(id: UUID) {
        while (true) {
            val before = observation.value
            if (before.retired || before.requestId != id || !before.pending) return
            if (observation.compareAndSet(before, before.copy(pending = false))) return
        }
    }
    internal fun publish(value: NavigationRestoration): RestorationOutcome {
        while (true) {
            val before = observation.value
            if (before.retired || !before.pending || before.requestId != value.requestId) return RestorationOutcome.Superseded
            if (observation.compareAndSet(before, before.copy(pending = false, lastResolved = value)))
                return RestorationOutcome.Published(value)
        }
    }
}

private fun freezeNavigationRead(read: NavigationRead): NavigationRead = read.copy(decoded = when (val value = read.decoded) {
    is NavigationDecoded.State -> try { NavigationCodec.decode(NavigationCodec.encode(value.value).bytes()) }
        catch (_: IllegalArgumentException) { NavigationDecoded.Invalid }
    else -> value
})

internal data class AvailabilityEvidence<T>(val stamp: UUID, val value: T)
internal sealed interface ManualAvailability {
    data object Missing : ManualAvailability
    data class Present(val contentRevision: Int, val anchorPresent: Boolean, val linkPresent: Boolean) : ManualAvailability
}
internal data class SettingsAvailability(val scopePresent: Boolean, val sectionPresent: Boolean,
    val controlPresent: Boolean, val anchorPresent: Boolean)
internal data class NavigationQuery(val tab: BrowseTab, val platformId: UUID?, val query: String,
    val sort: BrowseSort, val availability: LibraryAvailability, val minimumRatingTenths: Int?,
    val ratingSourceId: UUID?, val alphabet: AlphabetPosition?) {
    companion object {
        fun from(location: BrowseLocation) = NavigationQuery(location.tab, location.platformId, location.query,
            location.sort, location.availability, location.minimumRatingTenths, location.ratingSourceId, location.alphabet)
    }
}
internal enum class BrowseUnavailable { Platform, RatingSource, Query }
internal sealed interface BrowseAvailability {
    data class Unavailable(val reason: BrowseUnavailable) : BrowseAvailability
    data class Ready(val query: NavigationQuery, val selectedPresent: Boolean, val anchorPresent: Boolean,
        val nearestSelection: UUID? = null, val nearestAnchor: UUID? = null) : BrowseAvailability
}

/** Snapshot-bound local lookups only; implementations must be bounded and cooperate with cancellation. */
internal interface NavigationAvailability {
    val stamp: UUID
    fun isCurrent(): Boolean
    suspend fun manual(location: ManualLocation): AvailabilityEvidence<ManualAvailability>
    suspend fun settings(location: SettingsLocation): AvailabilityEvidence<SettingsAvailability>
    suspend fun browse(location: BrowseLocation): AvailabilityEvidence<BrowseAvailability>
}

/** Data-only resolver: no persistence writer, intent dispatcher, controller input or live session dependency. */
internal object NavigationResolver {
    private class Superseded : Exception()
    private class Unavailable(val issue: RestoreIssue) : Exception()

    suspend fun restore(cursor: NavigationRestoreCursor, checkpoint: NavigationRead, availability: NavigationAvailability,
        usablePanes: Set<NavigationPane> = NavigationPane.entries.toSet(), preferredPane: NavigationPane = NavigationPane.Manual): RestorationOutcome =
        resolve(cursor, checkpoint, availability, usablePanes, preferredPane)

    internal suspend fun restoreBound(cursor: NavigationRestoreCursor, availability: NavigationAvailability,
        usablePanes: Set<NavigationPane>, preferredPane: NavigationPane): RestorationOutcome =
        resolve(cursor, null, availability, usablePanes, preferredPane)

    private suspend fun resolve(cursor: NavigationRestoreCursor, checkpoint: NavigationRead?, availability: NavigationAvailability,
        usablePanes: Set<NavigationPane> = NavigationPane.entries.toSet(), preferredPane: NavigationPane = NavigationPane.Manual): RestorationOutcome {
        coroutineContext.ensureActive()
        val panes = usablePanes.toSet(); require(panes.isNotEmpty() && preferredPane in panes)
        val started = cursor.begin(checkpoint) ?: return RestorationOutcome.Superseded
        val request = started.id
        try {
            return withContext(Dispatchers.IO) {
                val frozen = freezeNavigationRead(started.checkpoint)
                val original = (frozen.decoded as? NavigationDecoded.State)?.value
                val issues = linkedSetOf<RestoreIssue>()
                fun fallback(issue: RestoreIssue): RestoredDestination {
                    issues += issue
                    return recovery(cursor.slot.kind, original, preferredPane)
                }
                val destination = try {
                    withTimeoutOrNull(2_000) {
                        val resolver = Attempt(cursor, request, availability, issues)
                        resolver.checkCurrent()
                        when {
                            !valid(frozen, cursor.slot.kind) -> fallback(RestoreIssue.InvalidCheckpoint)
                            frozen.decoded == null -> fallback(RestoreIssue.FirstUse)
                            frozen.decoded == NavigationDecoded.Invalid -> fallback(RestoreIssue.InvalidCheckpoint)
                            frozen.decoded is NavigationDecoded.UnsupportedVersion -> fallback(RestoreIssue.UnsupportedCheckpoint)
                            original is WorkspaceNavigation -> {
                                val active = if (original.activePane in panes) original.activePane else {
                                    issues += RestoreIssue.PaneUnavailable; preferredPane
                                }
                                RestoredDestination.Workspace(active)
                            }
                            original is PaneNavigation -> {
                                if (original.current.pane !in panes) fallback(RestoreIssue.PaneUnavailable)
                                else resolver.pane(original)
                            }
                            else -> fallback(RestoreIssue.InvalidCheckpoint)
                        }.also { resolver.checkCurrent() }
                    } ?: fallback(RestoreIssue.TimedOut)
                } catch (error: CancellationException) { throw error }
                catch (_: Superseded) { return@withContext RestorationOutcome.Superseded }
                catch (error: Unavailable) { fallback(error.issue) }
                catch (_: Exception) { fallback(RestoreIssue.LookupFailed) }
                cursor.publish(NavigationRestoration(request, frozen, destination, issues.toSet()))
            }
        } catch (error: CancellationException) { cursor.cancel(request); throw error }
    }

    private fun valid(read: NavigationRead, kind: CheckpointKind): Boolean =
        read.status.epoch > 0 && read.status.revision >= 0 &&
            ((read.revision == null && read.decoded == null) || (read.revision != null && read.revision in 1..read.status.revision && read.decoded != null)) &&
            ((read.decoded as? NavigationDecoded.State)?.value?.kind?.let { it == kind } ?: true)

    private fun query(location: NavigationLocation): String = when (location) {
        is ManualLocation -> location.query
        is SettingsLocation -> location.query
        is BrowseLocation -> location.query
    }
    private fun recovery(kind: CheckpointKind, state: NavigationState?, preferred: NavigationPane = NavigationPane.Manual): RestoredDestination =
        if (kind == CheckpointKind.Workspace) RestoredDestination.Workspace(preferred)
        else RestoredDestination.Recovery(when (kind) {
            CheckpointKind.Manual -> LocalRecoveryPage.ManualContents
            CheckpointKind.Settings -> LocalRecoveryPage.SettingsOverview
            else -> LocalRecoveryPage.BrowseRecovery
        }, (state as? PaneNavigation)?.current?.let(::query) ?: "")

    private class Attempt(val cursor: NavigationRestoreCursor, val request: UUID, val availability: NavigationAvailability,
        val issues: MutableSet<RestoreIssue>) {
        private var stamp: UUID? = null
        suspend fun checkCurrent() {
            coroutineContext.ensureActive()
            if (!cursor.isCurrent(request)) throw Superseded()
            if (stamp != null && (!availability.isCurrent() || availability.stamp != stamp)) throw Unavailable(RestoreIssue.SourceChanged)
        }
        private suspend fun <T> evidence(read: suspend () -> AvailabilityEvidence<T>): T {
            if (stamp == null) stamp = availability.stamp
            checkCurrent(); val reply = read(); checkCurrent()
            if (reply.stamp != stamp) throw Unavailable(RestoreIssue.SourceChanged)
            return reply.value
        }
        suspend fun pane(state: PaneNavigation): RestoredDestination = when (val location = state.current) {
            is ManualLocation -> manual(state, location)
            is SettingsLocation -> settings(state, location)
            is BrowseLocation -> browse(state, location)
        }
        private suspend fun manual(state: PaneNavigation, original: ManualLocation): RestoredDestination {
            for (index in state.history.size downTo 0) {
                val location = (if (index == state.history.size) original else state.history[index] as ManualLocation).copy(query = original.query)
                when (val facts = evidence { availability.manual(location) }) {
                    ManualAvailability.Missing -> issues += RestoreIssue.ArticleMissing
                    is ManualAvailability.Present -> {
                        if (facts.contentRevision <= 0) throw Unavailable(RestoreIssue.InvalidEvidence)
                        if (facts.contentRevision != location.contentRevision) issues += RestoreIssue.ArticleUpdated
                        if (index != state.history.size) issues += RestoreIssue.HistoryFallback
                        val anchor = location.anchor?.takeIf { facts.anchorPresent }.also {
                            if (it == null && location.anchor != null) issues += RestoreIssue.AnchorMissing
                        }
                        val link = location.focusedLink?.takeIf { facts.linkPresent }.also {
                            if (it == null && location.focusedLink != null) issues += RestoreIssue.LinkMissing
                        }
                        val effective = location.copy(contentRevision = facts.contentRevision, anchor = anchor, focusedLink = link,
                            focus = if (location.focus == ManualFocus.Link && link == null) ManualFocus.Article else location.focus)
                        return RestoredDestination.Pane(effective, state.history.take(index))
                    }
                }
            }
            return recovery(CheckpointKind.Manual, state)
        }
        private suspend fun settings(state: PaneNavigation, original: SettingsLocation): RestoredDestination {
            for (index in state.history.size downTo 0) {
                val location = (if (index == state.history.size) original else state.history[index] as SettingsLocation).copy(query = original.query)
                if (location.scope != original.scope) continue // Never guess a different/global scope.
                val facts = evidence { availability.settings(location) }
                if (!facts.scopePresent) { issues += RestoreIssue.ScopeUnavailable; return recovery(CheckpointKind.Settings, state) }
                if (!facts.sectionPresent) { issues += RestoreIssue.SectionUnavailable; continue }
                if (index != state.history.size) issues += RestoreIssue.HistoryFallback
                val field = location.field?.takeIf { facts.controlPresent }.also {
                    if (it == null && location.field != null) issues += RestoreIssue.ControlUnavailable
                }
                val anchor = location.anchor?.takeIf { facts.anchorPresent }.also {
                    if (it == null && location.anchor != null) issues += RestoreIssue.AnchorMissing
                }
                return RestoredDestination.Pane(location.copy(field = field, anchor = anchor,
                    focus = if (location.focus == SettingsFocus.Control && field == null) SettingsFocus.Sections else location.focus), state.history.take(index))
            }
            return recovery(CheckpointKind.Settings, state)
        }
        private suspend fun browse(state: PaneNavigation, location: BrowseLocation): RestoredDestination {
            return when (val facts = evidence { availability.browse(location) }) {
                is BrowseAvailability.Unavailable -> {
                    issues += when (facts.reason) {
                        BrowseUnavailable.Platform -> RestoreIssue.PlatformUnavailable
                        BrowseUnavailable.RatingSource -> RestoreIssue.RatingSourceUnavailable
                        BrowseUnavailable.Query -> RestoreIssue.QueryUnavailable
                    }
                    recovery(CheckpointKind.Browse, state)
                }
                is BrowseAvailability.Ready -> {
                    if (facts.query != NavigationQuery.from(location) ||
                        (facts.nearestSelection != null && (location.selectedGameId == null || facts.selectedPresent || facts.nearestSelection == location.selectedGameId)) ||
                        (facts.nearestAnchor != null && (location.anchor == null || facts.anchorPresent || facts.nearestAnchor == location.anchor.gameId)))
                        throw Unavailable(RestoreIssue.InvalidEvidence)
                    val selection = if (facts.selectedPresent) location.selectedGameId else facts.nearestSelection
                    val anchor = if (facts.anchorPresent) location.anchor else facts.nearestAnchor?.let { GameAnchor(it, 0) }
                    if (!facts.selectedPresent && location.selectedGameId != null) issues += RestoreIssue.SelectionMissing
                    if (!facts.anchorPresent && location.anchor != null) issues += RestoreIssue.AnchorMissing
                    val focus = if (!facts.selectedPresent && location.focus in setOf(BrowseFocus.SelectedCover, BrowseFocus.SelectedDetails, BrowseFocus.SelectedFavorite))
                        BrowseFocus.Results else location.focus
                    RestoredDestination.Pane(location.copy(selectedGameId = selection, anchor = anchor, focus = focus), state.history)
                }
            }
        }
    }
}
