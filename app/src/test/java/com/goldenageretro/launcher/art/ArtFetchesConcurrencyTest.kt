/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import com.goldenageretro.launcher.scrape.ScrapedGame
import com.goldenageretro.launcher.scrape.ScrapedMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Concurrency, bounded-retention, and post-delete orphan prevention regression tests for GA-IND-005.
 */
class ArtFetchesConcurrencyTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun contendedStartAndTakeProduceExactSingleWinner() {
        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(10) {
                val key = "race-${UUID.randomUUID()}"
                val gate = CountDownLatch(1)
                val ready = CountDownLatch(threads)
                val releaseWork = CompletableDeferred<Unit>()
                val workExecutions = AtomicInteger(0)
                val startWinners = AtomicInteger(0)
                val done = CountDownLatch(threads)

                repeat(threads) {
                    pool.submit {
                        ready.countDown()
                        gate.await(5, TimeUnit.SECONDS)
                        if (ArtFetches.start(key) {
                                workExecutions.incrementAndGet()
                                releaseWork.await()
                                "payload-$key"
                            }
                        ) {
                            startWinners.incrementAndGet()
                        }
                        done.countDown()
                    }
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                gate.countDown()
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertEquals("exactly one concurrent start must win", 1, startWinners.get())

                releaseWork.complete(Unit)
                runBlocking { ArtFetches.states.first { it[key] is ArtFetches.State.Done } }
                assertEquals(1, workExecutions.get())

                // Now race take() across 16 threads: exactly one thread must receive the outcome.
                val takeGate = CountDownLatch(1)
                val takeReady = CountDownLatch(threads)
                val takeDone = CountDownLatch(threads)
                val takenCount = AtomicInteger(0)
                repeat(threads) {
                    pool.submit {
                        takeReady.countDown()
                        takeGate.await(5, TimeUnit.SECONDS)
                        if (ArtFetches.take(key) == "payload-$key") takenCount.incrementAndGet()
                        takeDone.countDown()
                    }
                }
                assertTrue(takeReady.await(5, TimeUnit.SECONDS))
                takeGate.countDown()
                assertTrue(takeDone.await(5, TimeUnit.SECONDS))
                assertEquals("exactly one concurrent take must claim Done", 1, takenCount.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun doneRetentionIsBoundedWithoutEvictingActiveWorkingEntries() = runBlocking {
        val workingKey = "active-${UUID.randomUUID()}"
        val hold = CompletableDeferred<Unit>()
        assertTrue(ArtFetches.start(workingKey) { hold.await(); "kept" })
        try {
            val total = ArtFetches.MAX_DONE + 20
            val keys = (1..total).map { "evict-$it-${UUID.randomUUID()}" }
            for (k in keys) {
                assertTrue(ArtFetches.start(k) { k })
                ArtFetches.states.first { it[k] is ArtFetches.State.Done }
            }
            val snapshot = ArtFetches.states.value
            val doneCount = snapshot.values.count { it is ArtFetches.State.Done }
            assertTrue("Done map must stay <= MAX_DONE ($doneCount)", doneCount <= ArtFetches.MAX_DONE)
            assertTrue("active Working entry must never be evicted", snapshot[workingKey] is ArtFetches.State.Working)
            // Clean up keys created by this test.
            keys.forEach { ArtFetches.take(it) }
        } finally {
            hold.complete(Unit)
            ArtFetches.states.first { it[workingKey] is ArtFetches.State.Done }
            ArtFetches.take(workingKey)
        }
    }

    @Test fun scrapedMediaRefusesOrphanWriteAfterGameDeletion() {
        val root = temp.newFolder("scraped")
        val media = ScrapedMedia(root)
        val deletedId = "deleted-game-1"
        val game = ScrapedGame(null, "Ghost Title", "Desc", "1995", "Pub", emptyMap())

        val validPng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
        )
        val refused = media.saveAcknowledged(
            gameId = deletedId,
            game = game,
            files = mapOf(MediaKind.BOX to validPng),
            details = true,
            stillExists = { false },
        )
        assertEquals(0, refused.files)
        assertFalse(refused.details)
        assertFalse("deleted game must not leave an orphan folder", File(root, deletedId).exists())

        val aliveId = "alive-game-1"
        val saved = media.saveAcknowledged(
            gameId = aliveId,
            game = game,
            files = mapOf(MediaKind.BOX to validPng),
            details = false,
            stillExists = { true },
        )
        assertEquals(1, saved.files)
        assertFalse(saved.details)
        assertTrue(File(root, "$aliveId/box").isFile)
    }
}
