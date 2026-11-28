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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.goldenageretro.hardware.NavigationQueryAdmission
import com.goldenageretro.hardware.NavigationRefusal
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryPlatformGroup
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.SearchLibrary
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The exact live words, scope and data source; the turn prevents same-text/scope ABA from reviving a row. */
internal data class PlatformQueryKey(val text: String, val scope: LocalSearchScope, val source: Any,
    val locale: String, val turn: Int)
internal class PlatformOccurrence(val key: PlatformQueryKey)
internal data class PlatformMatch(val group: LibraryPlatformGroup, val label: String)

/** One result occurrence, never a navigation or launch permission. */
internal sealed interface PlatformAnswer {
    val occurrence: PlatformOccurrence
    data class Ready(override val occurrence: PlatformOccurrence, val proof: LibraryPlatformRead.Ready,
        val matches: List<PlatformMatch>) : PlatformAnswer
    data class Refused(override val occurrence: PlatformOccurrence, val message: Int) : PlatformAnswer
}

/** An admitted, single read-only opening; only its owner can finish it after the backend suspension. */
internal class PlatformOpening(val answer: PlatformAnswer.Ready, val row: PlatformMatch) {
    var job: Job? = null
}

/** UI-owned occurrence/open-operation fence. No game selection, provider action or durable write lives here. */
internal class PlatformSearchOwner {
    var turn by mutableIntStateOf(0)
        private set
    var opening by mutableStateOf<PlatformOpening?>(null)
        private set
    var rejected by mutableStateOf<PlatformOccurrence?>(null)
        private set
    var refusalMessage by mutableIntStateOf(R.string.platform_search_stale)
        private set
    private var occurrence: PlatformOccurrence? = null
    private var visible = true

    /**
     * The occurrence for [key] now (254 R1). Replacing it, or leaving the shown platform state (stopped, a scope
     * without platforms, blank words), cancels and clears any opening and refusal of the old one at once, so no
     * backend check begun for it can finish later.
     */
    fun bind(key: PlatformQueryKey, shown: Boolean): PlatformOccurrence? {
        visible = shown
        if (!shown || !key.scope.platforms || key.text.isBlank()) {
            if (occurrence != null) { occurrence = null; dropOpening() }
            return null
        }
        return occurrence?.takeIf { it.key == key } ?: PlatformOccurrence(key).also {
            occurrence = it; dropOpening()
        }
    }

    fun retire() { dropOpening(); occurrence = null; turn++ }
    fun stop() { visible = false; retire() }

    /** Ends [operation] without a refusal (a modal, capture or other owner took over); the results stay. */
    fun abandon(operation: PlatformOpening) {
        if (opening === operation) { operation.job?.cancel(); opening = null }
    }

    /** Ends whatever opening is pending, without a refusal; for a modal, selection or capture starting now. */
    fun abandonOpening() { opening?.let(::abandon) }

    private fun dropOpening() {
        opening?.job?.cancel()
        if (opening != null) opening = null
        if (rejected != null) rejected = null
    }
    fun current(answer: PlatformAnswer): Boolean = visible && occurrence === answer.occurrence
    fun current(at: PlatformOccurrence): Boolean = visible && occurrence === at

    fun begin(answer: PlatformAnswer.Ready, row: PlatformMatch, live: PlatformQueryKey): PlatformOpening? {
        if (!current(answer) || answer.occurrence.key != live || opening != null || rejected === answer.occurrence ||
            answer.matches.none { it === row }) return null
        return PlatformOpening(answer, row).also { opening = it }
    }

    fun current(operation: PlatformOpening, live: PlatformQueryKey): Boolean =
        opening === operation && current(operation.answer) && operation.answer.occurrence.key == live

    fun attach(operation: PlatformOpening, job: Job) {
        if (opening === operation && current(operation.answer)) operation.job = job else job.cancel()
    }

    fun refused(operation: PlatformOpening, message: Int = R.string.platform_search_stale) {
        if (opening === operation && current(operation.answer)) {
            opening = null; rejected = operation.answer.occurrence; refusalMessage = message
        }
    }
}

/** A composition's bounded result window, and only its exact owner's current answer. */
internal class PlatformLookup(val owner: PlatformSearchOwner, val occurrence: PlatformOccurrence?,
    private val delivered: PlatformAnswer?, val limit: Int, val more: () -> Unit) {
    val answer: PlatformAnswer? get() = delivered?.takeIf { owner.current(it) }
    val present: Boolean get() = occurrence?.let(owner::current) == true
}

/** Shared typed/voice scalar matching over at most512 exact source groups. Labels/aliases never become identity. */
private fun platformMatches(resources: Resources, words: String, read: LibraryPlatformRead.Ready): List<PlatformMatch> {
    val admitted = NavigationQueryAdmission.admit(words) as? NavigationQueryAdmission.Admitted ?: return emptyList()
    val query = admitted.normalized.removePrefix("go to ").split(' ').filter { it.isNotEmpty() }
    val labelled = read.groups.map { group ->
        group to (group.platformId?.let(SearchLibrary::systemName) ?: resources.getString(R.string.browser_no_system))
    }
    val duplicates = labelled.groupingBy { it.second }.eachCount()
    return labelled.mapNotNull { (group, label) ->
        val names = listOf(label) + group.platformId?.let { id ->
            listOf(id, SearchLibrary.canonicalSystem(id)) + SearchLibrary.systemAliases(id)
        }.orEmpty()
        val searchable = names.mapNotNull { (NavigationQueryAdmission.admit(it) as? NavigationQueryAdmission.Admitted)?.normalized }
            .joinToString(" ")
        if (query.all { searchable.contains(it) }) {
            // Distinct stored keys never collapse under one name (254 R1, Returned correction): an equal label gains
            // its complete stored key, already byte-bounded (256) at admission, so two keys sharing a prefix are still
            // told apart. The key is shown to disambiguate only, never an alias identity; no new hashing or merging.
            val id = group.platformId
            val shown = if (duplicates.getValue(label) > 1 && id != null)
                resources.getString(R.string.platform_view_filter, label, id) else label
            PlatformMatch(group, shown)
        } else null
    }
}

/** Reads only for admitted Platform scopes; effects and callbacks cannot borrow another occurrence or visible run. */
@Composable
internal fun rememberPlatformLookup(owner: PlatformSearchOwner, text: String, scope: LocalSearchScope, source: Any,
    settle: Boolean = false, read: suspend () -> LibraryPlatformRead): PlatformLookup {
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var visible by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(owner, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { owner.stop(); visible = false }
            if (event == Lifecycle.Event.ON_START) { owner.retire(); visible = true }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); owner.stop() }
    }
    val key = PlatformQueryKey(text, scope, source, resources.configuration.locales.toLanguageTags(), owner.turn)
    val occurrence = owner.bind(key, visible)
    var limit by remember(occurrence) { mutableIntStateOf(PAGE_SIZE) }
    val answer by produceState<PlatformAnswer?>(null, occurrence) {
        val at = occurrence ?: return@produceState
        val admission = NavigationQueryAdmission.admit(at.key.text)
        if (admission is NavigationQueryAdmission.Refused) {
            value = PlatformAnswer.Refused(at, when (admission.reason) {
                NavigationRefusal.QUERY_TOO_MANY_WORDS -> R.string.nav_too_many_words
                NavigationRefusal.QUERY_TOO_LONG, NavigationRefusal.NORMALIZED_TOO_LONG, NavigationRefusal.TEXT_TOO_LONG -> R.string.nav_too_long
                else -> R.string.nav_invalid
            })
            return@produceState
        }
        if (admission !is NavigationQueryAdmission.Admitted) return@produceState
        if (settle) delay(150)
        if (!owner.current(at)) return@produceState
        val found = try { read() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { LibraryPlatformRead.Refused(LibraryPlatformRefusal.UNAVAILABLE) }
        currentCoroutineContext().ensureActive()
        if (!owner.current(at)) return@produceState
        val result = when (found) {
            is LibraryPlatformRead.Ready -> {
                // The matching is its own charged operation, begun after the read returned (baseline 277): the caller's
                // read charges itself or awaits a charged producer, so no slot is held while waiting and none nests. A
                // full budget is the existing unavailable answer with Retry, never an empty match list.
                val matches = try {
                    LibraryBackgroundWork.run { withContext(Dispatchers.Default) { platformMatches(resources, at.key.text, found) } }
                } catch (_: LibraryBackgroundBusyException) { null }
                // Ownership again after the wait and the computation, before anything is published.
                currentCoroutineContext().ensureActive()
                if (!owner.current(at)) return@produceState
                matches?.let { PlatformAnswer.Ready(at, found, it) } ?: PlatformAnswer.Refused(at, R.string.platform_search_unavailable)
            }
            is LibraryPlatformRead.Refused -> PlatformAnswer.Refused(at, when (found.reason) {
                LibraryPlatformRefusal.NO_VIEW -> R.string.voice_no_library
                LibraryPlatformRefusal.TOO_MANY_GROUPS -> R.string.platform_search_limit
                LibraryPlatformRefusal.CHANGED -> R.string.platform_search_stale
                else -> R.string.platform_search_unavailable
            })
        }
        if (owner.current(at)) value = result
    }
    return PlatformLookup(owner, occurrence, answer, limit) {
        if (occurrence != null && owner.current(occurrence) && owner.opening == null)
            limit = (limit + PAGE_SIZE).coerceAtMost(MAX_ROWS)
    }
}

/** Platform entries have their own keys and unnumbered actions; game/NAV counts and selection stay separate. */
internal class PlatformSection(val lookup: PlatformLookup, val onOpen: (PlatformAnswer.Ready, PlatformMatch) -> Unit,
    /** Retires the caller's cached input first (254 R1), so Retry rereads the backend instead of replaying a proof. */
    private val onRetry: (() -> Unit)? = null) {
    fun appendTo(entries: MutableList<LocalEntry>) {
        if (!lookup.present) return
        val owner = lookup.owner
        val found = lookup.answer
        if (owner.rejected === lookup.occurrence) entries += LocalEntry.Line("platform-stale", owner.refusalMessage)
        if (owner.opening?.answer?.occurrence === lookup.occurrence) {
            entries += LocalEntry.Line("platform-opening", R.string.platform_search_opening)
        }
        when (found) {
            null -> entries += LocalEntry.Line("platform-loading", R.string.platform_search_loading)
            is PlatformAnswer.Refused -> {
                entries += LocalEntry.Line("platform-refused", found.message)
                entries += LocalEntry.PlatformRetry
            }
            is PlatformAnswer.Ready -> {
                entries += LocalEntry.PlatformHeader(found.matches.size)
                if (!found.proof.summary.completeScope) entries += LocalEntry.Line("platform-partial", R.string.platform_search_partial)
                if (found.matches.isEmpty()) entries += LocalEntry.Line("platform-empty", R.string.platform_search_empty)
                found.matches.take(lookup.limit).forEach { entries += LocalEntry.PlatformRow(it, found) }
                if (found.matches.size > lookup.limit) {
                    entries += LocalEntry.PlatformWindow(lookup.limit, found.matches.size,
                        canExpand = lookup.limit < MAX_ROWS)
                }
                if (owner.rejected === lookup.occurrence) entries += LocalEntry.PlatformRetry
            }
        }
    }

    val numbers = NumberFormat.getIntegerInstance()
    fun retry() {
        if (!lookup.present || lookup.owner.opening != null) return
        onRetry?.invoke()
        lookup.owner.retire()
    }
}

private const val PAGE_SIZE = 48
private const val MAX_ROWS = PAGE_SIZE * 3
