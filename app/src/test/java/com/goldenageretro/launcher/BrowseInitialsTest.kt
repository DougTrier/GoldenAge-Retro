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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseInitialsTest {
    @Test fun titlesAreReadOnceOffTheCallingThreadOnlyWhenTheAlphabetOpens() = runBlocking {
        val caller = Thread.currentThread()
        val readers = mutableListOf<Thread>()
        val titles = listOf(null, "", "Éclair.gbc", "Ｍario", "007", "Zebra")
        val initials = BrowseInitials(titles.asSequence().onEach { readers.add(Thread.currentThread()) })
        assertTrue(readers.isEmpty())
        val first = initials.read()
        assertEquals(jumpKeys(titles), first)
        assertSame(first, initials.read())
        assertEquals(titles.size, readers.size)
        assertTrue(readers.none { it === caller })
    }

    @Test fun cancellationAndFailureNeverPublishOrCachePartialKeys() {
        var attempt = 0
        val initials = BrowseInitials(sequence {
            attempt++
            if (attempt != 3) {
                repeat(128) { yield("A") }
                if (attempt == 1) throw CancellationException("closed")
                error("unavailable")
            }
            yield("Z")
        })
        assertThrows(CancellationException::class.java) { runBlocking { initials.read() } }
        assertNull(runBlocking { initials.read() })
        assertEquals(setOf("Z"), runBlocking { initials.read() })
    }
}
