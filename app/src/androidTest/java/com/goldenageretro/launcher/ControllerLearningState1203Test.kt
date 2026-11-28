/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Bundle
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.ControllerLayouts
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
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
import org.junit.runner.RunWith

/** Existing-store and controlled owner boundaries; no physical controller or default-store writes. */
@RunWith(AndroidJUnit4::class)
class ControllerLearningState1203Test {
    private val digest = ControllerLayouts.digest("controller-state1203")
    private val other = ControllerLayouts.digest("controller-other1203")
    private val x = KeyEvent.KEYCODE_BUTTON_X
    private val y = KeyEvent.KEYCODE_BUTTON_Y

    @Test fun initialReadCancellationIsUnknownAndStillCancelsOnlyItsChild() = fixture { fixture, scope ->
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = throw CancellationException("owned read cancelled1203")
            override suspend fun learn(digest: String, yKeyCode: Int) = Unit
        }
        val state = fixture.main { ControllerLearningState1203(scope, access) }
        withTimeout(20_000) { state.initialRead.join() }
        assertTrue(state.initialRead.isCancelled)
        assertTrue(scope.coroutineContext[Job]!!.isActive)
        fixture.main {
            assertEquals(ControllerLoad1203.Unknown, state.load)
            assertEquals(ControllerFeedback1203.ReadFailed, state.feedback)
        }
    }

    @Test fun pendingWriteRetainsItsDraftAndDuplicateRetryNeverSubmitsAgain() = fixture { fixture, scope ->
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writes = AtomicInteger()
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = emptyMap()
            override suspend fun learn(digest: String, yKeyCode: Int) {
                writes.incrementAndGet()
                entered.complete(Unit)
                release.await()
            }
        }
        val state = fixture.main { ControllerLearningState1203(scope, access) }
        state.initialRead.join()
        fixture.main { state.accept(digest, x) }
        try {
            withTimeout(20_000) { entered.await() }
            fixture.main {
                assertEquals(ControllerFeedback1203.Pending, state.feedback)
                assertEquals(x, state.known[digest])
                val saved = ControllerLearningSnapshot1203.decode(state.snapshot())
                assertEquals(ControllerWrite1203.Unknown, saved.attempts.single().state)
                state.retry()
                state.retry()
            }
            release.complete(Unit)
            drain(scope)
            assertEquals(1, writes.get())
            fixture.main { assertNull(state.feedback) }
        } finally { release.complete(Unit) }
    }

    @Test fun failedWriteRetainsDesiredAndRetryCommitsOnlyIntoTheOwnedStore() = fixture { fixture, scope ->
        val real = controllerLearningAccess(fixture.context)
        real.learn(other, y)
        val calls = AtomicInteger()
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = real.all()
            override suspend fun learn(digest: String, yKeyCode: Int) {
                if (calls.incrementAndGet() == 1) throw IOException("owned refusal1203")
                real.learn(digest, yKeyCode)
            }
        }
        val state = fixture.main { ControllerLearningState1203(scope, access) }
        state.initialRead.join()
        fixture.main { state.accept(digest, x) }
        drain(scope)
        fixture.main {
            assertEquals(x, state.known[digest])
            assertEquals(ControllerFeedback1203.WriteFailed, state.feedback)
        }
        assertEquals(mapOf(other to y), real.all())
        fixture.main { state.retry() }
        drain(scope)
        fixture.main { assertNull(state.feedback) }
        assertEquals(2, calls.get())
        fixture.drain()
        assertEquals(mapOf(other to y, digest to x), controllerLearningAccess(fixture.context).all())
    }

    @Test fun failedReadIsNotEmptyAndRetryCannotOverwriteANewerAnswer() = fixture { fixture, scope ->
        val reads = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> {
                if (reads.incrementAndGet() == 1) throw IOException("owned unreadable1203")
                entered.complete(Unit)
                release.await()
                return mapOf(digest to x)
            }
            override suspend fun learn(digest: String, yKeyCode: Int) = Unit
        }
        val state = fixture.main { ControllerLearningState1203(scope, access) }
        state.initialRead.join()
        fixture.main {
            assertEquals(ControllerLoad1203.Failed, state.load)
            assertEquals(ControllerFeedback1203.ReadFailed, state.feedback)
            state.retry()
        }
        try {
            withTimeout(20_000) { entered.await() }
            fixture.main { state.accept(digest, y) }
            release.complete(Unit)
            drain(scope)
            fixture.main {
                assertEquals(ControllerLoad1203.Ready, state.load)
                assertEquals(y, state.known[digest])
                assertNull(state.feedback)
            }
        } finally { release.complete(Unit) }
    }

    @Test fun staleQueuedRetryNeverWritesAfterANewerAcceptedChoice() = fixture { fixture, scope ->
        val writes = mutableListOf<Pair<String, Int>>()
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = emptyMap()
            override suspend fun learn(digest: String, yKeyCode: Int) {
                if (digest == other) { held.complete(Unit); release.await() }
                synchronized(writes) { writes.add(digest to yKeyCode) }
            }
        }
        val saved = ControllerLearningSnapshot1203.encode(
            listOf(ControllerAttempt1203(digest, x, ControllerWrite1203.Failed)), false)
        val state = fixture.main { ControllerLearningState1203(scope, access, saved) }
        state.initialRead.join()
        fixture.main { state.accept(other, x) }
        try {
            withTimeout(20_000) { held.await() }
            fixture.main {
                state.retry()
                state.retry()
                state.accept(digest, y)
            }
            release.complete(Unit)
            drain(scope)
            assertEquals(listOf(other to x, digest to y), synchronized(writes) { writes.toList() })
            fixture.main { assertEquals(y, state.known[digest]); assertNull(state.feedback) }
        } finally { release.complete(Unit) }
    }

    @Test fun twoReconstructedOwnersKeepTheExactPendingIntentWithoutAutomaticReplay() = fixture { fixture, scope ->
        val calls = AtomicInteger()
        val access = object : ControllerLearningAccess {
            override suspend fun all(): Map<String, Int> = mapOf(digest to y)
            override suspend fun learn(digest: String, yKeyCode: Int) { calls.incrementAndGet() }
        }
        var saved = ControllerLearningSnapshot1203.encode(
            listOf(ControllerAttempt1203(digest, x, ControllerWrite1203.Pending)), false)
        repeat(2) {
            val state = fixture.main { ControllerLearningState1203(scope, access, saved) }
            state.initialRead.join()
            fixture.main {
                assertEquals(x, state.known[digest])
                assertEquals(ControllerFeedback1203.Unknown, state.feedback)
                saved = state.snapshot()
            }
            assertEquals(0, calls.get())
        }
        val state = fixture.main { ControllerLearningState1203(scope, access, saved) }
        state.initialRead.join()
        fixture.main { state.retry() }
        drain(scope)
        assertEquals(1, calls.get())
        fixture.main { assertNull(state.feedback) }
    }

    @Test fun malformedSnapshotsAndOverflowAreRefusedRatherThanReportedEmptyOrSaved() =
        fixture { fixture, scope ->
            val empty = ControllerLearningSnapshot1203.encode(emptyList(), false)
            assertFalse(ControllerLearningSnapshot1203.decode(empty).unavailable)
            val wrong = Bundle(empty).apply { putString("keys", "wrong type") }
            assertTrue(ControllerLearningSnapshot1203.decode(wrong).unavailable)
            val wrongOuter = Bundle().apply { putString(ControllerLearningSnapshot1203.KEY, "wrong outer type") }
            assertTrue(ControllerLearningSnapshot1203.decode(
                ControllerLearningSnapshot1203.fromActivity(wrongOuter)).unavailable)
            val duplicate = ControllerLearningSnapshot1203.encode(listOf(
                ControllerAttempt1203(digest, x, ControllerWrite1203.Failed),
                ControllerAttempt1203(digest, y, ControllerWrite1203.Failed)), false)
            assertTrue(ControllerLearningSnapshot1203.decode(duplicate).unavailable)
            val valid = ControllerLearningSnapshot1203.encode(
                listOf(ControllerAttempt1203(digest, x, ControllerWrite1203.Failed)), false)
            assertFalse(ControllerLearningSnapshot1203.decode(valid).unavailable)
            val refused = listOf(
                "version" to Bundle(valid).apply { putInt("version", 99) },
                "digest" to Bundle(valid).apply { putStringArrayList("digests", arrayListOf("not a digest")) },
                "key" to Bundle(valid).apply { putIntArray("keys", intArrayOf(KeyEvent.KEYCODE_BUTTON_A)) },
                "kind" to Bundle(valid).apply { putIntArray("states", intArrayOf(99)) },
                "length" to Bundle(valid).apply { putIntArray("keys", intArrayOf()) },
            )
            refused.forEach { (rule, input) ->
                assertTrue("the otherwise valid $rule mutation must refuse",
                    ControllerLearningSnapshot1203.decode(input).unavailable)
            }
            val overflow = (0..64).map {
                ControllerAttempt1203(ControllerLayouts.digest("overflow1203-$it"), x, ControllerWrite1203.Failed)
            }
            val saved = ControllerLearningSnapshot1203.encode(overflow, false)
            assertTrue(saved.getBoolean("unavailable"))
            assertTrue(ControllerLearningSnapshot1203.decode(saved).unavailable)
            val access = object : ControllerLearningAccess {
                override suspend fun all(): Map<String, Int> = emptyMap()
                override suspend fun learn(digest: String, yKeyCode: Int) = Unit
            }
            val state = fixture.main { ControllerLearningState1203(scope, access, wrong) }
            state.initialRead.join()
            fixture.main {
                assertEquals(ControllerLoad1203.Ready, state.load)
                assertEquals(ControllerFeedback1203.RetentionFailed, state.feedback)
            }
        }

    private suspend fun drain(scope: CoroutineScope) {
        withTimeout(20_000) { scope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
    }

    private fun fixture(block: suspend (GenreEditorFixture, CoroutineScope) -> Unit) = runBlocking {
        val fixture = GenreEditorFixture(1)
        val scope = CoroutineScope(Job() + Dispatchers.Main.immediate)
        try { withTimeout(30_000) { block(fixture, scope) } }
        finally {
            scope.cancel()
            try { drain(scope) } finally { fixture.close() }
        }
    }
}
