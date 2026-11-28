/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.launcher.appearance.ThemeContext
import com.goldenageretro.launcher.appearance.ThemeDetailsCandidate
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route/root admission only; actual Library source certification and pixels need separate native integration. */
class ThemeDetailsRouteTest {
    private fun candidate() = ThemeDetailsCandidate(LibraryGamePreview(UUID(0, 1), "gb", "Theme route fixture",
        LibraryTitleSource.SOURCE_LABEL, false, false, false, 0, 0, 0, true), "Theme route fixture")

    private fun command(f: ThemeDetailsRouteFixture, token: String): JSONObject {
        val state = detailsJson(f.send(path = "/theme/navigation"))
        return JSONObject().put("source", state.getString("source")).put("turn", state.getLong("turn"))
            .put("choice", token)
    }

    private fun token(f: ThemeDetailsRouteFixture): String = runBlocking {
        f.host.detailsPreview.offers.choices().single().choice
    }

    /** Exact512-byte choice packets preserve older3/5/6 shapes; no old route can enter Details directly. */
    @Test fun exactChoicePacketsCannotBecomeGenericNavigationOrLaunches() = ThemeDetailsRouteFixture().use { f ->
        f.host.detailsPreview.offers.producer().publish(listOf(candidate())) { true }
        val good = command(f, token(f))
        val invalid = listOf("{}", "[]", "null", "{", good.toString() + " ".repeat(513)) +
            listOf("context", "action", "path", "key", "game").map {
                JSONObject(good.toString()).put(it, "play").toString()
            } + listOf("play", "../game", candidate().game.gameId.toString(), "").map {
                JSONObject(good.toString()).put("choice", it).toString()
            } + listOf(-1, 1.5, "1", 9_007_199_254_740_992L).map {
                JSONObject(good.toString()).put("turn", it).toString()
            } + listOf(false, "0".repeat(31)).map {
                JSONObject(good.toString()).put("source", it).toString()
            }
        for (packet in invalid) assertEquals(packet, 422, detailsStatus(f.send(packet)))
        val old = detailsJson(f.send(path = "/theme/navigation"))
        assertEquals(422, detailsStatus(f.send(JSONObject(old.toString()).put("context", "details").toString(),
            "/theme/navigation")))
        assertEquals(setOf("source", "turn", "context"), old.keys().asSequence().toSet())
        assertEquals(5, detailsJson(f.send(path = "/theme/companion")).length())
        assertEquals(6, detailsJson(f.send(path = "/theme/element")).length())
        assertEquals(512, f.session.bodyLimit(f.peer, "POST", "/theme/details", true))
        assertEquals(404, detailsStatus(f.send(good.toString(), method = "PUT")))
        assertEquals(0, f.selections)
        f.unchanged()
    }

    /** Deliberate handoff retains the chosen native value, while typed exit consumes its preview authority. */
    @Test fun oneSharedTurnOwnsDetailsSelectionNoOpAndTypedExit() = ThemeDetailsRouteFixture().use { f ->
        val producer = f.host.detailsPreview.offers.producer()
        producer.publish(listOf(candidate())) { true }
        val token = token(f)
        val packet = command(f, token)
        val selected = detailsJson(f.send(packet.toString()))
        assertEquals(packet.getLong("turn") + 1, selected.getLong("turn"))
        assertEquals(token, selected.getString("selected"))
        assertEquals(candidate().game, checkNotNull(f.host.detailsPreview.selection).game)
        assertEquals("details", detailsJson(f.send(path = "/theme/navigation")).getString("context"))
        assertEquals(409, detailsStatus(f.send(packet.toString())))
        f.host.observe(ThemeContext.CONTROLS)
        assertEquals(ThemeContext.DETAILS, f.host.snapshot()?.context)
        producer.close()
        assertEquals(selected.toString(), detailsJson(f.send(command(f, token).toString())).toString())
        val presence = f.host.companionPreview.producer().also { it.publish(true) }
        try {
            val stale = command(f, token).toString()
            val scene = detailsJson(f.send(path = "/theme/companion"))
            val wall = JSONObject().put("source", scene.getString("source")).put("turn", scene.getLong("turn"))
                .put("companion", "wall")
            assertEquals(200, detailsStatus(f.send(wall.toString(), "/theme/companion")))
            assertEquals(409, detailsStatus(f.send(stale)))
            assertEquals(candidate().game, checkNotNull(f.host.detailsPreview.selection).game)
        } finally { presence.close() }
        val back = detailsJson(f.send(path = "/theme/navigation")).put("context", "controls")
        assertEquals(200, detailsStatus(f.send(back.toString(), "/theme/navigation")))
        assertNull(f.host.detailsPreview.selection)
        assertEquals(409, detailsStatus(f.send(command(f, token).toString())))
        f.unchanged()
    }

    /** Re-registering the same root must retire its old publisher as well as its old source/turn. */
    @Test fun aRootResetCannotRepublishItsOldNativeGameChoices() = ThemeDetailsRouteFixture().use { f ->
        val producer = f.host.detailsPreview.offers.producer()
        producer.publish(listOf(candidate())) { true }
        val stale = command(f, token(f)).toString()
        f.registry.register(f.host).use {
            producer.publish(listOf(candidate())) { true }
            producer.close()
            val state = detailsJson(f.send())
            assertEquals(0, state.getJSONArray("choices").length())
            assertTrue(state.isNull("selected"))
            assertEquals(409, detailsStatus(f.send(stale)))
            assertEquals(0, f.selections)
            f.unchanged()
        }
    }

    /** Queued selection is fenced by peer/Stop/root/visibility/common-turn retirement before dispatch. */
    @Test fun queuedDetailsCannotActAfterItsAuthorityRetires() {
        for (retirement in listOf("peer", "stop", "root", "hidden", "turn")) {
            val queue = LinkedBlockingQueue<Runnable>()
            val dispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
            }
            ThemeDetailsRouteFixture(dispatcher).use { f ->
                f.host.detailsPreview.offers.producer().publish(listOf(candidate())) { true }
                val packet = command(f, token(f)).toString()
                val worker = Executors.newSingleThreadExecutor()
                try {
                    val pending = worker.submit<String> { f.send(packet) }
                    val dispatch = checkNotNull(queue.poll(2, TimeUnit.SECONDS))
                    retire(f, retirement)
                    dispatch.run()
                    assertEquals(retirement, if (retirement in setOf("peer", "stop")) 403 else 409,
                        detailsStatus(pending.get(3, TimeUnit.SECONDS)))
                    assertEquals(retirement, 0, f.selections)
                    assertNull(f.host.detailsPreview.selection)
                    f.unchanged()
                } finally { worker.shutdownNow() }
            }
        }
    }

    /** A real proof suspension holds no session lock and must recheck every authority before choosing. */
    @Test fun suspendedSourceProofCannotOutlivePeerRootTurnOrStop() {
        for (retirement in listOf("peer", "stop", "root", "hidden", "turn")) {
            ThemeDetailsRouteFixture().use { f ->
                val gate = CompletableDeferred<Boolean>()
                val entered = CountDownLatch(1)
                var wait = false
                f.host.detailsPreview.offers.producer().publish(listOf(candidate())) {
                    if (wait) { entered.countDown(); gate.await() } else true
                }
                val packet = command(f, token(f)).toString()
                wait = true
                val worker = Executors.newSingleThreadExecutor()
                try {
                    val pending = worker.submit<String> { f.send(packet) }
                    assertTrue(entered.await(2, TimeUnit.SECONDS))
                    retire(f, retirement)
                    gate.complete(true)
                    assertEquals(retirement, if (retirement in setOf("peer", "stop")) 403 else 409,
                        detailsStatus(pending.get(3, TimeUnit.SECONDS)))
                    assertEquals(retirement, 0, f.selections)
                    assertNull(f.host.detailsPreview.selection)
                    f.unchanged()
                } finally { gate.complete(false); worker.shutdownNow() }
            }
        }
    }

    /** Source withdrawal withholds selected labels; a concurrent GET proof never blocks session Stop. */
    @Test fun sourceWithdrawalAndIndependentCatalogStopWithholdPrivateMetadata() = ThemeDetailsRouteFixture().use { f ->
        var ready = true
        val gate = CompletableDeferred<Boolean>()
        val entered = CountDownLatch(1)
        var wait = false
        f.host.detailsPreview.offers.producer().publish(listOf(candidate())) {
            if (wait) { entered.countDown(); gate.await() } else ready
        }
        val token = token(f)
        detailsJson(f.send(command(f, token).toString()))
        ready = false
        val hidden = detailsJson(f.send())
        assertEquals(0, hidden.getJSONArray("choices").length())
        assertTrue(hidden.isNull("selected"))
        assertEquals(409, detailsStatus(f.send(command(f, token).toString())))
        ready = true; wait = true
        val worker = Executors.newSingleThreadExecutor()
        try {
            val pending = worker.submit<String> { f.send() }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            f.session.close()
            gate.complete(true)
            assertEquals(403, detailsStatus(pending.get(3, TimeUnit.SECONDS)))
            f.unchanged()
        } finally { gate.complete(false); worker.shutdownNow() }
    }

    /** Timeout cancels queued native work, so resuming it cannot publish a preview afterward. */
    @Test fun timedOutDetailsSelectionCannotExecuteWhenItsQueueResumes() {
        val queue = LinkedBlockingQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
        }
        ThemeDetailsRouteFixture(dispatcher).use { f ->
            f.host.detailsPreview.offers.producer().publish(listOf(candidate())) { true }
            val packet = command(f, token(f)).toString()
            val worker = Executors.newSingleThreadExecutor()
            try {
                val pending = worker.submit<String> { f.send(packet) }
                val dispatch = checkNotNull(queue.poll(2, TimeUnit.SECONDS))
                assertEquals(409, detailsStatus(pending.get(4, TimeUnit.SECONDS)))
                dispatch.run()
                assertEquals(0, f.selections)
                assertNull(f.host.detailsPreview.selection)
                f.unchanged()
            } finally { worker.shutdownNow() }
        }
    }

    private fun retire(f: ThemeDetailsRouteFixture, retirement: String) {
        when (retirement) {
            "peer" -> f.session.claim("new-details-peer")
            "stop" -> f.session.close()
            "root" -> f.lease.close()
            "hidden" -> f.live.set(false)
            "turn" -> f.host.invalidate()
        }
    }
}
