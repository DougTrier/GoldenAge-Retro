/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.BuiltInLooks
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** LTE-OWNER-01: old-API-compatible owner regressions; only operator-owned .themeproof emulator data. */
@RunWith(AndroidJUnit4::class)
class AppearanceOwnerIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "appearance-owner-${UUID.randomUUID()}")
    private val state = File(folder, "appearance.json")
    private var admitted = false
    private val preferenceNames = linkedSetOf<String>()
    private val owner = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = folder
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val scoped = folder.name + "-" + name
            preferenceNames += scoped
            return context.getSharedPreferences(scoped, mode)
        }
    }

    @Before fun isolatedOwner() {
        check(context.packageName.endsWith(".themeproof"))
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(folder.mkdirs())
        admitted = true
        state.writeText(JSONObject().put("schema", 1).put("revision", 0).put("look", Look.EMPTY.toJson()).toString())
        MotionSound.forget()
        Appearance.load(owner)
    }

    @After fun restoreOwner() {
        if (!admitted) return
        try {
            Appearance.load(context)
            MotionSound.forget()
        } finally {
            preferenceNames.forEach(context::deleteSharedPreferences)
            check(folder.parentFile == context.cacheDir && folder.name.startsWith("appearance-owner-"))
            folder.deleteRecursively()
        }
    }

    @Test fun resetClearsLocalMotionAndUndoRestoresIt() {
        assertTrue(MotionSound.set(owner, MotionSound.Choice.COVER_SPIN, true))
        assertTrue(Appearance.resetAll())
        assertFalse("Reset all must clear the durable local motion choice",
            MotionSound.on(owner, MotionSound.Choice.COVER_SPIN))
        assertTrue(Appearance.undo())
        assertTrue(MotionSound.on(owner, MotionSound.Choice.COVER_SPIN))
    }

    @Test fun nativeMotionAfterPcEditRetiresRemoteUndo() {
        val saved = pcEdit()
        assertTrue(saved.canUndo)
        assertTrue(MotionSound.set(owner, MotionSound.Choice.COVER_SPIN, true))
        val now = requireNotNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertFalse("A native motion revision must block stale PC Undo", now.canUndo)
        assertEquals("#224488", Appearance.shown.value.overrides["el.primaryButton.fill"])
    }

    @Test fun pcEditKeepsLocalSongWithoutExportingItsUri() {
        val song = "content://example.test/local-only-song"
        val local = JSONObject().put("music-on", false).put("music-file", song)
        state.writeText(JSONObject().put("schema", 1).put("revision", 0).put("look", Look.EMPTY.toJson())
            .put("motionSound", local).toString())
        Appearance.load(owner)
        val before = requireNotNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertFalse(ThemeWorkspaceCatalog.json(owner, before, "local-owner").toString().contains(song))
        val saved = pcEdit()
        assertEquals("PC publication must retain the device-local song", song,
            JSONObject(state.readText()).optJSONObject("motionSound")?.optString("music-file"))
        assertFalse(ThemeWorkspaceCatalog.json(owner, saved, "local-owner").toString().contains(song))
    }

    @Test fun damagedHistoryKeepsNativeOrderAndQuarantinesPcUndo() {
        val older = Look(mapOf("metric.cornerDp" to "8"), emptyMap())
        val newer = Look(mapOf("metric.cornerDp" to "12"), emptyMap())
        val saved = Look(mapOf("metric.cornerDp" to "24"), emptyMap())
        state.writeText(JSONObject().put("schema", 1).put("revision", 9).put("look", saved.toJson())
            .put("history", JSONArray().put(older.toJson()).put("corrupt").put(JSONObject.NULL).put(newer.toJson()))
            .put("workspaceHistory", JSONArray().put(false).put(true).put(false).put(true)).toString())
        val original = state.readBytes()
        Appearance.load(owner)
        assertEquals(saved, Appearance.shown.value)
        assertArrayEquals(original, state.readBytes())
        assertTrue("Skipped native history cannot retarget a PC origin", Appearance.workspaceProblem())
        assertNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertTrue(Appearance.undo())
        assertEquals(newer, Appearance.shown.value)
        assertTrue(Appearance.undo())
        assertEquals(older, Appearance.shown.value)
        assertFalse(Appearance.canUndo())
        assertTrue("Native Undo cannot silently repair remote authority", Appearance.workspaceProblem())
        assertTrue(Appearance.recoverWorkspace())
        assertEquals(older, Appearance.shown.value)
        assertFalse(Appearance.workspaceProblem())
    }

    @Test fun failedMotionPublicationPreservesPcReceiptAndUndo() {
        val saved = pcEdit()
        val original = state.readBytes()
        val blocked = File(state.path + ".new")
        check(blocked.mkdir())
        try {
            assertFalse("Motion cannot bypass the obstructed atomic appearance writer",
                MotionSound.set(owner, MotionSound.Choice.COVER_SPIN, true))
            assertArrayEquals(original, state.readBytes())
            assertFalse(MotionSound.on(owner, MotionSound.Choice.COVER_SPIN))
            val now = requireNotNull(Appearance.workspaceState(Appearance.colorGeneration()))
            assertEquals(saved.revision, now.revision)
            assertTrue(now.canUndo)
        } finally { check(blocked.delete()) }
    }

    @Test fun resetKeepsTheSavedTrialPredecessor() {
        val saved = Look(mapOf("metric.cornerDp" to "12"), emptyMap())
        assertTrue(Appearance.commit(saved))
        Appearance.startTrial("Preview", Look(mapOf("metric.cornerDp" to "24"), emptyMap()))
        assertTrue(Appearance.resetAll())
        assertNull(Appearance.trying.value)
        assertTrue(Appearance.undo())
        assertEquals(saved, Appearance.shown.value)
    }

    @Test fun resetOfDefaultTrialDoesNotAddUndo() {
        Appearance.startTrial("Preview", Look(mapOf("metric.cornerDp" to "24"), emptyMap()))
        assertTrue(Appearance.resetAll())
        assertNull(Appearance.trying.value)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertFalse(Appearance.canUndo())
    }

    @Test fun localMotionDoesNotKeepOrCancelAClassicVisualTrial() {
        val saved = Look(mapOf("metric.cornerDp" to "12"), emptyMap())
        val preview = Look(mapOf("metric.cornerDp" to "24"), emptyMap())
        assertTrue(Appearance.commit(saved))
        Appearance.startTrial("Preview", preview)
        assertTrue(MotionSound.set(owner, MotionSound.Choice.COVER_SPIN, true))
        assertEquals(preview, Appearance.shown.value)
        assertTrue(Appearance.trying.value != null)
        assertEquals(saved, Look.of(JSONObject(state.readText()).getJSONObject("look")))
        Appearance.cancelTrial()
        assertEquals(saved, Appearance.shown.value)
    }

    @Test fun nativeMotionPreemptsAPcTrialWithoutKeepingItsPreview() {
        val saved = pcEdit()
        val baseline = Appearance.shown.value
        val lease = ThemeTrialOwner()
        startPcTrial(saved, lease)
        assertTrue(MotionSound.set(owner, MotionSound.Choice.COVER_SPIN, true))
        assertNull("Native motion must retire the PC preview", Appearance.trying.value)
        assertNull(lease.active)
        assertEquals(baseline, Appearance.shown.value)
        assertEquals(baseline, Look.of(JSONObject(state.readText()).getJSONObject("look")))
        val now = requireNotNull(Appearance.workspaceState(Appearance.colorGeneration()))
        assertEquals(saved.revision + 1, now.revision)
        assertFalse(now.canUndo)
        Appearance.cancelWorkspaceTrial(lease)
        assertEquals(baseline, Appearance.shown.value)
        assertTrue(MotionSound.on(owner, MotionSound.Choice.COVER_SPIN))
    }

    @Test fun failedNativeMotionDuringAPcTrialKeepsItsLeaseAndPreview() {
        val saved = pcEdit()
        val baseline = Appearance.shown.value
        val lease = ThemeTrialOwner()
        startPcTrial(saved, lease)
        val trial = requireNotNull(Appearance.trying.value)
        val identity = lease.active
        val original = state.readBytes()
        val blocked = File(state.path + ".new")
        check(blocked.mkdir())
        try {
            assertFalse("A failed native motion write cannot preempt or bypass the PC trial",
                MotionSound.set(owner, MotionSound.Choice.COVER_SPIN, true))
            assertEquals(trial, Appearance.trying.value)
            assertEquals(identity, lease.active)
            assertEquals(trial.second, Appearance.shown.value)
            assertArrayEquals(original, state.readBytes())
            assertFalse(MotionSound.on(owner, MotionSound.Choice.COVER_SPIN))
        } finally { check(blocked.delete()) }
        Appearance.cancelWorkspaceTrial(lease)
        assertEquals(baseline, Appearance.shown.value)
    }

    private fun startPcTrial(saved: ThemeWorkspaceState, lease: ThemeTrialOwner) {
        val command = ThemeWorkspaceCommand(UUID.randomUUID().toString().replace("-", ""), saved.revision,
            "try", "look", "a".repeat(32))
        assertEquals("trying", Appearance.editWorkspace(Appearance.colorGeneration(), command,
            ThemeLookChoice.Bundled(BuiltInLooks.all().first()), lease).status)
        assertTrue(Appearance.trying.value != null)
        assertFalse(Appearance.shown.value == Look.of(JSONObject(state.readText()).getJSONObject("look")))
    }

    private fun pcEdit(): ThemeWorkspaceState {
        val generation = Appearance.colorGeneration()
        val before = requireNotNull(Appearance.workspaceState(generation))
        val command = ThemeWorkspaceCommand(UUID.randomUUID().toString().replace("-", ""), before.revision,
            "set", "el.primaryButton.fill", "#224488")
        val result = Appearance.editWorkspace(generation, command)
        assertEquals("saved", result.status)
        return requireNotNull(result.state)
    }
}
