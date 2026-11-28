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
import android.database.SQLException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A place in one bundled Manual topic: its stable id and how far into its measured text, 0..1000. */
data class ManualAnchor(val topic: String, val fraction: Int) {
    init { require(fraction in 0..ManualPlaces.WHOLE) }
}

/**
 * Where the reader was in the Manual (baselines 178 and 178C1): the raw [query], the result [selected] for Back, the
 * reading view's [reading] anchor, the [open] article with its own [article] anchor, and the result list's own
 * [results] viewport anchor. Four distinct positions; a selection is never an anchor, an article anchor always belongs
 * to the open topic, and the result list's position is never the reading page's.
 */
data class ManualPlace(
    val query: String = "",
    val selected: String? = null,
    val reading: ManualAnchor? = null,
    val open: String? = null,
    val article: ManualAnchor? = null,
    val results: ManualAnchor? = null,
) {
    init { require(article == null || article.topic == open) }
}

/** What the bundled Manual holds now: its content revision and its topic ids in reading order. */
data class ManualCatalogFacts(val contentRevision: Int, val topics: List<String>) {
    init { require(contentRevision > 0 && topics.isNotEmpty()) }
}

/** Why a restored place differs from the stored one; each is distinct, none is an empty success. */
enum class ManualRestoreIssue {
    InvalidCheckpoint, NewerCheckpoint, TopicMissing, ContentUpdated, AnchorMissing, SelectionMissing, ArticleFallback,
    LookupFailed,
}

/** What restoring found. [Superseded]: the reader acted first, so nothing old may be applied. */
sealed interface ManualRestored {
    /** Nothing was ever kept: the Manual starts at its contents. */
    data object FirstUse : ManualRestored

    /** The kept [place], adjusted for today's content; [issues] say what changed. */
    data class Place(val place: ManualPlace, val issues: Set<ManualRestoreIssue>) : ManualRestored

    /** No place could be restored: the contents, with the stored words when they were readable, and why. */
    data class Contents(val query: String, val issues: Set<ManualRestoreIssue>) : ManualRestored

    /** The reader acted while the place was read. */
    data object Superseded : ManualRestored

    /**
     * The store could not be read now (baseline 178C2): nothing is known about the stored place, so it must never be
     * taken for an empty one or written over without the reader's own newer change.
     */
    data object Unavailable : ManualRestored
}

/**
 * Whether a ticket still belongs to the live state (baseline 178C2), as observed now: [Current]; [Replaced], with
 * evidence (another session or handle, a released session, a closed store, or another generation or epoch); or
 * [Unavailable], when the store could not be read, so nothing is known either way. An observation only.
 */
enum class ManualCurrency { Current, Replaced, Unavailable }

/**
 * What ending a session did (baseline 178C2): [Released], or [Busy] when the shared writer still has this session's
 * work queued or running, so its slot, session and cache entry are all kept and the caller may drain and retry.
 */
enum class ManualRelease { Released, Busy }

/**
 * Why a keep or a retry was refused before anything was written. [Stale]: the ticket's session, generation or epoch
 * has been replaced, so its command may not be replayed there. [Unavailable] (178C2): the store could not be read or
 * opened now, so nothing is known and nothing is replayed.
 */
enum class ManualRefusal {
    NotRepresentable, NewerCheckpoint, Busy, Capacity, Closed, RecoveryRequired, Invalid, Stale, Unavailable,
}

/** A finished keep. Only [Kept] means the place is durable; every other result keeps the older durable place. */
sealed interface ManualKeepResult {
    /** Durable at the slot's [revision]. */
    data class Kept(val revision: Long) : ManualKeepResult

    /** Replaced before it was written by the newer keep [by]; not a failure. */
    data class Superseded(val by: UUID) : ManualKeepResult

    /** The slot moved to [actualRevision] first; nothing was written. */
    data class Conflict(val actualRevision: Long) : ManualKeepResult

    /** The session's generation or epoch ended first; nothing was written. */
    data object Expired : ManualKeepResult

    /** The keep it was chained after failed, so it was not written. */
    data class PredecessorFailed(val predecessor: UUID) : ManualKeepResult

    /** Refused for [reason]; nothing was written. */
    data class Refused(val reason: ManualRefusal) : ManualKeepResult

    /** Whether it was written is not known; [retryable] when its exact command can be reconciled. */
    data class Unknown(val retryable: Boolean) : ManualKeepResult
}

/** One accepted keep. [await] gives its own result; a retry is a new ticket for the same operation. */
class ManualKeepTicket internal constructor(internal val inner: NavigationTicket) {
    val operationId: UUID get() = inner.operationId
    val finished: Boolean get() = inner.outcome != null

    /** Waits for this keep's own result. */
    suspend fun await(): ManualKeepResult = ManualPlaces.result(inner, inner.await())
}

/** Whether a keep was taken on: accepted with its [ManualKeepTicket], or refused with nothing written. */
sealed interface ManualKeepAdmission {
    /** Taken on; [ticket] gives its result. */
    data class Accepted(val ticket: ManualKeepTicket) : ManualKeepAdmission

    /** Refused for [reason]; nothing was written. */
    data class Refused(val reason: ManualRefusal) : ManualKeepAdmission
}

/** Opening the Manual's session: the process's one [ManualPlaces], or why it is unavailable. */
sealed interface ManualPlacesOpen {
    /** The session to restore and keep through. */
    data class Opened(val places: ManualPlaces) : ManualPlacesOpen

    /** Not available for [reason]. */
    data class Refused(val reason: ManualRefusal) : ManualPlacesOpen
}

/**
 * The Manual workspace's remembered place (baselines 178 and 178C1): a public facade over the store's existing
 * navigation lane (`DurableStore.checkpoints()`), one Manual slot per workspace, with no table, schema, codec or key
 * change. The process store and its shared writer are used as they are, never opened twice or closed here; one session
 * per store and workspace holds the slot. Each keep takes generation, epoch and slot revision from the session's own
 * bound observation, so the store's atomic checks at commit refuse it if anything changed behind the session (they,
 * not this facade, are the authority); [current] observes whether a ticket's session, generation and epoch still
 * stand, so stale work is never retried, rebased or reported in a replaced one. A newer version's checkpoint makes
 * every keep refuse, so newer data is never overwritten; an unreadable one is replaced only by the reader's next
 * change. Restoring never writes.
 */
class ManualPlaces internal constructor(
    private val queue: NavigationQueue,
    private val handle: NavigationHandle,
    private val workspace: UUID,
    private val observer: suspend (NavigationSlot) -> NavigationRead,
) {
    /** This session's identity; a keeper bound to another session must reopen. */
    val session: UUID = UUID.randomUUID()
    private val chain = Mutex()
    private var last: NavigationTicket? = null
    private val owned = mutableListOf<NavigationTicket>()
    @Volatile private var released = false

    /** The reader acted: any restoration still on its way is now obsolete and will not be applied. */
    fun userActed() = handle.invalidateRestoration()

    /** The stored place checked against [facts]; reads only. A store that cannot be read now is [Unavailable]. */
    suspend fun restore(facts: ManualCatalogFacts): ManualRestored = if (released) ManualRestored.Unavailable else try {
        val outcome = queue.restore(handle, Availability(facts), setOf(NavigationPane.Manual), NavigationPane.Manual)
        if (outcome is RestorationOutcome.Published) restored(outcome.value, facts) else ManualRestored.Superseded
    } catch (error: CancellationException) {
        throw error
    } catch (_: IOException) {
        ManualRestored.Unavailable
    } catch (_: SQLException) {
        ManualRestored.Unavailable
    }

    /**
     * Keeps [place] for [facts]' content on top of what this session last observed; refused, and nothing written, if
     * the place cannot be stored exactly or a newer version owns the slot. A change made behind the session is a
     * conflict at commit, never overwritten.
     */
    suspend fun keep(place: ManualPlace, facts: ManualCatalogFacts, continuous: Boolean): ManualKeepAdmission =
        chain.withLock {
            if (released) ManualKeepAdmission.Refused(ManualRefusal.Closed)
            else admit(handle.current.value.snapshot, place, facts, continuous)
        }

    /**
     * Reconciles an unknown outcome with its exact original command, only while [ticket] is observed current; a
     * replaced ticket is refused as [ManualRefusal.Stale], one whose currency cannot be read now as
     * [ManualRefusal.Unavailable] (never replayed on unknown currency), anything else as invalid.
     */
    suspend fun retry(ticket: ManualKeepTicket): ManualKeepAdmission = chain.withLock {
        val command = ticket.inner.outcome?.takeIf { it.result == NavigationResult.OutcomeUnknown }?.command
        when (currency(ticket)) {
            ManualCurrency.Replaced -> ManualKeepAdmission.Refused(ManualRefusal.Stale)
            ManualCurrency.Unavailable -> ManualKeepAdmission.Refused(ManualRefusal.Unavailable)
            ManualCurrency.Current -> if (command == null) ManualKeepAdmission.Refused(ManualRefusal.Invalid)
                else admitted(queue.retry(handle, command))
        }
    }

    /**
     * Ends this session (baseline 178C2), for a test workspace's fixture; the Manual's own session lives as long as the
     * process. The writer's own answer decides: only a successful unregister, or the lane's proof that the registration
     * is already gone (closed, or no longer its own), releases the session and drops its cache entry.
     * [ManualRelease.Busy] while its work is queued or running keeps everything as it was; nothing is forced or
     * cancelled.
     */
    suspend fun release(): ManualRelease = opening.withLock {
        when (if (released) null else queue.release(handle)) {
            NavigationResult.Busy -> ManualRelease.Busy
            else -> {
                released = true
                sessions.remove(queue to workspace, this)
                ManualRelease.Released
            }
        }
    }

    /** Waits for every ticket this session accepted to finish its own way (baseline 178C2); cancels nothing. */
    suspend fun drain() {
        synchronized(owned) { owned.toList() }.forEach { it.await() }
    }

    /**
     * Whether [ticket] still belongs to the live state: issued by this session, this session still registered for its
     * store and workspace, and an authoritative read of the slot still in the ticket's generation and epoch. A closed,
     * replaced or unreadable store is not current. This is an observation that decides only whether a caller may
     * report, retry or rebase through [ticket]; it never authorizes a write. The store's own atomic generation, epoch
     * and revision checks at commit remain the only authority over what is written.
     */
    suspend fun current(ticket: ManualKeepTicket): Boolean = currency(ticket) == ManualCurrency.Current

    /**
     * [ticket]'s currency as observed now (baseline 178C2): [ManualCurrency.Replaced] only with evidence, and
     * [ManualCurrency.Unavailable] when the slot cannot be read, which is never taken for replacement. An observation;
     * the store's own commit checks remain the authority.
     */
    suspend fun currency(ticket: ManualKeepTicket): ManualCurrency {
        val inner = ticket.inner
        val registered = opening.withLock { sessions[queue to workspace] === this }
        if (inner.handle !== handle || released || !registered) return ManualCurrency.Replaced
        return when (val seen = observe()) {
            Observation.Closed -> ManualCurrency.Replaced
            Observation.Failed -> ManualCurrency.Unavailable
            is Observation.Read -> if (seen.value.status.generation == inner.generation &&
                seen.value.status.epoch == inner.epoch) ManualCurrency.Current else ManualCurrency.Replaced
        }
    }

    private sealed interface Observation {
        data class Read(val value: NavigationRead) : Observation
        data object Closed : Observation
        data object Failed : Observation
    }

    /**
     * The slot as the store holds it now. A failed state check is closure only when this lane reports closing;
     * otherwise the defect propagates. Recovery in progress
     * and ordinary I/O or SQLite failures are [Observation.Failed]: unknown, never a guess. Cancellation propagates.
     */
    private suspend fun observe(): Observation = try {
        Observation.Read(observer(handle.slot))
    } catch (error: CancellationException) {
        throw error
    } catch (error: IllegalStateException) {
        if (queue.closing) Observation.Closed else throw error
    } catch (_: IOException) {
        Observation.Failed
    } catch (_: SQLException) {
        Observation.Failed
    }

    private suspend fun admit(read: NavigationRead, place: ManualPlace, facts: ManualCatalogFacts,
        continuous: Boolean): ManualKeepAdmission {
        val newer = read.decoded is NavigationDecoded.UnsupportedVersion
        val payload = if (newer) null else encoded(place, facts)
        val pending = last?.takeIf {
            it.outcome == null && it.generation == read.status.generation && it.epoch == read.status.epoch
        }
        val expected = pending?.let { NavigationRevision.After(it) } ?: NavigationRevision.At(read.revision ?: 0)
        return when {
            newer -> ManualKeepAdmission.Refused(ManualRefusal.NewerCheckpoint)
            payload == null -> ManualKeepAdmission.Refused(ManualRefusal.NotRepresentable)
            else -> admitted(queue.submit(handle, NavigationPlan(read.status.generation, read.status.epoch,
                UUID.randomUUID(), expected, payload,
                cadence = if (continuous) CheckpointCadence.Continuous else CheckpointCadence.Immediate)))
        }
    }

    private fun admitted(admission: NavigationAdmission): ManualKeepAdmission = when (admission) {
        is NavigationAdmission.Accepted -> {
            last = admission.ticket
            synchronized(owned) {
                owned.removeAll { it.outcome != null }
                owned += admission.ticket
            }
            ManualKeepAdmission.Accepted(ManualKeepTicket(admission.ticket))
        }
        is NavigationAdmission.Rejected -> ManualKeepAdmission.Refused(refusal(admission.reason))
    }

    private class Availability(private val facts: ManualCatalogFacts) : NavigationAvailability {
        override val stamp: UUID = UUID.randomUUID()
        override fun isCurrent() = true
        override suspend fun manual(location: ManualLocation): AvailabilityEvidence<ManualAvailability> =
            AvailabilityEvidence(stamp, if (location.article.value !in facts.topics) ManualAvailability.Missing
            else ManualAvailability.Present(facts.contentRevision, location.anchor?.token?.value in facts.topics,
                location.focusedLink?.value in facts.topics))
        override suspend fun settings(location: SettingsLocation): AvailabilityEvidence<SettingsAvailability> =
            error("the Manual slot holds no Settings location")
        override suspend fun browse(location: BrowseLocation): AvailabilityEvidence<BrowseAvailability> =
            error("the Manual slot holds no Browse location")
    }

    /** The anchor scale, the fixed Manual slot and the process's sessions. */
    companion object {
        /** An anchor's whole topic: fractions run 0..[WHOLE]. */
        const val WHOLE = 1000
        private const val STORE_NAME = "goldenage-retro.db"
        private const val READING = 0
        private const val RESULTS = 1
        private const val ARTICLE = 2

        /** The single Manual workspace's slot identity: fixed, so every process finds the same place. */
        internal val WORKSPACE: UUID = UUID.nameUUIDFromBytes("goldenage.manual.workspace".toByteArray(Charsets.UTF_8))
        private val sessions = mutableMapOf<Pair<NavigationQueue, UUID>, ManualPlaces>()
        private val opening = Mutex()

        /** The process's one Manual session on the app's durable store. */
        suspend fun open(context: Context): ManualPlacesOpen = open(context, WORKSPACE)

        /**
         * The one session for another Manual [workspace] on the app's durable store: its own slot, never the Manual's
         * own place. Production uses [open] with the fixed workspace; tests give each case its own slot.
         */
        suspend fun open(context: Context, workspace: UUID): ManualPlacesOpen =
            open(DurableStore.open(context.applicationContext, STORE_NAME), workspace)

        /**
         * The one session for [store]'s current navigation lane and [workspace]; the test seam names its own store and,
         * for core tests only, the [observer] currency reads use (production: the store's own read). An ordinary I/O
         * or SQLite failure while opening is [ManualRefusal.Unavailable]; cancellation propagates.
         */
        internal suspend fun open(store: DurableStore, workspace: UUID,
            observer: suspend (NavigationSlot) -> NavigationRead = store::navigation): ManualPlacesOpen =
            opening.withLock {
                try {
                    session(store, workspace, observer)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: IOException) {
                    ManualPlacesOpen.Refused(ManualRefusal.Unavailable)
                } catch (_: SQLException) {
                    ManualPlacesOpen.Refused(ManualRefusal.Unavailable)
                }
            }

        private suspend fun session(store: DurableStore, workspace: UUID,
            observer: suspend (NavigationSlot) -> NavigationRead): ManualPlacesOpen {
            val queue = store.checkpoints()
            val known = sessions[queue to workspace]
            val slot = NavigationSlot(workspace, NavigationSurface.Primary, CheckpointKind.Manual)
            return if (known != null) ManualPlacesOpen.Opened(known)
            else when (val opened = queue.open(slot, UUID.randomUUID())) {
                is NavigationOpen.Opened -> ManualPlacesOpen.Opened(
                    ManualPlaces(queue, opened.handle, workspace, observer).also {
                        sessions.keys.retainAll { key -> key.first === queue }
                        sessions[queue to workspace] = it
                    })
                is NavigationOpen.Rejected -> ManualPlacesOpen.Refused(refusal(opened.reason))
            }
        }

        /** [place] as the stored Manual pane navigation, or null when the store cannot hold it exactly. */
        internal fun encoded(place: ManualPlace, facts: ManualCatalogFacts): NavigationPayload? = try {
            NavigationCodec.encode(state(place, facts))
        } catch (_: IllegalArgumentException) { null }

        /**
         * The stored layers, by index (the resolver tries the last first and reports how many lay below the one it
         * kept): 0 the reading base, 1 the result list with its selection, 2 the open article.
         */
        internal fun state(place: ManualPlace, facts: ManualCatalogFacts): PaneNavigation {
            val first = facts.topics.first()
            val base = ManualLocation(NavigationToken(place.reading?.topic ?: first), facts.contentRevision,
                place.query, place.reading?.let(::stored),
                if (place.query.isBlank()) ManualFocus.Contents else ManualFocus.Search)
            val listed = place.query.isNotBlank() || place.selected != null || place.results != null ||
                place.open != null
            // The list layer names the catalog's first topic, so a lost selection or a lost list anchor is each
            // reported on its own and never drops the other.
            val results = if (!listed) null else ManualLocation(NavigationToken(first), facts.contentRevision,
                place.query, place.results?.let(::stored),
                if (place.selected != null) ManualFocus.Link else ManualFocus.Search,
                place.selected?.let(::NavigationToken))
            val article = place.open?.let {
                ManualLocation(NavigationToken(it), facts.contentRevision, place.query, place.article?.let(::stored),
                    ManualFocus.Article)
            }
            val layers = listOfNotNull(base, results, article)
            return PaneNavigation(layers.last(), layers.dropLast(1))
        }

        private fun stored(anchor: ManualAnchor) = ContentAnchor(NavigationToken(anchor.topic), anchor.fraction)

        /**
         * The stored layers read back as one place. The layer the resolver kept is checked by it; the layers below it
         * are checked here against the same [facts]: an absent topic drops its anchor or selection and says so, and a
         * content change drops every anchor.
         */
        internal fun restored(value: NavigationRestoration, facts: ManualCatalogFacts): ManualRestored {
            val issues = value.issues.mapNotNullTo(linkedSetOf(), ::issue)
            return when (val destination = value.destination) {
                is RestoredDestination.Pane -> (destination.location as? ManualLocation)
                    ?.let { Layers(it, destination.unresolvedHistory, value.stored, facts, issues).place() }
                    ?.let { ManualRestored.Place(it, issues.toSet()) }
                    ?: ManualRestored.Contents("", issues + ManualRestoreIssue.LookupFailed)
                is RestoredDestination.Recovery ->
                    if (value.issues == setOf(RestoreIssue.FirstUse)) ManualRestored.FirstUse
                    else ManualRestored.Contents(destination.query, issues)
                is RestoredDestination.Workspace ->
                    ManualRestored.Contents("", issues + ManualRestoreIssue.LookupFailed)
            }
        }

        /** The kept layer [kept] (its role is how many layers lay below it) with the raw layers [below] it. */
        private class Layers(val kept: ManualLocation, val below: List<NavigationLocation>, val stored: NavigationRead,
            val facts: ManualCatalogFacts, val issues: MutableSet<ManualRestoreIssue>) {
            private val role = below.size
            private val anchors = ManualRestoreIssue.ContentUpdated !in issues

            fun place(): ManualPlace? {
                if (role > ARTICLE) return null
                val base = if (role == READING) kept else below[READING] as? ManualLocation
                val list = if (role == RESULTS) kept else (below.getOrNull(RESULTS) as? ManualLocation)
                if (role == READING && lostSelection()) issues += ManualRestoreIssue.SelectionMissing
                val open = kept.article.value.takeIf { role == ARTICLE }
                return ManualPlace(kept.query, list?.let { selection(it, it === kept) },
                    base?.let { anchor(it, it === kept) }, open,
                    open?.let { anchor(kept, true) }?.takeIf { it.topic == open },
                    list?.let { anchor(it, it === kept) })
            }

            /** The result layer was lost below the reading base while it held a selection. */
            private fun lostSelection(): Boolean {
                val layers = ((stored.decoded as? NavigationDecoded.State)?.value as? PaneNavigation)
                    ?.let { it.history + it.current }
                return (layers?.getOrNull(RESULTS) as? ManualLocation)?.focusedLink != null
            }

            private fun selection(layer: ManualLocation, checked: Boolean): String? {
                val link = layer.focusedLink?.value ?: return null
                val present = checked || link in facts.topics
                if (!present) issues += ManualRestoreIssue.SelectionMissing
                return link.takeIf { present }
            }

            private fun anchor(layer: ManualLocation, checked: Boolean): ManualAnchor? {
                val anchor = layer.anchor?.takeIf { anchors } ?: return null
                val present = checked || anchor.token.value in facts.topics
                if (!present) issues += ManualRestoreIssue.AnchorMissing
                return ManualAnchor(anchor.token.value, anchor.fraction).takeIf { present }
            }
        }

        private fun issue(value: RestoreIssue): ManualRestoreIssue? = when (value) {
            RestoreIssue.FirstUse -> null
            RestoreIssue.InvalidCheckpoint -> ManualRestoreIssue.InvalidCheckpoint
            RestoreIssue.UnsupportedCheckpoint -> ManualRestoreIssue.NewerCheckpoint
            RestoreIssue.ArticleMissing -> ManualRestoreIssue.TopicMissing
            RestoreIssue.ArticleUpdated -> ManualRestoreIssue.ContentUpdated
            RestoreIssue.AnchorMissing -> ManualRestoreIssue.AnchorMissing
            RestoreIssue.LinkMissing -> ManualRestoreIssue.SelectionMissing
            RestoreIssue.HistoryFallback -> ManualRestoreIssue.ArticleFallback
            else -> ManualRestoreIssue.LookupFailed
        }

        internal fun result(ticket: NavigationTicket, outcome: NavigationOutcome): ManualKeepResult =
            when (val result = outcome.result) {
                is NavigationResult.Durable -> ticket.durableRevision()?.let { ManualKeepResult.Kept(it) }
                    ?: ManualKeepResult.Refused(ManualRefusal.Invalid)
                is NavigationResult.Coalesced -> ManualKeepResult.Superseded(result.replacementOperationId)
                is NavigationResult.Conflict -> ManualKeepResult.Conflict(result.actualRevision)
                is NavigationResult.PredecessorFailed -> ManualKeepResult.PredecessorFailed(result.operationId)
                NavigationResult.WrongGeneration, NavigationResult.OutcomeExpired -> ManualKeepResult.Expired
                NavigationResult.OutcomeUnknown -> ManualKeepResult.Unknown(outcome.command != null)
                else -> ManualKeepResult.Refused(refusal(result))
            }

        private fun refusal(result: NavigationResult): ManualRefusal = when (result) {
            NavigationResult.Busy -> ManualRefusal.Busy
            NavigationResult.Capacity -> ManualRefusal.Capacity
            NavigationResult.Closed -> ManualRefusal.Closed
            NavigationResult.RecoveryRequired -> ManualRefusal.RecoveryRequired
            else -> ManualRefusal.Invalid
        }
    }
}
