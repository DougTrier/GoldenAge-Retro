/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupFileWrites767Test {
    @Test fun activeWriteRefusesCaptureThenLeavesAUsableClock() {
        val clock = BackupWriteClock(); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val writer = executor.submit<Boolean> { clock.changing {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); true
            } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertThrows(IOException::class.java) { clock.stamp() }
            release.countDown(); assertTrue(writer.get(5, TimeUnit.SECONDS)); clock.verify(clock.stamp())
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }
    @Test fun abaAndFailedAttemptsInvalidateEarlierCapture() {
        val clock = BackupWriteClock(); val before = clock.stamp(); var value = false
        clock.changing { value = true }; clock.changing { value = false }
        assertFalse(value); assertThrows(IOException::class.java) { clock.verify(before) }
        val later = clock.stamp()
        assertFalse(clock.changing { false })
        assertThrows(IOException::class.java) { clock.verify(later) }; clock.verify(clock.stamp())
    }
    @Test fun nestedExceptionalWritesReleaseEveryActiveSlot() {
        val clock = BackupWriteClock(); val before = clock.stamp()
        val error = assertThrows(IOException::class.java) {
            clock.changing { clock.changing { throw IOException("nested767") } }
        }
        assertEquals("nested767", error.message)
        assertThrows(IOException::class.java) { clock.verify(before) }; clock.verify(clock.stamp())
    }
    @Test fun exhaustionRefusesCaptureWithoutRefusingOrdinaryWrites() {
        val clock = BackupWriteClock(Long.MAX_VALUE); var writes = 0
        assertEquals(41, clock.changing { writes++; 41 })
        assertThrows(IOException::class.java) { clock.stamp() }
        assertEquals(42, clock.changing { writes++; 42 }); assertEquals(2, writes)
    }
    @Test fun suspendedExceptionalWriteBalancesItsActiveSlot() = runBlocking<Unit> {
        val clock = BackupWriteClock(); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val writer = async {
            try { clock.changingAsync { entered.complete(Unit); release.await(); throw IOException("async767") }; null }
            catch (error: IOException) { error }
        }
        try {
            entered.await(); assertThrows(IOException::class.java) { clock.stamp() }
        } finally { release.complete(Unit) }
        assertEquals("async767", writer.await()!!.message); clock.verify(clock.stamp())
    }
    @Test fun writersEnterConcurrentlyWithoutWaitingForCapture() {
        val clock = BackupWriteClock(); val before = clock.stamp()
        val entered = CountDownLatch(2); val release = CountDownLatch(1); val executor = Executors.newFixedThreadPool(2)
        try {
            val writers = List(2) { executor.submit<Boolean> { clock.changing {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); true
            } } }
            assertTrue(entered.await(5, TimeUnit.SECONDS)); assertThrows(IOException::class.java) { clock.stamp() }
            release.countDown(); writers.forEach { assertTrue(it.get(5, TimeUnit.SECONDS)) }
            assertThrows(IOException::class.java) { clock.verify(before) }; clock.verify(clock.stamp())
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }
}
