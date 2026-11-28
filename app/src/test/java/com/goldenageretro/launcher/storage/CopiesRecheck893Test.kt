/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import com.goldenageretro.launcher.CopyAndPlay
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline 1176, Codex's recheck of the kept-copies fixes: every planned copy checked before any is removed (06,
 * INV-893), a run's own mark in every name it makes (N1, INV-895), a copy kept in an earlier folder left as it is (N2,
 * INV-896) and Copy and play armed at the press (N3, INV-897).
 */
class CopiesRecheck893Test {
    private fun copy(id: String, pinned: Boolean = false, doc: String = "copies/$id/$id.iso", used: Long = 1) =
        GameCopy(id, id, "share", "share/$id", 10, 0, "hash", "copies", doc, used, pinned)

    @Test fun aPinOnTheSecondPlannedCopyLeavesThePlanUnmetBeforeTheFirstIsRemoved() {
        val planned = listOf(copy("a"), copy("b"))
        val pinnedB = mapOf("a" to copy("a"), "b" to copy("b", pinned = true))
        assertFalse("checked for both before either is removed", GameCopies.stillPlanned(planned) { pinnedB[it] })
        val replacedA = mapOf("a" to copy("a", doc = "copies/a/new.iso"), "b" to copy("b"))
        assertFalse(GameCopies.stillPlanned(planned) { replacedA[it] })
        val playedSince = mapOf("a" to copy("a", used = 99), "b" to null)
        assertTrue("only when it was last played may differ; one already gone is fine",
            GameCopies.stillPlanned(planned) { playedSince[it] })
    }

    @Test fun aRunMarksEveryNameItMakesAndSettlingFindsTheOriginalName() {
        val mark = GameCopies.RunMark.next()
        assertTrue(Regex("[0-9a-f]{8}").matches(mark))
        assertNotEquals("two runs, two marks", mark, GameCopies.RunMark.next())
        assertEquals("the name journaled with it", "Game.iso",
            CopySwap.originalOf("Game.iso.1a2b3c4d.previous", "Game.iso"))
        assertEquals("an entry from before names were journaled", "Game.iso",
            CopySwap.originalOf("Game.iso.previous", null))
        // INV-904 (baseline 1177): never guessed from the name's shape.
        assertEquals("track.deadbeef", CopySwap.originalOf("track.deadbeef.previous", null))
        val folder = Names("Game.iso")
        CopySwap.swap(folder, listOf("Game.iso"), listOf("Game.iso.1a2b3c4d.part" to "Game.iso"),
            ".1a2b3c4d" + CopySwap.ASIDE) { true }
        assertTrue("set aside under the run's mark", folder.log.contains("rename Game.iso>Game.iso.1a2b3c4d.previous"))
    }

    @Test fun aCopyKeptInAnEarlierFolderIsNeverSetAsideThere() {
        val kept = copy("g").copy(members = listOf(CopyFile("share/g2", "copies/g/g.bin", 4, 0, "h")))
        assertEquals(listOf("copies/g/g.iso", "copies/g/g.bin"), GameCopies.setAsideFrom(kept, "copies"))
        assertEquals("another folder: left as it is", emptyList<String>(),
            GameCopies.setAsideFrom(kept, "newer-folder"))
        assertEquals(emptyList<String>(), GameCopies.setAsideFrom(null, "copies"))
    }

    @Test fun copyAndPlayPlaysTheRunItsPressStartedOnceEvenWhenKeptBeforeTheAnswer() {
        val early = CopyAndPlay()
        assertFalse("kept before the press heard back", early.reached(7, CopyState.KEPT))
        assertTrue("its run was already kept: it plays now", early.started(7))
        val request = CopyAndPlay()
        assertFalse(request.started(8))
        assertFalse(request.reached(8, CopyState.COPYING))
        assertTrue(request.reached(8, CopyState.KEPT))
        assertFalse("once", request.reached(8, CopyState.KEPT))
        assertFalse("a failed run plays nothing", CopyAndPlay().apply { started(9) }.reached(9, CopyState.FAILED))
    }

    /** INV-905 (baseline 1177): requests by run, never one shared flag. */
    @Test fun aRefusedPressOrAnotherRunNeverTouchesARequest() {
        val request = CopyAndPlay()
        assertFalse(request.started(10))
        // A second press was refused (another copy under way): it calls nothing, so the first still plays.
        assertFalse("another run of the same game is not this press's", request.reached(11, CopyState.KEPT))
        assertTrue(request.reached(10, CopyState.KEPT))
        val other = CopyAndPlay()
        assertFalse(other.reached(12, CopyState.KEPT))
        assertFalse("a run kept before is not the run this press started", other.started(13))
    }

    /** INV-903 (baseline 1177): changes run in the order they were asked for, never a later one first. */
    @Test fun changesRunInTheOrderTheyWereAskedFor() = runBlocking {
        val presses = java.util.concurrent.Executors.newSingleThreadExecutor()
        val order = java.util.Collections.synchronizedList(mutableListOf<Int>())
        try {
            withContext(presses.asCoroutineDispatcher()) {
                // Earlier changes take longer, so any that ran side by side would finish out of order.
                (1..20).map { press ->
                    launch { GameCopies.edit { Thread.sleep(21L - press); order += press } }
                }.joinAll()
            }
        } finally {
            presses.shutdown()
        }
        assertEquals((1..20).toList(), order)
    }

    /** A copies folder whose documents are names; renames are logged. */
    private class Names(vararg names: String) : CopySwap.Docs<String> {
        val files = linkedSetOf(*names)
        val log = mutableListOf<String>()
        override fun exists(doc: String): String? = doc.takeIf { it in files }
        override fun rename(doc: String, name: String): String? {
            log += "rename $doc>$name"
            if (doc !in files || name in files) return null
            files -= doc; files += name; return name
        }
        override fun delete(doc: String): Boolean = files.remove(doc)
    }
}
