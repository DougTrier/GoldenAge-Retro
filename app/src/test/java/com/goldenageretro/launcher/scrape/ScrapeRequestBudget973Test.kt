/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.scrape

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Independent overlapping admission controls, without a network/client/Android replacement. */
class ScrapeRequestBudget973Test {
    @Test fun concurrentGamesCannotSpendTheSameRemainingAllowance973() = runBlocking {
        val budget = ScrapeRequestBudget(97, 100)
        val first = checkNotNull(budget.acquire(2))
        val second = async(start = CoroutineStart.UNDISPATCHED) { budget.acquire(2) }
        assertFalse("another game must wait for the first reservation", second.isCompleted)
        first.dispatched()
        first.close()
        val remaining = withTimeout(1000) { checkNotNull(second.await()) }
        remaining.dispatched(); remaining.dispatched(); remaining.close()
        assertEquals(1L, first.attempts)
        assertEquals(2L, remaining.attempts)
        assertNull(budget.acquire(1))
    }

    @Test fun cancellingAWaitDoesNotLeakOrInventARequest973() = runBlocking {
        val budget = ScrapeRequestBudget(0, 3)
        val first = checkNotNull(budget.acquire(2))
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { budget.acquire(2) }
        assertFalse(waiting.isCompleted)
        waiting.cancelAndJoin()
        first.close(); first.close()
        val all = withTimeout(1000) { budget.acquire(3) }
        assertNotNull(all)
        assertEquals(0L, first.attempts)
        checkNotNull(all).close()
    }

    @Test fun onlyReservedDispatchesCountAndClosedTicketsCannotBeReused973() = runBlocking {
        val budget = ScrapeRequestBudget(0, 1)
        val one = checkNotNull(budget.acquire(1))
        one.dispatched()
        assertThrows(IllegalStateException::class.java) { one.dispatched() }
        one.close()
        assertThrows(IllegalStateException::class.java) { one.dispatched() }
        assertEquals(1L, one.attempts)
        assertNull(budget.acquire(1))
    }
}
