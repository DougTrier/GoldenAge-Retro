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

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.lang.reflect.InvocationTargetException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** INV-01/09/275/369: owned payload incidents; host/callback reopen is not actual process/power loss. */
class BbsPayloadRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val bbsDir by lazy { temp.newFolder() }
    private val clock = { 1_800_000_000_000L }
    private val voice = VoiceCheckTest()
    private fun hex(bytes: ByteArray) = com.goldenageretro.peer.relay.NostrEvent.hex(bytes)
    private fun fp(n: Int) = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(n.toByte()))
    private fun store(dir: File = bbsDir) = BbsStateStore(dir, syncFolder = {})
    private fun open(store: BbsStateStore = store()) = BbsState.open(store, clock)
    private fun audio() = File(bbsDir, "voice-${hex(MessageDigest.getInstance("SHA-256").digest(voice.voice(100)))}.ogg")
    private fun count(state: BbsState, audio: Boolean): Int = if (audio) {
        (state.notices.firstOrNull { it is BbsState.Notice.AudioSkipped } as? BbsState.Notice.AudioSkipped)?.count ?: 0
    } else {
        (state.notices.firstOrNull { it is BbsState.Notice.BoardPostsLost } as? BbsState.Notice.BoardPostsLost)?.boards ?: 0
    }
    private fun evidence() = bbsDir.listFiles()!!.filter { it.isFile && it.name.startsWith("lost-") }
        .associate { it.name to hex(MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }
    private fun slots() = BbsStateStore.SLOTS.filter { File(bbsDir, it).isFile }
        .associateWith { File(bbsDir, it).readBytes().toList() }
    private fun failure(action: () -> Unit): IOException {
        try { action() } catch (e: IOException) { return e }
        throw AssertionError("storage failure must remain observable")
    }

    /** Imported Android tests are another Kotlin module; inspect only this owned store's exact private publisher. */
    private fun publishDamage(kind: String, key: String, source: File?) {
        val owner = store()
        val field = BbsStateStore::class.java.getDeclaredField("payloadRecovery").apply { isAccessible = true }
        val publisher = field.get(owner)
        val method = publisher.javaClass.getMethod("damaged", String::class.java, String::class.java, File::class.java)
        try { method.invoke(publisher, kind, key, source) }
        catch (e: InvocationTargetException) { throw e.targetException }
    }
    private fun seed(store: BbsStateStore = store()): String {
        val state = open(store)
        state.name = "Saved name"
        state.voice.setGreeting(voice.voice(200)); state.voice.turnOn()
        state.voice.leave(fp(1), "Mike", "1", voice.voice(100))
        val board = state.boards.create("Owned board", false)
        state.boards.addPost(board.id, "Mike", hex(fp(1)), "Old post")
        state.persist()
        return board.id
    }
    private fun damage(board: String) {
        audio().writeBytes(voice.voice(120))
        File(bbsDir, "board-$board.json").writeText("{owned damaged posts")
    }

    @Test fun mixedUnseenIncidentsSurviveOrdinaryEditsAndFreshOwners() {
        val board = seed()
        damage(board)
        val state = open()
        assertEquals(1, count(state, true)); assertEquals(1, count(state, false))
        val kept = evidence()
        state.name = "New name"
        state.boards.addPost(board, "Ann", hex(fp(2)), "New post")
        state.persist()
        val again = open()
        assertEquals("New name", again.name)
        assertEquals("New post", again.boards.posts(board).single().text)
        assertTrue(again.voice.on)
        assertEquals(1, count(again, true)); assertEquals(1, count(again, false))
        assertEquals(kept, evidence())
    }

    @Test fun exactAllKindAcknowledgmentIsDurableWithoutWritingReplacementMainState() {
        val board = seed()
        damage(board)
        val state = open()
        val kept = evidence()
        val main = slots()
        assertFalse(state.acknowledgeUnreadable(state.notices.toList()))
        assertTrue(state.acknowledgeUnreadable(state.notices))
        assertTrue(state.notices.isEmpty())
        assertTrue(open().notices.isEmpty())
        assertEquals(main, slots()); assertEquals(kept, evidence())
    }

    @Test fun blockedReceiptKeepsExactIntentAndErrorAcrossOrdinarySaveUntilRetry() {
        val board = seed()
        damage(board)
        val state = open()
        val shown = state.notices
        val obstacle = File(bbsDir, "recovery-b").apply { assertTrue(mkdir()) }
        val problem = failure { state.acknowledgeUnreadable(shown) }
        assertSame(problem, state.acknowledgmentProblem)
        state.name = "Ordinary saved edit"; state.persist()
        assertSame(shown, state.notices); assertSame(problem, state.acknowledgmentProblem)
        assertEquals(2, open().notices.size)
        assertTrue(obstacle.delete())
        assertTrue(state.retryUnreadableAcknowledgment())
        assertNull(state.acknowledgmentProblem)
        assertTrue(open().notices.isEmpty())
    }

    @Test fun aStaleShownSnapshotCannotAcknowledgeNewPayloadDamage() {
        val board = seed()
        damage(board)
        val state = open()
        val shown = state.notices
        audio().writeBytes(voice.voice(140))
        val newer = open()
        assertEquals(2, count(newer, true))
        assertFalse(state.acknowledgeUnreadable(shown))
        assertEquals(2, count(state, true))
        assertFalse(state.acknowledgeUnreadable(shown))
        assertTrue(newer.acknowledgeUnreadable(newer.notices))
        assertTrue(open().notices.isEmpty())
    }

    @Test fun repairThenIdenticalOrMissingDamageNeverInheritsAnOldReceipt() {
        seed()
        val bad = voice.voice(120)
        audio().writeBytes(bad)
        val first = open()
        assertTrue(first.acknowledgeUnreadable(first.notices))
        audio().writeBytes(voice.voice(100))
        assertTrue(open().notices.isEmpty())
        audio().writeBytes(bad)
        val second = open()
        assertEquals(1, count(second, true))
        assertEquals(2, evidence().size)
        assertTrue(second.acknowledgeUnreadable(second.notices))
        audio().writeBytes(voice.voice(100)); assertTrue(open().notices.isEmpty())
        assertTrue(audio().delete())
        assertEquals("repair followed by new absence is a new occurrence", 1, count(open(), true))
    }

    @Test fun repeatedMissingPayloadReadsDoNotCreateOrReacknowledgeIncidents() {
        val board = seed()
        assertTrue(audio().delete()); assertTrue(File(bbsDir, "board-$board.json").delete())
        val first = open()
        val kept = evidence()
        repeat(4) { assertEquals(2, open().notices.size); assertEquals(kept, evidence()) }
        assertTrue(first.acknowledgeUnreadable(first.notices))
        repeat(4) { assertTrue(open().notices.isEmpty()); assertEquals(kept, evidence()) }
    }

    @Test fun sharedAudioReferencesHaveSeparateNoticesAndRetainTheOriginalOnce() {
        val state = open()
        val shared = voice.voice(100)
        state.voice.setGreeting(shared); state.voice.turnOn()
        state.voice.leave(fp(1), "Mike", "1", shared)
        state.voice.leave(fp(2), "Ann", "2", shared)
        state.persist()
        val bad = voice.voice(120)
        audio().writeBytes(bad)
        val loaded = open()
        assertEquals(3, count(loaded, true))
        val files = bbsDir.listFiles()!!.filter { it.name.startsWith("lost-") }
        assertEquals(3, files.size)
        assertEquals(1, files.count { it.readBytes().contentEquals(bad) })
        assertTrue(loaded.acknowledgeUnreadable(loaded.notices))
        assertTrue(open().notices.isEmpty())
    }

    @Test fun interruptedArchiveFlushRequiresConfirmationBeforePublishingRecovery() {
        var refuse = false
        val problem = IOException("owned folder confirmation failure")
        val owned = BbsStateStore(bbsDir, syncFolder = { if (refuse) throw problem })
        val board = seed(owned)
        val bad = "{owned original".toByteArray(Charsets.UTF_8)
        File(bbsDir, "board-$board.json").writeBytes(bad)
        refuse = true
        assertSame(problem, failure { open(owned) })
        val original = bbsDir.listFiles()!!.single { it.name.startsWith("lost-") }
        assertArrayEquals(bad, original.readBytes())
        assertSame(problem, failure { open(owned) })
        refuse = false
        assertEquals(1, count(open(owned), false))
        assertArrayEquals(bad, original.readBytes())
        assertEquals(1, evidence().size)
    }

    @Test fun unknownNonregularAndLinkedNamesNeverGainPayloadAuthority() {
        val state = open()
        val boardKey = "a".repeat(16)
        File(bbsDir, "lost-123-b-$boardKey").mkdir()
        File(bbsDir, "lost-124-b-" + "a".repeat(64)).writeText("wrong key length")
        File(bbsDir, "lost-9223372036854775808-b-$boardKey").writeText("overflow")
        assertTrue(open().notices.isEmpty())
        val outside = temp.newFolder("outside")
        val sentinel = File(outside, "sentinel").apply { writeText("owned sentinel") }
        if (System.getProperty("os.name")?.startsWith("Windows") == true) {
            val link = File(bbsDir, "linked-root")
            val command = ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, outside.absolutePath)
                .redirectErrorStream(true).start()
            val output = command.inputStream.bufferedReader().use { it.readText() }
            assertEquals("owned junction creation: $output", 0, command.waitFor())
            try { failure { store(link).load() } }
            finally { Files.delete(link.toPath()) }
        } else {
            val link = File(bbsDir, "voice-" + "a".repeat(64) + ".ogg")
            Files.createSymbolicLink(link.toPath(), sentinel.toPath())
            try { failure { store().readFile(link.name) } }
            finally { Files.delete(link.toPath()) }
        }
        assertEquals("owned sentinel", sentinel.readText())
        failure { publishDamage("b", boardKey, sentinel) }
        assertEquals("an outside payload is never moved", "owned sentinel", sentinel.readText())
        val obstacle = File(bbsDir, "board-$boardKey.json").apply { assertTrue(mkdir()) }
        failure { publishDamage("b", boardKey, obstacle) }
        assertTrue(obstacle.isDirectory)
        assertTrue(state.notices.isEmpty())
        File(bbsDir, "seen-${Long.MAX_VALUE}-b-$boardKey").writeText("")
        failure { publishDamage("b", "b".repeat(16), null) }
    }

    @Test fun overLimitVoiceBookkeepingPreservesTheMalformedMainState() {
        seed()
        val loaded = (store().load() as BbsStateStore.Load.Loaded).state
        val mailbox = loaded["voice"] as Map<*, *>
        val message = (mailbox["messages"] as List<*>).single()
        val changed = mailbox.entries.associate { it.key as String to it.value }.toMutableMap()
        changed["messages"] = List(VoiceMailbox.MAX_MESSAGES + 1) { message }
        store().also { it.load(); it.save(loaded + ("voice" to changed)) }
        val original = File(bbsDir, "state-a").readBytes()
        val state = open()
        assertNotNull(state.notices.firstOrNull { it is BbsState.Notice.Unreadable })
        assertTrue(bbsDir.listFiles()!!.any { it.isFile && it.name.startsWith("unreadable-") && it.readBytes().contentEquals(original) })
    }

    @Test fun overLimitBoardBookkeepingPreservesTheMalformedMainState() {
        seed()
        val loaded = (store().load() as BbsStateStore.Load.Loaded).state
        val board = (loaded["boards"] as List<*>).single()
        store().also { it.load(); it.save(loaded + ("boards" to List(BoardStore.MAX_BOARDS + 1) { board })) }
        val original = File(bbsDir, "state-a").readBytes()
        val state = open()
        assertNotNull(state.notices.firstOrNull { it is BbsState.Notice.Unreadable })
        assertTrue(bbsDir.listFiles()!!.any { it.isFile && it.name.startsWith("unreadable-") && it.readBytes().contentEquals(original) })
    }

    @Test fun healthyLoadsAndRepeatedRepairObservationDoNotWriteNewEvidence() {
        seed()
        val before = bbsDir.listFiles()!!.associate { it.name to it.readBytes().toList() }
        repeat(3) { assertTrue(open().notices.isEmpty()) }
        assertEquals(before, bbsDir.listFiles()!!.associate { it.name to it.readBytes().toList() })
        audio().writeBytes(voice.voice(120)); assertEquals(1, count(open(), true))
        audio().writeBytes(voice.voice(100))
        val repaired = open()
        assertEquals("repair does not acknowledge unseen damage", 1, count(repaired, true))
        val after = bbsDir.listFiles()!!.associate { it.name to it.readBytes().toList() }
        repeat(3) { assertEquals(1, count(open(), true)) }
        assertEquals(after, bbsDir.listFiles()!!.associate { it.name to it.readBytes().toList() })
        assertTrue(repaired.acknowledgeUnreadable(repaired.notices))
        assertTrue(open().notices.isEmpty())
    }
}
