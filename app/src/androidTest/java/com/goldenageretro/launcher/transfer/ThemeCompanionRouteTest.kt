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
import com.goldenageretro.launcher.appearance.ThemeCompanionScene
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

/** Authenticated scene routes with a UUID-owned appearance file; no library, package or generic input access. */
class ThemeCompanionRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "companion-route-" + UUID.randomUUID())
    private val file = File(root, "appearance.json")
    private val peer = "synthetic-scene-peer"

    @Before fun ownedOwner() {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        check(root.mkdir())
        file.writeText(JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
        Appearance.load(file)
    }

    @After fun restoreOwner() { Appearance.load(context); root.deleteRecursively() }

    private fun request(session: ThemeColorSession, body: String? = null, path: String = "/theme/companion",
        token: String = peer): String = ByteArrayOutputStream().also {
        session.route(token, Request(if (body == null) "GET" else "POST", path, "", emptyMap(),
            body?.toByteArray() ?: byteArrayOf()), "synthetic").write(it)
    }.toString("UTF-8")

    private fun status(wire: String) = wire.substringAfter(' ').take(3).toInt()
    private fun body(wire: String) = JSONObject(wire.substringAfter("\r\n\r\n"))
    private fun command(state: JSONObject) = JSONObject().put("source", state.getString("source"))
        .put("turn", state.getLong("turn")).put("companion", "wall")

    @Test fun onlyTheExactBoundedScenePacketIsAdmitted() {
        val registry = ThemeContextRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val host = ThemeContextHost(scope, { true }) { error("Scene route cannot navigate Main") }
        val lease = registry.register(host)
        host.companionPreview.producer().publish(true)
        val session = ThemeColorSession(context, contexts = registry).also { it.claim(peer) }
        try {
            val before = file.readBytes()
            val state = body(request(session))
            val good = command(state)
            val invalid = listOf("{}", "[]", "null", "{", good.toString() + " ".repeat(513),
                JSONObject(good.toString()).put("context", "library").toString(),
                JSONObject(good.toString()).put("source", "0".repeat(31)).toString(),
                JSONObject(good.toString()).put("source", true).toString(),
                JSONObject(good.toString()).put("turn", -1).toString(),
                JSONObject(good.toString()).put("turn", "1").toString(),
                JSONObject(good.toString()).put("turn", 1.5).toString(),
                JSONObject(good.toString()).put("turn", 9_007_199_254_740_992L).toString()) +
                listOf("play", "KEYCODE_ENTER", "../wall", "WALL", "", "library").map {
                    JSONObject(good.toString()).put("companion", it).toString()
                }
            for (packet in invalid) assertEquals(packet, 422, status(request(session, packet)))
            assertEquals(ThemeCompanionScene.DEFAULT, host.companionPreview.scene)
            assertEquals(409, status(request(session, JSONObject(good.toString())
                .put("source", "0".repeat(32)).toString())))
            assertEquals(200, status(request(session, good.toString())))
            assertEquals(ThemeCompanionScene.WALL, host.companionPreview.scene)
            assertEquals(409, status(request(session, good.toString())))
            assertArrayEquals(before, file.readBytes())
        } finally { session.close(); lease.close(); scope.cancel() }
    }

    @Test fun coherentSceneMetadataDoesNotWidenTheOlderMainPacket() {
        val registry = ThemeContextRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val host = ThemeContextHost(scope, { true }) { }
        val lease = registry.register(host)
        host.companionPreview.producer().publish(true)
        val session = ThemeColorSession(context, contexts = registry).also { it.claim(peer) }
        try {
            val before = file.readBytes()
            val scene = body(request(session))
            assertEquals(setOf("source", "turn", "context", "companion", "companionAvailable"),
                scene.keys().asSequence().toSet())
            val main = body(request(session, path = "/theme/navigation"))
            assertEquals(setOf("source", "turn", "context"), main.keys().asSequence().toSet())
            assertEquals(scene.getString("source"), main.getString("source"))
            assertEquals(scene.getLong("turn"), main.getLong("turn"))
            assertEquals(422, status(request(session, scene.toString(), "/theme/navigation")))
            assertEquals(200, status(request(session, main.put("context", "library").toString(), "/theme/navigation")))
            assertEquals(409, status(request(session, command(scene).toString())))
            assertArrayEquals(before, file.readBytes())
        } finally { session.close(); lease.close(); scope.cancel() }
    }

    @Test fun aQueuedSceneCannotActAfterAnyOwnerOrCapabilityRetirement() {
        for (retirement in listOf("peer", "stop", "root", "hidden", "capability", "capability-aba")) {
            val queue = LinkedBlockingQueue<Runnable>()
            val scope = CoroutineScope(object : CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
            } + SupervisorJob())
            val live = AtomicBoolean(true)
            val registry = ThemeContextRegistry()
            val host = ThemeContextHost(scope, live::get) { error("No Main navigation") }
            val lease = registry.register(host)
            val producer = host.companionPreview.producer().also { it.publish(true) }
            val session = ThemeColorSession(context, contexts = registry).also { it.claim(peer) }
            val worker = Executors.newSingleThreadExecutor()
            try {
                val before = file.readBytes()
                val packet = command(body(request(session))).toString()
                val pending = worker.submit<String> { request(session, packet) }
                val dispatch = checkNotNull(queue.poll(2, TimeUnit.SECONDS))
                when (retirement) {
                    "peer" -> session.claim("replacement")
                    "stop" -> session.close()
                    "root" -> lease.close()
                    "hidden" -> live.set(false)
                    "capability" -> producer.publish(false)
                    "capability-aba" -> { producer.publish(false); producer.publish(true) }
                    else -> error("Unknown fixture")
                }
                dispatch.run()
                assertEquals(retirement, if (retirement in setOf("peer", "stop")) 403 else 409,
                    status(pending.get(3, TimeUnit.SECONDS)))
                assertEquals(retirement, ThemeCompanionScene.DEFAULT, host.companionPreview.scene)
                assertArrayEquals(before, file.readBytes())
            } finally { session.close(); lease.close(); scope.cancel(); worker.shutdownNow() }
        }
    }

    @Test fun aTimedOutSceneCannotRunAfterTheNativeQueueResumes() {
        val queue = LinkedBlockingQueue<Runnable>()
        val scope = CoroutineScope(object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
        } + SupervisorJob())
        val registry = ThemeContextRegistry()
        val host = ThemeContextHost(scope, { true }) { error("No Main navigation") }
        val lease = registry.register(host)
        host.companionPreview.producer().publish(true)
        val session = ThemeColorSession(context, contexts = registry).also { it.claim(peer) }
        try {
            val before = file.readBytes()
            val initial = body(request(session))
            assertEquals(409, status(request(session, command(initial).toString())))
            checkNotNull(queue.poll(1, TimeUnit.SECONDS)).run()
            assertEquals(ThemeCompanionScene.DEFAULT, host.companionPreview.scene)
            assertEquals(initial.toString(), body(request(session)).toString())
            assertArrayEquals(before, file.readBytes())
        } finally { session.close(); lease.close(); scope.cancel() }
    }

    @Test fun unpairedRetiredAndWrongMethodRequestsCannotSelectAScene() {
        val registry = ThemeContextRegistry()
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val host = ThemeContextHost(scope, { true }) { error("No Main navigation") }
        val lease = registry.register(host)
        host.companionPreview.producer().publish(true)
        val session = ThemeColorSession(context, contexts = registry)
        try {
            val before = file.readBytes()
            assertEquals(403, status(request(session)))
            session.claim(peer)
            val packet = command(body(request(session))).toString()
            assertEquals(403, status(request(session, packet, token = "other")))
            val wire = ByteArrayOutputStream().also {
                session.route(peer, Request("PUT", "/theme/companion", "", emptyMap(), packet.toByteArray()),
                    "synthetic").write(it)
            }.toString("UTF-8")
            assertEquals(404, status(wire))
            assertEquals(512, session.bodyLimit(peer, "POST", "/theme/companion", true))
            session.close()
            assertEquals(403, status(request(session, packet)))
            assertEquals(ThemeCompanionScene.DEFAULT, host.companionPreview.scene)
            assertArrayEquals(before, file.readBytes())
        } finally { session.close(); lease.close(); scope.cancel() }
    }
}
