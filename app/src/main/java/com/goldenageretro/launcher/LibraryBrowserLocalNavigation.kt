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
    reload: Int,
    exclusions: Set<String>?,
    choiceView: PlatformLibraryView,
    liveWords: () -> String,
    liveTitleSource: () -> TitleSource,
    pages: LibraryBrowsePages<BrowseView>,
    pools: OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>,
    poolKey: (PlatformLibraryView, Int) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView) -> suspend () -> ShelfSearch,
): LibraryLocalNavState {
    fun liveSession(): Long? = voice.controller.heard?.takeIf { it.text == searchWords.heardWords }?.session
    val heardSession = liveSession()
    val titleSource = TitleSource(reload, exclusions, choiceView)
    val local = rememberLocalLookup(words, LocalSearchScope.ALL, heardSession, titleSource, settle = true) { occ ->
        val source = occ.evidence as? TitleSource
        val ids = source?.exclusions
        val pool = if (source == null || ids == null) null
        else pools.await(poolKey(source.choice, source.reload), poolRead(source.choice))
        val strong = if (pool == null && source != null && ids != null && pages.neverBuiltAt == source.reload) false
        else pool?.let { search -> resultOrNull { LibraryBackgroundWork.run { search.strongTitle(occ.text) } } }
        if (strong == false) TitleEvidence.NOT_A_TITLE else TitleEvidence.MAYBE_A_TITLE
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
    choiceView: PlatformLibraryView,
    reload: Int,
    exclusions: Set<String>?,
    browseLetters: Boolean,
    filterTurn: () -> Int,
    pools: OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>,
    poolKey: (PlatformLibraryView, Int) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView) -> suspend () -> ShelfSearch,
): Set<String>? {
    val lettersView = remember(choiceView, reload, exclusions, browseLetters) {
        LettersView(reload, exclusions, browseLetters, choiceView)
    }
    val letters by produceState<Pair<LettersView, Set<String>>?>(null, lettersView) {
        val asked = lettersView
        val ids = asked.exclusions
        val turn = filterTurn()
        if (!asked.shown || ids == null) return@produceState
        pools.await(poolKey(asked.choice, asked.reload), poolRead(asked.choice))
            ?.takeIf { filterTurn() == turn }?.let { value = asked to it.initials }
    }
    return letters?.takeIf { it.first === lettersView }?.second
}
