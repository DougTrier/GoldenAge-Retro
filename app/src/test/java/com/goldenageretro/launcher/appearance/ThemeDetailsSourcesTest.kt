/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import com.goldenageretro.hardware.TalkState
import com.goldenageretro.persistence.LibraryChangeRead
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import com.goldenageretro.persistence.providers.GameProviderKind
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bounded native data proof only; real Ready queries, source removal and pixels need separate device tests. */
class ThemeDetailsSourcesTest {
    private val base = LibraryChangeStamp("details-fixture-generation", "details-fixture-head", 1, 0, 0, 0)
    private fun candidate(n: Long = 1) = ThemeDetailsCandidate(LibraryGamePreview(UUID(0, n), "gb",
        "Details source fixture $n", LibraryTitleSource.SOURCE_LABEL, false, false, false, 0, 0, 0, true),
        "Details source fixture $n")

    /** At most40 Ready reads occur at admission; later proof reads only one trusted stamp. */
    @Test fun admissionIsBoundedAndFrameProofDoesNotReadGamesAgain() = runBlocking<Unit> {
        val reads = mutableListOf<String>()
        var stamps = 0
        val proof = checkNotNull(proveThemeDetailsSources(List(100) { candidate(it.toLong()) },
            { reads += it; true }) { stamps++; LibraryChangeRead.Current(base) })
        assertEquals(40, proof.candidates.size)
        assertEquals(40, reads.size)
        assertEquals(2, stamps)
        assertTrue(proof.current())
        assertEquals(3, stamps)
        assertEquals(40, reads.size)
    }

    /** Private, hidden and nonlocal metadata never even reaches the source reader; unavailable sources are omitted. */
    @Test fun onlyEligibleReadyLocalGamesCanBecomeOfferedMetadata() = runBlocking<Unit> {
        val game = candidate()
        val invalid = listOf(game.copy(game = game.game.copy(providerKinds = listOf(GameProviderKind.ANDROID))),
            game.copy(game = game.game.copy(providerKinds = listOf(GameProviderKind.APP_SHORTCUT))),
            game.copy(game = game.game.copy(hidden = true)),
            game.copy(game = game.game.copy(hasCurrentLocalSource = false)),
            game.copy(game = game.game.copy(unavailable = true)))
        var reads = 0
        val proof = checkNotNull(proveThemeDetailsSources(invalid + listOf(candidate(2), candidate(3)),
            { reads++; it == candidate(2).game.gameId.toString() }) { LibraryChangeRead.Current(base) })
        assertEquals(2, reads)
        assertEquals(listOf(candidate(2)), proof.candidates)
    }

    /** No stable stamp, a duplicate identity or an admission race yields no reusable proof. */
    @Test fun duplicateMissingAndUnstableAdmissionNeverPublishACertificate() = runBlocking<Unit> {
        assertNull(proveThemeDetailsSources(listOf(candidate(), candidate()), { error("Duplicate source read") }) {
            LibraryChangeRead.Current(base)
        })
        assertNull(proveThemeDetailsSources(listOf(candidate()), { error("Unavailable stamp read games") }) {
            LibraryChangeRead.Unavailable
        })
        var count = 0
        assertNull(proveThemeDetailsSources(listOf(candidate()), { true }) {
            LibraryChangeRead.Current(if (count++ == 0) base else base.copy(roots = 1))
        })
    }

    /** A committed source change or an unreadable stamp invalidates a previously admitted value without a hint. */
    @Test fun everyLaterProofFencesCommittedSourceChangesAndUnavailableStamps() = runBlocking<Unit> {
        var stamp: LibraryChangeRead = LibraryChangeRead.Current(base)
        var reads = 0
        val proof = checkNotNull(proveThemeDetailsSources(listOf(candidate()), { reads++; true }) { stamp })
        stamp = LibraryChangeRead.Current(base.copy(roots = 1))
        assertFalse(proof.current())
        stamp = LibraryChangeRead.Unavailable
        assertFalse(proof.current())
        assertEquals(1, reads)
    }

    /** Errors deny the whole uncertain batch; cancellation retains coroutine semantics. */
    @Test fun sourceErrorsDenyAndCancellationIsNotAUsableCertificate() = runBlocking<Unit> {
        assertNull(proveThemeDetailsSources(listOf(candidate()), { throw IOException("fixture") }) {
            LibraryChangeRead.Current(base)
        })
        var cancelled = false
        try {
            proveThemeDetailsSources(listOf(candidate()), { throw CancellationException("fixture") }) {
                LibraryChangeRead.Current(base)
            }
        } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }

    /** The choice's small label cannot leave an unpaired high surrogate when it is shortened. */
    @Test fun longNativeChoiceLabelsKeepWholeUnicodeCharacters() {
        val title = "x".repeat(254) + "\uD83D\uDE00" + "tail"
        val shortened = detailsChoiceLabel(title)
        assertTrue(shortened.length <= 256)
        assertEquals("x".repeat(254) + "…", shortened)
        assertEquals("A game", detailsChoiceLabel("A game"))
    }

    /** Safe local choices do not grant capture of a mixed private Library, nor allow words/voice/modal content. */
    @Test fun localChoiceEligibilityKeepsWholeLibraryPrivacyAndInterruptionRefusal() {
        val private = candidate().game.copy(providerKinds = listOf(GameProviderKind.ANDROID))
        val content = ThemeLibraryContent("", false, TalkState.Idle, false, listOf(candidate(2).game, private), emptyList())
        assertTrue(content.detailsSafe())
        assertFalse(content.safe())
        assertFalse(content.copy(words = "private query").detailsSafe())
        assertFalse(content.copy(heard = true).detailsSafe())
        assertFalse(content.copy(interrupted = true).detailsSafe())
    }
}
