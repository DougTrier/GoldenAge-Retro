/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineShelfResultTest {
    private val shelf = InlineShelfResult.read { listOf("Desktop", "Arcade", "遊戲") }

    @Test fun theGridAndResultCountFollowTheFilterButThePickerKeepsTheTotal() {
        val filtered = shelf.search("  遊  ") { title, term -> title.contains(term) }
        assertEquals(listOf("遊戲"), filtered.items)
        assertEquals(1, filtered.shown)
        assertEquals(1, filtered.matched)
        assertEquals(3, filtered.total)
        assertEquals(0, shelf.search("absent") { title, term -> title.contains(term) }.matched)
        assertSame(shelf, shelf.search("  ") { _, _ -> false })
        assertNull(shelf.matched)
    }

    @Test fun aRefusedReadDoesNotReportZeroApps() {
        val refused = InlineShelfResult.read<String> { throw SecurityException() }
        assertTrue(refused.failed)
        assertNull(refused.total)
        assertNull(refused.shown)
        assertEquals(0, InlineShelfResult.read<String> { emptyList() }.shown)
    }

    @Test(expected = CancellationException::class)
    fun aCancelledReadIsNeverPublished() {
        InlineShelfResult.read<String> { throw CancellationException() }
    }

    @Test fun folderOnboardingAndRetryNeverReplaceAnExplicitlySelectedShelf() {
        for (offer in Offer.entries) {
            val status = LibraryBrowserStatus(false, false, false, false, false, false, 0, offer)
            assertSame(status, status.forShelf(null))
            assertNull(status.forShelf(shelf).activeOffer)
            assertNull(status.forShelf(InlineShelfResult<String>()).activeOffer)
        }
    }
}
