/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.goldenageretro.hardware.TalkState
import com.goldenageretro.persistence.LibraryBackgroundWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only a current, successful negative match may allow a direct navigation command. */
internal suspend fun libraryTitleEvidence(isCurrent: () -> Boolean, strongTitle: () -> Boolean): TitleEvidence {
    if (!isCurrent()) return TitleEvidence.MAYBE_A_TITLE
    val strong = resultOrNull {
        LibraryBackgroundWork.run { withContext(Dispatchers.Default) { strongTitle() } }
    }
    return if (strong == false && isCurrent()) TitleEvidence.NOT_A_TITLE else TitleEvidence.MAYBE_A_TITLE
}

/** Local pages/settings/help lookup state & submit handler owned by [LibraryBrowser]. */
@Stable
internal class LibraryLocalNavState(
    val lookupReady: Boolean,
    val section: LocalSection,
    val localShown: Boolean,
    val onSubmit: () -> Unit,
    val onClearRefused: () -> Unit,
)

/** Wires local navigation lookup, heard go-to auto-opening, and keyboard submit for [LibraryBrowser]. */
@Composable
internal fun rememberLibraryLocalNavState(
    words: String,
    searchWords: LibrarySearchWords,
    searchScope: LocalSearchScope,
    voice: TalkHold,
    exclusions: Set<String>?,
    liveWords: () -> String,
    liveTitleSource: () -> TitleSource,
    pages: LibraryBrowsePages<BrowseView>,
    pools: OwnedPreparation<LibrarySearchKey, ShelfSearch>,
    poolKey: LibrarySearchKey,
    poolRead: (PlatformLibraryView) -> suspend () -> ShelfSearch,
): LibraryLocalNavState {
    fun liveSession(): Long? = voice.controller.heard?.takeIf { it.text == searchWords.heardWords }?.session
    val heardSession = liveSession()
    val titleSource = TitleSource(poolKey, exclusions)
    val local = rememberLocalLookup(
        words, LocalSearchScope.ALL, heardSession, titleSource, settle = true, directOnly = true,
    ) { occ ->
        fun current() = occ.text == liveWords().trim() && occ.session == liveSession() &&
            occ.evidence == liveTitleSource()
        if (exclusions == null || !current()) return@rememberLocalLookup TitleEvidence.MAYBE_A_TITLE
        val pool = pools.await(poolKey, poolRead(poolKey.view))
        when {
            pool != null -> libraryTitleEvidence(::current) { pool.strongTitle(occ.text) }
            pages.neverBuiltAt == poolKey.reload && current() -> TitleEvidence.NOT_A_TITLE
            else -> TitleEvidence.MAYBE_A_TITLE
        }
    }
    val shell = LocalShellNavigation.current
    var refusedFor by remember { mutableStateOf<LocalOccurrence?>(null) }
    fun openLocal(row: LocalRow, answer: LocalAnswer) {
        val navigation = shell ?: return
        val talking = voice.controller.talk.let { it is TalkState.Listening || it is TalkState.Finishing }
        val live = LocalLive(
            liveWords(), LocalSearchScope.ALL, liveSession(), liveTitleSource(), navigation.current(), talking,
        )
        if (!local.admits(answer, live)) return
        voice.controller.cancel()
        val admitted = (LocalQueryAdmission.admit(live.text) as? LocalAdmission.Admitted)?.text
        if (!navigation.go(row.place, answer.occurrence.projection, admitted, searchWords.isHeard, searchScope)) {
            refusedFor = answer.occurrence
        }
    }
    val delivered = local.answer
    LaunchedEffect(delivered) {
        val answer = delivered ?: return@LaunchedEffect
        val goTo = answer.lookup as? LocalLookup.GoTo ?: return@LaunchedEffect
        if (answer.heard) openLocal(goTo.row, answer)
    }
    val section = LocalSection(
        local.lookup?.takeUnless { it is LocalLookup.Hits || it is LocalLookup.Unavailable },
        typedGoTo = local.answer?.heard == false,
        refused = refusedFor != null && refusedFor === local.occurrence,
        onOpen = { row -> local.answer?.let { openLocal(row, it) } },
        onSettings = { shell?.openSettings() },
        onManual = { shell?.openManual() },
        platforms = null,
    )
    return LibraryLocalNavState(
        lookupReady = local.lookup != null,
        section = section,
        localShown = section.entries.isNotEmpty(),
        onSubmit = {
            val answer = local.answer
            if (answer != null) (answer.lookup as? LocalLookup.GoTo)?.let { openLocal(it.row, answer) }
        },
        onClearRefused = { refusedFor = null },
    )
}

/** Reads the set of non-empty jump initials for browse-mode letter selection. */
@Composable
internal fun rememberBrowseLettersWithGames(
    exclusions: Set<String>?,
    browseLetters: Boolean,
    filterTurn: () -> Int,
    pools: OwnedPreparation<LibrarySearchKey, ShelfSearch>,
    poolKey: LibrarySearchKey,
    livePoolKey: () -> LibrarySearchKey,
    poolRead: (PlatformLibraryView) -> suspend () -> ShelfSearch,
): Set<String>? {
    // A title, selection or genre refresh can retire a pending pool without changing the visible filter.
    val lettersView = remember(poolKey, exclusions, browseLetters) {
        LettersView(poolKey, exclusions, browseLetters)
    }
    val letters by produceState<Pair<LettersView, Set<String>>?>(null, lettersView) {
        val asked = lettersView
        val ids = asked.exclusions
        val turn = filterTurn()
        fun current() = filterTurn() == turn && livePoolKey() == asked.poolKey
        if (!asked.shown || ids == null || !current()) return@produceState
        val pool = pools.await(asked.poolKey, poolRead(asked.poolKey.view)) ?: return@produceState
        if (!current()) return@produceState
        val initials = pool.initials.read() ?: return@produceState
        if (current()) value = asked to initials
    }
    return letters?.takeIf { it.first === lettersView }?.second
}
