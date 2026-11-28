/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.IconDependency984
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.LookCredits897
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.appearance.ThemeLookChoice
import com.goldenageretro.launcher.appearance.ThemeTrialOwner
import com.goldenageretro.launcher.appearance.ThemeTrialTimer
import com.goldenageretro.launcher.appearance.ThemeViewPixels
import com.goldenageretro.launcher.appearance.ThemeViewRegistry
import com.goldenageretro.launcher.appearance.ThemeViewRequest
import com.goldenageretro.launcher.appearance.ThemeViewSource
import com.goldenageretro.launcher.appearance.ThemeViewTag
import com.goldenageretro.launcher.appearance.ThemeWorkspaceCommand
import com.goldenageretro.launcher.appearance.ThemeWorkspaceReceipt
import com.goldenageretro.theme.BuiltInLooks
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Isolated native owner/protocol evidence; synthetic sources below are not real-screen pixel qualification. */
class ThemeLookTrialTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "theme-trial-test-" + UUID.randomUUID())
    private val file = File(root, "owner/appearance.json")
    private val sessions = mutableListOf<ThemeColorSession>()
    private var sequence = 100

    @Before fun ownOwner() {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        check(file.parentFile!!.mkdirs()); seed(base())
    }

    @After fun restoreOwner() {
        sessions.forEach { it.close() }; Appearance.load(context); root.deleteRecursively()
    }

    private fun base() = Look(mapOf("color.accent" to "#112233"), emptyMap(),
        LookCredits897("Synthetic author", "Preserved baseline"),
        iconDependency = IconDependency984("com.synthetic.icons"))

    private fun seed(look: Look) {
        file.writeText(JSONObject().put("schema", 1).put("revision", 0).put("look", look.toJson()).toString())
        Appearance.load(file)
    }

    private fun session(registry: ThemeViewRegistry = ThemeViewRegistry()) =
        ThemeColorSession(context, registry).also { it.claim("trial-peer"); sessions += it }

    private fun route(session: ThemeColorSession, command: JSONObject? = null,
        peer: String = "trial-peer", path: String = "/theme/workspace"): Pair<Int, String> {
        val requestPath = path.substringBefore('?'); val query = path.substringAfter('?', "")
        val response = session.route(peer, Request(if (command == null) "GET" else "POST", requestPath, query,
            emptyMap(), command?.toString()?.toByteArray() ?: byteArrayOf()), "synthetic-device")
        val wire = ByteArrayOutputStream().also(response::write).toString("UTF-8")
        return wire.substringBefore("\r\n").split(' ')[1].toInt() to wire.substringAfter("\r\n\r\n")
    }

    private fun state(session: ThemeColorSession, command: JSONObject? = null): JSONObject {
        val (code, body) = route(session, command); assertEquals(body.take(120), 200, code)
        return JSONObject(body)
    }

    private fun command(action: String, value: String, revision: Long = 0): JSONObject = JSONObject()
        .put("id", (++sequence).toString(16).padStart(32, '0')).put("revision", revision).put("action", action)
        .put("key", if (action in setOf("keep", "cancel")) "trial" else "look").put("value", value)

    private fun choice(state: JSONObject, kind: String): String {
        val options = state.getJSONObject("looks").getJSONArray("options")
        return (0 until options.length()).map(options::getJSONObject).first { it.getString("kind") == kind }
            .getString("value")
    }

    private fun trying(session: ThemeColorSession): Pair<JSONObject, JSONObject> {
        val read = state(session)
        val cmd = command("try", choice(read, "bundled"), read.getLong("revision"))
        return cmd to state(session, cmd)
    }

    @Test fun tryIsEphemeralExactRetriesDoNotRestartAndOrdinaryWritesStayBlocked() {
        val session = session(); val bytes = file.readBytes()
        val (cmd, trial) = trying(session); val preview = Appearance.shown.value
        assertEquals("trying", trial.getString("outcome")); assertEquals(0L, trial.getLong("revision"))
        assertFalse(trial.getBoolean("canUndo")); assertArrayEquals(bytes, file.readBytes())
        assertEquals(trial.getJSONObject("trial").toString(), state(session, cmd).getJSONObject("trial").toString())
        assertTrue(state(session, cmd).getBoolean("replayed")); assertEquals(preview, Appearance.shown.value)
        assertNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertEquals(409, route(session()).first)
        val set = command("set", "#ABCDEF").put("key", "color.accent")
        assertEquals(409, route(session, set).first)
        assertEquals(409, route(session, command("name", "Not kept")).first)
        val undo = JSONObject().put("id", "f".repeat(32)).put("revision", 0).put("action", "undo")
        assertEquals(409, route(session, undo).first)
        assertEquals(409, route(session, path = "/theme").first); assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun keepDurablyReplaysAfterReloadAndOneUndoRestoresTheCreditedBaseline() {
        val baseline = Appearance.shown.value; assertTrue(Appearance.name("Base")); val names = Appearance.names()
        var session = session(); val trial = trying(session).second; val preview = Appearance.shown.value
        val keep = command("keep", trial.getJSONObject("trial").getString("id"))
        val saved = state(session, keep)
        assertEquals("saved", saved.getString("outcome")); assertEquals(1L, saved.getLong("revision"))
        assertEquals(1, saved.getInt("undoDepth")); assertTrue(saved.isNull("trial"))
        assertNull(Appearance.trying.value)
        assertEquals(baseline.iconDependency, preview.iconDependency); assertEquals(names, Appearance.names())
        Appearance.load(file); session = session(); assertTrue(state(session, keep).getBoolean("replayed"))
        assertEquals(preview, Appearance.shown.value)
        val undo = JSONObject().put("id", "e".repeat(32)).put("revision", 1).put("action", "undo")
        assertEquals(0, state(session, undo).getInt("undoDepth")); assertEquals(baseline, Appearance.shown.value)
        Appearance.load(file); assertEquals(baseline, Appearance.shown.value); assertEquals(names, Appearance.names())
    }

    @Test fun failedKeepRetainsPreviewAndRollsBackTheReceiptBeforeExactRetry() {
        assertTrue(Appearance.name("Base")); val names = Appearance.names(); val session = session()
        val prior = command("look", choice(state(session), "saved")); state(session, prior)
        val bytes = file.readBytes(); val trial = trying(session).second; val preview = Appearance.shown.value
        val keep = command("keep", trial.getJSONObject("trial").getString("id"))
        val folder = file.parentFile!!; val held = File(root, "held")
        assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
        try {
            val (code, body) = route(session, keep); assertEquals(503, code)
            assertNotNull(JSONObject(body).optJSONObject("trial")); assertEquals(preview, Appearance.shown.value)
            assertEquals(names, Appearance.names())
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(bytes, file.readBytes())
        val priorReceipt = JSONObject(file.readText()).getJSONObject("workspaceReceipt").getJSONObject("command")
        assertEquals(prior.getString("id"), priorReceipt.getString("id"))
        assertEquals(1L, state(session, keep).getLong("revision")); assertEquals(preview, Appearance.shown.value)
        Appearance.load(file); assertTrue(state(session(), keep).getBoolean("replayed"))
    }

    @Test fun failedKeepCanBeCancelledWithoutPublishingItsCandidateOrReceipt() {
        val session = session(); val bytes = file.readBytes(); val baseline = Appearance.shown.value
        val trial = trying(session).second; val identity = trial.getJSONObject("trial").getString("id")
        val keep = command("keep", identity); val folder = file.parentFile!!; val held = File(root, "held")
        assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
        try { assertEquals(503, route(session, keep).first) }
        finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        state(session, command("cancel", identity)); assertEquals(baseline, Appearance.shown.value)
        assertEquals(409, route(session, keep).first); assertArrayEquals(bytes, file.readBytes())
        Appearance.load(file); assertEquals(baseline, Appearance.shown.value)
    }

    @Test fun cancelReplayCannotCancelANewerTrialAndRetiredTriesCannotResurrect() {
        val session = session(); val baseline = Appearance.shown.value; val bytes = file.readBytes()
        val (first, trial) = trying(session)
        val cancel = command("cancel", trial.getJSONObject("trial").getString("id"))
        assertEquals("cancelled", state(session, cancel).getString("outcome"))
        assertEquals(baseline, Appearance.shown.value)
        assertEquals(409, route(session, first).first)
        val next = trying(session).second.getJSONObject("trial").getString("id")
        val replay = state(session, cancel); assertTrue(replay.getBoolean("replayed"))
        assertEquals(next, replay.getJSONObject("trial").getString("id")); assertArrayEquals(bytes, file.readBytes())
        assertTrue(route(session, first).first != 200)
        assertEquals(next, state(session).getJSONObject("trial").getString("id"))
    }

    @Test fun stopAndPeerReplacementCancelOnlyTheExactNativeOwner() {
        val session = session(); val baseline = Appearance.shown.value
        trying(session); session.claim("replacement"); assertEquals(baseline, Appearance.shown.value)
        assertEquals(403, route(session).first)
        session.claim("trial-peer"); trying(session)
        val native = base().copy(overrides = mapOf("color.accent" to "#445566"))
        Appearance.startTrial("Newer native trial", native); session.close()
        assertEquals("Old session Stop must leave a newer native trial alone", native, Appearance.shown.value)
        assertEquals("Newer native trial", Appearance.trying.value?.first)
        Appearance.cancelTrial(); assertEquals(baseline, Appearance.shown.value)
        val next = session(); trying(next); val preview = Appearance.shown.value
        session.close(); assertEquals(preview, Appearance.shown.value)
        next.close(); assertEquals(baseline, Appearance.shown.value)
    }

    @Test fun nativeCommitAndOwnerLoadRetireTheOldLeaseWithoutLaterCancellation() {
        val session = session(); trying(session)
        val native = base().copy(overrides = mapOf("color.accent" to "#445566"))
        assertTrue(Appearance.commit(native)); session.close(); assertEquals(native, Appearance.shown.value)
        val next = session(); val trial = trying(next).second
        val keep = command("keep", trial.getJSONObject("trial").getString("id"), 1)
        Appearance.load(file); assertEquals(native, Appearance.shown.value)
        assertEquals(409, route(next, keep).first); next.close(); assertEquals(native, Appearance.shown.value)
    }

    @Test fun noOpKeepStillWritesItsReceiptWithoutAnUndoEntry() {
        seed(Look(BuiltInLooks.all().first().overrides, emptyMap()))
        val session = session(); val bytes = file.readBytes(); val trial = trying(session).second
        assertArrayEquals(bytes, file.readBytes())
        val keep = command("keep", trial.getJSONObject("trial").getString("id"))
        val saved = state(session, keep); assertEquals(0L, saved.getLong("revision"))
        assertEquals(0, saved.getInt("undoDepth")); assertNull(Appearance.trying.value)
        Appearance.load(file); assertTrue(state(session(), keep).getBoolean("replayed"))
        assertFalse(Appearance.canUndo())
    }

    @Test fun strictShapesAndUnkeptReceiptsCannotCreateDurableTrialAuthority() {
        val session = session(); val offered = choice(state(session), "bundled"); val before = file.readBytes()
        assertEquals(409, route(session, command("look", offered)).first)
        val valid = command("try", offered)
        for (invalid in listOf(JSONObject(valid.toString()).put("look", JSONObject()),
            JSONObject(valid.toString()).put("value", "../looks/file"),
            JSONObject(valid.toString()).put("key", "trial"))) assertEquals(400, route(session, invalid).first)
        assertArrayEquals(before, file.readBytes())
        for (action in listOf("try", "cancel")) {
            val cmd = command(action, "a".repeat(32))
            val receipt = JSONObject().put("command", cmd).put("revision", 0)
            assertNull(ThemeWorkspaceReceipt.read(receipt, 0))
            file.writeText(JSONObject(String(before)).put("workspaceReceipt", receipt).toString())
            Appearance.load(file)
            val malformed = file.readBytes(); assertEquals(409, route(session()).first)
            assertArrayEquals(malformed, file.readBytes()); seed(base())
        }
    }

    @Test fun aPendingPictureBlocksTryUntilTheUploadIsExplicitlyCancelled() {
        val session = session(); val plan = ThemePicturePlan("a".repeat(32), 0, "backdrop.MAIN", 8, "b".repeat(64))
        assertEquals(200, route(session, plan.json(), path = "/theme/picture/start").first)
        val offered = choice(state(session), "bundled"); val cmd = command("try", offered)
        assertEquals(409, route(session, cmd).first); assertNull(Appearance.trying.value)
        assertEquals(200, route(session, JSONObject().put("id", plan.id), path = "/theme/picture/cancel").first)
        assertEquals("trying", state(session, cmd).getString("outcome"))
    }

    private class Timer : ThemeTrialTimer {
        val pending = linkedMapOf<Runnable, Long>()
        var posted = 0
        override fun post(task: Runnable, delayMs: Long) {
            posted++; pending[task] = delayMs; check(pending.size == 1)
        }
        override fun remove(task: Runnable) { pending.remove(task) }
        fun take(): Runnable = pending.keys.single().also { pending.remove(it) }
    }

    @Test fun renewalQueuesOneTaskAndARetiredTaskCannotRescheduleANewerTrial() {
        var now = 0L; val timer = Timer(); val owner = ThemeTrialOwner({ now }, timer)
        val generation = Appearance.colorGeneration(); val choice = ThemeLookChoice.Bundled(BuiltInLooks.all().first())
        val first = checkNotNull(ThemeWorkspaceCommand.read(command("try", "a".repeat(32))))
        assertEquals("trying", Appearance.editWorkspace(generation, first, choice, owner).status)
        val old = timer.take(); now = 29_000
        Appearance.workspaceState(generation, owner, heartbeat = true)
        now = 30_000; old.run(); assertEquals(29_000L, timer.pending.values.single())
        val stale = timer.pending.keys.single(); val id = checkNotNull(owner.active).id
        val cancel = checkNotNull(ThemeWorkspaceCommand.read(command("cancel", id)))
        assertEquals("cancelled", Appearance.editWorkspace(generation, cancel, owner = owner).status)
        val next = checkNotNull(ThemeWorkspaceCommand.read(command("try", "b".repeat(32))))
        assertEquals("trying", Appearance.editWorkspace(generation, next, choice, owner).status)
        val task = timer.pending.keys.single(); val posted = timer.posted
        stale.run(); assertEquals("A retired timeout must not touch the new timer", posted, timer.posted)
        assertTrue(task === timer.pending.keys.single())
        Appearance.cancelWorkspaceTrial(owner); assertTrue(timer.pending.isEmpty())
    }

    @Test fun overdueReadCannotRenewOrKeepAndExpiryLeavesDurableBytesAlone() {
        var now = 0L; val timer = Timer(); val owner = ThemeTrialOwner({ now }, timer)
        val generation = Appearance.colorGeneration(); val baseline = Appearance.shown.value
        val bytes = file.readBytes()
        val cmd = checkNotNull(ThemeWorkspaceCommand.read(command("try", "a".repeat(32))))
        val choice = ThemeLookChoice.Bundled(BuiltInLooks.all().first())
        Appearance.editWorkspace(generation, cmd, choice, owner); val id = checkNotNull(owner.active).id
        now = ThemeTrialOwner.TIMEOUT_MS
        assertNull(Appearance.workspaceState(generation, owner, heartbeat = true)?.trial)
        assertEquals(baseline, Appearance.shown.value); assertTrue(timer.pending.isEmpty())
        val keep = checkNotNull(ThemeWorkspaceCommand.read(command("keep", id)))
        assertEquals("conflict", Appearance.editWorkspace(generation, keep, owner = owner).status)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun nativeTimerCancelsADisconnectedPreviewWithoutAnotherStateRead() {
        val owner = ThemeTrialOwner(); val generation = Appearance.colorGeneration()
        val baseline = Appearance.shown.value; val bytes = file.readBytes()
        val cmd = checkNotNull(ThemeWorkspaceCommand.read(command("try", "a".repeat(32))))
        val choice = ThemeLookChoice.Bundled(BuiltInLooks.all().first())
        assertEquals("trying", Appearance.editWorkspace(generation, cmd, choice, owner).status)
        SystemClock.sleep(ThemeTrialOwner.TIMEOUT_MS + 1_000)
        assertNull("Native timer must restore the baseline without a browser callback", Appearance.trying.value)
        assertEquals(baseline, Appearance.shown.value); assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun scopedReadoutAllowsOnlyItsTrialAndRejectsPixelsCompletedAfterCancel() {
        val registry = ThemeViewRegistry(); val session = session(registry); val trial = trying(session).second
        val tag = ThemeViewTag(Appearance.shown.value, 16, 16, 0, 1)
        var cancelDuringRead = false
        val cancel = command("cancel", trial.getJSONObject("trial").getString("id"))
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val png = try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
            finally { bitmap.recycle() }
        val source = ThemeViewSource(ScreenScope.MAIN, 0, "controls", "Synthetic trial source", { tag }, {
            if (cancelDuringRead) state(session, cancel)
            ThemeViewRequest(CompletableFuture.completedFuture(ThemeViewPixels(it, png)),
                CompletableFuture.completedFuture(Unit)) { }
        })
        registry.register(source).use {
            val query = "/theme/view/frame?screen=main&source=" + source.id + "&revision=0&epoch=1"
            val catalog = JSONObject(route(session, path = "/theme/views").second)
            assertEquals(trial.getJSONObject("trial").getString("id"), catalog.getString("trial"))
            assertEquals(200, route(session, path = query).first)
            assertEquals(409, route(session(registry), path = "/theme/views").first)
            SystemClock.sleep(550); cancelDuringRead = true
            assertEquals(409, route(session, path = query).first)
        }
    }
}
