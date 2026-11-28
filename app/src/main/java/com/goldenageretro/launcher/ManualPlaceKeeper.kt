/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.database.SQLException
import android.os.Looper
import androidx.compose.runtime.staticCompositionLocalOf
import com.goldenageretro.persistence.ManualCatalogFacts
import com.goldenageretro.persistence.ManualCurrency
import com.goldenageretro.persistence.ManualKeepAdmission
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualKeepTicket
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRefusal
import com.goldenageretro.persistence.ManualRestoreIssue
import com.goldenageretro.persistence.ManualRestored
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [block]; an operational failure of the store (I/O or SQLite, as this project's store raises them) gives
 * [failed] instead (baseline 178C2). Cancellation propagates, and any other error is a defect and stays visible.
 */
private suspend fun <T> operational(failed: () -> T, block: suspend () -> T): T = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (_: IOException) {
    failed()
} catch (_: SQLException) {
    failed()
}

/** The keeper the Manual's search uses; null means the process's own ([ManualPlaceKeeper.shared]). */
internal val LocalManualPlaceKeeper = staticCompositionLocalOf<ManualPlaceKeeper?> { null }

/**
 * The one writer of the Manual's remembered place in this process (baselines 178, 178C1 and 178C2; INV-89/90/91/92).
 * Every change of place is admitted on the main thread with the next intent revision and shows Queued at once; only
 * the newest intent may change the status, so an older keep finishing later never says Kept over a newer place.
 * Places are written one at a time, newest first. Each attempt runs through the session the facade answers at that
 * moment, and after every wait it observes whether that session, generation and epoch still stand: a replaced one
 * stops the attempt without reporting, and only a still-newest intent is written again through the current session,
 * within [ManualKeepState.REBASES]; an observation that cannot be made says Unknown and never retries or rebases. An
 * unknown outcome is reconciled once, with its own command. Each intent has its own boundary for the store's
 * operational failures (I/O and SQLite): it ends that intent visibly, as Unknown when a ticket had been accepted, else
 * as not kept, and the next intent is still written; cancellation propagates, and any other error is a defect left
 * visible. When the worker has ended, every later keep is refused visibly rather than queued unseen. Revisions never
 * wrap. Restoring reads only; a store that cannot be read is Unavailable, never an empty place; and any reader action
 * taken while it reads makes its answer obsolete. While a place this keeper admitted is still on its way, it is this
 * process's newest place and restoring answers it, never an older stored one (baseline 536). Nothing here focuses,
 * types, talks or acts.
 *
 * [await], [start] and [observe] are seams for deterministic tests over real facade tickets; production uses the
 * defaults. [scope] must use a Main dispatcher (Main or Main.immediate), because admission and the worker share the
 * main thread; any other is refused with IllegalArgumentException before anything starts (baseline 210).
 */
internal class ManualPlaceKeeper(
    private val open: suspend () -> ManualPlacesOpen,
    scope: CoroutineScope,
    private val await: suspend (ManualKeepTicket) -> ManualKeepResult = { it.await() },
    start: Long = 0,
    private val observe: suspend (ManualPlaces, ManualKeepTicket) -> ManualCurrency =
        { session, ticket -> session.currency(ticket) },
) {
    private inner class QueuedIntent(val revision: Long, val place: ManualPlace, val facts: ManualCatalogFacts,
        val continuous: Boolean) {
        /** Whether this is still the newest intent, so it may change the status, retry or rebase. */
        val newest: Boolean get() = !exhausted && revision == newestIntentRevision
    }

    private val intentQueue = Channel<QueuedIntent>(Channel.CONFLATED)
    private val state = MutableStateFlow(ManualKeepState())
    private val restoreNotice = MutableStateFlow(ManualRestoreNotice.None)
    private val opening = Mutex()
    private val actions = AtomicInteger()
    private var places: ManualPlaces? = null
    private var newestIntentRevision = start
    private var acceptedTicketRevision = Long.MIN_VALUE
    private var exhausted = false
    @Volatile private var closing = false

    init {
        require(scope.coroutineContext[ContinuationInterceptor] is MainCoroutineDispatcher) {
            "ManualPlaceKeeper needs a Main or Main.immediate scope: admission and its worker share the main thread"
        }
    }

    /** The newest admitted place until it ends (baseline 536); declared before the worker that ends it. */
    private val unfinished = ManualUnfinishedPlace()

    /** The newest revision the worker has taken, rebases included (main thread). */
    private var handled = start

    // Each intent inside its own boundary for the store's operational failures (baseline 178C2). Once its write has
    // ended, whatever the outcome, every place admitted up to the newest one it took has ended (baseline 536); a
    // worker that ends for any reason leaves nothing on its way.
    private val worker: Job = scope.launch {
        for (intent in intentQueue) {
            handled = intent.revision
            operational({ unconfirmed(intent) }) { write(intent) }
            unfinished.ended(handled)
        }
    }.also { job -> job.invokeOnCompletion { unfinished.ended(Long.MAX_VALUE) } }

    /** True while a place this keeper admitted has not yet ended (written, refused, failed or given up). */
    val onItsWay: StateFlow<Boolean> get() = unfinished.onItsWay

    /** The latest intent's state; an older keep's completion never changes it. */
    val keep: StateFlow<ManualKeepState> = state.asStateFlow()

    /** What the last restore found that the reader should know. */
    val notice: StateFlow<ManualRestoreNotice> = restoreNotice.asStateFlow()

    /** The reader acted (typed, cleared, opened, went back, scrolled): a restore still reading is now obsolete. */
    fun userActed() {
        actions.incrementAndGet()
        places?.userActed()
    }

    /**
     * Admits [place] as the newest intent (main thread): Queued now, written when its turn comes; a newer intent
     * replaces one not yet written. Refused visibly, and nothing written, when revisions have run out or the worker
     * has ended. Off the main thread it throws IllegalStateException and admits nothing (baseline 210).
     */
    fun keep(place: ManualPlace, facts: ManualCatalogFacts, continuous: Boolean) {
        check(Looper.getMainLooper().isCurrentThread) { "ManualPlaceKeeper.keep must be called on the main thread" }
        if (exhausted || newestIntentRevision == Long.MAX_VALUE) exhausted = true
        val refusal = when {
            closing || !worker.isActive -> ManualRefusal.Closed
            exhausted -> ManualRefusal.Capacity
            else -> null
        }
        if (refusal != null) {
            state.value = ManualKeepState(null, ManualKeepStatus.Queued).refused(refusal)
        } else {
            newestIntentRevision += 1
            unfinished.admitted(newestIntentRevision, place, facts)
            state.update { it.queued() }
            intentQueue.trySend(QueuedIntent(newestIntentRevision, place, facts, continuous))
        }
    }

    /**
     * Stops admitting (later keeps are refused visibly), lets the worker finish the intents already admitted with
     * their real writes, and waits up to [deadline] ms (tests' fixtures; the process's keeper is never closed). Past
     * the deadline only this keeper's own worker is cancelled, and false is returned so the caller reports it. The
     * caller's scope is never cancelled: this keeper owns only its worker.
     */
    suspend fun close(deadline: Long): Boolean {
        closing = true
        intentQueue.close()
        val finished = withTimeoutOrNull(deadline) { worker.join() } != null
        if (!finished) worker.cancel()
        return finished
    }

    /**
     * The stored place for [facts]; [ManualRestored.Superseded] if the reader acted while it was read, and
     * [ManualRestored.Unavailable] when the store could not be opened or read now. While a place this keeper admitted
     * is still on its way (queued, waiting for its batch or being written), the store holds only an older one: that
     * newest place is answered instead, so no older stored place is ever applied over the reader's newer reading
     * (baseline 536; INV-91). It is the reader's own place in this process, so it carries no restore notice.
     */
    suspend fun restore(facts: ManualCatalogFacts): ManualRestored {
        unfinished.newest(facts)?.let { newest ->
            restoreNotice.value = ManualRestoreNotice.None
            return ManualRestored.Place(newest, emptySet())
        }
        val before = actions.get()
        val found = operational({ ManualRestored.Unavailable }) {
            (opened(null) as? ManualPlacesOpen.Opened)?.places?.restore(facts) ?: ManualRestored.Unavailable
        }
        val restored = found.takeIf { actions.get() == before } ?: return ManualRestored.Superseded
        val issues = when (restored) {
            is ManualRestored.Place -> restored.issues
            is ManualRestored.Contents -> restored.issues
            else -> emptySet()
        }
        restoreNotice.value =
            if (restored == ManualRestored.Unavailable) ManualRestoreNotice.Unread else restoreNotice(issues)
        if (ManualRestoreIssue.NewerCheckpoint in issues) state.update { it.copy(status = ManualKeepStatus.ReadOnly) }
        return restored
    }

    /**
     * The session to use now, resolved afresh for every restore, attempt and observation: the facade answers the
     * current store's one session, so a replaced session is never used again. A refusal is shown only for the newest
     * [intent].
     */
    private suspend fun opened(intent: QueuedIntent?): ManualPlacesOpen = opening.withLock {
        open().also { opened ->
            when (opened) {
                is ManualPlacesOpen.Opened -> places = opened.places
                is ManualPlacesOpen.Refused ->
                    if (intent?.newest == true) state.update { it.refused(opened.reason) }
            }
        }
    }

    /**
     * [intent] ended without a known result: Unknown if one of its tickets was accepted, else not kept; newest only.
     */
    private fun unconfirmed(intent: QueuedIntent) {
        if (intent.newest) state.update {
            if (it.status == ManualKeepStatus.ReadOnly) it
            else ManualKeepState(null,
                if (acceptedTicketRevision == intent.revision) ManualKeepStatus.Unknown else ManualKeepStatus.Failed)
        }
    }

    private suspend fun write(first: QueuedIntent) {
        var intent = first
        var rebases = ManualKeepState.REBASES
        var step = ManualKeepStep.Rebase
        while (step == ManualKeepStep.Rebase && intent.newest) {
            val session = (opened(intent) as? ManualPlacesOpen.Opened)?.places
            step = if (session == null) ManualKeepStep.Stop else attempt(session, intent, rebases)
            if (step == ManualKeepStep.Rebase) {
                // Rebase only the current intent: a newer wanted place replaces this one and starts afresh.
                val newer = intentQueue.tryReceive().getOrNull()
                if (newer != null) {
                    intent = newer
                    handled = newer.revision
                    rebases = ManualKeepState.REBASES
                } else rebases--
            }
        }
    }

    /**
     * One attempt for [intent] through [session]: its admission, its own result, and at most one exact retry of an
     * unknown outcome. Stops without reporting once [intent] is no longer newest; a session, generation or epoch
     * observed replaced while it waited makes the attempt stale, so it rebases (only a newest intent is ever written
     * again).
     */
    private suspend fun attempt(session: ManualPlaces, intent: QueuedIntent, rebases: Int): ManualKeepStep {
        var admission = session.keep(intent.place, intent.facts, intent.continuous)
        var retried = false
        var ticket: ManualKeepTicket? = null
        var step: ManualKeepStep? = null
        while (step == null) {
            step = when (val current = admission) {
                is ManualKeepAdmission.Refused -> refused(intent, current.reason, rebases)
                is ManualKeepAdmission.Accepted -> {
                    ticket = current.ticket
                    acceptedTicketRevision = intent.revision
                    finished(session, intent, current.ticket, rebases, retried)
                }
            }
            if (step == ManualKeepStep.Retry) {
                retried = true
                admission = session.retry(checkNotNull(ticket))
                step = null
            }
        }
        return step
    }

    private fun refused(intent: QueuedIntent, reason: ManualRefusal, rebases: Int): ManualKeepStep = when {
        !intent.newest -> ManualKeepStep.Stop
        reason == ManualRefusal.Stale && rebases > 0 -> ManualKeepStep.Rebase
        reason == ManualRefusal.Unavailable && acceptedTicketRevision == intent.revision ->
            ManualKeepStep.Stop.also { unconfirmed(intent) }
        else -> ManualKeepStep.Stop.also { state.update { it.refused(reason) } }
    }

    /**
     * Shows [ticket] pending, waits for its own result and publishes it only while it is newest and observed live; an
     * observation that cannot be made says Unknown and neither retries nor rebases.
     */
    private suspend fun finished(session: ManualPlaces, intent: QueuedIntent, ticket: ManualKeepTicket, rebases: Int,
        retried: Boolean): ManualKeepStep {
        if (intent.newest) state.update { it.submitted(ticket.operationId) }
        val result = await(ticket)
        val currency = if (intent.newest) currency(intent, session, ticket) else ManualCurrency.Current
        return when {
            !intent.newest -> ManualKeepStep.Stop
            currency == ManualCurrency.Unavailable -> ManualKeepStep.Stop.also { unconfirmed(intent) }
            currency == ManualCurrency.Replaced -> if (rebases > 0) ManualKeepStep.Rebase
                else ManualKeepStep.Stop.also { state.update { it.refused(ManualRefusal.Stale) } }
            else -> state.value.finished(ticket.operationId, result, rebases, retried).let { (next, step) ->
                state.value = next
                step
            }
        }
    }

    /**
     * [ticket]'s currency now: replaced when the facade answers another session or a closed store, unavailable when it
     * cannot be opened now, else the captured session's own observation.
     */
    private suspend fun currency(intent: QueuedIntent, session: ManualPlaces,
        ticket: ManualKeepTicket): ManualCurrency =
        when (val now = opened(intent)) {
            is ManualPlacesOpen.Opened ->
                if (now.places !== session) ManualCurrency.Replaced else observe(session, ticket)
            is ManualPlacesOpen.Refused ->
                if (now.reason == ManualRefusal.Closed) ManualCurrency.Replaced else ManualCurrency.Unavailable
        }

    companion object {
        @Volatile private var shared: ManualPlaceKeeper? = null

        /** The process's one keeper, writing through the app's durable store. */
        fun shared(context: Context): ManualPlaceKeeper = shared ?: synchronized(this) {
            shared ?: ManualPlaceKeeper({ ManualPlaces.open(context.applicationContext) },
                CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)).also { shared = it }
        }
    }
}

/**
 * A keeper's newest admitted place while it is still on its way (baseline 536; INV-91): admitted at a revision and not
 * yet ended, whether written, refused, failed or given up. Until it ends the store holds only an older place, so this
 * one is the process's newest and a restore answers it. Continuous places wait for their write batch, so without this
 * a pane composed again moments after the reader scrolled (the compact Settings switch and back, a tab and back, a
 * rotation) restored the older stored place over the reader's newer reading. Thread-safe: restores may run off the
 * main thread.
 */
internal class ManualUnfinishedPlace {
    private var admitted = Long.MIN_VALUE
    private var ended = Long.MIN_VALUE
    private var place: ManualPlace? = null
    private var facts: ManualCatalogFacts? = null
    private val waiting = MutableStateFlow(false)

    /** True while an admitted place has not ended. */
    val onItsWay: StateFlow<Boolean> = waiting.asStateFlow()

    /** [place] for [facts] was admitted at [revision]; only a newer revision replaces the newest place. */
    @Synchronized fun admitted(revision: Long, place: ManualPlace, facts: ManualCatalogFacts) {
        if (revision <= admitted) return
        admitted = revision
        this.place = place
        this.facts = facts
        waiting.value = ended < admitted
    }

    /** Every place admitted up to [revision] has ended; an older end never reopens a newer one. */
    @Synchronized fun ended(revision: Long) {
        if (revision > ended) ended = revision
        waiting.value = ended < admitted
    }

    /** The newest place still on its way for [facts]; null once it ended, before any, or for another catalog. */
    @Synchronized fun newest(facts: ManualCatalogFacts): ManualPlace? =
        place?.takeIf { ended < admitted && this.facts == facts }
}
