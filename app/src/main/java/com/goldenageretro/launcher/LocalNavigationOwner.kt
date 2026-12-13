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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.hardware.NavigationCompletion
import com.goldenageretro.hardware.NavigationIssuance
import com.goldenageretro.hardware.NavigationOrigin
import com.goldenageretro.hardware.NavigationRequestState
import com.goldenageretro.hardware.NavigationRequests
import com.goldenageretro.hardware.NavigationResult
import com.goldenageretro.hardware.NavigationTicket
import kotlinx.coroutines.delay

/** A Manual topic opened by navigation (baseline 248): one closed request, compared by identity, taken once. */
internal class ManualTopicRequest(val topicId: String)

/**
 * Where a navigation left from, in memory only and for its landing only (baseline 248): the origin page and section,
 * the admitted words, whether they were [heard] (then they are only ever restored into memory, never saved state;
 * baseline 248 C1) and the scope. Back hands the words and scope back once; nothing else is restored, never a
 * capture, a held input or an action.
 */
internal class LocalReturn(val page: String, val section: String, val query: String?, val heard: Boolean,
    val scope: LocalSearchScope, val libraryView: PlatformLibraryView? = null, val libraryPlatform: String? = null,
    // Presence is separate from nullable All. The default retains legacy callers carrying a platform marker.
    val libraryViewPresent: Boolean = libraryPlatform != null)

/**
 * The shell's navigation for its pages (baseline 248): the [projection] of the composition that made it, [current]
 * (the live projection, read at the moment of a press), [go], which revalidates a place against the live projection
 * and opens it with one closed transition, and the two always-available pages an explanation offers.
 */
internal class ShellNavigation(
    val projection: LocalProjection?,
    val current: () -> LocalProjection?,
    private val open: (LocalPlace, LocalProjection, String?, Boolean, LocalSearchScope) -> Boolean,
    val openSettings: () -> Unit,
    val openManual: () -> Unit,
    private val openPlatform: (PlatformLibraryView, String?, Boolean, LocalSearchScope, LocalReturn?) -> Boolean =
        { _, _, _, _, _ -> false },
) {
    /**
     * Opens [place], found in [from] for [query] (its provenance [heard]) in [scope], which Back hands back to the
     * origin the shell records. False, opening nothing, when [from] is no longer the current projection or the place is
     * no longer exposed or shipped.
     */
    fun go(place: LocalPlace, from: LocalProjection, query: String?, heard: Boolean, scope: LocalSearchScope): Boolean =
        open(place, from, query, heard, scope)

    /** Closed Library transition after the caller's own platform/backend fences; independent of the NAV index. */
    fun goPlatform(view: PlatformLibraryView, query: String?, heard: Boolean, scope: LocalSearchScope,
        origin: LocalReturn? = null): Boolean = openPlatform(view, query, heard, scope, origin)
}

/** The shell's navigation; null outside the shell (wiring tests), where no local lookup is offered. */
internal val LocalShellNavigation = compositionLocalOf<ShellNavigation?> { null }

/** What a library read says about words as a game title, for an explicit go-to (baseline 248). */
internal enum class TitleEvidence {
    /** A read for exactly this occurrence succeeded and no title matches the words strongly (none exist when empty). */
    NOT_A_TITLE,

    /** A title matches strongly, or the read is unavailable, failed or not this occurrence's: never proof of none. */
    MAYBE_A_TITLE,
}

/**
 * One occurrence of a local lookup (baseline 248): its words, scope, projection, heard session and [evidence] source
 * (what a title check for it must read, exactly), remembered on those and the owner's visibility epoch, so any
 * replacement, even the same words again after other words, is another object. Compared by identity only.
 */
internal class LocalOccurrence(val text: String, val scope: LocalSearchScope, val projection: LocalProjection,
    val session: Long?, val evidence: Any?)

/** A delivered lookup, with the occurrence it answers and whether it came from heard words this hold. */
internal class LocalAnswer(val occurrence: LocalOccurrence, val lookup: LocalLookup, val heard: Boolean)

/**
 * One input owner's authority (baselines 248 and 248 C1; 127's [NavigationRequests] underneath). Main thread only.
 * [latest] is the occurrence its newest composition made, set where that occurrence is remembered, so it is current
 * before any effect runs. Hidden ([hide], on stop), nothing it began is delivered and no answer is shown or admitted;
 * shown again, [epoch] moves on, so the next lookup is a new occurrence. Retired ([retire], on leaving), it never acts
 * again. Heard words use their recognizer session, which must be newer than any taken; the same heard words looked up
 * again (a new occurrence) are issued as typed and so never act by themselves.
 */
internal class LocalSearchOwner {
    private var state: NavigationRequestState = NavigationRequests.initial()
    private var latest: LocalOccurrence? = null
    var visible by mutableStateOf(true)
        private set
    var retired by mutableStateOf(false)
        private set
    var epoch by mutableIntStateOf(0)
        private set

    fun hide() {
        state = NavigationRequests.hide(state)
        visible = false
        latest = null
    }

    fun show() {
        if (!retired && !visible) {
            state = NavigationRequests.show(state)
            visible = true
            epoch++
        }
    }

    fun retire() {
        hide()
        retired = true
    }

    /** Records [occurrence] as the newest this owner made, and returns it. */
    fun made(occurrence: LocalOccurrence?): LocalOccurrence? {
        latest = occurrence
        return occurrence
    }

    /** True while [occurrence] is the newest this owner made and the owner is shown and not retired. */
    fun owns(occurrence: LocalOccurrence): Boolean = !retired && visible && latest === occurrence

    fun begin(projection: LocalProjection, session: Long?): NavigationTicket? {
        if (retired) return null
        val catalog = projection.places.catalog
        val heard = session?.let { NavigationRequests.beginHeard(state, projection.generation, catalog, it) }
        val issuance = heard?.takeIf { it is NavigationIssuance.Issued }
            ?: NavigationRequests.beginTyped(heard?.state ?: state, projection.generation, catalog)
        state = issuance.state
        return (issuance as? NavigationIssuance.Issued)?.ticket
    }

    /** [ticket]'s one result, or null when it is no longer current, the owner is hidden or the catalog changed. */
    fun complete(ticket: NavigationTicket, projection: LocalProjection, text: String, strongGameTitle: Boolean):
        NavigationResult? {
        val done = NavigationRequests.completeScalars(state, ticket, projection.generation, projection.places.catalog, text,
            strongGameTitle)
        state = done.state
        return (done as? NavigationCompletion.Delivered)?.result
    }

    /** The Library only presents explicit navigation. Voice search also presents ranked pages, settings and help. */
    suspend fun lookup(
        asked: LocalOccurrence,
        settle: Boolean,
        directOnly: Boolean,
        evidence: suspend (LocalOccurrence) -> TitleEvidence,
    ): LocalAnswer? {
        if (!owns(asked)) return null
        val direct = when (val admitted = LocalQueryAdmission.admit(asked.text)) {
            LocalAdmission.Blank -> return null
            is LocalAdmission.Refused -> return LocalAnswer(asked, LocalLookup.Refused(admitted.reason), heard = false)
            is LocalAdmission.Admitted -> admitted.direct
        }
        val ticket = begin(asked.projection, asked.session) ?: return null
        if (directOnly && !direct) {
            // Consume the voice session even when the words only name a game, so replay cannot navigate.
            state = NavigationRequests.cancel(state)
            return null
        }
        val heard = ticket.origin == NavigationOrigin.HEARD
        if (settle && !heard) delay(LOCAL_SETTLE_MS)
        val strong = direct && asked.scope == LocalSearchScope.ALL && evidence(asked) != TitleEvidence.NOT_A_TITLE
        val result = complete(ticket, asked.projection, asked.text, strong) ?: return null
        if (directOnly && result is NavigationResult.Search) return null
        val lookup = LocalLookups.interpret(asked.projection, result, asked.text, asked.scope)
        return if (owns(asked)) LocalAnswer(asked, lookup, heard) else null
    }
}

/**
 * What a screen's lookup state is at the moment of a press (baseline 248 C1), read live then, never from an older
 * callback's captures: the words, scope, heard session and evidence source in force, the shell's live projection, and
 * whether a hold is capturing words now.
 */
internal class LocalLive(val text: String, val scope: LocalSearchScope, val session: Long?, val evidence: Any?,
    val projection: LocalProjection?, val capturing: Boolean)

/**
 * A screen's local lookup now: the current [occurrence] (null with no words, in the Games scope or with no catalog),
 * its [answer] only while the owner is shown and that answer is for exactly this, its newest occurrence, and
 * [unavailable] when words are asked for but the shell has no catalog to look in.
 */
internal class LocalLookupView(val occurrence: LocalOccurrence?, val answer: LocalAnswer?, val unavailable: Boolean,
    private val owner: LocalSearchOwner) {
    /** What to show: the unavailable explanation, the current answer, or nothing yet. */
    val lookup: LocalLookup? get() = if (unavailable) LocalLookup.Unavailable else answer?.lookup

    /**
     * True when [answer] may act now: the owner is shown and not retired, it answers the owner's newest occurrence
     * (an older one never regains authority, A, B, then A again included), and [live] state read at this moment is
     * still the occurrence's own (a change not yet drawn counts), with no newer hold capturing words.
     */
    fun admits(answer: LocalAnswer, live: LocalLive): Boolean {
        val occurrence = answer.occurrence
        return owner.owns(occurrence) && !live.capturing && occurrence.text == live.text.trim() &&
            occurrence.scope == live.scope && occurrence.session == live.session &&
            occurrence.evidence == live.evidence && occurrence.projection === live.projection
    }
}

/**
 * Looks [text] up among pages, settings and help in [scope] (baseline 248): admitted first, then one request through
 * the fence; typed words settle first when [settle] (heard words arrive whole); then, only for an explicit go-to in
 * the All scope, [evidence] reads exactly the occurrence's own [evidenceSource], so a strong title keeps the game
 * search first and unavailable or stale evidence never permits a go-to. The other scopes read no games at all. The
 * answer is delivered once, for its own occurrence, and stops being shown the moment the screen is hidden or left.
 */
@Composable
internal fun rememberLocalLookup(
    text: String, scope: LocalSearchScope, session: Long?, evidenceSource: Any?,
    settle: Boolean, directOnly: Boolean = false, evidence: suspend (LocalOccurrence) -> TitleEvidence,
): LocalLookupView {
    val shell = LocalShellNavigation.current
    val projection = shell?.projection
    val owner = remember { LocalSearchOwner() }
    val context = LocalContext.current
    DisposableEffect(owner, context) {
        val lifecycle = (context as? ComponentActivity)?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) owner.hide()
            if (event == Lifecycle.Event.ON_START) owner.show()
        }
        lifecycle?.addObserver(observer)
        // Leaving retires the owner itself, not only its observer: nothing it began can act afterwards.
        onDispose {
            lifecycle?.removeObserver(observer)
            owner.retire()
        }
    }
    val words = text.trim()
    val epoch = owner.epoch
    val visible = owner.visible && !owner.retired
    val occurrence = remember(words, scope, projection, session, evidenceSource, epoch, visible, directOnly) {
        owner.made(if (words.isEmpty() || !scope.local || projection == null || !visible) null
            else LocalOccurrence(words, scope, projection, session, evidenceSource))
    }
    val answer by produceState<LocalAnswer?>(null, occurrence) {
        val asked = occurrence ?: return@produceState
        owner.lookup(asked, settle, directOnly, evidence)?.let { value = it }
    }
    val unavailable = words.isNotEmpty() && scope.local && shell != null && projection == null
    val current = answer?.takeIf { occurrence != null && it.occurrence === occurrence && owner.owns(occurrence) }
    return LocalLookupView(occurrence, current, unavailable, owner)
}

/** Typed words settle this long before a lookup, as the browser's game search does. */
private const val LOCAL_SETTLE_MS = 250L
