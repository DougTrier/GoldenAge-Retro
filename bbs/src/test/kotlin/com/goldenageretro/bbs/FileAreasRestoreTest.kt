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
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Shared-file restoration admission (baseline 112; INV-09/143/263/275/304/305/315/369): the whole saved form is bounded and
 * understood before any source is looked up; an unsupported record is refused, never silently defaulted, replaced or
 * dropped. Sources are references only and are never read while restoring. Real checksummed state where a BBS is involved.
 */
class FileAreasRestoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val clock = { 1_800_000_000_000L }
    private val audio = VoiceCheckTest()
    private val asideName = Regex("unreadable-[0-9]+-state-[ab]")

    /** A source that records any content read; restoration must never read one. */
    private class Counting(override val size: Long) : FileAreas.Source {
        var reads = 0
        override fun read(offset: Long, into: ByteArray, length: Int): Int { reads++; return -1 }
    }
    private val looked = mutableListOf<String>()
    private val sources = mutableListOf<Counting>()
    private val resolver: (String) -> FileAreas.Source? = { ref -> looked += ref; Counting(10L).also { sources += it } }

    private fun id(n: Int) = "%016x".format(n)
    private fun member(n: Int) = "%064x".format(n)
    private fun sha(n: Int) = SessionProtocol.hex(MessageDigest.getInstance("SHA-256").digest(byteArrayOf(n.toByte())))
    private fun area(n: Int, vararg changes: Pair<String, Any?>): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id(n), "name" to "Area $n", "private" to false, "members" to emptyList<String>(), "uploads" to false,
    ).apply { changes.forEach { (k, v) -> put(k, v) } }
    private fun file(n: Int, area: Int, vararg changes: Pair<String, Any?>): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id(1000 + n), "area" to id(area), "name" to "game-$n.nes", "ref" to "content://shared/$n", "size" to 10L,
        "sha256" to sha(n),
    ).apply { changes.forEach { (k, v) -> put(k, v) } }
    private fun without(form: Map<String, Any?>, key: String) = form - key
    /** Through the real durable JSON, as BbsState hands it to [FileAreas.restore]. */
    private fun durable(areas: List<Any?>, files: List<Any?>, extra: Map<String, Any?> = emptyMap()): Map<*, *> =
        Json.parse(Json.write(mapOf("areas" to areas, "files" to files) + extra)) as Map<*, *>
    private fun restore(form: Map<*, *>) = FileAreas.restore(form, resolver)

    private fun assertRefused(label: String, form: Map<*, *>) {
        looked.clear()
        assertNull("$label: an unsupported form is refused, never partly restored", restore(form))
        assertEquals("$label: refused before any source is looked up", emptyList<String>(), looked)
    }
    private fun assertRestored(label: String, form: Map<*, *>): FileAreas {
        looked.clear()
        val restored = restore(form)
        assertNotNull("$label: a supported form restores", restored)
        assertTrue("$label: restoring never reads content", sources.all { it.reads == 0 })
        return restored!!
    }

    @Test fun moreThanThirtyTwoAreasAreRefusedBeforeAnySourceIsLookedUp() {
        for (count in listOf(FileAreas.MAX_AREAS + 1, 64)) {
            assertRefused("$count areas", durable((1..count).map { area(it) }, listOf(file(1, 1))))
        }
    }

    @Test fun moreThanTwoHundredFiftySixSharedFilesAreRefusedBeforeAnySourceIsLookedUp() {
        val over = FileAreas.MAX_SHARED + 1
        assertRefused("$over files in one area", durable(listOf(area(1)), (1..over).map { file(it, 1) }))
        assertRefused("$over files over two areas", durable(listOf(area(1), area(2)), (1..over).map { file(it, 1 + it % 2) }))
    }

    @Test fun aDuplicateAreaIdIsRefusedInsteadOfReplacingItsPrivacyMembersOrUploads() {
        val kept = area(1, "private" to true, "members" to listOf(member(7)), "uploads" to true)
        for (second in listOf(area(1), area(1, "name" to "Replacement"), kept)) {
            assertRefused("duplicate ${second["name"]}", durable(listOf(kept, second), listOf(file(1, 1))))
        }
    }

    @Test fun aDuplicateFileIdIsRefusedInsteadOfReplacingAPublishedReference() {
        val first = file(1, 1)
        for (second in listOf(file(1, 2), file(1, 1, "ref" to "content://shared/other", "name" to "other.nes"), first)) {
            assertRefused("duplicate ${second["ref"]}", durable(listOf(area(1), area(2)), listOf(first, second)))
        }
    }

    @Test fun aFileWhoseAreaIsMissingIsRefusedInsteadOfBeingSilentlyDropped() {
        assertRefused("orphan", durable(listOf(area(1)), listOf(file(1, 1), file(2, 9))))
        assertRefused("orphan with no areas", durable(emptyList(), listOf(file(1, 1))))
        for (bad in listOf(5L, true, null, listOf(id(1)))) {
            assertRefused("area=$bad", durable(listOf(area(1)), listOf(file(1, 1, "area" to bad))))
        }
    }

    @Test fun wrongKindUploadsAreRefusedWhileLegacyAbsenceAndNullStayOffAndBooleansAreKept() {
        for (bad in listOf("true", "false", 1L, 0L, listOf(true), mapOf("on" to true))) {
            assertRefused("uploads=$bad", durable(listOf(area(1, "uploads" to bad)), emptyList()))
        }
        val legacy = assertRestored("absent", durable(listOf(without(area(1), "uploads")), emptyList()))
        assertFalse(legacy.all().single().acceptsUploads)
        assertFalse(assertRestored("null", durable(listOf(area(1, "uploads" to null)), emptyList())).all().single().acceptsUploads)
        for (on in listOf(true, false)) {
            assertEquals(on, assertRestored("uploads=$on", durable(listOf(area(1, "uploads" to on)), emptyList())).all().single().acceptsUploads)
        }
    }

    @Test fun missingNullOrWrongKindRequiredMetadataIsRefused() {
        for (form in listOf<Map<String, Any?>>(mapOf("files" to emptyList<Any?>()), mapOf("areas" to emptyList<Any?>()),
            mapOf("areas" to null, "files" to emptyList<Any?>()), mapOf("areas" to "none", "files" to emptyList<Any?>()),
            mapOf("areas" to emptyList<Any?>(), "files" to mapOf("id" to id(1))))) {
            assertRefused("root $form", Json.parse(Json.write(form)) as Map<*, *>)
        }
        assertRefused("area not a map", durable(listOf(id(1)), emptyList()))
        assertRefused("file not a map", durable(listOf(area(1)), listOf("content://shared/1")))
        val areaWrong = mapOf("id" to listOf(5L, true), "name" to listOf(5L, false, listOf("Area")),
            "private" to listOf("true", 1L, mapOf("on" to true)), "members" to listOf("", 5L, mapOf("m" to member(1)), listOf(5L)))
        for ((key, values) in areaWrong) {
            assertRefused("area $key missing", durable(listOf(without(area(1), key)), emptyList()))
            for (value in values + listOf(null)) assertRefused("area $key=$value", durable(listOf(area(1, key to value)), emptyList()))
        }
        val fileWrong = mapOf("id" to listOf(5L, true), "name" to listOf(5L, listOf("a.nes")), "ref" to listOf(5L, true),
            "size" to listOf("10", true, listOf(10L)), "sha256" to listOf(5L, sha(1).uppercase(), sha(1).dropLast(2), sha(1) + "00"))
        for ((key, values) in fileWrong) {
            assertRefused("file $key missing", durable(listOf(area(1)), listOf(without(file(1, 1), key))))
            for (value in values + listOf(null)) {
                assertRefused("file $key=$value", durable(listOf(area(1)), listOf(file(1, 1, key to value))))
            }
        }
    }

    @Test fun uncleanOrEmptyNamesAreRefusedWhileCleanedUnicodeAndExtensionNamesRoundTrip() {
        val longArea = "A".repeat(CallFrame.MAX_NAME_CHARS + 1)
        for (bad in listOf("", "   ", " Padded", "Padded ", "Bad\u0000name", "Right\u202Eleft", "Line\u2028break", longArea)) {
            assertRefused("area name ${bad.length}:$bad", durable(listOf(area(1, "name" to bad)), emptyList()))
        }
        val longFile = "f".repeat(SafeName.MAX) + ".nes"
        for (bad in listOf("", " ", "../../etc/passwd", "folder/game.nes", "C:\\games\\x.nes", ".hidden", "..", " lead.nes",
            "bell\u0007.nes", "quote\".nes", "pipe|.nes", "Right\u202Eedon.exe", longFile)) {
            assertRefused("file name $bad", durable(listOf(area(1)), listOf(file(1, 1, "name" to bad))))
        }
        val names = listOf("Café ☕ Games" to "ポケモン 赤.gb", "Retro Den" to "Résumé.final.v2.zip", "R" to "a")
        for ((areaName, fileName) in names) {
            assertEquals(areaName, CallFrame.cleanName(areaName))
            assertEquals(fileName, SafeName.of(fileName))
            val restored = assertRestored(fileName, durable(listOf(area(1, "name" to areaName)), listOf(file(1, 1, "name" to fileName))))
            assertEquals(areaName, restored.all().single().name)
            assertEquals(fileName, restored.entries(id(1)).single().name)
        }
    }

    @Test fun malformedIdsAndMemberFingerprintsAreRefusedWhileExactLengthsAreKept() {
        // Uppercase cases carry hex letters: a digits-only id is unchanged by uppercase() and is a valid id.
        val badIds = listOf("", "%016X".format(0xabcL), id(1).dropLast(1), id(1) + "0", "zz" + id(1).drop(2), "../" + id(1).drop(3))
        for (bad in badIds) {
            assertRefused("area id $bad", durable(listOf(area(1, "id" to bad)), listOf(file(1, 1, "area" to bad))))
            assertRefused("file id $bad", durable(listOf(area(1)), listOf(file(1, 1, "id" to bad))))
        }
        for (bad in listOf("", "%064X".format(0xabcL), member(7).dropLast(1), member(7) + "0", "g" + member(7).drop(1))) {
            assertRefused("member $bad", durable(listOf(area(1, "private" to true, "members" to listOf(member(1), bad))), emptyList()))
        }
        val restored = assertRestored("exact", durable(listOf(area(1, "private" to true, "members" to listOf(member(1), member(2)))),
            listOf(file(1, 1))))
        assertEquals(setOf(member(1), member(2)), restored.all().single().members)
        assertTrue(restored.open(id(1), member(2)))
        assertFalse(restored.open(id(1), member(3)))
        assertEquals(id(1001), restored.entries(id(1)).single().id)
    }

    @Test fun aRepeatedReferenceWithinOneAreaIsRefusedButAcrossAreasAndEmptyLegacyReferencesStay() {
        assertRefused("same ref twice in an area",
            durable(listOf(area(1)), listOf(file(1, 1), file(2, 1, "ref" to "content://shared/1"))))
        val restored = assertRestored("allowed",
            durable(listOf(area(1), area(2)), listOf(file(1, 1), file(2, 2, "ref" to "content://shared/1"),
                file(3, 1, "ref" to ""), file(4, 1, "ref" to ""))))
        assertEquals(3, restored.entries(id(1)).size)
        assertEquals(1, restored.entries(id(2)).size)
        assertEquals("an empty legacy reference is never looked up", listOf("content://shared/1", "content://shared/1"), looked)
        assertTrue(restored.entries(id(1)).filter { it.ref.isEmpty() }.none { it.available })
    }

    @Test fun aValidFullFormKeepsEveryChoiceAndReferenceWithoutReadingOrCopyingContent() {
        val dir = temp.newFolder()
        val real = FileAreas()
        val private = real.createArea("Members only", isPrivate = true)
        real.assign(private.id, member(4)); real.setUploads(private.id, true)
        val open = real.createArea("Open", isPrivate = false)
        val bytes = "shared bytes".toByteArray()
        val shared = real.publish(private.id, "Pong.nes", Counting(bytes.size.toLong()), MessageDigest.getInstance("SHA-256").digest(bytes), "content://p/1")
        real.publish(open.id, "Readme.txt", Counting(4L), MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1)), "content://p/2")
        val saved = real.save()
        val form = Json.parse(Json.write(saved)) as Map<*, *>
        val restored = FileAreas.restore(form) { ref -> looked += ref; Counting(if (ref == "content://p/1") bytes.size.toLong() else 4L).also { sources += it } }
        assertNotNull(restored)
        assertEquals("every choice and reference round-trips", saved, restored!!.save())
        assertEquals(listOf("content://p/1", "content://p/2"), looked)
        assertTrue("no content is read while restoring", sources.all { it.reads == 0 })
        val back = restored.entries(private.id).single()
        assertEquals(shared.id, back.id)
        assertArrayEquals(shared.sha256, back.sha256)
        assertTrue(restored.area(private.id)!!.acceptsUploads)
        assertTrue(restored.area(private.id)!!.isPrivate)
        assertTrue(restored.open(private.id, member(4)))
        assertTrue("no copy made anywhere", dir.listFiles()!!.isEmpty())
    }

    @Test fun missingThrowingOrChangedSourcesStayListedUnavailableAndNotOfferedThroughSaveAndReopen() {
        val refs = listOf("content://gone", "content://throws", "content://changed", "content://fine")
        val form = durable(listOf(area(1)), refs.mapIndexed { i, ref -> file(i, 1, "ref" to ref) })
        val lookup: (String) -> FileAreas.Source? = { ref ->
            when (ref) {
                "content://gone" -> null
                "content://throws" -> throw SecurityException("test-owned lost permission")
                "content://changed" -> Counting(11L)
                else -> Counting(10L)
            }
        }
        var restored = FileAreas.restore(form, lookup)!!
        repeat(2) {
            assertEquals("every reference stays listed for the SYSOP", refs, restored.entries(id(1)).map { it.ref })
            assertEquals("only the unchanged source is offered", listOf("content://fine"), restored.offered(id(1)).map { it.ref })
            for (entry in restored.entries(id(1)).dropLast(1)) assertNull(restored.entryFor(entry.id, member(1)))
            val again = Json.parse(Json.write(restored.save())) as Map<*, *>
            assertEquals(form["files"], again["files"])
            restored = FileAreas.restore(again, lookup)!!
        }
    }

    @Test fun zeroAndMaximumSizesAreKeptExactlyWhileNegativeOrWrongKindSizesAreRefused() {
        for (size in listOf(0L, Long.MAX_VALUE)) {
            val restored = assertRestored("size $size", durable(listOf(area(1)), listOf(file(1, 1, "size" to size))))
            assertEquals(size, restored.entries(id(1)).single().size)
            assertEquals(size, (restored.save()["files"] as List<*>).filterIsInstance<Map<*, *>>().single()["size"])
        }
        for (bad in listOf(-1L, Long.MIN_VALUE, "10", true, listOf(10L), mapOf("size" to 10L))) {
            assertRefused("size $bad", durable(listOf(area(1)), listOf(file(1, 1, "size" to bad))))
        }
    }

    @Test fun aRealMalformedNestedFormKeepsOriginalsAndPayloadsAndItsNoticeUntilExactDurableAcknowledgment() {
        val dir = temp.newFolder()
        val first = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock, resolver)
        val area = first.files.createArea("Members only", isPrivate = true)
        first.files.publish(area.id, "Pong.nes", Counting(10L), ByteArray(32) { 1 }, "content://kept/1")
        val board = first.boards.create("Kept board", false).id
        first.boards.addPost(board, "Fixture", "11".repeat(32), "Kept post")
        first.voice.setGreeting(audio.voice(200)); first.voice.turnOn()
        first.persist()
        val writer = BbsStateStore(dir, syncFolder = {})
        val loaded = (writer.load() as BbsStateStore.Load.Loaded).state.toMutableMap()
        val files = loaded["files"] as Map<*, *>
        // The same area twice: last-value replacement would silently make the private area public.
        val areas = files["areas"] as List<*>
        val public = (areas.single() as Map<*, *>).toMutableMap().apply { put("private", false) }
        loaded["files"] = mapOf("areas" to areas + listOf(public), "files" to files["files"])
        writer.save(loaded)
        val before = dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes().toList() }
        looked.clear()
        val opened = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock, resolver)
        assertEquals("refused before any source lookup", emptyList<String>(), looked)
        assertEquals(2, (opened.notices.single() as BbsState.Notice.Unreadable).keptAside)
        assertTrue(opened.files.all().isEmpty())
        val after = dir.listFiles()!!.filter { it.isFile }.associate { it.name to it.readBytes().toList() }
        val aside = after.filterKeys { it.matches(asideName) }
        assertEquals("both checksummed originals kept exactly", BbsStateStore.SLOTS.map { before[it] }.toSet(), aside.values.toSet())
        assertEquals("owned payloads untouched", before - BbsStateStore.SLOTS, after - aside.keys)
        opened.name = "Edited after damage"; opened.persist()
        val fresh = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock, resolver)
        assertEquals(2, (fresh.notices.single() as BbsState.Notice.Unreadable).keptAside)
        assertEquals("Edited after damage", fresh.name)
        assertFalse("a copied list cannot acknowledge", fresh.acknowledgeUnreadable(fresh.notices.toList()))
        assertTrue(fresh.acknowledgeUnreadable(fresh.notices))
        assertTrue(BbsState.open(BbsStateStore(dir, syncFolder = {}), clock, resolver).notices.isEmpty())
        assertEquals("originals never changed", aside, dir.listFiles()!!.filter { it.isFile && it.name.matches(asideName) }
            .associate { it.name to it.readBytes().toList() })
    }

    @Test fun aMalformedLaterRecordIsRefusedBeforeAnEarlierValidReferenceIsLookedUp() {
        val later = listOf(file(2, 1, "sha256" to "not-a-hash"), file(2, 9), file(1, 1, "ref" to "content://shared/other"),
            file(2, 1, "size" to -1L), file(2, 1, "name" to "../x"), file(2, 1, "ref" to "content://shared/1"))
        for (bad in later) assertRefused("later $bad", durable(listOf(area(1)), listOf(file(1, 1), bad)))
        assertRefused("later area", durable(listOf(area(1), area(2, "private" to "yes")), listOf(file(1, 1))))
    }

    @Test fun boundaryThirtyTwoAreasAndTwoHundredFiftySixReferencesWithExtraFieldsRestoreWithoutRewritingState() {
        val areas = (1..FileAreas.MAX_AREAS).map { area(it, "future" to "kept admissible", "members" to listOf(member(it))) }
        val files = (1..FileAreas.MAX_SHARED).map { file(it, 1 + it % FileAreas.MAX_AREAS, "futureShape" to mapOf("n" to 3L)) }
        val form = durable(areas, files, mapOf("future" to listOf(1L)))
        val restored = assertRestored("boundary", form)
        assertEquals(FileAreas.MAX_AREAS, restored.all().size)
        assertEquals(FileAreas.MAX_SHARED, restored.all().sumOf { restored.entries(it.id).size })
        assertEquals(FileAreas.MAX_SHARED, looked.size)

        val dir = temp.newFolder()
        BbsState.open(BbsStateStore(dir, syncFolder = {}), clock, resolver).apply { name = "Kept"; persist() }
        val writer = BbsStateStore(dir, syncFolder = {})
        val loaded = (writer.load() as BbsStateStore.Load.Loaded).state
        writer.save(loaded + ("files" to form))
        fun slots() = BbsStateStore.SLOTS.associateWith { File(dir, it).readBytes().toList() }
        val before = slots()
        val state = BbsState.open(BbsStateStore(dir, syncFolder = {}), clock, resolver)
        assertTrue(state.notices.isEmpty())
        assertEquals(FileAreas.MAX_AREAS, state.files.all().size)
        assertEquals("opening never rewrites a supported state", before, slots())
        state.persist()
        assertEquals("an unchanged restored state is not written", before, slots())
    }
}
