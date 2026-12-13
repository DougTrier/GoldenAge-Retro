/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.persistence.LibraryChange
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.UnifiedLibraryStamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** A verified durable write whose full change snapshot was unavailable; bounded receipt evidence, not a flag. */
internal data class PendingFilterWrite(val generation: String, val revision: Long)

/** Debug-only observation of committed readiness and an optional scheduling pause for a native test. */
internal object FilterVerificationProbe {
    @Volatile var current: Lease? = null
        private set

    @Synchronized fun open(): Lease {
        check(BuildConfig.DEBUG) { "fixture observation requires a debug build" }
        check(current == null) { "fixture observation already owned" }
        return Lease().also { current = it }
    }

    class Lease internal constructor() : java.io.Closeable {
        @Volatile var checkpoint: FilterCheckpoint? = null
            private set

        private var queryPause: CompletableDeferred<Unit>? = null
        @Volatile var previewKeys: Int = 0
            private set

        internal fun observedPreviewKey() { previewKeys++ }

        fun holdQueries(): java.io.Closeable = synchronized(FilterVerificationProbe) {
            check(current === this && queryPause == null)
            val hold = CompletableDeferred<Unit>().also { queryPause = it }
            java.io.Closeable {
                synchronized(FilterVerificationProbe) {
                    if (queryPause === hold) queryPause = null
                    hold.complete(Unit)
                }
            }
        }

        internal suspend fun awaitQuery() {
            val hold = synchronized(FilterVerificationProbe) { queryPause }
            hold?.await()
        }

        internal fun publish(value: FilterCheckpoint) = synchronized(FilterVerificationProbe) {
            if (current === this) checkpoint = value
        }

        override fun close() = synchronized(FilterVerificationProbe) {
            if (current === this) current = null
            checkpoint = null
            queryPause?.complete(Unit)
            queryPause = null
        }
    }
}

/**
 * The Library's saved filter session (baseline 250): only bounded scalars, the scan finish last seen in this
 * [process] and the last validated library [stamp]; never rows, artwork, paths or heard words. [malformed] marks a
 * restored checkpoint that could not be read back, which is treated as a cold start.
 */
internal data class FilterCheckpoint(val process: String, val scanSeen: Long, val stamp: LibraryChangeStamp?,
    val malformed: Boolean = false, val pendingWrite: PendingFilterWrite? = null) {
    companion object {
        /** A new session: whatever scan already finished in this process is not a new finish. */
        fun fresh(): FilterCheckpoint = FilterCheckpoint(ScanSession.process, ScanSession.finished.value?.sequence ?: 0L, null)
    }
}

/** A targeted rescan may replace a browse head, but cannot explain an edit or a different store. */
private fun FilterCheckpoint.permitsPlatformRefresh(now: LibraryChangeStamp?): Boolean {
    if (pendingWrite != null || malformed) return false
    val before = stamp ?: return true
    return now == null || (before.generation == now.generation && before.roots == now.roots &&
        before.folderChoices == now.folderChoices && before.gameState == now.gameState)
}

internal fun FilterCheckpoint.platformRefresh(done: ScanSession.Finished): String? =
    done.platformId?.takeIf {
        done.sequence > scanSeen && (done.status is LibraryScanStatus.Published ||
            done.status is LibraryScanStatus.UpToDate) && permitsPlatformRefresh(done.resetCheckpoint)
    }

/** A Room read can win the race with either publication of Finished or its delivery to Compose. */
internal fun FilterCheckpoint.platformPublication(
    now: LibraryChangeStamp,
    activePlatform: String?,
    finished: ScanSession.Finished?,
): String? {
    val before = stamp ?: return null
    if (!permitsPlatformRefresh(now) || now.browseId == null ||
        (before.browseId == now.browseId && before.browseHeadRevision == now.browseHeadRevision)
    ) return null
    val published = finished?.resetCheckpoint
    if (finished != null && finished.sequence > scanSeen && published != null && published.browseId == now.browseId &&
        published.browseHeadRevision == now.browseHeadRevision
    ) return platformRefresh(finished)
    return activePlatform
}

/** Saves [FilterCheckpoint] as a short list of scalars; anything else restores as malformed (baseline 250). */
internal val FilterCheckpointSaver: Saver<FilterCheckpoint, Any> = Saver(
    save = { point ->
        val stamp = point.stamp
        arrayListOf<Any?>(CHECKPOINT_VERSION, point.process, point.scanSeen, stamp?.generation, stamp?.browseId,
            stamp?.browseHeadRevision, stamp?.gameState, stamp?.roots, stamp?.membership, stamp?.folderChoices, stamp?.browseClock, stamp?.storeRevision,
            point.pendingWrite?.generation, point.pendingWrite?.revision, stamp?.aliasClock)
    },
    restore = { saved -> restoreCheckpoint(saved) },
)

/** [FilterCheckpointSaver]'s reading: exact version, types and sizes, else malformed; never a guessed stamp. */
private fun restoreCheckpoint(saved: Any): FilterCheckpoint {
    val malformed = FilterCheckpoint.fresh().copy(malformed = true)
    val list = saved as? List<*> ?: return malformed
    val legacy = list.size == 14 && list[0] == 2
    if (!legacy && (list.size != CHECKPOINT_FIELDS || list[0] != CHECKPOINT_VERSION)) return malformed
    val aliases = if (legacy) 0L else list[14] as? Long
    val process = (list[1] as? String)?.takeIf { it.length <= MAX_TEXT } ?: return malformed
    val seen = (list[2] as? Long)?.takeIf { it >= 0 } ?: return malformed
    val pendingGeneration = list[12]
    val pendingRevision = list[13]
    val pending = if (pendingGeneration == null && pendingRevision == null) null else {
        if (pendingGeneration !is String || pendingGeneration.length > MAX_TEXT || pendingRevision !is Long ||
            pendingRevision <= 0) return malformed
        PendingFilterWrite(pendingGeneration, pendingRevision)
    }
    val generation = list[3] as? String
    if (list[3] != null && generation == null) return malformed
    if (generation == null) {
        return if (list.subList(4, 12).all { it == null } && (legacy || list[14] == null)) FilterCheckpoint(process, seen, null, pendingWrite = pending)
            else malformed
    }
    val browseId = list[4]
    val numbers = list.subList(5, 12).map { it as? Long ?: return malformed }
    if (generation.length > MAX_TEXT || (browseId != null && (browseId !is String || browseId.length > MAX_TEXT)) ||
        numbers.any { it < 0 } || aliases == null || aliases < 0) return malformed
    return FilterCheckpoint(process, seen, LibraryChangeStamp(generation, browseId, numbers[0], numbers[1],
        numbers[2], numbers[3], numbers[4], numbers[5], numbers[6], aliases), pendingWrite = pending)
}

/**
 * The Library page's watch for committed library changes (baseline 250 C1). [unavailable]: changes cannot be checked
 * now (the filter is kept, never reset and never called unchanged); [uncertain]: membership moved by itself while a
 * filter was in force, which can be scan staging; it proves no published change. Committed folder ticks have their own guarded
 * clock.
 * Main thread only. Every observation and read carries the [owner] it began with and acts only while it is current.
 */
internal class LibraryChangeWatch(saved: MutableState<FilterCheckpoint>) {
    internal var checkpoint by saved
    internal var readFailed by mutableStateOf(false)
    internal var observeFailed by mutableStateOf(false)
    /** The membership value last seen moving by itself while a filter was in force; null when nothing is uncertain. */
    var uncertain by mutableStateOf<Long?>(null)
        private set
    private var refreshedPlatform: PlatformLibraryView? = null
    internal var asks by mutableIntStateOf(0)
    internal var observeTurn by mutableIntStateOf(0)
    internal var started by mutableStateOf(true)
    internal var owner: Any = Any()
        private set

    val unavailable: Boolean get() = readFailed || observeFailed

    /** Local half of the proof. The displayed provider selection must also match the same read. */
    internal fun unchangedPlatform(done: ScanSession.Finished, view: PlatformLibraryView): Boolean {
        val seen = checkpoint
        val before = seen.stamp ?: return false
        val target = done.platformId ?: return false
        return started && !unavailable && uncertain == null && before.browseId != null &&
            done.sequence == seen.scanSeen + 1 && done.status is LibraryScanStatus.UpToDate &&
            seen.platformRefresh(done) == target && view.localPlatformForPublication() == target &&
            done.resetCheckpoint == before
    }

    /** Observes again, which reads again once registered; a retry alone never resets the filter. */
    fun retry() { observeTurn++ }

    /**
     * A verified Saved edit may reset now only if it is not already represented (252). Exact transaction evidence
     * replaces no newer observed generation. Missing evidence remains unavailable, never a blind latest adoption.
     */
    fun ownChange(change: ShelfChange, starting: LibraryChangeStamp?): Boolean {
        val after = change.after
        val before = change.before
        val current = checkpoint.stamp
        val generation = change.generation ?: after?.generation
        val revision = change.fieldRevision
        if (after == null && current != null && generation == current.generation && revision != null &&
            current.storeRevision >= revision) return false // This verified snapshot already contains the write.
        if (generation != null && current != null && generation != current.generation && current !== starting) {
            asks++ // A different generation was observed during the wait; no late reset/adoption.
            return false
        }
        if (after == null) {
            if (generation != null && revision != null) checkpoint = checkpoint.copy(pendingWrite = PendingFilterWrite(generation, revision))
            readFailed = true
            asks++
            return false // Keep the desired filter until the first trusted containing snapshot, not two resets.
        }
        if (before != null && before.generation == after.generation &&
            before.gameState == after.gameState) return false // No new mutation (including receipt replay).
        if (current != null) {
            if (current.generation == after.generation && current.gameState >= after.gameState) return false
            if (current.generation != after.generation && current !== starting) {
                // Observation changed generation during the write: its late snapshot has no current authority.
                asks++
                return false
            }
        }
        resetCheckpoint(after)
        return true
    }

    /** Retires older reads before a reset, retaining a dominating checkpoint rather than regressing it. */
    internal fun resetCheckpoint(stamp: LibraryChangeStamp?) {
        retire()
        asks++
        if (stamp == null) { readFailed = true; return }
        val current = checkpoint.stamp
        val covered = current != null && current.generation == stamp.generation &&
            current.gameState >= stamp.gameState && current.roots >= stamp.roots &&
            current.folderChoices >= stamp.folderChoices && current.membership >= stamp.membership &&
            current.browseClock >= stamp.browseClock && current.aliasClock >= stamp.aliasClock
        if (!covered) adopt(stamp)
        readFailed = false
    }

    /** Nothing narrows the view any more: a membership move seen meanwhile hides nothing and joins the base. */
    fun filterCleared() {
        val moved = uncertain ?: return
        uncertain = null
        checkpoint.stamp?.let { checkpoint = checkpoint.copy(stamp = it.copy(membership = moved)) }
    }

    /**
     * Retires every live observation/read at once. The adopted scalar checkpoint survives stop, scope and disposal;
     * no delayed own-change marker exists to be lost or to swallow a foreign change.
     */
    internal fun retire() { owner = Any() }

    internal fun adopt(stamp: LibraryChangeStamp) {
        checkpoint = checkpoint.copy(stamp = stamp)
        uncertain = null
        val pending = checkpoint.pendingWrite
        if (pending != null && pending.generation == stamp.generation && stamp.storeRevision >= pending.revision) {
            checkpoint = checkpoint.copy(pendingWrite = null)
        }
    }

    internal fun markUncertain(membership: Long) { uncertain = membership }

    /** Remember the selected view occurrence only for a targeted publication consumed by this open Library. */
    internal fun notePlatformRefresh(target: String?, view: PlatformLibraryView) {
        refreshedPlatform = view.takeIf { target != null && it.localPlatformForPublication() == target }
    }

    /**
     * Retiring old scan generations after publication also advances membership. A verified read of the same
     * published head with every other clock intact still describes the refreshed platform. Keep warnings for
     * other views, later scans, unverified edits and any movement outside that single clock.
     */
    internal fun observeMembership(
        now: LibraryChangeStamp,
        view: PlatformLibraryView,
        finished: ScanSession.Finished?,
        scanning: Boolean,
    ) {
        val base = checkpoint.stamp
        val published = finished?.resetCheckpoint
        val verified = !scanning && !unavailable && uncertain == null && checkpoint.pendingWrite == null &&
            view === refreshedPlatform && finished != null && finished.sequence == checkpoint.scanSeen &&
            finished.status is LibraryScanStatus.Published &&
            finished.platformId == view.localPlatformForPublication() &&
            published != null && published.browseId != null && base != null &&
            base.membership >= published.membership && now.membership > base.membership &&
            base.copy(membership = published.membership) == published &&
            now.copy(membership = published.membership) == published
        if (verified) adopt(now) else markUncertain(now.membership)
    }
}

/**
 * Watches [shelf] for committed library changes while this page is started and [active] (a scope with games; a Pages,
 * Settings or Help search reads nothing, baseline 248) and calls [onChanged] once per actual change: a successful scan
 * finish of this process or a validated stamp that differs from the one saved with the session. A targeted
 * UpToDate may keep a live title search only after verifying the local and combined views together.
 * Every new observation first registers Room's observer, whose first hint asks the verification read; later hints,
 * resume and Retry ask again. [liveActive] and [filtered] are read live after every suspension. Nothing polls, and the
 * shared store is never closed here. A malformed restored checkpoint is a cold start: [onChanged] resets to All games.
 * A change only of the content-hash and alias proofs (baseline 862's clock) calls [onProofChanged] when given: still a
 * change that reads the whole page again, never ignored (INV-852, baseline 1162).
 */
@Composable
internal fun rememberLibraryChangeWatch(shelf: LibraryShelf, active: Boolean, liveActive: () -> Boolean,
    scopeOwner: GameScopeToken, liveScopeOwner: () -> GameScopeToken, filtered: () -> Boolean,
    includeCollections: Boolean = false, includeGenres: Boolean = false, onProofChanged: (() -> Unit)? = null,
    liveChoice: () -> PlatformLibraryView, onPlatformRefresh: (String) -> Unit,
    keepTitleSearch: (UnifiedLibraryStamp) -> Boolean,
    onChanged: () -> Unit): LibraryChangeWatch {
    val lifecycle = (LocalActivity.current as? ComponentActivity)?.lifecycle
    val saved = rememberSaveable(stateSaver = FilterCheckpointSaver) { mutableStateOf(FilterCheckpoint.fresh()) }
    val watch = remember(saved) {
        LibraryChangeWatch(saved).also { it.started = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) ?: true }
    }
    val changed by rememberUpdatedState(onChanged)
    val platformChanged by rememberUpdatedState(onPlatformRefresh)
    val currentChoice by rememberUpdatedState(liveChoice)
    val keepSearch by rememberUpdatedState(keepTitleSearch)
    val proofChanged by rememberUpdatedState(onProofChanged)
    val live by rememberUpdatedState(liveActive)
    val liveScope by rememberUpdatedState(liveScopeOwner)
    val narrowed by rememberUpdatedState(filtered)
    // A checkpoint from another process compares no scan sequence; one that could not be read back starts over.
    LaunchedEffect(Unit) {
        val restored = watch.checkpoint
        if (restored.malformed) {
            watch.checkpoint = FilterCheckpoint.fresh()
            changed()
        } else if (restored.process != ScanSession.process) {
            watch.checkpoint = restored.copy(process = ScanSession.process, scanSeen = FilterCheckpoint.fresh().scanSeen)
        }
    }
    // A finish supplies its producer's pre-event reset checkpoint; no UI query or later blind adoption.
    val finished by ScanSession.finished.collectAsState()
    LaunchedEffect(finished) {
        val done = finished ?: return@LaunchedEffect
        val seen = watch.checkpoint
        if (seen.malformed || seen.process != ScanSession.process || done.sequence <= seen.scanSeen) return@LaunchedEffect
        val sameSearch = done.unified?.let { proof ->
            live() && watch.unchangedPlatform(done, currentChoice()) && keepSearch(proof)
        } == true
        watch.checkpoint = seen.copy(scanSeen = done.sequence)
        if (sameSearch) {
            // Keep the Room observer and any in-flight verification alive. An edit after this finish
            // must still reach the view even though no new scope will register a replacement observer.
            watch.notePlatformRefresh(null, currentChoice())
            watch.asks++
            SearchStabilityTrace.record { "scan_unchanged kept_title_search sequence=${done.sequence}" }
            return@LaunchedEffect
        }
        if (done.status is LibraryScanStatus.Published || done.status is LibraryScanStatus.UpToDate) {
            // If a different generation was observed after the producer snapshot, retain it and verify afresh.
            val reset = done.resetCheckpoint
            val current = watch.checkpoint.stamp
            if (reset != null && current != null && reset.generation != current.generation) {
                watch.retire(); watch.asks++
            } else watch.resetCheckpoint(reset)
            SearchStabilityTrace.record { "source_invalidation operation=scan-finish sequence=${done.sequence} alias=${reset?.aliasClock}" }
            val target = seen.platformRefresh(done)
            watch.notePlatformRefresh(target, currentChoice())
            if (target != null) platformChanged(target) else changed()
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> watch.started = true
                // Stopped: nothing in flight may act any more, before any later frame.
                Lifecycle.Event.ON_STOP -> { watch.started = false; watch.retire() }
                // A return from a game, another app or a display change: what changed meanwhile is read again.
                Lifecycle.Event.ON_RESUME -> if (live()) watch.asks++
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); watch.retire() }
    }
    // One observation per started, game-scope occurrence; leaving or re-entering retires the one before. Its first
    // hint, sent once Room has registered it, asks the verification read, so no change falls between them.
    LaunchedEffect(watch.started, active, scopeOwner, watch.observeTurn, includeCollections, includeGenres) {
        watch.retire()
        watch.observeFailed = false
        if (!watch.started || !active) return@LaunchedEffect
        val mine = watch.owner
        try {
            shelf.changeHints(includeCollections, includeGenres).collect { if (watch.owner === mine && liveScope() === scopeOwner && live()) watch.asks++ }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (watch.owner === mine && liveScope() === scopeOwner && live()) watch.observeFailed = true
        }
    }
    LaunchedEffect(watch.asks, scopeOwner) {
        val asked = watch.asks
        val mine = watch.owner
        fun current() = watch.owner === mine && liveScope() === scopeOwner && watch.asks == asked && watch.started && live()
        if (asked == 0 || !current()) return@LaunchedEffect
        // A burst of hints settles into one read; an ask replaced meanwhile is cancelled before its read starts.
        delay(HINT_SETTLE_MS)
        if (!current()) return@LaunchedEffect
        val read = resultOrNull { shelf.changeStamp() } ?: LibraryChangeRead.Unavailable
        // Retired, replaced, stopped or out of the game scopes meanwhile: this read says nothing at all.
        if (!current()) return@LaunchedEffect
        if (read !is LibraryChangeRead.Current) {
            watch.readFailed = true
            return@LaunchedEffect
        }
        watch.readFailed = false
        val base = watch.checkpoint
        val stamp = base.stamp
        val pending = base.pendingWrite
        when {
            pending != null && (pending.generation != read.stamp.generation || read.stamp.storeRevision >= pending.revision) -> {
                // First trusted containment of an acknowledged edit, or a proved generation change: reset NOW.
                // The snapshot and reset happen together; changes after it still compare normally.
                watch.checkpoint = base.copy(pendingWrite = null)
                watch.adopt(read.stamp)
                changed()
            }
            base.malformed -> Unit
            stamp == null -> watch.adopt(read.stamp)
            else -> when (read.stamp.against(stamp)) {
                LibraryChange.Changed -> {
                    watch.adopt(read.stamp)
                    val onProof = proofChanged
                    val proofs = proofOnly(read.stamp, stamp)
                    SearchStabilityTrace.record { "source_invalidation operation=room-watch proofs_only=$proofs alias_before=${stamp.aliasClock} alias_after=${read.stamp.aliasClock} browse_before=${stamp.browseId} browse_after=${read.stamp.browseId}" }
                    val target = base.platformPublication(
                        read.stamp, ScanSession.activePlatform, ScanSession.finished.value,
                    )
                    when {
                        onProof != null && proofs -> onProof()
                        target != null -> platformChanged(target)
                        else -> changed()
                    }
                }
                // Broader membership-only movement never resets; committed folder ticks already compare as Changed.
                LibraryChange.MembershipOnly -> if (narrowed()) {
                    watch.observeMembership(
                        read.stamp, currentChoice(), ScanSession.finished.value, ScanSession.running.value,
                    )
                } else watch.adopt(read.stamp)
                LibraryChange.Unchanged -> Unit
            }
        }
    }
    PublishFilterVerification(watch)
    return watch
}

/**
 * Whether [now] differs from [base] only in the content-hash and alias proof clock (and the membership clock, which never
 * resets on its own): the library's games, folders, choices and published head are the same (INV-852, baseline 1162).
 */
internal fun proofOnly(now: LibraryChangeStamp, base: LibraryChangeStamp): Boolean =
    now.aliasClock != base.aliasClock && now.copy(aliasClock = base.aliasClock).against(base) != LibraryChange.Changed

@Composable
private fun PublishFilterVerification(watch: LibraryChangeWatch) {
    if (BuildConfig.DEBUG) {
        val proof = FilterVerificationProbe.current
        if (proof != null) {
            val committed = watch.checkpoint
            SideEffect { proof.publish(committed) }
        }
    }
}

private const val CHECKPOINT_VERSION = 3
private const val CHECKPOINT_FIELDS = 15
private const val MAX_TEXT = 64
private const val HINT_SETTLE_MS = 100L
