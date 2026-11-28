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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Old-API-compatible missing-route regressions can execute unchanged against the earlier installed app. */
class ThemeDetailsAdmissionTest {
    /** The root offers bounded empty metadata without inventing a game or mutating appearance. */
    @Test fun nativeDetailsCatalogExistsWithoutFabricatedGames() = ThemeDetailsRouteFixture().use { f ->
        val state = detailsJson(f.send())
        assertEquals(setOf("source", "turn", "choices", "selected"), state.keys().asSequence().toSet())
        assertEquals(0, state.getJSONArray("choices").length())
        assertTrue(state.isNull("selected"))
        f.unchanged()
    }

    /** An otherwise valid unknown choice is a stale/unavailable selection, never a general route or launch. */
    @Test fun anUnknownNativeChoiceIsRefusedByTheDetailsRoute() = ThemeDetailsRouteFixture().use { f ->
        val root = detailsJson(f.send(path = "/theme/navigation"))
        val command = JSONObject().put("source", root.getString("source")).put("turn", root.getLong("turn"))
            .put("choice", "0".repeat(32))
        assertEquals(409, detailsStatus(f.send(command.toString())))
        assertEquals(0, f.selections)
        f.unchanged()
    }
}

/** This fixture deliberately depends only on APIs available in the earlier6d57 app. */
internal class ThemeDetailsRouteFixture(dispatcher: CoroutineDispatcher = Dispatchers.Unconfined) : AutoCloseable {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root: File
    private val file: File
    private val before: ByteArray
    val scope = CoroutineScope(dispatcher + SupervisorJob())
    val live = AtomicBoolean(true)
    var selections = 0
    val host = ThemeContextHost(scope, live::get) { selections++ }
    val registry = ThemeContextRegistry()
    val lease = registry.register(host)
    val peer = "details-test-peer"
    val session: ThemeColorSession

    init {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        root = File(context.cacheDir, "details-route-" + UUID.randomUUID()).apply { check(mkdir()) }
        file = File(root, "appearance.json")
        file.writeText(JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
        Appearance.load(file)
        before = file.readBytes()
        session = ThemeColorSession(context, contexts = registry).also { it.claim(peer) }
    }

    fun send(body: String? = null, path: String = "/theme/details",
        method: String = if (body == null) "GET" else "POST"): String = ByteArrayOutputStream().also {
        session.route(peer, Request(method, path, "", emptyMap(), body?.toByteArray() ?: byteArrayOf()),
            "synthetic").write(it)
    }.toString("UTF-8")

    fun unchanged() = assertArrayEquals(before, file.readBytes())

    override fun close() {
        session.close(); lease.close(); scope.cancel(); Appearance.load(context); root.deleteRecursively()
    }
}

internal fun detailsStatus(wire: String): Int = wire.substringAfter(' ').take(3).toInt()

internal fun detailsJson(wire: String): JSONObject {
    assertEquals("Details metadata must come from the actual native root", 200, detailsStatus(wire))
    return JSONObject(wire.substringAfter("\r\n\r\n"))
}
