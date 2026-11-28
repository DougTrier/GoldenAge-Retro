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
import com.goldenageretro.launcher.appearance.ThemeLookChoice
import com.goldenageretro.launcher.appearance.ThemeWorkspaceCommand
import com.goldenageretro.launcher.appearance.ThemeWorkspaceReceipt
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Isolated owner/route tests. Managed-picture fixtures here prove metadata, not imported image bytes. */
class ThemeLookCatalogTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.cacheDir, "theme-look-test-" + UUID.randomUUID())
    private val file = File(root, "owner/appearance.json")
    private val sessions = mutableListOf<ThemeColorSession>()

    @Before fun ownOwner() {
        check(context.packageName == "com.goldenageretro.launcher.themeproof")
        check(file.parentFile!!.mkdirs())
        seed(Look.EMPTY)
    }

    @After fun restoreOwner() {
        sessions.forEach { it.close() }; Appearance.load(context); root.deleteRecursively()
    }

    private fun seed(look: Look) {
        file.writeText(JSONObject().put("schema", 1).put("revision", 0).put("look", look.toJson()).toString())
        Appearance.load(file)
    }

    private fun session() = ThemeColorSession(context).also { it.claim("look-peer"); sessions += it }

    private fun route(session: ThemeColorSession, command: JSONObject? = null,
        peer: String = "look-peer"): Pair<Int, String> {
        val response = session.route(peer, Request(if (command == null) "GET" else "POST", "/theme/workspace", "",
            emptyMap(), command?.toString()?.toByteArray() ?: byteArrayOf()), "synthetic-device")
        val wire = ByteArrayOutputStream().also(response::write).toString("UTF-8")
        return wire.substringAfter(' ').take(3).toInt() to wire.substringAfter("\r\n\r\n")
    }

    private fun state(session: ThemeColorSession, command: JSONObject? = null): JSONObject {
        val (code, body) = route(session, command)
        assertEquals(body.take(80), 200, code)
        return JSONObject(body)
    }

    private fun command(id: Int, revision: Long, value: String): JSONObject = JSONObject()
        .put("id", id.toString(16).padStart(32, '0')).put("revision", revision)
        .put("action", "look").put("key", "look").put("value", value)

    private fun offered(state: JSONObject, kind: String): String {
        val options = state.getJSONObject("looks").getJSONArray("options")
        return (0 until options.length()).map(options::getJSONObject).single { it.getString("kind") == kind }
            .getString("value")
    }

    @Test fun bundledLooksAreOfferedForTryWithoutWritingTheCurrentLook() {
        val bytes = file.readBytes(); val looks = state(session()).getJSONObject("looks")
        val options = looks.getJSONArray("options")
        val bundled = (0 until options.length()).map(options::getJSONObject)
            .filter { it.getString("kind") == "bundled" }
        assertEquals("Bundled looks need a native Try offer", 3, bundled.size)
        assertEquals(com.goldenageretro.theme.BuiltInLooks.all().map { it.name }, bundled.map { it.getString("label") })
        assertTrue(looks.getBoolean("trials")); assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun offeredMetadataIsStableAndDoesNotWriteOrExposeLookPayloads() {
        seed(Look.EMPTY.copy(iconDependency = IconDependency984("com.synthetic.icons")))
        assertTrue(Appearance.name("Saved fixture"))
        val before = file.readBytes(); val session = session()
        val first = state(session); val second = state(session)
        assertEquals(offered(first, "saved"), offered(second, "saved"))
        assertEquals(offered(first, "default"), offered(second, "default"))
        val options = first.getJSONObject("looks").getJSONArray("options")
        assertEquals(2 + com.goldenageretro.theme.BuiltInLooks.all().size, options.length())
        for (index in 0 until options.length()) {
            assertEquals(setOf("kind", "label", "value"), options.getJSONObject(index).keys().asSequence().toSet())
        }
        assertFalse(options.toString().contains("com.synthetic.icons"))
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun savedSelectionKeepsMetadataAndExactlyReplaysAfterReloadThenUndoesOneChange() {
        val credits = LookCredits897("Synthetic author", "Synthetic source credits")
        val saved = Look(mapOf("color.background" to "#102030", "future.optional" to "kept"),
            mapOf(ScreenScope.MAIN to "a".repeat(64)), credits, mapOf("color.background" to credits))
        seed(saved); assertTrue(Appearance.name("Saved fixture"))
        assertTrue(Appearance.commit(Look.EMPTY))
        var session = session(); val before = state(session)
        val change = command(1, before.getLong("revision"), offered(before, "saved"))
        val kept = state(session, change)
        assertEquals(saved, Appearance.shown.value)
        assertEquals(1, kept.getInt("undoDepth"))
        Appearance.load(file); session = session()
        val replay = state(session, change)
        assertTrue(replay.getBoolean("replayed"))
        assertEquals(kept.getLong("revision"), replay.getLong("revision"))
        val undo = JSONObject().put("id", "2".padStart(32, '0')).put("action", "undo")
            .put("revision", replay.getLong("revision"))
        state(session, undo)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertEquals(saved, Appearance.names().single().look)
    }

    @Test fun sameNameAndRevisionCannotSubstituteDifferentContentForANativeSnapshot() {
        assertTrue(Appearance.name("Same name"))
        val current = Appearance.names().single()
        val stale = current.copy(look = Look.EMPTY.copy(overrides = mapOf("color.background" to "#102030")))
        val before = file.readBytes()
        val command = ThemeWorkspaceCommand("3".padStart(32, '0'), current.revision, "look", "look", "f".repeat(32))
        val result = Appearance.editWorkspace(Appearance.colorGeneration(), command, ThemeLookChoice.Saved(stale))
        assertEquals("conflict", result.status)
        assertArrayEquals(before, file.readBytes())
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun defaultIconPreservingNoOpWritesTheCorrectReceiptWithoutHistory() {
        val own = Look.EMPTY.copy(iconDependency = IconDependency984(null)); seed(own)
        val session = session(); val change = command(4, 0, offered(state(session), "default"))
        val kept = state(session, change)
        assertEquals(0L, kept.getLong("revision")); assertEquals(0, kept.getInt("undoDepth"))
        assertEquals(own, Appearance.shown.value)
        val disk = JSONObject(file.readText())
        assertTrue("No-op receipt must be durable", disk.has("workspaceReceipt"))
        assertEquals(0L, disk.getJSONObject("workspaceReceipt").getLong("revision"))
        Appearance.load(file)
        assertTrue(state(session(), change).getBoolean("replayed"))
        assertFalse(Appearance.workspaceProblem())
    }

    @Test fun failedSelectionRetainsOwnerHistoryAndCanRetryTheExactCommand() {
        assertTrue(Appearance.set("color.background", "#102030"))
        val session = session(); val read = state(session)
        val change = command(5, read.getLong("revision"), offered(read, "default"))
        val before = file.readBytes(); val look = Appearance.shown.value
        val held = File(root, "held"); val folder = file.parentFile!!
        assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
        try {
            assertEquals(503, route(session, change).first)
            assertEquals(look, Appearance.shown.value)
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(before, file.readBytes())
        val kept = state(session, change)
        assertEquals(read.getLong("revision") + 1, kept.getLong("revision"))
        assertEquals(1, kept.getInt("undoDepth"))
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun retiredSelectorsAndArbitraryLookPayloadsCannotCreateFreshChanges() {
        val session = session(); val read = state(session)
        val stale = command(6, read.getLong("revision"), offered(read, "default"))
        session.claim("new-peer")
        assertEquals(403, route(session, stale).first)
        assertEquals(409, route(session, stale, "new-peer").first)
        val before = file.readBytes()
        assertEquals(400, route(session, stale.put("value", JSONObject().put("look", "arbitrary")), "new-peer").first)
        assertEquals(400, route(session, stale.put("value", "f".repeat(32)).put("key", "account"), "new-peer").first)
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun invalidSavedNameInventoryStaysIntactAndDoesNotBlockScalarMetadata() {
        val names = JSONArray()
        repeat(21) {
            names.put(JSONObject().put("name", "Fixture $it").put("revision", 0).put("look", Look.EMPTY.toJson()))
        }
        val duplicate = JSONArray().put(names.getJSONObject(0)).put(names.getJSONObject(0))
        val oversized = JSONArray().put(JSONObject(names.getJSONObject(0).toString()).put("name", "x".repeat(49)))
        for (inventory in listOf(names, duplicate, oversized)) {
            file.writeText(JSONObject(file.readText()).put("named", inventory).toString()); Appearance.load(file)
            val before = file.readBytes(); val read = state(session())
            assertFalse(read.getJSONObject("looks").getBoolean("savedAvailable"))
            val offered = read.getJSONObject("looks").getJSONArray("options")
            val choices = (0 until offered.length()).map(offered::getJSONObject)
            assertEquals(1, choices.count { it.getString("kind") == "default" })
            assertEquals(com.goldenageretro.theme.BuiltInLooks.all().map { it.name },
                choices.filter { it.getString("kind") == "bundled" }.map { it.getString("label") })
            assertTrue(choices.all { it.getString("kind") in setOf("default", "bundled") })
            assertTrue(read.getJSONArray("fields").length() > 0)
            assertEquals(inventory.length(), Appearance.names().size)
            assertArrayEquals(before, file.readBytes())
        }
    }

    @Test fun namingDuringATrialKeepsCommittedNamesReceiptsAndHistoryUntouched() {
        val source = Look(mapOf("color.accent" to "#FFCC00"), mapOf(ScreenScope.MAIN to "a".repeat(64)),
            LookCredits897("Synthetic author", "Synthetic credits"))
        seed(source)
        var session = session()
        val change = command(15, 0, offered(state(session), "default"))
        val saved = state(session, change)
        assertTrue(Appearance.name("Before trial"))
        val before = file.readBytes(); val names = Appearance.names(); val durable = Appearance.shown.value
        val preview = Look(mapOf("color.accent" to "#00FFCC"), emptyMap())
        Appearance.startTrial("Temporary fixture", preview)
        assertEquals(preview, Appearance.shown.value)
        assertFalse("Naming must not keep a temporary trial", Appearance.name("Do not keep"))
        assertArrayEquals(before, file.readBytes())
        assertEquals(names, Appearance.names())
        assertEquals("Temporary fixture" to preview, Appearance.trying.value)
        Appearance.cancelTrial(); assertEquals(durable, Appearance.shown.value)
        Appearance.load(file); session = session()
        val replay = state(session, change)
        assertTrue(replay.getBoolean("replayed"))
        assertEquals(saved.getLong("revision"), replay.getLong("revision"))
        assertEquals(1, replay.getInt("undoDepth"))
        assertArrayEquals(before, file.readBytes())
        state(session, JSONObject().put("id", "10".padStart(32, '0')).put("action", "undo")
            .put("revision", replay.getLong("revision")))
        assertEquals(source, Appearance.shown.value)
        assertEquals(names, Appearance.names())
    }

    @Test fun cancelAfterNamingATrialCannotResurrectItOnReload() {
        val durable = Look(mapOf("color.accent" to "#FFCC00"), emptyMap(),
            LookCredits897("Synthetic author", "Durable fixture credits"))
        seed(durable); assertTrue(Appearance.name("Durable fixture"))
        val names = Appearance.names()
        Appearance.startTrial("Temporary fixture", Look(mapOf("color.accent" to "#00FFCC"), emptyMap()))
        Appearance.name("Do not keep") // A caller ignoring the refusal cannot turn a preview into durable state.
        Appearance.cancelTrial(); assertEquals(durable, Appearance.shown.value)
        Appearance.load(file)
        assertEquals("Cancel followed by reload must retain the committed look", durable, Appearance.shown.value)
        assertEquals(names, Appearance.names())
        assertTrue(Appearance.name("After cancel"))
        Appearance.load(file)
        assertEquals(durable, Appearance.shown.value)
        assertEquals(listOf("After cancel", "Durable fixture"), Appearance.names().map { it.name })
        assertTrue(Appearance.names().all { it.look == durable })
    }

    private fun naming(id: Int, revision: Long, name: String, key: String = "look"): JSONObject =
        command(id, revision, name).put("action", "name").put("key", key)

    private fun namedOffer(state: JSONObject, name: String): String {
        val options = state.getJSONObject("looks").getJSONArray("options")
        return (0 until options.length()).map(options::getJSONObject).single {
            it.getString("kind") == "saved" && it.getString("label") == name
        }.getString("value")
    }

    @Test fun pcNamingCreatesWithoutAThemeRevisionAndReplaysWithoutReplacingNewerNativeNames() {
        val look = Look(mapOf("color.accent" to "#FFCC00"), mapOf(ScreenScope.MAIN to "b".repeat(64)),
            LookCredits897("Synthetic author", "Synthetic credits"))
        seed(look); var session = session()
        val edit = naming(29, 0, "PC fixture label").put("action", "set").put("key", "label.play")
        state(session, edit); val namedLook = Appearance.shown.value
        val change = naming(17, 1, "PC fixture")
        val saved = state(session, change)
        assertEquals(1L, saved.getLong("revision")); assertEquals(1, saved.getInt("undoDepth"))
        assertEquals(namedLook, Appearance.shown.value); assertEquals(namedLook, Appearance.names().single().look)
        val before = file.readBytes(); Appearance.load(file); session = session()
        assertTrue(state(session, change).getBoolean("replayed"))
        assertArrayEquals(before, file.readBytes()); assertEquals(1, Appearance.names().size)
        assertTrue(Appearance.set("metric.cornerDp", "12")); assertTrue(Appearance.name("PC fixture"))
        val updated = Appearance.names().single(); val nativeBytes = file.readBytes()
        assertTrue(state(session, change).getBoolean("replayed"))
        assertEquals(updated, Appearance.names().single()); assertArrayEquals(nativeBytes, file.readBytes())
        assertTrue(Appearance.undo()); assertEquals(namedLook, Appearance.shown.value)
        assertEquals(updated, Appearance.names().single())
        val ready = state(session); assertEquals(1, ready.getInt("undoDepth"))
        state(session, JSONObject().put("id", "1e".padStart(32, '0')).put("action", "undo")
            .put("revision", ready.getLong("revision")))
        assertEquals(look, Appearance.shown.value); assertEquals(updated, Appearance.names().single())
    }

    @Test fun pcNamingUpdatesOnlyTheExactOfferedSnapshotIncludingSameRevisionContent() {
        assertTrue(Appearance.name("Existing")); assertTrue(Appearance.set("metric.cornerDp", "12"))
        val session = session(); val read = state(session)
        val old = naming(18, read.getLong("revision"), "Existing", namedOffer(read, "Existing"))
        assertTrue(Appearance.name("Existing")); val before = file.readBytes()
        assertEquals(409, route(session, old).first); assertArrayEquals(before, file.readBytes())
        val native = Appearance.names().single()
        val stale = ThemeLookChoice.Saved(native.copy(look = Look.EMPTY))
        val synthetic = ThemeWorkspaceCommand("12".padStart(32, '0'), read.getLong("revision"),
            "name", "a".repeat(32), "Existing")
        assertEquals("conflict", Appearance.editWorkspace(Appearance.colorGeneration(), synthetic, stale).status)
        assertArrayEquals(before, file.readBytes())
        assertTrue(Appearance.set("metric.cornerDp", "16")); val fresh = state(session)
        val saved = state(session, naming(19, fresh.getLong("revision"), "Existing", namedOffer(fresh, "Existing")))
        assertEquals(fresh.getLong("revision"), saved.getLong("revision"))
        assertEquals(Appearance.shown.value, Appearance.names().single().look)
        assertEquals(fresh.getInt("undoDepth"), saved.getInt("undoDepth"))
    }

    @Test fun pcNamingNeverPrunesAFullInventoryOrImplicitlyReplacesADuplicate() {
        repeat(20) { assertTrue(Appearance.name("Saved $it")) }
        val session = session(); val before = file.readBytes(); val original = Appearance.names()
        assertEquals(422, route(session, naming(20, 0, "New name")).first)
        assertEquals(422, route(session, naming(21, 0, "Saved 0")).first)
        assertArrayEquals(before, file.readBytes()); assertEquals(original, Appearance.names())
        assertTrue(Appearance.set("metric.cornerDp", "12")); val read = state(session)
        state(session, naming(22, read.getLong("revision"), "Saved 0", namedOffer(read, "Saved 0")))
        assertEquals(20, Appearance.names().size)
        assertEquals(original.filter { it.name != "Saved 0" }, Appearance.names().filter { it.name != "Saved 0" })
        assertEquals(Appearance.shown.value, Appearance.names().single { it.name == "Saved 0" }.look)
    }

    @Test fun failedPcNamingRollsBackNamesAndReceiptBeforeTheExactRetry() {
        assertTrue(Appearance.name("Existing")); val session = session()
        val prior = command(23, 0, offered(state(session), "default")); state(session, prior)
        val before = file.readBytes(); val names = Appearance.names(); val change = naming(24, 0, "Retry name")
        val held = File(root, "held"); val folder = file.parentFile!!
        assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
        try {
            assertEquals(503, route(session, change).first)
            assertEquals("Failed naming must restore the old names", names, Appearance.names())
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(before, file.readBytes())
        assertTrue("Failed naming must restore the old receipt", state(session, prior).getBoolean("replayed"))
        val saved = state(session, change)
        assertEquals(0L, saved.getLong("revision")); assertEquals(0, saved.getInt("undoDepth"))
        assertEquals(listOf("Retry name", "Existing"), Appearance.names().map { it.name })
        Appearance.load(file)
        assertTrue(state(session(), change).getBoolean("replayed")); assertEquals(2, Appearance.names().size)
    }

    @Test fun pcNamingRejectsHostileShapesAndBrokenUnicodeAndKeepsValidUnicodeWhole() {
        val session = session(); val before = file.readBytes()
        for (value in listOf("", " ", " padded", "padded ", "x".repeat(49),
            "bad" + 9.toChar() + "name", "bad" + 10.toChar() + "name")) {
            assertEquals(400, route(session, naming(25, 0, value)).first)
        }
        for (body in listOf(naming(25, 0, "Valid").put("key", "account.password"),
            naming(25, 0, "Valid").put("value", JSONObject()),
            naming(25, 0, "Valid").put("look", Look.EMPTY.toJson()))) {
            assertEquals(400, route(session, body).first)
        }
        for (invalid in listOf("\\uD800", "\\uDC00")) {
            val bytes = ("{\"id\":\"" + "19".padStart(32, '0') +
                "\",\"revision\":0,\"action\":\"name\",\"key\":\"look\",\"value\":\"" + invalid + "\"}")
                .toByteArray(Charsets.UTF_8)
            val reply = session.route("look-peer",
                Request("POST", "/theme/workspace", "", emptyMap(), bytes), "fixture")
            val wire = ByteArrayOutputStream().also(reply::write).toString("UTF-8")
            assertTrue(wire.startsWith("HTTP/1.1 400"))
        }
        assertEquals(409, route(session, naming(25, 0, "Valid", offered(state(session), "default"))).first)
        assertArrayEquals(before, file.readBytes())
        val clean = "Café " + String(Character.toChars(0x1F3AE))
        val change = naming(26, 0, clean); state(session, change); Appearance.load(file)
        assertEquals(clean, Appearance.names().single().name)
        assertEquals(null, ThemeWorkspaceReceipt.read(JSONObject().put("command", change).put("revision", 1), 1))
        assertTrue(ThemeWorkspaceReceipt.read(JSONObject().put("command", change).put("revision", 0), 1) != null)
    }

    @Test fun pcNamingRefusesRetiredPeersOwnersTrialsAndMalformedInventoriesWithoutRepair() {
        var session = session(); val before = file.readBytes(); val change = naming(27, 0, "New name")
        session.claim("replacement"); assertEquals(403, route(session, change).first)
        Appearance.load(file); assertEquals(409, route(session, change, "replacement").first)
        session = session(); Appearance.startTrial("Temporary", Look(mapOf("color.accent" to "#FFCC00"), emptyMap()))
        assertEquals(409, route(session, change).first); Appearance.cancelTrial()
        assertArrayEquals(before, file.readBytes())
        val names = JSONArray()
        repeat(21) {
            names.put(JSONObject().put("name", "Saved $it").put("revision", 0).put("look", Look.EMPTY.toJson()))
        }
        file.writeText(JSONObject(file.readText()).put("named", names).toString()); Appearance.load(file)
        session = session(); val malformed = file.readBytes()
        assertEquals(422, route(session, change).first); assertArrayEquals(malformed, file.readBytes())
        assertEquals(21, Appearance.names().size)
        val scalar = naming(28, 0, "Still usable").put("action", "set").put("key", "label.play")
        state(session, scalar); assertEquals(21, Appearance.names().size)
    }

    @Test fun nativeNamingNeverSplitsASupplementaryCharacterAtItsExistingLimit() {
        val emoji = String(Character.toChars(0x1F3AE))
        val cases = listOf(
            "a".repeat(47) + emoji to "a".repeat(47),
            "a".repeat(46) + emoji to ("a".repeat(46) + emoji),
            "a".repeat(48) + emoji to "a".repeat(48),
            emoji.repeat(24) to emoji.repeat(24), emoji.repeat(25) to emoji.repeat(24),
            " " + "a".repeat(49) + " " to "a".repeat(48),
        )
        val look = Look(mapOf("color.accent" to "#FFCC00"), emptyMap(),
            LookCredits897("Synthetic author", "Durable native name fixture"))
        for ((input, expected) in cases) {
            seed(look); assertTrue(Appearance.name(input))
            assertEquals("Native names must keep a complete bounded prefix", expected, Appearance.names().single().name)
            Appearance.load(file)
            assertEquals(expected, Appearance.names().single().name)
            assertEquals(look, Appearance.shown.value); assertEquals(look, Appearance.names().single().look)
        }
    }

    @Test fun acknowledgedNativeNamesRoundtripWithoutReplacementAndMalformedPrefixesRefuse() {
        val input = "b".repeat(47) + String(Character.toChars(0x1F3AE))
        assertTrue(Appearance.name(input)); val acknowledged = Appearance.names().single()
        Appearance.load(file)
        assertEquals("Acknowledged native name must roundtrip unchanged", acknowledged, Appearance.names().single())
        val before = file.readBytes(); val names = Appearance.names()
        for (invalid in listOf(0xD800, 0xDC00)) {
            val malformed = "bad" + invalid.toChar() + "name"
            assertFalse(Appearance.name(malformed))
            assertArrayEquals(before, file.readBytes()); assertEquals(names, Appearance.names())
        }
        assertTrue(Appearance.name("Ordinary name")); assertTrue(Appearance.name(" Ordinary name "))
        assertEquals(2, Appearance.names().size)
        assertEquals("Ordinary name", Appearance.names().first().name)
    }

    @Test fun failedTrialKeepRetainsTheVisibleCandidateUntilCancelAndReload() {
        val base = Look(mapOf("color.accent" to "#112233"), emptyMap(),
            LookCredits897("Synthetic base", "Preserved source"))
        seed(base); assertTrue(Appearance.name("Base"))
        val session = session(); val prior = command(28, 0, offered(state(session), "saved"))
        state(session, prior)
        val bytes = file.readBytes(); val names = Appearance.names()
        val candidate = base.copy(overrides = mapOf("color.accent" to "#AABBCC"))
        Appearance.startTrial("Candidate", candidate)
        val trial = Appearance.trying.value
        val held = File(root, "held"); val folder = file.parentFile!!
        assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
        try {
            assertFalse(Appearance.keepTrial())
            assertEquals("Failed Keep must retain the visible preview until Cancel", candidate, Appearance.shown.value)
            assertEquals(trial, Appearance.trying.value); assertEquals(names, Appearance.names())
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(bytes, file.readBytes())
        Appearance.cancelTrial(); assertEquals(base, Appearance.shown.value)
        assertEquals(null, Appearance.trying.value); assertArrayEquals(bytes, file.readBytes())
        assertTrue(state(session, prior).getBoolean("replayed"))
        Appearance.load(file); assertEquals(base, Appearance.shown.value); assertEquals(names, Appearance.names())
    }

    @Test fun failedTrialKeepCanRetryThenUndoOneDurableRevisionWithoutLosingMetadata() {
        val base = Look(mapOf("color.accent" to "#112233"), emptyMap(),
            LookCredits897("Synthetic base", "Preserved source"),
            iconDependency = IconDependency984("com.synthetic.icons"))
        seed(base); assertTrue(Appearance.name("Base"))
        val session = session(); val prior = command(28, 0, offered(state(session), "saved"))
        state(session, prior)
        val bytes = file.readBytes(); val names = Appearance.names()
        val candidate = base.copy(overrides = mapOf("color.accent" to "#AABBCC"))
        Appearance.startTrial("Candidate", candidate)
        val held = File(root, "held"); val folder = file.parentFile!!
        assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
        try {
            assertFalse(Appearance.keepTrial())
            assertEquals("Failed Keep must retain the visible preview for Retry", candidate, Appearance.shown.value)
        } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
        assertArrayEquals(bytes, file.readBytes()); assertTrue(Appearance.keepTrial())
        assertEquals(null, Appearance.trying.value); assertEquals(candidate, Appearance.shown.value)
        assertEquals(1L, JSONObject(file.readText()).getLong("revision")); assertEquals(names, Appearance.names())
        assertTrue(state(session, prior).getBoolean("replayed"))
        assertTrue(Appearance.undo()); assertEquals(base, Appearance.shown.value)
        Appearance.load(file); assertEquals(base, Appearance.shown.value); assertEquals(names, Appearance.names())
    }

    @Test fun nativeReplacementDuringATrialUsesCommittedUndoAndIconInheritance() {
        val base = Look(mapOf("color.accent" to "#112233"), mapOf(ScreenScope.MAIN to "a".repeat(64)),
            LookCredits897("Original author", "Original art"), iconDependency = IconDependency984("com.synthetic.base"))
        val replacement = Look(mapOf("color.accent" to "#445566"), emptyMap(),
            LookCredits897("Native author", "Deliberate replacement"))
        for (icons in listOf(base.iconDependency, IconDependency984("com.synthetic.unkept"))) {
            seed(base); assertTrue(Appearance.name("Before trial")); val names = Appearance.names()
            val preview = base.copy(overrides = mapOf("color.accent" to "#AABBCC"),
                backdrops = mapOf(ScreenScope.MAIN to "b".repeat(64)), iconDependency = icons)
            Appearance.startTrial("Unkept", preview)
            assertTrue(Appearance.commit(replacement)); assertEquals(null, Appearance.trying.value)
            assertEquals(base.iconDependency, Appearance.shown.value.iconDependency)
            assertEquals(replacement.sourceCredits, Appearance.shown.value.sourceCredits)
            assertEquals(names, Appearance.names())
            assertTrue(Appearance.undo())
            assertEquals("Native replacement Undo must restore the last committed look", base, Appearance.shown.value)
            Appearance.load(file); assertEquals(base, Appearance.shown.value); assertEquals(names, Appearance.names())
        }
        seed(base); val bytes = file.readBytes()
        Appearance.startTrial("Unkept", replacement)
        assertTrue(Appearance.commit(base)); assertEquals(base, Appearance.shown.value)
        assertEquals(null, Appearance.trying.value); assertArrayEquals(bytes, file.readBytes())
        assertFalse(Appearance.undo())
    }

    @Test fun nativeFieldBatchAndPictureEditsCannotCarryUnkeptUnrelatedValues() {
        val base = Look(mapOf("color.accent" to "#112233"), mapOf(ScreenScope.COMPANION to "a".repeat(64)),
            LookCredits897("Original author", "Original companion"),
            iconDependency = IconDependency984("com.synthetic.base"))
        val actions: List<() -> Boolean> = listOf(
            { Appearance.set("metric.cornerDp", "14") },
            { Appearance.setMany(mapOf("metric.cornerDp" to "14", "metric.bodySp" to "20")) },
            { Appearance.setBackdrop(ScreenScope.MAIN, "c".repeat(64)) },
        )
        for ((index, edit) in actions.withIndex()) {
            seed(base); assertTrue(Appearance.name("Before trial")); val names = Appearance.names()
            Appearance.startTrial("Unkept", base.copy(overrides = mapOf("color.accent" to "#AABBCC"),
                backdrops = mapOf(ScreenScope.COMPANION to "b".repeat(64)),
                iconDependency = IconDependency984("com.synthetic.unkept")))
            assertTrue(edit())
            assertEquals("Native field edits must not keep an unrelated trial color",
                "#112233", Appearance.shown.value.overrides["color.accent"])
            val changes = when (index) {
                0 -> mapOf("metric.cornerDp" to "14")
                1 -> mapOf("metric.cornerDp" to "14", "metric.bodySp" to "20")
                else -> emptyMap()
            }
            assertEquals(base.overrides + changes, Appearance.shown.value.overrides)
            val pictures = if (index == 2) base.backdrops + (ScreenScope.MAIN to "c".repeat(64)) else base.backdrops
            assertEquals(pictures, Appearance.shown.value.backdrops)
            assertEquals(base.iconDependency, Appearance.shown.value.iconDependency)
            assertEquals(null, Appearance.trying.value); assertEquals(names, Appearance.names())
            assertEquals(1L, JSONObject(file.readText()).getLong("revision"))
            assertTrue(Appearance.undo()); assertEquals(base, Appearance.shown.value)
            Appearance.load(file); assertEquals(base, Appearance.shown.value); assertEquals(names, Appearance.names())
        }
    }

    @Test fun nativeIconChoiceDuringATrialKeepsCommittedUnrelatedValues() {
        val base = Look(mapOf("color.accent" to "#112233"), mapOf(ScreenScope.MAIN to "a".repeat(64)),
            LookCredits897("Original author", "Original art"), iconDependency = IconDependency984("com.synthetic.base"))
        seed(base); assertTrue(Appearance.name("Before trial")); val names = Appearance.names()
        Appearance.startTrial("Unkept", base.copy(overrides = mapOf("color.accent" to "#AABBCC"),
            backdrops = mapOf(ScreenScope.MAIN to "b".repeat(64)),
            iconDependency = IconDependency984("com.synthetic.unkept")))
        val ownedContext = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = this@ThemeLookCatalogTest.file.parentFile!!
        }
        val chosen = IconDependency984("com.synthetic.chosen")
        assertEquals(true, Appearance.chooseIcon984(ownedContext, chosen))
        assertEquals("Native icon choice must not keep trial colors", base.overrides, Appearance.shown.value.overrides)
        assertEquals(base.backdrops, Appearance.shown.value.backdrops)
        assertEquals(chosen, Appearance.shown.value.iconDependency); assertEquals(names, Appearance.names())
        assertEquals(null, Appearance.trying.value); assertTrue(Appearance.undo())
        assertEquals(base, Appearance.shown.value); Appearance.load(file)
        assertEquals(base, Appearance.shown.value); assertEquals(names, Appearance.names())
    }

    @Test fun failedNativeTrialPreemptionAndEmptyBatchRetainTheExactPreview() {
        val base = Look(mapOf("color.accent" to "#112233"), emptyMap(),
            iconDependency = IconDependency984("com.synthetic.same"))
        val preview = base.copy(overrides = mapOf("color.accent" to "#AABBCC"))
        val actions: List<() -> Boolean> = listOf(
            { Appearance.commit(base.copy(overrides = mapOf("color.accent" to "#445566"))) },
            { Appearance.set("metric.cornerDp", "14") },
            { Appearance.setMany(mapOf("metric.cornerDp" to "14")) },
            { Appearance.setBackdrop(ScreenScope.MAIN, "c".repeat(64)) },
        )
        for (edit in actions) {
            seed(base); assertTrue(Appearance.name("Before trial"))
            val bytes = file.readBytes(); val names = Appearance.names()
            Appearance.startTrial("Unkept", preview); val trial = Appearance.trying.value
            val folder = file.parentFile!!; val held = File(root, "held")
            assertTrue(folder.renameTo(held)); folder.writeText("synthetic write refusal")
            try {
                assertFalse(edit()); assertEquals(preview, Appearance.shown.value)
                assertEquals(trial, Appearance.trying.value); assertEquals(names, Appearance.names())
            } finally { assertTrue(folder.delete()); assertTrue(held.renameTo(folder)) }
            assertArrayEquals(bytes, file.readBytes()); assertTrue(Appearance.setMany(emptyMap()))
            assertEquals(preview, Appearance.shown.value); assertEquals(trial, Appearance.trying.value)
            assertArrayEquals(bytes, file.readBytes())
            assertTrue(Appearance.set("color.accent", "#AABBCC"))
            assertTrue(Appearance.setMany(mapOf("color.accent" to "#AABBCC")))
            assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, null))
            val ownedContext = object : android.content.ContextWrapper(context) {
                override fun getApplicationContext(): android.content.Context = this
                override fun getFilesDir(): File = this@ThemeLookCatalogTest.file.parentFile!!
            }
            assertEquals(true, Appearance.chooseIcon984(ownedContext, IconDependency984("com.synthetic.same")))
            assertEquals(preview, Appearance.shown.value); assertEquals(trial, Appearance.trying.value)
            assertArrayEquals(bytes, file.readBytes()); Appearance.cancelTrial()
            Appearance.load(file); assertEquals(base, Appearance.shown.value); assertEquals(names, Appearance.names())
        }
    }

    @Test fun aMaximumLengthReminderWrapsInsideItsInspectorColumn() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val finished = java.util.concurrent.CountDownLatch(1)
        val dimensions = java.util.concurrent.atomic.AtomicReference<String>()
        var view: android.webkit.WebView? = null
        try {
            instrumentation.runOnMainSync {
                val owned = android.webkit.WebView(context)
                view = owned
                owned.settings.blockNetworkLoads = true
                owned.settings.javaScriptEnabled = true
                owned.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(web: android.webkit.WebView, url: String?) {
                        web.evaluateJavascript(
                            "JSON.stringify([document.getElementById('lookReminder').clientWidth," +
                                "document.getElementById('lookReminder').scrollWidth])",
                        ) { result -> dimensions.set(result); finished.countDown() }
                    }
                }
                owned.layout(0, 0, 600, 800)
                val html = "<!doctype html><style>" + ThemeColorPage.CSS +
                    "</style><p id='lookReminder' style='width:294px'>PC reminder: " + "W".repeat(48) + ".</p>"
                owned.loadDataWithBaseURL("https://fixture.invalid/", html, "text/html", "UTF-8", null)
            }
            assertTrue("Owned reminder document did not load",
                finished.await(10, java.util.concurrent.TimeUnit.SECONDS))
            val encoded = org.json.JSONTokener(checkNotNull(dimensions.get())).nextValue() as String
            val values = JSONArray(encoded)
            assertTrue(values.getInt(0) > 0)
            assertEquals("Reminder text must stay inside its own column", values.getInt(0), values.getInt(1))
        } finally { instrumentation.runOnMainSync { view?.destroy() } }
    }
}
