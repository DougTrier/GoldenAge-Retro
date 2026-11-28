/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.keys.SteamGame
import com.goldenageretro.launcher.keys.SteamGamesCache
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Actual private cache operations, paused inside serialization; no account, key or provider operation. */
@RunWith(AndroidJUnit4::class)
class SteamCache808Test {
    @Test fun aClearWaitsForAnOlderWriteOnTheSameOwner() = overlap808(false, Action808.CLEAR)
    @Test fun bClearWaitsAcrossSeparateOwners() = overlap808(true, Action808.CLEAR)
    @Test fun cReadWaitsForACompleteWriteAcrossOwners() = overlap808(true, Action808.READ)
    @Test fun dSecondWriteWaitsAcrossOwnersAndWinsAfterward() = overlap808(true, Action808.WRITE)

    private enum class Action808 { CLEAR, READ, WRITE }

    private fun overlap808(separate808: Boolean, action808: Action808) {
        val app808 = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.goldenageretro.launcher.proof", app808.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("steam808-mode"))
        val first808 = SteamGamesCache(app808)
        val second808 = if (separate808) SteamGamesCache(app808) else first808
        val old808 = listOf(SteamGame(8081, "previous808", 1))
        val new808 = listOf(SteamGame(8082, "pending808", 2))
        val last808 = listOf(SteamGame(8083, "latest808", 3))
        assertTrue(first808.save(old808)); assertEquals(old808, first808.read())
        val inside808 = CountDownLatch(1); val release808 = CountDownLatch(1)
        val entered808 = CountDownLatch(1); val done808 = CountDownLatch(1)
        val failure808 = AtomicReference<Throwable?>()
        val observed808 = AtomicReference<List<SteamGame>>()
        val gated808 = object : AbstractList<SteamGame>() {
            override val size: Int get() = 1
            override fun get(index: Int): SteamGame {
                check(index == 0); inside808.countDown()
                check(release808.await(10, TimeUnit.SECONDS)) { "owned write release deadline" }
                return new808.single()
            }
        }
        fun worker808(body808: () -> Unit) = Thread {
            try { body808() } catch (caught808: Throwable) { failure808.compareAndSet(null, caught808) }
        }
        val writing808 = worker808 { assertTrue(first808.save(gated808)) }
        val later808 = worker808 {
            entered808.countDown()
            try {
                when (action808) {
                    Action808.CLEAR -> second808.clear()
                    Action808.READ -> observed808.set(second808.read())
                    Action808.WRITE -> assertTrue(second808.save(last808))
                }
            } finally { done808.countDown() }
        }
        try {
            writing808.start(); assertTrue(inside808.await(5, TimeUnit.SECONDS))
            later808.start(); assertTrue(entered808.await(5, TimeUnit.SECONDS))
            assertFalse("overlapping cache operation completed inside an unfinished write",
                done808.await(250, TimeUnit.MILLISECONDS))
        } finally {
            release808.countDown(); writing808.join(5_000); later808.join(5_000)
            assertFalse("first worker still running", writing808.isAlive)
            assertFalse("second worker still running", later808.isAlive)
        }
        failure808.get()?.let { throw AssertionError("actual cache worker failed", it) }
        assertEquals(0L, done808.count)
        when (action808) {
            Action808.CLEAR -> assertEquals(emptyList<SteamGame>(), first808.read())
            Action808.READ -> {
                assertEquals(new808, observed808.get()); assertEquals(new808, first808.read())
            }
            Action808.WRITE -> assertEquals(last808, first808.read())
        }
        first808.clear(); assertEquals(emptyList<SteamGame>(), second808.read())
    }
}
