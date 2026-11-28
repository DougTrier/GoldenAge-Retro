/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.ThemeColorCommand
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Owned-file tests for the live editor's durable/authorized boundary; never loads or changes the user's look. */
@RunWith(AndroidJUnit4::class)
class ThemeColorEditorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "theme-color-test-" + UUID.randomUUID())
    private val folder = File(root, "owner")
    private val file get() = File(folder, "appearance.json")
    private val key = ThemeColorCommand.KEY
    private fun id(n: Int) = n.toString(16).padStart(32, '0')
    private fun generation() = Appearance.colorGeneration()
    private fun state() = checkNotNull(Appearance.colorState(generation()))
    private fun set(n: Int, expected: Long, color: String) =
        Appearance.editColor(generation(), ThemeColorCommand(id(n), expected, color))

    @Before fun ownedOwner() {
        assertTrue(context.packageName in setOf("com.goldenageretro.launcher.proof", "com.goldenageretro.launcher.themeproof"))
        folder.mkdirs()
        file.writeText(JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
        Appearance.load(file)
    }

    @After fun restoreOwner() { Appearance.load(context); root.deleteRecursively() }

    @Test fun savingReplayReloadAndUndoShareOneDurableHistory() {
        assertEquals("saved", set(1, 0, "#224488").status)
        assertEquals(1L, state().revision)
        assertEquals("#224488", Appearance.shown.value.overrides[key])
        assertTrue(set(1, 0, "#224488").replayed)
        assertEquals(1L, state().revision)
        assertEquals("conflict", set(1, 1, "#DD8844").status)
        Appearance.load(file)
        assertEquals("#224488", state().color)
        assertTrue(state().canUndo)
        assertTrue(set(1, 0, "#224488").replayed)
        assertEquals("saved", Appearance.editColor(generation(), ThemeColorCommand(id(2), 1, null)).status)
        assertFalse(Appearance.shown.value.overrides.containsKey(key))
        assertFalse(state().canUndo)
        assertEquals(2L, state().revision)
    }

    @Test fun existingNoFillSurvivesReadColorAndUndo() {
        assertTrue(Appearance.set(key, com.goldenageretro.theme.Theme.NO_FILL))
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        val before = file.readBytes()
        val original = state()
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, original.color)
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, original.effective)
        assertNotNull(com.goldenageretro.theme.ThemeColor.parse(original.pickerColor))
        assertArrayEquals(before, file.readBytes())
        assertEquals("saved", set(1, original.revision, "#224488").status)
        assertEquals("saved", Appearance.editColor(generation(), ThemeColorCommand(id(2), state().revision, null)).status)
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, state().color)
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, state().effective)
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        Appearance.load(file)
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, state().effective)
        assertTrue(Appearance.set(key, null))
        assertTrue(Appearance.set("all.fill", com.goldenageretro.theme.Theme.NO_FILL))
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, state().color)
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, state().effective)
        assertNotNull(com.goldenageretro.theme.ThemeColor.parse(state().pickerColor))
        assertEquals("saved", set(3, state().revision, "#224488").status)
        assertEquals("saved", Appearance.editColor(generation(), ThemeColorCommand(id(4), state().revision, null)).status)
        assertFalse(Appearance.shown.value.overrides.containsKey(key))
        assertEquals(com.goldenageretro.theme.Theme.NO_FILL, state().effective)
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun nativeChangesAndAbaRefuseStaleColorAndUndo() {
        assertEquals("saved", set(1, 0, "#224488").status)
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        assertEquals("conflict", set(2, 1, "#DD8844").status)
        assertEquals("nothingToUndo", Appearance.editColor(generation(), ThemeColorCommand(id(3), 2, null)).status)
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertTrue(Appearance.set("metric.cornerDp", null))
        assertEquals("conflict", set(4, 1, "#DD8844").status)
        assertEquals("#224488", state().color)
    }

    @Test fun failedPublicationRollsBackStateReceiptAndHistory() {
        assertEquals("saved", set(1, 0, "#224488").status)
        val bytes = file.readBytes()
        val held = File(root, "held")
        assertTrue(folder.renameTo(held)); folder.writeText("test-owned write obstruction")
        try {
            assertEquals("notSaved", set(2, 1, "#DD8844").status)
            assertEquals(1L, state().revision)
            assertEquals("#224488", state().color)
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals("saved", set(2, 1, "#DD8844").status)
        assertEquals("saved", Appearance.editColor(generation(), ThemeColorCommand(id(3), 2, null)).status)
        assertEquals("#224488", state().color)
    }

    @Test fun noOpAndHistoryBoundsKeepOneStepPerCompletedChange() {
        assertEquals("saved", set(1, 0, "#224488").status)
        assertEquals("saved", set(2, 1, "#224488").status)
        assertEquals(1L, state().revision)
        for (n in 3..36) assertEquals("saved", set(n, state().revision, if (n % 2 == 0) "#224488" else "#DD8844").status)
        val json = JSONObject(file.readText())
        assertEquals(30, json.getJSONArray("history").length())
        assertEquals(30, json.getJSONArray("colorHistory").length())
        assertFalse(json.toString().contains("csrf"))
    }

    @Test fun undoRestoresOnlyTheLastCompletedColorAndKeepsEarlierWork() {
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        assertEquals("saved", set(1, state().revision, "#224488").status)
        assertEquals("saved", set(2, state().revision, "#DD8844").status)
        val beforeUndo = state().revision
        assertEquals("saved", Appearance.editColor(generation(), ThemeColorCommand(id(3), beforeUndo, null)).status)
        assertEquals("#224488", state().color)
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals(beforeUndo + 1, state().revision)
        Appearance.load(file)
        assertEquals("#224488", state().color)
        assertTrue(state().canUndo)
    }

    /** Hold the owner lock so a native caller waits while the PC transaction publishes first. */
    private fun nativeAfterPc(edit: () -> Boolean) {
        val monitor = checkNotNull(Appearance::class.java.getDeclaredField("lock")
            .apply { isAccessible = true }.get(null))
        val result = java.util.concurrent.atomic.AtomicBoolean()
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val writer = Thread {
            try { result.set(edit()) } catch (error: Throwable) { failure.set(error) }
        }
        try {
            synchronized(monitor) {
                writer.start()
                val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
                while (writer.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1)
                assertEquals("Native writer did not reach the owner lock", Thread.State.BLOCKED, writer.state)
                assertEquals("saved", set(1, 0, "#224488").status)
            }
        } finally { writer.join(5_000) }
        assertFalse("Owned writer did not finish", writer.isAlive)
        assertNull(failure.get())
        assertTrue(result.get())
        assertEquals("A native edit erased the PC's completed change", "#224488", state().color)
        assertEquals(2L, state().revision)
    }

    @Test fun waitingNativePropertyEditPreservesTheCompletedPcColor() {
        nativeAfterPc { Appearance.set("metric.cornerDp", "12") }
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
    }

    @Test fun waitingNativeGroupedEditPreservesTheCompletedPcColor() {
        nativeAfterPc { Appearance.setMany(mapOf("metric.cornerDp" to "12", "color.accent" to "#F1CF8E")) }
        assertEquals("12", Appearance.shown.value.overrides["metric.cornerDp"])
        assertEquals("#F1CF8E", Appearance.shown.value.overrides["color.accent"])
    }

    @Test fun waitingNativeBackdropEditPreservesTheCompletedPcColor() {
        nativeAfterPc { Appearance.setBackdrop(com.goldenageretro.launcher.appearance.ScreenScope.BOTH, "a".repeat(64)) }
        assertEquals("a".repeat(64), Appearance.shown.value.backdrops[com.goldenageretro.launcher.appearance.ScreenScope.BOTH])
    }

    private fun wire(response: Response): String = ByteArrayOutputStream().also(response::write).toString("UTF-8")
    private fun status(wire: String): Int = wire.substringAfter(' ').take(3).toInt()
    private fun body(wire: String) = JSONObject(wire.substringAfter("\r\n\r\n"))

    @Test fun themeInstanceRequiresItsGateAndCannotUseReceivingTools() {
        val session = ThemeColorSession()
        val server = TransferServer(context, InetAddress.getByName("127.0.0.1"),
            TransferStore(context, File(root, "journal")), session) {}
        val route = TransferServer::class.java.getDeclaredMethod("route", Request::class.java).apply { isAccessible = true }
        fun request(method: String, path: String, headers: Map<String, String>, data: String = ""): String =
            wire(route.invoke(server, Request(method, path, "", headers, data.toByteArray())) as Response)
        val head = mapOf("host" to "127.0.0.1:0", "origin" to server.origin)
        try {
            assertEquals(401, status(request("GET", "/theme", head)))
            val paired = request("POST", "/pair", head, JSONObject().put("code", server.code).toString())
            val cookie = paired.lineSequence().first { it.startsWith("Set-Cookie:") }.substringAfter(": ").substringBefore(';')
            val auth = head + mapOf("cookie" to cookie, "x-goldenage-csrf" to body(paired).getString("csrf"))
            assertEquals(200, status(request("GET", "/theme", auth)))
            assertEquals(403, status(request("POST", "/theme", auth + ("origin" to "https://foreign.example"), "{}")))
            assertEquals(401, status(request("POST", "/theme", auth - "x-goldenage-csrf", "{}")))
            for (path in listOf("/plan", "/publish", "/game", "/account", "/stream-key")) {
                assertEquals(404, status(request("POST", path, auth, "{}")))
            }
            assertEquals(404, status(request("GET", "/library", auth)))
            val command = ThemeColorCommand(id(1), 0, "#224488").json().toString()
            assertEquals(200, status(request("POST", "/theme", auth, command)))
            assertEquals(400, status(request("POST", "/theme", auth, "{\"action\":\"set\"}")))
            session.close()
            assertEquals(403, status(request("POST", "/theme", auth, command)))
        } finally { server.stop() }
    }

    private fun request(server: TransferServer, method: String, path: String,
        headers: Map<String, String>, data: String = ""): String {
        val route = TransferServer::class.java.getDeclaredMethod("route", Request::class.java).apply { isAccessible = true }
        return wire(route.invoke(server, Request(method, path, "", headers, data.toByteArray())) as Response)
    }

    @Test fun themePairDoesNotPersistRememberedAuthorization() {
        val remembered = File(context.filesDir, "transfer-remembered.json")
        val before = remembered.takeIf { it.exists() }?.readBytes()
        val server = TransferServer(context, InetAddress.getByName("127.0.0.1"),
            TransferStore(context, File(root, "journal")), ThemeColorSession()) {}
        try {
            val paired = request(server, "POST", "/pair", mapOf("host" to "127.0.0.1:0", "origin" to server.origin),
                JSONObject().put("code", server.code).put("remember", true).put("name", "owned-editor-fixture").toString())
            assertEquals(200, status(paired))
            assertFalse("Editor authorization must remain live-session only", paired.contains("Max-Age="))
            assertArrayEquals(before, remembered.takeIf { it.exists() }?.readBytes())
        } finally {
            server.stop()
            if (before == null) remembered.delete() else remembered.writeBytes(before)
        }
    }

    @Test fun newEditorPairingRetiresTheEarlierBrowser() {
        val server = TransferServer(context, InetAddress.getByName("127.0.0.1"),
            TransferStore(context, File(root, "journal")), ThemeColorSession()) {}
        val head = mapOf("host" to "127.0.0.1:0", "origin" to server.origin)
        fun pair(): Map<String, String> {
            val paired = request(server, "POST", "/pair", head, JSONObject().put("code", server.code).toString())
            assertEquals(200, status(paired))
            val cookie = paired.lineSequence().first { it.startsWith("Set-Cookie:") }.substringAfter(": ").substringBefore(';')
            return head + mapOf("cookie" to cookie, "x-goldenage-csrf" to body(paired).getString("csrf"))
        }
        try {
            val first = pair()
            assertEquals(200, status(request(server, "GET", "/theme", first)))
            val second = pair()
            assertEquals(401, status(request(server, "GET", "/theme", first)))
            assertEquals(200, status(request(server, "GET", "/theme", second)))
            val command = ThemeColorCommand(id(1), 0, "#224488").json().toString()
            assertEquals(401, status(request(server, "POST", "/theme", first, command)))
            assertEquals(200, status(request(server, "POST", "/theme", second, command)))
        } finally { server.stop() }
    }

    @Test fun anAlreadyAdmittedOldPeerCannotWriteAfterReplacement() {
        val session = ThemeColorSession()
        session.claim("first-synthetic-peer")
        session.claim("second-synthetic-peer")
        val command = ThemeColorCommand(id(1), 0, "#224488").json()
        assertEquals(403, status(wire(session.forPeer("first-synthetic-peer") { session.change(command) })))
        assertEquals(0L, state().revision)
        assertEquals(200, status(wire(session.forPeer("second-synthetic-peer") { session.change(command) })))
        session.close()
        assertEquals(403, status(wire(session.forPeer("second-synthetic-peer") { session.change(command) })))
    }

    @Test fun retiredOwnerAndStoppedReceiverCannotResumeEditing() {
        val old = ThemeColorSession()
        Appearance.load(file)
        assertEquals(409, status(wire(old.state())))
        val server = TransferServer(context, InetAddress.getByName("127.0.0.1"),
            TransferStore(context, File(root, "journal")), ThemeColorSession()) {}
        server.stop()
        try { server.start(); fail("A stopped editor opened a socket") } catch (_: java.io.IOException) { }
        assertEquals(0, server.port)
        assertEquals(0L, state().revision)
    }
}
