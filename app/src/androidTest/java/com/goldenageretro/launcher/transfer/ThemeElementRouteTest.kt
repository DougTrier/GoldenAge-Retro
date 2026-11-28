/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.ThemeContextHost
import com.goldenageretro.launcher.appearance.ThemeContextRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Fixed native element selection; no theme write or general input capability. */
class ThemeElementRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var file: File
    private val peer = "element-test-peer"

    /** Use one new UUID look in the isolated test package; no existing appearance file is replaced. */
    @Before fun ownLook() {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        root = File(context.cacheDir, "element-route-" + UUID.randomUUID()).apply { check(mkdir()) }
        file = File(root, "appearance.json")
        file.writeText(JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
        Appearance.load(file)
    }
    /** Restore the normal Appearance owner and remove only this test cache directory. */
    @After fun restoreLook() { Appearance.load(context); root.deleteRecursively() }

    private fun status(wire: String) = wire.substringAfter(' ').take(3).toInt()
    private fun json(wire: String): JSONObject {
        assertEquals("Element metadata must use the native root", 200, status(wire))
        return JSONObject(wire.substringAfter("\r\n\r\n"))
    }
    private fun command(state: JSONObject, element: String = "gameCard") = JSONObject()
        .put("source", state.getString("source")).put("turn", state.getLong("turn")).put("element", element)

    private inner class Fixture(dispatcher: CoroutineDispatcher = Dispatchers.Unconfined) : AutoCloseable {
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val live = AtomicBoolean(true)
        var selections = 0
        val host = ThemeContextHost(scope, live::get) { selections++ }
        val registry = ThemeContextRegistry()
        val lease = registry.register(host)
        val producer = host.companionPreview.producer().also { it.publish(true) }
        val session = ThemeColorSession(context, contexts = registry).also { it.claim(peer) }
        val before = file.readBytes()
        fun send(body: String? = null, path: String = "/theme/element",
            method: String = if (body == null) "GET" else "POST"): String = ByteArrayOutputStream().also {
            session.route(peer, Request(method, path, "", emptyMap(), body?.toByteArray() ?: byteArrayOf()),
                "synthetic").write(it)
        }.toString("UTF-8")
        fun unchanged() = assertArrayEquals(before, file.readBytes())
        override fun close() { session.close(); producer.close(); lease.close(); scope.cancel() }
    }

    /** Admit one exact enum command and refuse malformed, mixed, stale or oversized packets. */
    @Test fun onlyTheExactBoundedNativeElementPacketIsAdmitted() = Fixture().use { f ->
        val state = json(f.send())
        assertEquals("primaryButton", state.getString("element"))
        val good = command(state)
        val invalid = listOf("{}", "[]", "null", "{", good.toString() + " ".repeat(513),
            JSONObject(good.toString()).put("context", "library").toString(),
            JSONObject(good.toString()).put("companion", "wall").toString(),
            JSONObject(good.toString()).put("source", "0".repeat(31)).toString(),
            JSONObject(good.toString()).put("source", false).toString(),
            JSONObject(good.toString()).put("turn", -1).toString(),
            JSONObject(good.toString()).put("turn", "1").toString(),
            JSONObject(good.toString()).put("turn", 1.5).toString(),
            JSONObject(good.toString()).put("turn", 9_007_199_254_740_992L).toString()) +
            listOf("play", "KEYCODE_ENTER", "../gameCard", "GAME_CARD", "", "library").map {
                JSONObject(good.toString()).put("element", it).toString()
            }
        for (packet in invalid) assertEquals(packet, 422, status(f.send(packet)))
        assertEquals(409, status(f.send(JSONObject(good.toString()).put("source", "0".repeat(32)).toString())))
        val selected = json(f.send(good.toString()))
        assertEquals("gameCard", selected.getString("element"))
        assertEquals(state.getLong("turn") + 1, selected.getLong("turn"))
        assertEquals(selected.toString(), json(f.send(command(selected).toString())).toString())
        f.unchanged()
    }

    /** Preserve both older JSON shapes while all three command families share one native turn. */
    @Test fun coherentElementMetadataPreservesOlderPacketsAndOneSharedTurn() = Fixture().use { f ->
        val state = json(f.send())
        assertEquals(setOf("source", "turn", "context", "companion", "companionAvailable", "element"),
            state.keys().asSequence().toSet())
        val main = json(f.send(path = "/theme/navigation"))
        val scene = json(f.send(path = "/theme/companion"))
        assertEquals(setOf("source", "turn", "context"), main.keys().asSequence().toSet())
        assertEquals(setOf("source", "turn", "context", "companion", "companionAvailable"),
            scene.keys().asSequence().toSet())
        assertEquals(state.getLong("turn"), main.getLong("turn"))
        assertEquals(422, status(f.send(state.toString(), "/theme/navigation")))
        assertEquals(200, status(f.send(main.put("context", "library").toString(), "/theme/navigation")))
        assertEquals(409, status(f.send(command(state).toString())))
        val selected = json(f.send(command(json(f.send())).toString()))
        assertEquals("controls", selected.getString("context"))
        assertEquals("gameCard", selected.getString("element"))
        val staleScene = JSONObject().put("source", scene.getString("source"))
            .put("turn", scene.getLong("turn")).put("companion", "wall")
        assertEquals(409, status(f.send(staleScene.toString(), "/theme/companion")))
        f.unchanged()
    }

    /** Exercise every native element key without changing any durable appearance bytes. */
    @Test fun everyExistingElementUsesTheNativeEnumWithoutDurableEdits() = Fixture().use { f ->
        for (element in com.goldenageretro.theme.ThemeElement.entries) {
            val selected = json(f.send(command(json(f.send()), element.key).toString()))
            assertEquals(element.key, selected.getString("element"))
            assertEquals("controls", selected.getString("context"))
        }
        f.unchanged()
    }

    /** Revoke queued commands before dispatch when any exact owner or common turn retires. */
    @Test fun aQueuedElementCannotActAfterPeerRootVisibilityOrSharedTurnRetirement() {
        for (retirement in listOf("peer", "stop", "root", "hidden", "presence-aba")) {
            val queue = LinkedBlockingQueue<Runnable>()
            val dispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
            }
            Fixture(dispatcher).use { f ->
                val packet = command(json(f.send())).toString()
                val worker = Executors.newSingleThreadExecutor()
                try {
                    val pending = worker.submit<String> { f.send(packet) }
                    val dispatch = checkNotNull(queue.poll(2, TimeUnit.SECONDS))
                    when (retirement) {
                        "peer" -> f.session.claim("replacement")
                        "stop" -> f.session.close()
                        "root" -> f.lease.close()
                        "hidden" -> f.live.set(false)
                        "presence-aba" -> { f.producer.publish(false); f.producer.publish(true) }
                    }
                    dispatch.run()
                    assertEquals(retirement, if (retirement in setOf("peer", "stop")) 403 else 409,
                        status(pending.get(3, TimeUnit.SECONDS)))
                    assertEquals(retirement, 0, f.selections)
                    assertEquals(com.goldenageretro.theme.ThemeElement.PRIMARY_BUTTON, f.host.previewElement)
                    f.unchanged()
                } finally { worker.shutdownNow() }
            }
        }
    }

    /** Refuse wrong methods and prove timed-out native work cannot execute after its queue resumes. */
    @Test fun aTimedOutOrWrongMethodElementCannotExecuteLater() {
        val queue = LinkedBlockingQueue<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
        }
        Fixture(dispatcher).use { f ->
            val packet = command(json(f.send())).toString()
            assertEquals(404, status(f.send(packet, method = "PUT")))
            assertEquals(512, f.session.bodyLimit(peer, "POST", "/theme/element", true))
            val worker = Executors.newSingleThreadExecutor()
            try {
                val pending = worker.submit<String> { f.send(packet) }
                val dispatch = checkNotNull(queue.poll(2, TimeUnit.SECONDS))
                assertEquals(409, status(pending.get(4, TimeUnit.SECONDS)))
                dispatch.run()
                assertEquals(0, f.selections)
                assertEquals(com.goldenageretro.theme.ThemeElement.PRIMARY_BUTTON, f.host.previewElement)
                f.unchanged()
            } finally { worker.shutdownNow() }
        }
    }
}
