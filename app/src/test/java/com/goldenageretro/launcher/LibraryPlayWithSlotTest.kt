/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.setup.PendingPreLaunchPrompt
import com.goldenageretro.launcher.setup.PreLaunchGateDecision
import com.goldenageretro.persistence.GameProviderCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.MixedLaunchChoiceCommand
import com.goldenageretro.persistence.ProviderAction
import java.util.UUID
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, baseline 260, INV-659: the Library's one Play with sheet, its reopen note and the cores hand-over. */
class LibraryPlayWithSlotTest {
    private val reopen = mutableStateOf<String?>(null)
    private val slot = LibraryPlayWithSlot<String>(reopen)
    private val game = LibraryGamePreview(UUID(0x3000L, 1), "gbc", "Game 1", LibraryTitleSource.entries.first(),
        unavailable = false, favorite = false, hidden = false, favoriteRevision = 1, hiddenRevision = 1,
        identityLinkRevision = 1, editable = true)
    private val authority = PlayWithAuthority(Any(), "", false, LocalSearchScope.GAMES, null, 0, null, 0L)

    private fun sheet(origin: PlayWithOrigin = PlayWithOrigin.DETAILS) =
        LibraryPlayWithSheet(game, "gbc", authority, origin).also { it.job = Job() }

    private fun prompt(owns: () -> Boolean = { true }, proceed: () -> Unit) =
        PendingPreLaunchPrompt(PreLaunchGateDecision.ProceedImmediately, false, owns, proceed)

    private fun savedSheet(): LibraryPlayWithSheet {
        val owner = sheet()
        slot.open(owner)
        val empty = LaunchPreference(null, null, null, 0)
        val old = LaunchChoiceSnapshot(UUID(1, 1), 1, game.gameId.toString(), "gbc", UUID(2, 2), 1, empty, empty)
        val picked = RouteOption("chosen", "Chosen", false, "fingerprint")
        val other = RouteOption("other", "Other", false, "different")
        val choices = RouteChoices(old, listOf(picked, other), RouteChoiceReason.Unchosen)
        val command = checkNotNull(choices.command(picked, LaunchChoiceScope.Game, askEveryTime = true))
        val stored = old.copy(game = LaunchPreference(picked.routeId, picked.fingerprint, true, 1))
        val confirmed = RouteConfirmation(command, LaunchChoiceResult.Durable(stored, command.operationId))
        val provider = GameProviderCommand(old.generation, old.epoch, command.operationId, 1,
            ProviderAction.Choose(game.gameId, 1, null, 0))
        owner.mixedCommand = MixedLaunchChoiceCommand(provider, old, command)
        val saved = LibraryPlayWithState.SavedNotSent(picked, choices, confirmed)
        owner.finish(owner.begin(saved), saved)
        return owner
    }

    @Test fun chooserSetupSurvivesThePickerWithTheSameReceiptAndResumesOnlyOnce() {
        val owner = savedSheet()
        val saved = owner.state as LibraryPlayWithState.SavedNotSent
        val token = owner.token
        var starts = 0
        slot.offerForSheet(owner, PreLaunchGateDecision.ProceedImmediately, { true }) { rendered, current ->
            assertSame(token, rendered)
            assertTrue(current())
            assertSame(saved, owner.state)
            assertSame(saved.confirmation.command, owner.mixedCommand?.local)
            assertTrue(saved.confirmation.saved.snapshot.askEveryTime)
            starts++
        }
        val shown = checkNotNull(slot.prompt)
        slot.stop(keepCoreAccess = true, rebuilding = false) { error("no active dispatch") }
        assertSame(owner, slot.sheet)
        assertTrue(slot.ownsPrompt(shown))
        assertNull(slot.beginPlay())
        slot.finishPrompt(shown, true)
        slot.finishPrompt(shown, true)
        assertEquals(1, starts)
        assertSame(owner, slot.sheet)
    }

    @Test fun cancelAndRebuildNeverReplayASavedChooserOrItsPrompt() {
        val owner = savedSheet()
        fun offer() = slot.offerForSheet(owner, PreLaunchGateDecision.ProceedImmediately, { true }) { _, _ ->
            error("unexpected resume")
        }
        offer()
        val cancelled = checkNotNull(slot.prompt)
        slot.finishPrompt(cancelled, false)
        assertSame(owner, slot.sheet)
        assertTrue(owner.state is LibraryPlayWithState.SavedNotSent)
        offer()
        val replacement = checkNotNull(slot.prompt)
        slot.finishPrompt(cancelled, true)
        assertSame(replacement, slot.prompt)
        slot.stop(keepCoreAccess = true, rebuilding = true) { true }
        slot.finishPrompt(replacement, true)
        assertTrue(owner.retired)
        assertNull(slot.prompt)
        assertNull(slot.sheet)
    }

    @Test fun mixedCommandAndRenderChangesInvalidateApprovalEvenWhileFocusReturns() {
        val owner = savedSheet()
        val decision = PreLaunchGateDecision.ProceedImmediately
        slot.offerForSheet(owner, decision, { true }) { _, _ -> error("different mixed choice") }
        val shown = checkNotNull(slot.prompt)
        owner.mixedCommand = checkNotNull(owner.mixedCommand).copy()
        assertFalse(slot.ownsPrompt(shown))
        slot.finishPrompt(shown, true)
        var ownsAfterFocus: (() -> Boolean)? = null
        slot.offerForSheet(owner, decision, { true }) { _, current -> ownsAfterFocus = current }
        slot.finishPrompt(checkNotNull(slot.prompt), true)
        assertTrue(checkNotNull(ownsAfterFocus)())
        owner.begin(LibraryPlayWithState.ChoiceChanged)
        assertFalse(checkNotNull(ownsAfterFocus)())
    }

    @Test fun changedViewOrReplacedGameRetiresTheDialogEvenWhenLabelsAndIdsMatch() {
        val source = LibraryPlaySource(game, authority, PlayWithOrigin.OPTIONS, null)
        var games = listOf(game)
        var current = authority
        fun offer() = prompt({ source.matches(current, games, null) }) { error("retired game") }
        val old = offer()
        val token = checkNotNull(slot.beginPlay())
        slot.offer(token, old)
        assertTrue(slot.ownsPrompt(old))
        assertTrue(slot.dialogOpen)
        games = listOf(game.copy())
        assertFalse(slot.ownsPrompt(old))
        slot.retireStalePrompt()
        assertNull(slot.prompt)
        assertFalse(slot.dialogOpen)
        assertFalse(slot.ownsPlay(token))

        games = listOf(game)
        val next = offer()
        slot.offer(checkNotNull(slot.beginPlay()), next)
        assertTrue(slot.ownsPrompt(next))
        current = PlayWithAuthority(Any(), "", false, LocalSearchScope.GAMES, null, 0, null, 0L)
        assertFalse(slot.ownsPrompt(next))
        slot.finishPrompt(next, true)
        assertNull(slot.prompt)
        assertTrue(slot.canOpen(false, true))
    }

    @Test fun pickerKeepsTheExactDetailsOwnerAcrossStopButNotAfterClosingTheDossier() {
        val id = game.gameId.toString()
        var viewed: String? = id
        val source = LibraryPlaySource(game, authority, PlayWithOrigin.DETAILS, id)
        var starts = 0
        fun offer() = PendingPreLaunchPrompt(PreLaunchGateDecision.ProceedImmediately, true,
            { source.matches(authority, listOf(game), viewed) }) { starts++ }
        val first = offer()
        slot.offer(checkNotNull(slot.beginPlay()), first)
        slot.stop(keepCoreAccess = true, rebuilding = false) { true }
        slot.retireStalePrompt()
        assertTrue(slot.ownsPrompt(first))
        slot.finishPrompt(first, true)
        assertEquals(1, starts)

        val second = offer()
        val token = checkNotNull(slot.beginPlay())
        slot.offer(token, second)
        viewed = null
        assertFalse(slot.ownsPrompt(second))
        slot.retireStalePrompt()
        viewed = id
        slot.finishPrompt(second, true)
        assertFalse(slot.ownsPlay(token))
        assertEquals(1, starts)
    }

    @Test fun reverseCompletionAndRepeatedPromptCallbacksOnlyProceedOnceForTheLastGame() {
        var starts = 0
        val retired = checkNotNull(slot.beginPlay())
        val current = checkNotNull(slot.beginPlay())
        val a = prompt { error("stale game") }
        val b = prompt { starts++ }
        slot.offer(retired, a)
        assertNull(slot.prompt)
        slot.offer(current, b)
        slot.offer(retired, a)
        slot.finishPrompt(a, true)
        assertSame(b, slot.prompt)
        assertFalse(slot.canOpen(false, true))
        assertNull(slot.beginPlay())
        slot.finishPrompt(b, true)
        slot.finishPrompt(b, true)
        assertNull(slot.prompt)
        assertEquals(1, starts)
        assertTrue(slot.ownsPlay(current))
        slot.open(sheet())
        assertFalse(slot.ownsPlay(current))
    }

    @Test fun stopRetiresPendingReadsButAllowsTheOwnedControllerPickerToReturn() {
        val prompt = prompt { error("unexpected play") }
        val stale = checkNotNull(slot.beginPlay())
        slot.stop(keepCoreAccess = true, rebuilding = false) { true }
        slot.offer(stale, prompt)
        assertNull(slot.prompt)
        val current = checkNotNull(slot.beginPlay())
        slot.offer(current, prompt)
        slot.stop(keepCoreAccess = true, rebuilding = false) { true }
        assertSame(prompt, slot.prompt)
        assertTrue(slot.dialogOpen)
        slot.finishPrompt(prompt, false)
        assertNull(slot.prompt)
        assertFalse(slot.dialogOpen)
        assertFalse(slot.ownsPlay(current))
        slot.finishPrompt(prompt, true)
    }

    @Test fun disposedViewCannotProceedOrRetireAReplacementPrompt() {
        val old = prompt { error("old prompt") }
        val next = prompt { error("new prompt") }
        slot.offer(checkNotNull(slot.beginPlay()), old)
        slot.stop(keepCoreAccess = true, rebuilding = true) { true }
        assertNull(slot.prompt)
        slot.offer(checkNotNull(slot.beginPlay()), next)
        slot.finishPrompt(old, true)
        assertSame(next, slot.prompt)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        slot.finishPrompt(next, true)
        assertNull(slot.prompt)
    }

    @Test
    fun oneSheetAtATimeAndNothingWhileHandingOver() {
        assertTrue(slot.canOpen(selecting = false, started = true))
        assertFalse("nothing opens on a stopped page", slot.canOpen(selecting = false, started = false))
        assertFalse("nothing opens while selecting", slot.canOpen(selecting = true, started = true))
        val first = sheet()
        slot.open(first)
        assertTrue(slot.dialogOpen)
        assertFalse("a second sheet never opens over the first", slot.canOpen(selecting = false, started = true))
        slot.handToCoreAccess(first, "cores")
        assertFalse(slot.dialogOpen)
        assertNull(slot.sheet)
        assertFalse("the hand-over owns the page", slot.canOpen(selecting = false, started = true))
    }

    @Test
    fun onlyASheetFromTheDetailsIsReopened() {
        val fromDetails = sheet(PlayWithOrigin.DETAILS)
        slot.open(fromDetails)
        assertEquals(game.gameId.toString(), reopen.value)
        assertFalse("not while the sheet is still open", slot.reopensFor(game.gameId.toString()))
        slot.stop(keepCoreAccess = false, rebuilding = true) { true }
        assertTrue("a view rebuilt by Android opens it again", slot.reopensFor(game.gameId.toString()))
        slot.open(sheet(PlayWithOrigin.OPTIONS))
        assertNull("a sheet from the options dialog is not reopened", reopen.value)
    }

    @Test
    fun aStopRetiresTheSheetAndForgetsItUnlessRebuilding() {
        val open = sheet()
        slot.open(open)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        assertNull(slot.sheet)
        assertTrue(open.retired)
        assertTrue("its unsent work is cancelled", open.job!!.isCancelled)
        assertFalse(slot.owns(open))
        assertNull("an ordinary stop forgets the reopen note", reopen.value)
    }

    @Test
    fun anAcceptedLaunchKeepsFinishingThroughAStopOrClose() {
        val stopped = sheet()
        slot.open(stopped)
        slot.stop(keepCoreAccess = false, rebuilding = false) { false }
        assertTrue(stopped.retired)
        assertFalse("an accepted handoff keeps finishing", stopped.job!!.isCancelled)
        val closed = sheet()
        slot.open(closed)
        assertTrue(slot.close(closed) { false })
        assertFalse(closed.job!!.isCancelled)
    }

    @Test
    fun theDispatchCheckIsAskedOnlyWithASheetOpen() {
        var asked = 0
        slot.stop(keepCoreAccess = false, rebuilding = false) { asked++; true }
        assertEquals("no sheet, no question", 0, asked)
        val open = sheet()
        assertFalse("closing a sheet that is not open asks nothing", slot.close(open) { asked++; true })
        assertEquals(0, asked)
        slot.open(open)
        slot.stop(keepCoreAccess = false, rebuilding = false) { asked++; true }
        assertEquals(1, asked)
    }

    @Test
    fun onlyTheOpenSheetCloses() {
        val older = sheet()
        slot.open(older)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        val newer = sheet()
        slot.open(newer)
        assertFalse("an older sheet's close changes nothing", slot.close(older) { true })
        assertSame(newer, slot.sheet)
        assertTrue(slot.close(newer) { true })
        assertNull(slot.sheet)
        assertNull(reopen.value)
    }

    @Test
    fun theHandOverSurvivesOnlyAStopThatKeepsIt() {
        val open = sheet()
        slot.open(open)
        slot.handToCoreAccess(open, "cores")
        assertTrue(open.retired)
        assertTrue(open.job!!.isCancelled)
        slot.stop(keepCoreAccess = true, rebuilding = false) { true }
        assertEquals("a page stop keeps the picker's request", "cores", slot.coreAccess)
        slot.stop(keepCoreAccess = false, rebuilding = false) { true }
        assertNull(slot.coreAccess)
    }

    @Test
    fun onlyTheCurrentHandOverEnds() {
        slot.handToCoreAccess(sheet(), "first")
        slot.handToCoreAccess(sheet(), "second")
        assertFalse("an older request's result changes nothing", slot.endCoreAccess("first"))
        assertEquals("second", slot.coreAccess)
        assertTrue(slot.endCoreAccess("second"))
        assertNull(slot.coreAccess)
    }
}
