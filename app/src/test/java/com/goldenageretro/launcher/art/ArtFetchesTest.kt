/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * INV-657 (baseline 1059): a game's art fetch finishes and leaves its outcome even when the screen that asked for it is
 * taken down mid-fetch, as a rotation does. Found on the emulator (API 30): the picture was saved, but the follow-up
 * that tells the cards ran in the screen's scope and was cancelled with it.
 */
class ArtFetchesTest {
    private fun key() = "test:" + UUID.randomUUID()

    private suspend fun waitDone(key: String) = withTimeout(5_000) {
        while (ArtFetches.states.value[key] !is ArtFetches.State.Done) kotlinx.coroutines.delay(5)
    }

    @Test fun aFetchFinishesAndItsFollowUpRunsWhenItsScreenGoesAway() = runBlocking {
        val key = key()
        val release = CompletableDeferred<Unit>()
        val followUps = AtomicInteger()
        // The screen's own scope, taken down mid-fetch the way a rotation takes down the view.
        val screen = CoroutineScope(Job() + Dispatchers.Default)
        assertTrue(ArtFetches.start(key) { release.await(); followUps.incrementAndGet(); "saved" })
        screen.cancel()
        release.complete(Unit)
        waitDone(key)
        assertEquals(1, followUps.get())
        // The rebuilt screen takes the outcome once.
        assertEquals("saved", ArtFetches.take(key))
        assertNull(ArtFetches.take(key))
    }

    @Test fun aSecondPressWhileOneWorksStartsNothing() = runBlocking {
        val key = key()
        val release = CompletableDeferred<Unit>()
        assertTrue(ArtFetches.start(key) { release.await(); 1 })
        assertFalse(ArtFetches.start(key) { 2 })
        assertNull(ArtFetches.take(key))
        release.complete(Unit)
        waitDone(key)
        assertEquals(1, ArtFetches.take(key))
    }

    @Test fun aFailureIsLeftAsTheOutcomeNotLost() = runBlocking {
        val key = key()
        assertTrue(ArtFetches.start(key) { throw IllegalStateException("no network") })
        waitDone(key)
        assertTrue(ArtFetches.take(key) is IllegalStateException)
    }
}
