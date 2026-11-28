/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureRetireResult
import com.goldenageretro.persistence.LibraryCaptureHistoryRead
import com.goldenageretro.persistence.LibraryFavoriteJobsRead
import com.goldenageretro.persistence.LibraryFavoriteSnapshot
import com.goldenageretro.persistence.LibraryFavoriteState
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCaptureRetireCommand
import com.goldenageretro.persistence.LibraryCaptureState
import com.goldenageretro.persistence.LibraryFavoriteStart
import com.goldenageretro.persistence.LibraryFavoriteResult
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryPlatformRead
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real small-library Add all and safe scoped job/capture history controls; original826 regression is untouched. */
@RunWith(AndroidJUnit4::class)
class BulkHistory827Test {
    @get:Rule val ui827 = createAndroidComposeRule<MainActivity>()
    private val context827 = InstrumentationRegistry.getInstrumentation().targetContext
    private val shelf827: LibraryShelf = LibraryShelf.open(context827)
    private fun word827(id827: Int): String = context827.getString(id827)

    private fun jobs827(): List<LibraryFavoriteSnapshot> = runBlocking {
        val read827 = shelf827.bulkFavorites().jobs()
        check(read827 is LibraryFavoriteJobsRead.Ready && read827.next == null)
        read827.jobs
    }

    private fun favorites827(): Set<UUID> = runBlocking {
        LibraryShelf.every(context827, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null).map { it.gameId }.toSet()
    }

    private fun captures827(): Set<UUID> = runBlocking {
        val query827 = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            ui827.activity.resources.configuration.locales[0].toLanguageTag(), LibraryGameQuery.Order.Title).forUnified()
        val key827 = query827.context(UUID.nameUUIDFromBytes(query827.specification.toByteArray(Charsets.UTF_8)))
        val read827 = shelf827.bulkCapture().history(key827)
        check(read827 is LibraryCaptureHistoryRead.Ready && read827.next == null)
        read827.captures.map { it.operationId }.toSet()
    }

    private fun press827(text827: String) {
        val target827 = hasText(text827) and hasClickAction()
        ui827.waitUntil(15000) { ui827.onAllNodes(target827).fetchSemanticsNodes().isNotEmpty() }
        val control827 = ui827.onAllNodes(target827).onFirst()
        if (!control827.isDisplayed()) control827.performScrollTo()
        control827.assertIsDisplayed().performClick()
        ui827.waitForIdle()
    }

    private fun select827() {
        val play827 = hasContentDescription(context827.getString(R.string.card_play_game, ""), substring = true)
        ui827.waitUntil(15000) {
            ui827.onAllNodes(play827).fetchSemanticsNodes().isNotEmpty() &&
                ui827.onAllNodes(hasText(word827(R.string.favorite266_jobs))).fetchSemanticsNodes().isEmpty()
        }
        ui827.waitForIdle()
        val card827 = hasContentDescription(context827.getString(R.string.browser_open_game, ""), substring = true)
        ui827.onAllNodes(card827).onFirst().performTouchInput { longClick(center) }
        press827(word827(R.string.batch_select))
    }

    private fun add827(): Triple<LibraryFavoriteSnapshot, LibraryFavoriteSnapshot, Set<UUID>> {
        select827()
        val card827 = hasContentDescription(context827.getString(R.string.browser_open_game, ""), substring = true)
        ui827.onAllNodes(card827).onFirst().performClick()
        press827(word827(R.string.favorite266_add_selected))
        ui827.waitUntil(15000) { jobs827().singleOrNull()?.state == LibraryFavoriteState.Complete }
        val first827 = jobs827().single()
        assertEquals(1L, first827.counts.added)
        val before827 = favorites827(); assertEquals(1, before827.size)
        select827()
        press827(word827(R.string.selection266_clear))
        val none827 = context827.resources.getQuantityString(R.plurals.batch_selected, 0, "0")
        ui827.waitUntil(15000) { ui827.onAllNodes(hasText(none827)).fetchSemanticsNodes().isNotEmpty() }
        press827(context827.getString(R.string.favorite266_add_all, "3"))
        ui827.waitUntil(15000) {
            val new827 = jobs827().filter { it.jobId != first827.jobId }
            new827.size == 1 && new827.single().state == LibraryFavoriteState.Complete
        }
        val all827 = jobs827().single { it.jobId != first827.jobId }
        assertEquals(3L, all827.expectedCount)
        assertEquals(3L, all827.counts.processed)
        assertEquals(2L, all827.counts.added)
        assertEquals(1L, all827.counts.alreadyFavorite)
        assertEquals(3, favorites827().size)
        return Triple(first827, all827, before827)
    }

    private fun undoRetire827(first827: LibraryFavoriteSnapshot, all827: LibraryFavoriteSnapshot, old827: Set<UUID>) {
        select827(); press827(word827(R.string.favorite266_jobs))
        press827(context827.getString(R.string.favorite266_job, all827.jobId.toString()))
        press827(word827(R.string.favorite266_undo))
        ui827.waitUntil(15000) { jobs827().any { it.jobId == all827.jobId && it.state == LibraryFavoriteState.Undone } }
        assertEquals(2L, jobs827().single { it.jobId == all827.jobId }.counts.undone)
        assertEquals(old827, favorites827())
        press827(word827(R.string.favorite274_forget_history))
        val keep827 = word827(R.string.favorite274_cancel_confirm)
        ui827.waitUntil(5000) { ui827.onAllNodes(hasText(keep827) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        press827(keep827)
        assertEquals(setOf(first827.jobId, all827.jobId), jobs827().map { it.jobId }.toSet())
        press827(word827(R.string.favorite274_forget_history))
        press827(word827(R.string.favorite274_confirm_forget))
        ui827.waitUntil(15000) { jobs827().map { it.jobId } == listOf(first827.jobId) }
        assertEquals(first827, jobs827().single())
        assertEquals(old827, favorites827())
        press827(word827(R.string.favorite266_close))
    }

    private fun forget827(first827: LibraryFavoriteSnapshot, all827: LibraryFavoriteSnapshot, old827: Set<UUID>) {
        select827(); press827(word827(R.string.capture276_history))
        press827(context827.getString(R.string.capture276_capture, all827.captureId.toString()))
        press827(word827(R.string.capture276_forget))
        val keep827 = word827(R.string.capture276_cancel_confirm)
        ui827.waitUntil(5000) { ui827.onAllNodes(hasText(keep827) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        press827(keep827)
        assertEquals(setOf(first827.captureId, all827.captureId), captures827())
        press827(word827(R.string.capture276_forget))
        press827(word827(R.string.capture276_confirm_forget))
        ui827.waitUntil(15000) { captures827() == setOf(first827.captureId) }
        press827(context827.getString(R.string.capture276_capture, first827.captureId.toString()))
        press827(word827(R.string.capture276_forget))
        press827(word827(R.string.capture276_confirm_forget))
        awaitReference827(first827.captureId)
        assertEquals(setOf(first827.captureId), captures827())
        assertEquals(first827, jobs827().single())
        assertEquals(old827, favorites827())
        press827(word827(R.string.capture276_close))
    }

    private fun awaitReference827(expected827: UUID) {
        try {
            ui827.waitUntil(15000) {
                LibraryCaptureHistoryWork.result == LibraryCaptureRetireResult.Referenced &&
                    LibraryCaptureHistoryWork.resultCaptureId == expected827
            }
            val message827 = hasText(word827(R.string.capture276_referenced))
            val ownMessage827 = message827 and hasAnyAncestor(isDialog())
            val nodes827 = ui827.onAllNodes(ownMessage827)
            if (nodes827.fetchSemanticsNodes().isEmpty() || !nodes827.onFirst().isDisplayed()) {
                ui827.onAllNodes(hasScrollToKeyAction() and hasAnyAncestor(isDialog())).onFirst()
                    .performScrollToNode(message827)
            }
            ui827.onAllNodes(ownMessage827).onFirst().assertIsDisplayed()
        } catch (failure827: ComposeTimeoutException) {
            val words827 = ui827.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
                .mapNotNull { it.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString(" ") }
                .take(60).joinToString("; ")
            throw AssertionError("Referenced refusal not visible; result=" + LibraryCaptureHistoryWork.result +
                "; resultCapture=" + LibraryCaptureHistoryWork.resultCaptureId +
                "; busy=" + LibraryCaptureHistoryWork.busy +
                "; pending=" + LibraryCaptureHistoryWork.pending + "; captures=" + captures827() +
                "; jobs=" + jobs827() + "; favorites=" + favorites827() + "; UI=" + words827, failure827)
        }
    }

    private fun begin831() {
        assertEquals("com.goldenageretro.launcher.proof", context827.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("bulk827-mode"))
        val tab831 = hasText(word827(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui827.waitUntil(20000) { ui827.onAllNodes(tab831).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(3L, runBlocking { shelf827.platforms().first })
        assertTrue(jobs827().isEmpty()); assertTrue(favorites827().isEmpty())
    }

    private fun query831() = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
        ui827.activity.resources.configuration.locales[0].toLanguageTag(), LibraryGameQuery.Order.Title).forUnified()

    private fun history831() = runBlocking {
        val query831 = query831()
        val key831 = query831.context(UUID.nameUUIDFromBytes(query831.specification.toByteArray(Charsets.UTF_8)))
        val read831 = shelf827.bulkCapture().history(key831)
        check(read831 is LibraryCaptureHistoryRead.Ready)
        read831
    }

    private fun capture831(): LibraryCapturedSnapshot = runBlocking {
        val query831 = query831()
        val key831 = query831.context(UUID.nameUUIDFromBytes(query831.specification.toByteArray(Charsets.UTF_8)))
        val catalog831 = com.goldenageretro.persistence.UnifiedLibraryCatalog.open(context827,
            ui827.activity.resources.configuration.locales[0].toLanguageTag())
        val shown831 = try {
            val page831 = catalog831.first(collection = query831.collection)
            check(page831 is com.goldenageretro.persistence.UnifiedLibraryView.Page)
            page831.summary
        } finally { catalog831.close() }
        val result831 = shelf827.bulkCapture().capture(LibraryCaptureCommand(UUID.randomUUID(),
            shelf827.selections().read(key831), query831, LibraryCaptureMode.AllMatches, shown831, 3))
        check(result831 is LibraryCaptureResult.Recorded && result831.snapshot.state == LibraryCaptureState.Ready)
        result831.snapshot
    }

    private fun retire831(ids831: Collection<UUID>) = runBlocking {
        for (id831 in ids831) {
            val first831 = history831()
            var page831 = first831
            while (page831.captures.none { it.operationId == id831 }) {
                val next831 = checkNotNull(page831.next)
                val nextRead831 = shelf827.bulkCapture().history(first831.authority.context, next831)
                check(nextRead831 is LibraryCaptureHistoryRead.Ready)
                page831 = nextRead831
            }
            val command831 = LibraryCaptureRetireCommand(UUID.randomUUID(),
                page831.captures.single { it.operationId == id831 }, first831.authority)
            assertEquals(LibraryCaptureRetireResult.Retired(id831), shelf827.bulkCapture().retire(command831))
        }
    }

    private fun row831(id831: UUID): Boolean = runCatching {
        ui827.onAllNodes(hasScrollToKeyAction() and hasAnyAncestor(isDialog())).onFirst()
            .performScrollToKey(id831)
    }.isSuccess

    private fun revealPress831(text831: String) {
        val target831 = hasText(text831) and hasClickAction()
        ui827.waitUntil(15000) {
            if (ui827.onAllNodes(target831).fetchSemanticsNodes().isEmpty()) {
                runCatching {
                    ui827.onAllNodes(hasScrollToKeyAction() and hasAnyAncestor(isDialog())).onFirst()
                        .performScrollToNode(target831)
                }
            }
            ui827.onAllNodes(target831).fetchSemanticsNodes().isNotEmpty()
        }
        press827(text831)
    }

    private fun budget831(block831: () -> Unit) {
        val scope831 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val release831 = CompletableDeferred<Unit>()
        val held831 = CountDownLatch(4)
        val holders831 = List(4) {
            scope831.launch { LibraryBackgroundWork.run { held831.countDown(); release831.await() } }
        }
        try {
            assertTrue("four real work slots held", held831.await(30, TimeUnit.SECONDS))
            block831()
        } finally {
            release831.complete(Unit)
            runBlocking { withTimeout(30000) { holders831.joinAll() } }
            scope831.cancel()
        }
    }

    @Test fun selectAllDraftSurvivesRecreationWithoutStartingWork() {
        begin831(); assertTrue(captures827().isEmpty())
        select827()
        press827(context827.getString(R.string.batch_select_all, "3"))
        val query831 = query831()
        val key831 = query831.context(UUID.nameUUIDFromBytes(query831.specification.toByteArray(Charsets.UTF_8)))
        ui827.waitUntil(15000) { runBlocking { shelf827.selections().read(key831).selectedCount == 3L } }
        val captured831 = history831().captures.single()
        assertEquals(3L, captured831.capturedCount); assertEquals(LibraryCaptureState.Ready, captured831.state)
        assertTrue(jobs827().isEmpty()); assertTrue(favorites827().isEmpty())
        ui827.activityRule.scenario.recreate()
        ui827.waitUntil(15000) {
            ui827.onAllNodes(hasText(word827(R.string.favorite266_jobs))).fetchSemanticsNodes().isEmpty() &&
                ui827.onAllNodes(hasContentDescription(context827.getString(R.string.card_play_game, ""), true))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        select827()
        val selected831 = context827.resources.getQuantityString(R.plurals.batch_selected, 3, "3")
        ui827.onAllNodes(hasText(selected831)).onFirst().assertIsDisplayed()
        press827(word827(R.string.batch_done)); select827()
        assertEquals(3L, runBlocking { shelf827.selections().read(key831).selectedCount })
        assertTrue(jobs827().isEmpty()); assertTrue(favorites827().isEmpty())
        press827(word827(R.string.selection266_clear)); press827(word827(R.string.batch_done))
        retire831(listOf(captured831.operationId)); assertTrue(captures827().isEmpty())
    }

    @Test fun historyPagingAndBusyRefusalPreserveExactCaptures() {
        begin831(); assertTrue(captures827().isEmpty())
        val made831 = mutableListOf<UUID>()
        while (history831().next == null) {
            check(made831.size < 65) { "bounded two-page fixture" }
            made831 += capture831().operationId
        }
        val first831 = history831()
        val second831 = runBlocking {
            val read831 = shelf827.bulkCapture().history(first831.authority.context, first831.next)
            check(read831 is LibraryCaptureHistoryRead.Ready)
            read831
        }
        select827(); press827(word827(R.string.capture276_history))
        ui827.waitUntil(15000) { row831(first831.captures.first().operationId) }
        for (capture831 in first831.captures) assertTrue(row831(capture831.operationId))
        assertTrue(!row831(second831.captures.first().operationId))
        press827(word827(R.string.capture276_next))
        ui827.waitUntil(15000) { row831(second831.captures.first().operationId) }
        for (capture831 in second831.captures) assertTrue(row831(capture831.operationId))
        assertTrue(!row831(first831.captures.first().operationId))
        press827(word827(R.string.capture276_previous))
        ui827.waitUntil(15000) { row831(first831.captures.first().operationId) }
        val capture831 = first831.captures.first()
        press827(context827.getString(R.string.capture276_capture, capture831.operationId.toString()))
        val lease831 = runBlocking { shelf827.bulkCapture().use(capture831) }
        checkNotNull(lease831)
        try {
            revealPress831(word827(R.string.capture276_forget)); press827(word827(R.string.capture276_confirm_forget))
            ui827.waitUntil(15000) {
                LibraryCaptureHistoryWork.result == LibraryCaptureRetireResult.Busy &&
                    LibraryCaptureHistoryWork.resultCaptureId == capture831.operationId
            }
            val message831 = hasText(word827(R.string.capture276_busy))
            ui827.onAllNodes(hasScrollToKeyAction() and hasAnyAncestor(isDialog())).onFirst()
                .performScrollToNode(message831)
            ui827.onAllNodes(message831 and hasAnyAncestor(isDialog())).onFirst().assertIsDisplayed()
            assertEquals(first831.captures, history831().captures)
            assertTrue(jobs827().isEmpty()); assertTrue(favorites827().isEmpty())
        } finally { lease831.close() }
        press827(word827(R.string.capture276_close)); press827(word827(R.string.batch_done))
        retire831(made831); assertTrue(captures827().isEmpty())
    }

    @Test fun cancelReachesAddAndUndoWhileAllWorkSlotsAreHeld() {
        begin831(); assertTrue(captures827().isEmpty())
        val capture831 = capture831()
        val started831 = runBlocking { shelf827.bulkFavorites().start(LibraryFavoriteStart(UUID.randomUUID(),
            capture831.generation, capture831.epoch, capture831)) }
        check(started831 is LibraryFavoriteResult.Recorded)
        ui827.activityRule.scenario.recreate()
        select827(); press827(word827(R.string.favorite266_jobs))
        press827(context827.getString(R.string.favorite266_job, started831.snapshot.jobId.toString()))
        android.os.SystemClock.sleep(2000)
        assertEquals(started831.snapshot, jobs827().single()); assertTrue(favorites827().isEmpty())
        budget831 {
            press827(word827(R.string.favorite266_resume))
            ui827.waitUntil(15000) { jobs827().single().executionId != null }
            assertEquals(0L, jobs827().single().counts.processed); assertTrue(favorites827().isEmpty())
            press827(word827(R.string.favorite266_cancel))
            ui827.waitUntil(15000) {
                jobs827().single().let { it.state == LibraryFavoriteState.Cancelled && it.executionId == null }
            }
        }
        ui827.waitUntil(15000) { LibraryFavoriteWork.active == null }
        assertEquals(0L, jobs827().single().counts.processed)
        press827(word827(R.string.favorite266_resume))
        ui827.waitUntil(15000) { jobs827().single().state == LibraryFavoriteState.Complete }
        assertEquals(3, favorites827().size)
        budget831 {
            press827(word827(R.string.favorite266_undo))
            ui827.waitUntil(15000) { jobs827().single().executionId != null }
            press827(word827(R.string.favorite266_cancel))
            ui827.waitUntil(15000) {
                jobs827().single().let { it.state == LibraryFavoriteState.UndoPaused && it.executionId == null }
            }
            assertEquals(0L, jobs827().single().counts.undoProcessed); assertEquals(3, favorites827().size)
        }
        ui827.waitUntil(15000) { LibraryFavoriteWork.active == null }
        press827(word827(R.string.favorite266_resume_undo))
        ui827.waitUntil(15000) { jobs827().single().state == LibraryFavoriteState.Undone }
        assertEquals(3L, jobs827().single().counts.undone); assertTrue(favorites827().isEmpty())
        press827(word827(R.string.favorite274_forget_history)); press827(word827(R.string.favorite274_confirm_forget))
        ui827.waitUntil(15000) { jobs827().isEmpty() }
        press827(word827(R.string.favorite266_close))
        val done831 = hasText(word827(R.string.batch_done)) and hasClickAction()
        val play831 = hasContentDescription(context827.getString(R.string.card_play_game, ""), true)
        ui827.waitUntil(15000) {
            ui827.onAllNodes(done831).fetchSemanticsNodes().isNotEmpty() ||
                ui827.onAllNodes(play831).fetchSemanticsNodes().isNotEmpty()
        }
        if (ui827.onAllNodes(done831).fetchSemanticsNodes().isNotEmpty()) press827(word827(R.string.batch_done))
        ui827.onAllNodes(play831).onFirst().assertIsDisplayed()
        retire831(listOf(capture831.operationId)); assertTrue(captures827().isEmpty())
    }

    @Test fun addAllUndoAndScopedHistoryKeepTheEarlierFavoriteAndJob() {
        assertEquals("com.goldenageretro.launcher.proof", context827.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("bulk827-mode"))
        val tab827 = hasText(word827(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui827.waitUntil(20000) { ui827.onAllNodes(tab827).fetchSemanticsNodes().isNotEmpty() }
        val diagnostic827 = InstrumentationRegistry.getArguments().getString("bulk827-diagnostic")
        if (diagnostic827 != null) {
            assertEquals("retained-reference-only", diagnostic827)
            val saved827 = jobs827().single()
            assertEquals(LibraryFavoriteState.Complete, saved827.state)
            assertEquals(1L, saved827.counts.added)
            assertEquals(setOf(saved827.captureId), captures827())
            val kept827 = favorites827(); assertEquals(1, kept827.size)
            select827(); press827(word827(R.string.capture276_history))
            press827(context827.getString(R.string.capture276_capture, saved827.captureId.toString()))
            press827(word827(R.string.capture276_forget))
            val keep827 = hasText(word827(R.string.capture276_cancel_confirm)) and isFocused()
            val ready827 = ui827.onAllNodes(keep827).fetchSemanticsNodes().isNotEmpty()
            android.util.Log.i("Bulk827", "pid=" + android.os.Process.myPid() + "; readyBeforeWait=" + ready827)
            ui827.waitUntil(5000) { ui827.onAllNodes(keep827).fetchSemanticsNodes().isNotEmpty() }
            press827(word827(R.string.capture276_confirm_forget))
            awaitReference827(saved827.captureId)
            android.util.Log.i("Bulk827", "result=" + LibraryCaptureHistoryWork.result)
            assertEquals(setOf(saved827.captureId), captures827())
            assertEquals(saved827, jobs827().single()); assertEquals(kept827, favorites827())
            return
        }
        assertEquals(3L, runBlocking { shelf827.platforms().first })
        assertTrue(favorites827().isEmpty()); assertTrue(jobs827().isEmpty()); assertTrue(captures827().isEmpty())
        val (first827, all827, before827) = add827()
        undoRetire827(first827, all827, before827)
        forget827(first827, all827, before827)
    }
}
