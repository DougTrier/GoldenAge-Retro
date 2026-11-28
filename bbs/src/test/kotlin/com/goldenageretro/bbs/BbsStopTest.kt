/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-858: turning the BBS off never waits on the caller's thread. With the worker held in a slow turn that ignores
 * interruption, [BbsEngine.stop] returns at once and admits nothing more; [BbsEngine.awaitStopped] says the worker is
 * still running until it really has finished. A real engine on an owned local relay, as in BbsRelaySaveTest.
 */
class BbsStopTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun stopReturnsAtOnceWhileTheWorkerIsHeldAndAwaitTellsTheTruth() {
        val relay = TestRelay()
        val holding = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { }), { 0L }).also { it.persist() }
        val engine = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), state, listOf(relay.uri), "Owned BBS",
            "Owned",
            {
                if (holding.get()) {
                    entered.countDown()
                    // A slow turn that does not answer interruption, like a blocking network write.
                    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
                    while (System.nanoTime() < end) {
                        try { if (release.await(50, TimeUnit.MILLISECONDS)) break } catch (_: InterruptedException) { }
                    }
                }
                0L
            }, candidates = { emptyList() }, allowLoopback = true, wall = System::currentTimeMillis)
        try {
            engine.start()
            holding.set(true)
            assertTrue("the worker reached the held turn", entered.await(7, TimeUnit.SECONDS))

            val started = System.nanoTime()
            engine.stop()
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("stop returned at once, not after the worker ($tookMs ms)", tookMs < 500)
            assertFalse("the BBS admits nothing once stopped", engine.isOn)
            assertFalse("the held worker is honestly still running", engine.stopped)
            assertFalse("a short wait says so", engine.awaitStopped(100))

            release.countDown()
            assertTrue("once released, the worker finishes", engine.awaitStopped(7_000))
            assertTrue(engine.stopped)
        } finally {
            release.countDown()
            engine.close()
            relay.close()
        }
    }
}
