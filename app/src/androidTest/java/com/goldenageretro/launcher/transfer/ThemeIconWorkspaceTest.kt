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
import com.goldenageretro.launcher.appearance.IconDependency984
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.LookCredits897
import com.goldenageretro.launcher.appearance.ScreenScope
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Portable desired decoration only; never reads or exports installed-package inventory. */
class ThemeIconWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "theme-icon-test-" + UUID.randomUUID())
    private val file = File(root, "owner/appearance.json")
    private val peer = "synthetic-icon-peer"
    private val pack = "com.example.deliberately_missing_icon_pack"

    @Before fun ownedOwner() {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        check(file.parentFile!!.mkdirs())
        seed(Look(emptyMap(), emptyMap()))
    }

    @After fun restoreOwner() { Appearance.load(context); root.deleteRecursively() }

    private fun seed(look: Look) {
        file.writeText(JSONObject().put("schema", 1).put("revision", 0).put("look", look.toJson()).toString())
        Appearance.load(file)
    }

    private fun session() = ThemeColorSession(context).also { it.claim(peer) }

    private fun request(session: ThemeColorSession, data: JSONObject? = null, status: Int = 200): JSONObject {
        val response = session.route(peer, Request(if (data == null) "GET" else "POST", "/theme/workspace", "",
            emptyMap(), data?.toString()?.toByteArray() ?: byteArrayOf()), "synthetic")
        val wire = ByteArrayOutputStream().also(response::write).toString("UTF-8")
        assertEquals(wire.take(100), status, wire.substringAfter(' ').take(3).toInt())
        return if (wire.substringAfter("\r\n\r\n").startsWith("{"))
            JSONObject(wire.substringAfter("\r\n\r\n")) else JSONObject()
    }

    private fun command(id: Int, revision: Long, value: String? = pack, action: String = "set"): JSONObject =
        JSONObject().put("id", id.toString(16).padStart(32, '0')).put("revision", revision).put("action", action).also {
            if (action != "undo") it.put("key", IconDependency984.KEY).put("value", value ?: JSONObject.NULL)
        }

    private fun icon(state: JSONObject): JSONObject {
        val fields = state.getJSONArray("fields")
        val offered = (0 until fields.length()).map(fields::getJSONObject).filter {
            it.getString("key") == IconDependency984.KEY
        }
        assertEquals("The portable icon preference needs exactly one PC control", 1, offered.size)
        return offered.single()
    }

    @Test fun catalogReportsOnlyTheDeclaredPreferenceWithoutAvailabilityOrWrites() {
        seed(Look(emptyMap(), emptyMap(), iconDependency = IconDependency984(pack)))
        val before = file.readBytes()
        val descriptor = icon(request(session()))
        assertEquals(setOf("key", "label", "group", "kind", "desired", "effective", "inherited", "adjusted",
            "maxLength", "advanced", "declaredDependency"), descriptor.keys().asSequence().toSet())
        assertEquals(pack, descriptor.getString("desired"))
        assertTrue(descriptor.isNull("effective"))
        assertTrue(descriptor.getBoolean("declaredDependency"))
        assertTrue(descriptor.getBoolean("advanced"))
        assertEquals(256, descriptor.getInt("maxLength"))
        assertFalse(descriptor.toString().contains(context.packageName))
        assertArrayEquals(before, file.readBytes())
        assertFalse(Appearance.canUndo())
    }

    @Test fun maximumPackagePreferencePersistsReplaysAndUndoesOneChangeAtATime() {
        val maximum = "com." + "x".repeat(252)
        val first = command(1, 0, maximum)
        val state = request(session(), first)
        assertEquals(1L, state.getLong("revision"))
        assertEquals(maximum, Appearance.shown.value.iconDependency?.packageName)
        assertFalse(Appearance.shown.value.overrides.containsKey(IconDependency984.KEY))
        Appearance.load(file)
        val next = session()
        val replay = request(next, first)
        assertTrue(replay.getBoolean("replayed"))
        assertEquals(1, replay.getInt("undoDepth"))
        assertEquals(maximum, icon(replay).getString("desired"))
        assertEquals(2L, request(next, command(2, 1, null)).getLong("revision"))
        assertEquals(IconDependency984(null), Appearance.shown.value.iconDependency)
        assertEquals("", icon(request(next)).getString("desired"))
        assertEquals(maximum, icon(request(next, command(3, 2, action = "undo"))).getString("desired"))
        val restored = request(next, command(4, 3, action = "undo"))
        assertTrue(icon(restored).isNull("desired"))
        assertEquals(null, Appearance.shown.value.iconDependency)
    }

    @Test fun malformedOrWidenedCommandsLeaveBytesRevisionAndHistoryUntouched() {
        val next = session(); val before = file.readBytes()
        val bad = listOf(command(1, 0, "com." + "x".repeat(253)), command(2, 0, "bad/path"),
            command(3, 0, "com.example\nsecret"), command(4, 0, "com.éxample"),
            command(5, 0, "missingdot"), command(6, 0).put("extra", true),
            command(7, 0).put("value", 7), command(8, 0, action = "match"),
            command(9, 0, "x".repeat(129)).put("key", "label.play"),
            command(10, 0).put("key", "icon.installed"))
        for (candidate in bad) request(next, candidate, 400)
        assertArrayEquals(before, file.readBytes())
        assertEquals(0L, request(next).getLong("revision"))
        assertFalse(Appearance.canUndo())
    }

    @Test fun nativeChangesAndRetiredPeersCannotBeOverwrittenByAnIconEdit() {
        val next = session()
        request(next, command(1, 0))
        assertTrue(Appearance.set("color.accent", "#DDBB66"))
        val before = file.readBytes()
        request(next, command(2, 1, null), 409)
        request(next, command(3, 2, action = "undo"), 409)
        assertArrayEquals(before, file.readBytes())
        next.close()
        request(next, command(4, 2, null), 403)
        assertArrayEquals(before, file.readBytes())
        assertEquals(pack, Appearance.shown.value.iconDependency?.packageName)
    }

    @Test fun failedPublicationPreservesThePriorPreferenceAndAllowsExactRetry() {
        val next = session(); val cmd = command(1, 0)
        val folder = checkNotNull(file.parentFile); val held = File(root, "held-owner")
        val before = file.readBytes()
        assertTrue(folder.renameTo(held)); folder.writeText("controlled publication refusal")
        try {
            assertEquals("notSaved", request(next, cmd, 503).getString("outcome"))
            assertEquals(null, Appearance.shown.value.iconDependency)
            assertFalse(Appearance.canUndo())
            assertArrayEquals(before, File(held, "appearance.json").readBytes())
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertEquals(1L, request(next, cmd).getLong("revision"))
        assertEquals(pack, Appearance.shown.value.iconDependency?.packageName)
    }

    @Test fun explicitAppIconsPreserveUnrelatedContentCreditsAndReloadWithoutLegacyNull() {
        val credits = LookCredits897("Synthetic artist", "Synthetic credit")
        val original = Look(mapOf("color.accent" to "#DDBB66"), mapOf(ScreenScope.MAIN to "a".repeat(64)),
            sourceCredits = credits, iconDependency = IconDependency984(pack))
        seed(original)
        val next = session()
        request(next, command(1, 0, ""))
        Appearance.load(file)
        val actual = Appearance.shown.value
        assertEquals(IconDependency984(null), actual.iconDependency)
        assertEquals(original.overrides, actual.overrides)
        assertEquals(original.backdrops, actual.backdrops)
        assertEquals(credits, actual.sourceCredits)
        val state = request(session())
        assertEquals("", icon(state).getString("desired"))
        assertEquals(1, state.getInt("undoDepth"))
    }
}
