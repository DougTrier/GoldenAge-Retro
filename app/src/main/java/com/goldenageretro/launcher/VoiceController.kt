/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.goldenageretro.hardware.ShownResults
import com.goldenageretro.hardware.VoiceChoice
import com.goldenageretro.hardware.VoiceChoiceState
import com.goldenageretro.hardware.VoiceChoiceStep
import com.goldenageretro.hardware.VoiceDecision
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.persistence.SearchPool
import com.goldenageretro.persistence.SearchIntent
import com.goldenageretro.persistence.SearchQuery
import com.goldenageretro.persistence.GenreSearchCoverage
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.pluralStringResource
import com.goldenageretro.persistence.SearchResult
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalConfiguration
import com.goldenageretro.hardware.NetworkChoice
import androidx.compose.foundation.gestures.PressGestureScope
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.launch.LaunchOutcome
import com.goldenageretro.launcher.launch.LaunchTarget
import com.goldenageretro.launcher.launch.OptionsOutcome
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.TalkEffect
import com.goldenageretro.hardware.TalkFailure
import com.goldenageretro.hardware.TalkSession
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.hardware.TalkStep
import com.goldenageretro.hardware.Unavailability
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchInterpreter
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.persistence.LibraryBackgroundBusyException
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryPlatformFilter
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibraryPlatformRefusal
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryEffectiveVoiceRead
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.persistence.SearchMatcher
import com.goldenageretro.persistence.SearchPage
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import java.text.NumberFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the heard text found: the same search typed text will use (INV-164, INV-166). */
internal sealed interface VoiceOutcome {
    /**
     * [all] is every match, numbered through the list; [page] is its first page (the typed-search shape).
     * [returned]: the one game the user came back from, found again by its stable identity — not a search and not
     * the earlier list. [genres]: for a genre search, how many games in its scope have no genre details, worked out
     * from the same library read as [all] (baseline 118).
     */
    data class Results(val page: SearchPage, val all: List<SearchResult> = page.results, val returned: Boolean = false,
        val genres: GenreSearchCoverage.Coverage = GenreSearchCoverage.Coverage.NotAsked) : VoiceOutcome
    data object NoLibrary : VoiceOutcome
    data object Unavailable : VoiceOutcome
    /** The returned game is missing, hidden, listed twice or on another platform now: nothing replaces it. */
    data object ReturnMissing : VoiceOutcome
}

/**
 * A voice launch the user came back from, by its stable identity only (INV-21, INV-162; baseline 116): never what
 * was said, a title, the list it was chosen from, or anything derived from them. Small enough for saved state.
 */
internal data class VoiceReturn(val launchId: String, val gameId: String, val platformId: String)

/** Saved state holds the three identifiers and nothing else. */
internal val VoiceReturnSaver: Saver<VoiceReturn?, ArrayList<String>> = Saver(
    save = { value -> value?.let { arrayListOf(it.launchId, it.gameId, it.platformId) } },
    restore = { saved -> saved.takeIf { it.size == 3 }?.let { VoiceReturn(it[0], it[1], it[2]) } },
)

/**
 * Voice search's steps outside its composition (baselines 114 and 116): what is shown for a spoken choice, finding a
 * returned game again, acting on a spoken decision, and moving a controller's focus to a row once that row exists.
 * The screen keeps all of its own state; each step changes it only through the functions it is given.
 */
internal object VoiceSteps {
    /** Frames to wait for a newly shown row to be composed before a controller's focus can move to it. */
    private const val FOCUS_FRAMES = 10

    /** Pure: the numbered list now shown, as [VoiceChoice] binds a spoken choice to it; null with no results. */
    fun shown(outcome: VoiceOutcome?, occurrence: Long, highlighted: String?): ShownResults? =
        (outcome as? VoiceOutcome.Results)?.all?.takeIf { it.isNotEmpty() }?.map { it.game.gameId }
            ?.let { ids -> ShownResults(occurrence, ids, highlighted?.takeIf { it in ids }) }

    /**
     * [VoiceChoice.heard] for one hold's final words ([heard]): the search's own strong-title policy over [pool], the
     * list [shown] now (compared with the hold's capture) and the rows visible in [list] (baseline 114).
     */
    fun decide(state: VoiceChoiceState, heard: HeardWords, pool: SearchPool, shown: ShownResults?,
        list: LazyListState, offset: Int = 0): VoiceChoiceStep =
        VoiceChoice.heard(state, heard.session, heard.text, SearchInterpreter.isStrongTitle(heard.text, pool), shown,
            // Legacy callers supply a bare game list. The headed screen restricts observations to real game rows.
            lastSeen(list, offset, if (offset == 0) Int.MAX_VALUE else shown?.ids?.size ?: 0))

    /**
     * The search hint for a library read as [games]: a general genre invitation only once a visible game has genre
     * details of its own; otherwise games and systems only. Never names a particular genre (baseline 118; INV-332).
     */
    fun hint(games: List<SearchGame>): Int =
        if (GenreSearchCoverage.known(games)) R.string.voice_say_genres else R.string.voice_say

    /** The talk panel's line with no question open: the [words] searched, or the [hint] for the library read. */
    @Composable
    fun said(words: String?, games: List<SearchGame>): String =
        words?.let { stringResource(R.string.voice_you_said, it) } ?: stringResource(hint(games))

    /** The logical index of the last fully visible row of [list], or -1: what "more" reveals after. */
    fun lastSeen(list: LazyListState, offset: Int = 0,
        gameCount: Int = Int.MAX_VALUE): Int = list.layoutInfo.let { layout ->
        val index = layout.visibleItemsInfo.lastOrNull {
            it.index.toLong() - offset in 0L until gameCount.toLong() &&
                it.offset + it.size <= layout.viewportEndOffset
        }?.index ?: -1
        if (index >= offset) index - offset else -1
    }

    /**
     * Pure: the returned game in the current library by its exact stable ID and platform only. Missing, hidden,
     * listed more than once or on another platform is [VoiceOutcome.ReturnMissing]: no title, near or first-game
     * fallback, and a hidden game stays hidden. A library that cannot be read keeps its own truthful outcome.
     */
    fun returnOutcome(read: SearchLibraryRead, target: VoiceReturn): VoiceOutcome = when (read) {
        is SearchLibraryRead.Ready -> read.games.filter { it.gameId == target.gameId }.singleOrNull()
            ?.takeIf { !it.hidden && it.platformId == target.platformId }
            ?.let { game ->
                val result = SearchResult(game, 0, 1)
                val query = SearchQuery(SearchIntent.Find, "", emptySet(), emptySet(), "")
                VoiceOutcome.Results(SearchPage(query, listOf(result), 0, 1), listOf(result), returned = true)
            } ?: VoiceOutcome.ReturnMissing
        SearchLibraryRead.NoLibrary -> VoiceOutcome.NoLibrary
        SearchLibraryRead.Unavailable -> VoiceOutcome.Unavailable
    }

    /**
     * Finds the returned game again for a fresh Voice search (baseline 116). [read]s the library and, only while
     * [current] holds (no newer search, cancel, hiding or return since), [show]s what was found; [show] gives back the
     * game when there is one. Then the list goes to its [top] and, while the focus [key] it then has stands, [focus]
     * moves a controller to the game's row once composed. Never searches, speaks for the user or launches; a stale read
     * is simply dropped.
     */
    suspend fun restore(target: VoiceReturn, read: suspend () -> SearchLibraryRead, current: () -> Boolean,
        show: (SearchLibraryRead, VoiceOutcome) -> SearchGame?, top: suspend () -> Unit, key: () -> FocusKey,
        focus: () -> Boolean) {
        val library = read()
        val game = (if (current()) show(library, returnOutcome(library, target)) else null) ?: return
        // Authorized now, before the scroll can suspend: anything that happens during it is a newer operation.
        val start = key()
        top()
        focusWhenComposed(start, key, game, focus)
    }

    /**
     * A spoken [decision] on the rows [shown] now (baseline 114): a [search], the shared [choose] of one game,
     * [reveal]ing a row ("more"; it then takes a controller's focus once composed) or [close]ing the list ("cancel").
     * Anything else does nothing.
     */
    suspend fun act(decision: VoiceDecision, shown: VoiceOutcome?, search: () -> Unit, choose: (SearchGame) -> Unit,
        reveal: (SearchGame) -> Unit, scroll: suspend (Int) -> Unit, close: () -> Unit, key: () -> FocusKey,
        focus: () -> Boolean) {
        val rows = (shown as? VoiceOutcome.Results)?.all.orEmpty()
        when (decision) {
            VoiceDecision.Search -> search()
            is VoiceDecision.Choose -> rows.firstOrNull { it.game.gameId == decision.id }?.game?.let(choose)
            is VoiceDecision.Reveal -> rows.indexOfFirst { it.game.gameId == decision.id }.takeIf { it >= 0 }
                ?.let { index ->
                    val game = rows[index].game
                    reveal(game)
                    // Authorized with the revealed row selected, before the scroll can suspend (116 C1).
                    val start = key()
                    scroll(index)
                    focusWhenComposed(start, key, game, focus)
                }
            VoiceDecision.Close -> close()
            VoiceDecision.AtEnd, VoiceDecision.Ignore -> Unit
        }
    }

    /**
     * Moves a controller's focus to [game]'s row once that row is composed, trying after each frame, but only while
     * the [start] key captured when the move was authorized (before any scroll) still stands: the same list, the same
     * operation, [game] still selected and a controller still in use. A newer search, cancel, hide, return or
     * selection, or a switch to touch, ends it, including one made while the scroll was suspended (116 C1).
     */
    internal suspend fun focusWhenComposed(start: FocusKey, key: () -> FocusKey, game: SearchGame,
        focus: () -> Boolean) {
        if (!start.keyboard || start.selected != game.gameId || key() != start) return
        repeat(FOCUS_FRAMES) {
            withFrameNanos { }
            if (key() != start || requested(focus)) return
        }
    }

    /**
     * [focus] once. Until the row is composed its FocusRequester has no focus target, which Compose reports with an
     * IllegalStateException: that alone means "not yet" (false). Cancellation, itself an IllegalStateException, and
     * every other failure propagate.
     */
    private fun requested(focus: () -> Boolean): Boolean = try {
        focus()
    } catch (notAttached: IllegalStateException) {
        if (notAttached is CancellationException) throw notAttached
        false
    }
}

/**
 * Who may still move a controller's focus to a shown row: the list shown ([list], its occurrence), the operation
 * ([operation]; moved on by a new search, cancel, hide or return), the [selected] game's ID and whether a controller is
 * in use. Any change ends a delayed focus move. In memory only; holds no words.
 */
internal data class FocusKey(val list: Long, val operation: Int, val selected: String?, val keyboard: Boolean)

/**
 * Pure: heard text plus the library read give the outcome shown, with what that same read says about any genre
 * asked for (baseline 118), so a count can never belong to another search or an older read.
 */
internal fun voiceSearch(heard: String, read: SearchLibraryRead): VoiceOutcome = when (read) {
    is SearchLibraryRead.Ready -> SearchInterpreter.parse(heard, SearchPool(read.games)).let { query ->
        VoiceOutcome.Results(SearchMatcher.page(query, read.games), SearchMatcher.all(query, read.games),
            genres = GenreSearchCoverage.of(query, read.games))
    }
    SearchLibraryRead.NoLibrary -> VoiceOutcome.NoLibrary
    SearchLibraryRead.Unavailable -> VoiceOutcome.Unavailable
}

/** Final words and the talk session that heard them; kept in memory only (INV-162). */
internal data class HeardWords(val session: Long, val text: String)

/** Effective process choice; explicit network approval is restored from this device's private receipt (417). */
internal var sessionChoice by mutableStateOf(NetworkChoice.Unasked)
internal val consentChoiceOwner = Any()
internal var consentChoiceRevision = 0L

/** Holds the talk state machine and applies its effects to the recognizer. */
internal class VoiceController(
    context: Context,
    private val clock: () -> Long,
    private val sink: ((TalkEffect) -> Unit)?,
    inputCheck: (() -> VoiceInput)? = null,
) {
    private val networkConsent = NetworkSpeechConsent(context.noBackupFilesDir)
    init {
        synchronized(consentChoiceOwner) {
            if (sessionChoice == NetworkChoice.Unasked) sessionChoice = networkConsent.read()
        }
    }
    var talk by mutableStateOf<TalkState>(TalkState.Idle)
        private set
    // Accepted approval survives process loss. Not now remains the current process's refusal; Voice Off still wins.
    var choice: NetworkChoice
        get() = sessionChoice
        set(value) { synchronized(consentChoiceOwner) { sessionChoice = value; consentChoiceRevision++ } }

    /** No capture here. A later answer wins over an approval completing for a retired question. */
    suspend fun rememberNetworkApproval(): Boolean {
        val expected = synchronized(consentChoiceOwner) { consentChoiceRevision }
        return withContext(Dispatchers.IO) {
            if (!networkConsent.approve()) false else synchronized(consentChoiceOwner) {
                if (expected != consentChoiceRevision) false else {
                    sessionChoice = NetworkChoice.Accepted
                    consentChoiceRevision++
                    true
                }
            }
        }
    }
    private var next = 1L
    /** Changes whenever another capture begins, even if its words have already arrived (baseline251 root C3). */
    val captureRevision: Long get() = next
    /**
     * The latest final words with the session that heard them: the same words in a later hold count again, once each.
     */
    var heard by mutableStateOf<HeardWords?>(null)
        private set
    val capture = VoiceCapture(context, ::deliver, { id, failure -> step(TalkSession.error(talk, next, id,
        failure)) }, inputCheck)

    /** A final result through the session check (INV-163); the wiring tests deliver theirs through this same path. */
    fun deliver(session: Long, text: String) {
        val before = talk
        step(TalkSession.result(talk, next, session, text))
        val now = talk
        if (now is TalkState.Heard && (before is TalkState.Listening ||
            before is TalkState.Finishing)) heard = HeardWords(session, now.text)
    }

    fun step(step: TalkStep) {
        talk = step.state; next = step.nextSession
        step.effects.forEach { sink?.invoke(it) ?: capture.apply(it) }
    }
    fun press(permitted: Boolean, recognizer: Recognizer, input: VoiceInput) =
        step(TalkSession.press(talk, next, clock(), permitted, recognizer, choice, input))
    fun release() = step(TalkSession.release(talk, next, clock()))
    fun tick() = step(TalkSession.tick(talk, next, clock()))
    fun cancel() = step(TalkSession.cancel(talk, next))
    /** Microphone source disconnected while capturing: retire session, reject late results, and show refusal. */
    fun disconnectMicrophone(reason: Unavailability = Unavailability.NoMicrophone) {
        val open = (talk as? TalkState.Listening)?.session ?: (talk as? TalkState.Finishing)?.session
        if (open != null) {
            step(TalkStep(TalkState.Unavailable(reason), listOf(TalkEffect.Cancel(open)), next))
        }
    }
    /** Device observation supervision failed: retire active capture and show unknown refusal. */
    fun supervisionFailed() {
        val open = (talk as? TalkState.Listening)?.session ?: (talk as? TalkState.Finishing)?.session
        if (open != null) {
            step(TalkStep(TalkState.Unavailable(Unavailability.MicrophoneUnknown), listOf(TalkEffect.Cancel(open)),
                next))
        }
    }
    /** Leaves a message state; never touches an open microphone. */
    fun dismiss() { if (talk !is TalkState.Listening && talk !is TalkState.Finishing) talk = TalkState.Idle }
}
