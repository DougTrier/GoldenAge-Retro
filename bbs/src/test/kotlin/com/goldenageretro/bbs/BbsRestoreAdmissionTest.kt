/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-52/275/369 (baseline 111): a checksummed state whose root values are present but not of the kind this version
 * saves is kept aside with the durable Unreadable notice, never restored as silent defaults; legacy absence/null still
 * loads with its defaults. Real files, real checksummed slots; not native fsync or process-death qualification.
 */
class BbsRestoreAdmissionTest {
    @get:Rule val temp = TemporaryFolder()
    private val clock = { 1_800_000_000_000L }
    private val audio = VoiceCheckTest()
    private val aside = Regex("unreadable-[0-9]+-state-[ab]")

    private fun store(dir: File, sync: (File) -> Unit = {}) = BbsStateStore(dir, syncFolder = sync)
    private fun open(dir: File, sync: (File) -> Unit = {}) = BbsState.open(store(dir, sync), clock)
    private fun snapshot(dir: File): Map<String, List<Byte>> =
        dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes().toList() }
    private fun slots(files: Map<String, List<Byte>>) = files.filterKeys { it in BbsStateStore.SLOTS }
    private fun choices(state: BbsState): Map<String, Any?> = mapOf("name" to state.name, "welcome" to state.welcome,
        "folder" to state.folder, "green" to state.green, "sounds" to state.sounds, "limit" to state.limit,
        "boards" to state.boards.all().map { it.name }, "files" to state.files.save())

    /** Real choices, a board with a post and a greeting, then the saved root changed only by [change]. */
    private fun saved(dir: File, change: (MutableMap<String, Any?>) -> Unit): Map<String, List<Byte>> {
        val state = open(dir)
        assertTrue(state.rename("Kept name", "Kept welcome"))
        state.green = true; state.sounds = false; state.folder = "content://kept"; state.limit = 4
        val board = state.boards.create("Kept board", false).id
        state.boards.addPost(board, "Fixture", "11".repeat(32), "Kept post")
        state.voice.setGreeting(audio.voice(200)); state.voice.turnOn()
        state.persist()
        val writer = store(dir)
        val form = (writer.load() as BbsStateStore.Load.Loaded).state.toMutableMap()
        change(form)
        writer.save(form)
        return snapshot(dir)
    }
    private val kept = mapOf<String, Any?>("name" to "Kept name", "welcome" to "Kept welcome", "folder" to "content://kept",
        "green" to true, "sounds" to false, "limit" to 4, "boards" to listOf("Kept board"), "files" to FileAreas().save())
    private val defaults = mapOf<String, Any?>("name" to null, "welcome" to null, "folder" to null, "green" to false,
        "sounds" to true, "limit" to 1, "boards" to emptyList<String>(), "files" to FileAreas().save())

    /** Refused: the durable Unreadable notice, both checksummed originals byte-identical aside, every payload untouched. */
    private fun assertRefused(label: String, dir: File, before: Map<String, List<Byte>>) {
        val state = open(dir)
        val notice = state.notices.singleOrNull() as? BbsState.Notice.Unreadable
        assertTrue("$label: unsupported root must be reported, not restored as defaults (${state.notices})", notice != null)
        assertEquals("$label: both original copies kept aside", slots(before).size, notice!!.keptAside)
        assertTrue("$label: no partially restored boards", state.boards.all().isEmpty())
        val after = snapshot(dir)
        val preserved = after.filterKeys { it.matches(aside) }
        for ((slot, bytes) in slots(before)) {
            assertEquals("$label: $slot original preserved exactly", listOf(bytes),
                preserved.filterKeys { it.endsWith("-$slot") }.values.toList())
        }
        assertEquals("$label: payloads untouched and no payload incident written before admission",
            before - BbsStateStore.SLOTS, after - preserved.keys)
    }
    private fun refuses(key: String, values: List<Any?>) = values.forEach { value ->
        val dir = temp.newFolder()
        val before = saved(dir) { it[key] = value }
        assertRefused("$key=$value", dir, before)
    }

    @Test fun presentMalformedCollectionRootsRefuseAndPreserveStateAndPayloadBytes() {
        refuses("boards", listOf("Kept board", 5L, true, mapOf("id" to "x", "name" to "Kept board")))
        // Files were already refused unless a map; kept here so a broadened change cannot regress them.
        refuses("files", listOf("none", 7L, false, listOf<Any?>()))
        // Order: admission precedes nested restore and payload bookkeeping. A damaged referenced payload would otherwise
        // be moved into a lost-* incident, and an obstructed one would throw while being read. Test-owned fixtures only.
        val unsupported = listOf<Pair<String, Any?>>("green" to "yes", "limit" to 0L, "name" to 5L, "files" to "none")
        for ((key, value) in unsupported) for (payload in listOf("board-", "voice-")) for (obstructed in listOf(false, true)) {
            val label = "$key=$value with ${if (obstructed) "obstructed" else "damaged"} $payload payload"
            val dir = temp.newFolder()
            val target = File(dir, saved(dir) { it[key] = value }.keys.single { it.startsWith(payload) })
            val owned = if (obstructed) {
                assertTrue(target.delete()); assertTrue(target.mkdir())
                File(target, "owned-obstruction").apply { writeText("test-only obstruction") }
            } else {
                target.writeBytes("test-only damaged payload".toByteArray(Charsets.UTF_8))
                null
            }
            val before = snapshot(dir)
            assertRefused(label, dir, before)
            assertTrue("$label: no incident or repair record", snapshot(dir).keys.none { it.startsWith("lost-") || it.startsWith("seen-") })
            if (owned != null) {
                assertTrue("$label: obstruction untouched", target.isDirectory)
                assertEquals(label, listOf(owned.name), target.list()!!.toList())
                assertEquals(label, "test-only obstruction", owned.readText())
            }
        }
    }

    @Test fun missingOrNullOptionalLegacyFieldsRestoreTheirDefaultsWithoutADamageNotice() {
        for (key in defaults.keys) for (absent in listOf(true, false)) {
            val label = "$key ${if (absent) "absent" else "null"}"
            val dir = temp.newFolder()
            val before = saved(dir) { if (absent) it.remove(key) else it[key] = null }
            val state = open(dir)
            assertTrue("$label: legacy form is not damage (${state.notices})", state.notices.isEmpty())
            assertEquals(label, kept + (key to defaults[key]), choices(state))
            assertEquals("$label: nothing kept aside or rewritten on load", slots(before), slots(snapshot(dir)))
            assertTrue(label, snapshot(dir).keys.none { it.matches(aside) })
        }
    }

    @Test fun presentWrongTypeTextsRefuseInsteadOfBecomingNull() {
        for (key in listOf("name", "welcome", "folder")) {
            refuses(key, listOf(5L, true, listOf("Kept name"), mapOf("text" to "Kept name")))
        }
    }

    @Test fun presentWrongTypeFlagsRefuseInsteadOfBecomingTheirDefaults() {
        for (key in listOf("green", "sounds")) refuses(key, listOf("true", "false", 1L, 0L, listOf(true), mapOf("on" to false)))
    }

    @Test fun nonIntegerOutOfRangeAndWrappingFriendLimitsRefuseWhileValidEndpointsAreKept() {
        // 4294967297 narrows to 1 and Long.MAX_VALUE to -1 through Int: the range is admitted on the saved Long.
        refuses("limit", listOf(0L, -1L, 11L, 4_294_967_297L, 4_294_967_306L, Long.MAX_VALUE, Long.MIN_VALUE,
            "5", true, listOf(5L), mapOf("limit" to 5L)))
        for (limit in listOf(1L, BbsHost.MAX_FRIENDS.toLong())) {
            val dir = temp.newFolder()
            saved(dir) { it["limit"] = limit }
            val state = open(dir)
            assertTrue("limit=$limit", state.notices.isEmpty())
            assertEquals(limit.toInt(), state.limit)
        }
        // A fraction or an integer beyond Long never reaches restoration: the parser refuses each checksummed copy.
        // Both slots carry it, since an unreadable newest copy alone correctly falls back to the older one.
        for (raw in listOf("2.5", "4e0", "99999999999999999999")) {
            val dir = temp.newFolder()
            saved(dir) { }
            val form = (store(dir).load() as BbsStateStore.Load.Loaded).state
            val body = Regex("\"limit\":\\s*4").replace(Json.write(form), "\"limit\":$raw")
            assertTrue(body.contains("\"limit\":$raw"))
            val bytes = body.toByteArray(Charsets.UTF_8)
            val sha = NostrEvent.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
            BbsStateStore.SLOTS.forEachIndexed { index, slot ->
                File(dir, slot).writeBytes("${BbsStateStore.MAGIC} ${BbsStateStore.VERSION} ${3 + index} $sha\n"
                    .toByteArray(Charsets.US_ASCII) + bytes)
            }
            assertRefused("raw limit $raw", dir, snapshot(dir))
        }
    }

    @Test fun validCurrentFormRestoresChoicesWithoutSlotWritesAndAdmitsUnknownExtraFields() {
        val dir = temp.newFolder()
        val before = saved(dir) { it["future"] = "a later version's field"; it["futureShape"] = mapOf("n" to 3L, "on" to true) }
        val state = open(dir)
        assertTrue(state.notices.isEmpty())
        assertEquals(kept, choices(state))
        assertEquals("Kept post", state.boards.posts(state.boards.all().single().id).single().text)
        assertTrue(state.voice.on)
        assertEquals("loading never rewrites a supported state", slots(before), slots(snapshot(dir)))
        state.persist()
        assertEquals("an unchanged restored state is not written", slots(before), slots(snapshot(dir)))
        assertTrue(snapshot(dir).keys.none { it.matches(aside) })
    }

    @Test fun malformedRootNoticeSurvivesOrdinaryEditsAndNewOwnersUntilItsExactDurableAcknowledgment() {
        val dir = temp.newFolder()
        val before = saved(dir) { it["green"] = "yes" }
        val first = open(dir)
        assertEquals(2, (first.notices.single() as BbsState.Notice.Unreadable).keptAside)
        val originals = snapshot(dir).filterKeys { it.matches(aside) }
        assertEquals(slots(before).values.toSet(), originals.values.toSet())
        assertTrue(first.rename("Edited after damage", "Welcome"))
        first.persist()
        val second = open(dir)
        assertEquals("an ordinary save and a new owner keep the unseen notice",
            2, (second.notices.single() as BbsState.Notice.Unreadable).keptAside)
        assertEquals("Edited after damage", second.name)
        second.name = "Second edit"; second.persist()
        assertFalse("a copied list has no acknowledgment authority", second.acknowledgeUnreadable(second.notices.toList()))
        assertFalse("an older owner's list cannot acknowledge", second.acknowledgeUnreadable(first.notices))
        assertTrue(second.acknowledgeUnreadable(second.notices))
        assertTrue(second.notices.isEmpty())
        val third = open(dir)
        assertTrue("acknowledgment is durable for a new owner", third.notices.isEmpty())
        assertEquals("Second edit", third.name)
        assertEquals("originals are never changed by edits or acknowledgment", originals, snapshot(dir).filterKeys { it.matches(aside) })
    }

    @Test fun failedFlushOfTheKeptAsideMalformedCopyPropagatesItsActualErrorWithoutAnOwner() {
        val dir = temp.newFolder()
        val before = saved(dir) { it["boards"] = "Kept board" }
        val failure = IOException("test-owned folder flush failure")
        var armed = true
        try {
            open(dir) { folder -> if (armed && folder.listFiles()!!.any { it.name.matches(aside) }) throw failure }
            fail("a failed flush of the preserved copy must not yield an available or default owner")
        } catch (e: IOException) {
            assertSame("the actual cause is propagated, not replaced or swallowed", failure, e)
        }
        armed = false
        val preserved = snapshot(dir).filterKeys { it.matches(aside) }
        assertEquals("the original bytes were kept, not lost", slots(before).values.toSet(), preserved.values.toSet())
        val again = open(dir)
        assertEquals("the preserved copy is still reported", 2, (again.notices.single() as BbsState.Notice.Unreadable).keptAside)
        assertNull(again.name)
        assertEquals(preserved, snapshot(dir).filterKeys { it.matches(aside) })
    }
}
