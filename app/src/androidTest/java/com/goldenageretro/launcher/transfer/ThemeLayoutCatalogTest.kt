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
import com.goldenageretro.launcher.appearance.LookParts955
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.persistence.RegisteredPlatforms
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Native metadata and ordinary durable edits; fixtures never enumerate a personal library. */
class ThemeLayoutCatalogTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "theme-layout-test-" + UUID.randomUUID())
    private val file = File(root, "owner/appearance.json")

    @Before fun ownedOwner() {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        check(file.parentFile!!.mkdirs())
        file.writeText(JSONObject().put("schema", 1).put("revision", 0)
            .put("look", JSONObject().put("overrides", JSONObject()).put("backdrops", JSONObject())).toString())
        Appearance.load(file)
    }

    @After fun restoreOwner() { Appearance.load(context); root.deleteRecursively() }

    private fun session() = ThemeColorSession(context).also { it.claim("synthetic-layout-peer") }

    private fun request(session: ThemeColorSession, command: JSONObject? = null): JSONObject {
        val response = session.route("synthetic-layout-peer", Request(if (command == null) "GET" else "POST",
            "/theme/workspace", "", emptyMap(), command?.toString()?.toByteArray() ?: byteArrayOf()), "synthetic")
        val wire = ByteArrayOutputStream().also(response::write).toString("UTF-8")
        assertEquals(wire.take(80), 200, wire.substringAfter(' ').take(3).toInt())
        return JSONObject(wire.substringAfter("\r\n\r\n"))
    }

    private fun command(id: Int, revision: Long, key: String? = null, value: String? = null): JSONObject =
        JSONObject().put("id", id.toString(16).padStart(32, '0')).put("revision", revision)
            .put("action", if (key == null) "undo" else "set").also {
                if (key != null) it.put("key", key).put("value", value ?: JSONObject.NULL)
            }

    private fun field(state: JSONObject, key: String): JSONObject {
        val fields = state.getJSONArray("fields")
        return (0 until fields.length()).map(fields::getJSONObject).single { it.getString("key") == key }
    }

    @Test fun everyShippedPlatformIsOfferedWithoutWritingOrEnumeratingTheLibrary() {
        val before = file.readBytes()
        val state = request(session())
        val scopes = state.getJSONArray("layoutScopes")
        val keys = (0 until scopes.length()).map { index ->
            val scope = scopes.getJSONObject(index)
            assertEquals(setOf("key", "label", "inherits"), scope.keys().asSequence().toSet())
            assertEquals("view.default", scope.getString("inherits"))
            assertTrue(scope.getString("label").isNotBlank())
            assertTrue(scope.getString("label").length <= 256)
            scope.getString("key").also { assertTrue(it.length <= 64) }
        }
        assertEquals(RegisteredPlatforms.ids.map(ThemeResolver::viewKey).sorted(), keys)
        assertTrue(keys.isNotEmpty() && keys.size <= 256)
        assertTrue(state.getJSONArray("fields").length() <= 512)
        assertFalse(field(state, "view.default").getBoolean("advanced"))
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun portableControlInventoryReportsEveryKeyAndTheRemainingNativeOnlyIconChoice() {
        val before = file.readBytes()
        val state = request(session())
        fun keys(name: String): List<String> = state.getJSONArray(name).let { array ->
            (0 until array.length()).map { array.getJSONObject(it).getString("key") }
        }
        val scalar = keys("fields"); val layout = keys("layoutScopes"); val pictures = keys("pictures")
        for (group in listOf(scalar, layout, pictures)) assertEquals(group.size, group.distinct().size)
        assertEquals("Native scalar catalog must include every shared-schema property",
            ThemeResolver.propertyKeys() + ThemeResolver.viewKey(null) + IconDependency984.KEY, scalar.toSet())
        assertEquals(ThemeResolver.viewKeys(RegisteredPlatforms.ids) - ThemeResolver.viewKey(null), layout.toSet())
        val expectedPictures = ThemeResolver.overlayKeys(RegisteredPlatforms.ids) +
            ScreenScope.entries.map(LookParts955::picture)
        assertEquals(expectedPictures, pictures.toSet())
        val offered = scalar.toSet() + layout + pictures
        assertTrue((offered - LookParts955.supported).isEmpty())
        val gap = LookParts955.supported - offered
        assertEquals("Every supported portable key needs a PC control", emptySet<String>(), gap)
        assertArrayEquals(before, file.readBytes())
        assertEquals(0L, state.getLong("revision")); assertFalse(Appearance.canUndo())
        val nonce = InstrumentationRegistry.getArguments().getString("controlInventoryCapture")
        if (nonce != null) {
            check(Regex("[0-9a-f]{32}").matches(nonce))
            File(context.cacheDir, "theme-control-" + nonce + ".json").writeText(JSONObject()
                .put("scope", "Native metadata inventory; remaining gap is not completed functionality")
                .put("scalars", JSONArray(scalar)).put("layouts", JSONArray(layout))
                .put("pictures", JSONArray(pictures)).put("unoffered", JSONArray(gap.sorted())).toString())
        }
    }

    @Test fun aNewPlatformChoiceSurvivesDefaultChangesAndReloadWithSingleChangeUndo() {
        var session = session()
        request(session, command(1, 0, "view.default", "grid"))
        var state = request(session, command(2, 1, "view.super-nintendo", "carousel"))
        assertEquals("carousel", field(state, "view.super-nintendo").getString("desired"))
        assertTrue(field(state, "view.super-nintendo").getBoolean("advanced"))
        request(session, command(3, 2, "view.default", "list"))
        Appearance.load(file)
        session = session()
        state = request(session)
        assertEquals("carousel", field(state, "view.super-nintendo").getString("effective"))
        assertEquals("list", field(state, "view.default").getString("effective"))
        state = request(session, command(4, 3))
        assertEquals("grid", field(state, "view.default").getString("effective"))
        assertEquals("carousel", field(state, "view.super-nintendo").getString("effective"))
        state = request(session, command(5, 4, "view.super-nintendo"))
        assertFalse(Appearance.shown.value.overrides.containsKey("view.super-nintendo"))
        assertEquals(5L, state.getLong("revision"))
        state = request(session, command(6, 5))
        assertEquals("carousel", field(state, "view.super-nintendo").getString("effective"))
        assertEquals("grid", field(state, "view.default").getString("effective"))
    }
}
