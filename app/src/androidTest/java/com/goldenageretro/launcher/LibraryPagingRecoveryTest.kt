/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryCollectionSelector
import com.goldenageretro.persistence.LibraryPageSession
import com.goldenageretro.persistence.LibraryPlatformFilter
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the actual effects with empty pages and controlled continuation outcomes. No library access. */
@RunWith(AndroidJUnit4::class)
class LibraryPagingRecoveryTest {
    @get:Rule val ui = createComposeRule()
    private val pages = LibraryBrowsePages<BrowseView>()
    private val catalog = mutableStateOf<LibraryPageSession?>(null)
    private val choice = PlatformLibraryView(
        LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, LibraryPlatformFilter("nds"),
        LibraryCollectionSelector(UUID(1, 1)),
    )
    private val view = mutableStateOf(BrowseView("M", 7, emptySet(), choice))
    private val opens = AtomicInteger()
    private val published = AtomicInteger()
    private val searching = mutableStateOf(false)

    private inner class Session(val id: Long, val stale: Boolean, val terminal: Boolean = false) : LibraryPageSession {
        private val token = UUID(2, id)
        @Volatile var closed = false
        val continuations = AtomicInteger()

        private fun page(next: UUID?) = LibraryBrowseView.Page(
            LibraryBrowseSummary(UUID(3, id), UUID(4, id), true, 0, 0, 0, false, id),
            emptyList(), next, letterFound = true,
        )

        override suspend fun first(
            scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, letter: String?,
            collection: LibraryCollectionSelector?,
        ): LibraryBrowseView {
            assertEquals(choice, PlatformLibraryView(scope, filter, collection))
            assertEquals("M", letter)
            return page(if (terminal) null else token)
        }

        override suspend fun next(token: UUID): LibraryBrowseView {
            assertEquals(this.token, token)
            assertEquals(1, continuations.incrementAndGet())
            return if (stale) LibraryBrowseView.Changed else page(null)
        }

        override fun close() { closed = true }
    }

    private fun show(vararg sessions: Session) {
        ui.setContent {
            LibraryCatalogPagingEffects(
                LocalContext.current, catalog, view.value, pages, rememberLazyGridState(), false, { false },
                accept = { answer, into ->
                    assertSame(view.value, into)
                    pages.accept(answer, into, into.reload) { true }
                    published.incrementAndGet()
                },
                openSession = { sessions[opens.getAndIncrement()] },
                deferFirstPage = searching.value,
            )
        }
    }

    @Test fun platformSearchDefersOnlyTheNewPageAndClearingResumesTheLatestViewOnce() {
        val session = Session(1, stale = false, terminal = true)
        searching.value = true
        show(session)
        ui.runOnIdle {
            assertEquals(0, opens.get())
            assertTrue(pages.loadingFor(view.value))
            view.value = BrowseView("M", 8, emptySet(), choice)
        }
        ui.runOnIdle {
            assertEquals(0, opens.get())
            searching.value = false
        }
        ui.waitUntil(5_000) { published.get() == 1 && !pages.loading }
        ui.runOnIdle {
            assertTrue(pages.holds(view.value))
            searching.value = true
        }
        ui.runOnIdle { searching.value = false }
        ui.runOnIdle {
            assertSame(session, catalog.value)
            assertFalse(session.closed)
            assertEquals(1, opens.get())
            assertEquals(1, published.get())
        }
    }

    @Test fun freshNonterminalPageContinuesOnItsOwnTokenWithoutAnotherScroll() {
        val old = Session(1, stale = true)
        val fresh = Session(2, stale = false)
        show(old, fresh)
        ui.waitUntil(5_000) { published.get() == 3 && !pages.loading }
        ui.runOnIdle {
            assertTrue(old.closed)
            assertSame(fresh, catalog.value)
            assertEquals(2, opens.get())
            assertEquals(1, fresh.continuations.get())
            assertFalse(pages.failed)
            assertNull(pages.next)
        }
    }

    @Test fun secondChangeStopsForManualRetryAndANewOccurrenceCanRecover() {
        val first = Session(1, stale = true)
        val again = Session(2, stale = true)
        val manual = Session(3, stale = true)
        val last = Session(4, stale = false, terminal = true)
        show(first, again, manual, last)
        ui.waitUntil(5_000) { pages.failed && !pages.loading }
        ui.runOnIdle {
            assertEquals(2, opens.get())
            assertNull(pages.next)
            view.value = BrowseView("M", 8, emptySet(), choice)
        }
        ui.waitUntil(5_000) { opens.get() == 4 && !pages.loading }
        ui.runOnIdle {
            assertTrue(again.closed && manual.closed)
            assertSame(last, catalog.value)
            assertFalse(pages.failed)
            assertEquals(0, last.continuations.get())
            assertNull(pages.next)
        }
    }
}
