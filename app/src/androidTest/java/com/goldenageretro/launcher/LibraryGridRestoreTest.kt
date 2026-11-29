/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Synthetic cards in the isolated test app. Exercises real scrolling, paging waits and canceled restoration. */
class LibraryGridRestoreTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var grid: LazyGridState
    private var cards by mutableStateOf(emptyList<LibraryGamePreview>())
    private var ready by mutableStateOf(true)
    private var live by mutableStateOf(true)
    private var hasNext by mutableStateOf(false)
    private var loading by mutableStateOf(false)
    private val reads = AtomicInteger()

    @After fun stopOwner() { scope.cancel() }

    private fun games(count: Int) = List(count) { i ->
        LibraryGamePreview(UUID(0, i + 1L), "nes", "Card $i", LibraryTitleSource.SOURCE_LABEL,
            false, null, null, 0, 0, 1, true)
    }

    private fun show(count: Int) {
        cards = games(count)
        ui.runOnUiThread { ui.activity.setContent {
            grid = rememberLazyGridState()
            LazyVerticalGrid(columns = GridCells.Fixed(1), state = grid, modifier = Modifier.height(180.dp)) {
                item(key = LibraryGridAnchor.HEADER) { Box(Modifier.height(50.dp)) { BasicText("Games") } }
                items(cards, key = { it.gameId.toString() }) { game ->
                    Box(Modifier.height(80.dp)) { BasicText(game.title.orEmpty()) }
                }
            }
        }
        }
        ui.waitForIdle()
    }

    private fun start(key: String, bound: Int = 48): Deferred<Boolean> = ui.runOnIdle {
        scope.async {
            restoreLibraryGrid(key, bound, 0, grid, read = {
                reads.incrementAndGet()
                LibraryGridRestoreView(cards, 1, ready, true, hasNext, loading, false)
            }, owns = { live }, inFront = { true })
        }
    }

    private fun result(job: Deferred<Boolean>): Boolean {
        ui.waitUntil(timeoutMillis = 10_000) { job.isCompleted }
        return runBlocking { job.await() }
    }

    @Test fun savedCardRestoresAfterLeadingRows() {
        show(48)
        assertTrue(result(start(cards[20].gameId.toString())))
        ui.runOnIdle { assertEquals(21, grid.firstVisibleItemIndex) }
    }

    @Test fun restorationWaitsForTheNextPageBeforeFindingItsOriginalCard() {
        hasNext = true
        loading = true
        show(2)
        val wanted = games(12)[8].gameId.toString()
        val job = start(wanted, bound = 8)
        ui.waitUntil(timeoutMillis = 10_000) { reads.get() >= 2 }
        ui.runOnIdle {
            cards = games(12)
            hasNext = false
            loading = false
        }
        assertTrue(result(job))
        ui.runOnIdle { assertEquals(9, grid.firstVisibleItemIndex) }
    }

    @Test fun changedOwnershipCancelsAWaitingRestore() {
        ready = false
        show(48)
        val job = start(cards[20].gameId.toString())
        ui.waitUntil(timeoutMillis = 10_000) { reads.get() > 0 }
        ui.runOnIdle { live = false }
        assertFalse(result(job))
        ui.runOnIdle { assertEquals(0, grid.firstVisibleItemIndex) }
    }

    @Test fun aMissingCardDoesNotRestoreToAnUnrelatedPosition() {
        show(3)
        assertFalse(result(start(UUID(0, 99).toString())))
        ui.runOnIdle { assertEquals(0, grid.firstVisibleItemIndex) }
    }
}
