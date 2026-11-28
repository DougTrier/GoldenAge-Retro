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
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-275 (BBS-SERVICE.md §3): the SYSOP's decisions and voice mail survive a restart, a torn write and a damaged
 * file, on a virtual clock (INV-265). "Restart" here is a new [BbsState] opened on the same folder.
 */
class BbsStateTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = 1_800_000_000_000L
    private val clock = { now }
    private val syncs = mutableListOf<String>()
    private val files = VoiceCheckTest()

    private fun store(dir: File = temp.root) = BbsStateStore(dir, syncFolder = { syncs += it.listFiles()!!.map { f -> f.name }.sorted().joinToString() })
    private fun open(dir: File = temp.root) = BbsState.open(store(dir), clock)
    private fun fp(n: Int) = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(n.toByte()))
    private fun hex(b: ByteArray) = com.goldenageretro.peer.relay.NostrEvent.hex(b)

    /** INV-369: a new state object cannot forget damage before the SYSOP has seen and acknowledged it. */
    @Test fun anUnseenDamageNoticeSurvivesReopeningTheState() {
        BbsStateStore.SLOTS.forEachIndexed { index, name -> File(temp.root, name).writeText("damaged-$index") }
        val first = open()
        assertEquals("first load reports both copies", 2, (first.notice as BbsState.Notice.Unreadable).keptAside)
        fun preserved() = temp.root.listFiles()!!.filter { it.name.startsWith("unreadable-") }
            .associate { it.name to hex(MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }
        val before = preserved()
        assertEquals("both original copies were preserved", 2, before.size)
        val again = open()
        assertEquals("reopening never modifies the preserved damage", before, preserved())
        assertEquals("unseen damage survives another open", 2, (again.notice as? BbsState.Notice.Unreadable)?.keptAside ?: 0)
    }

    /** INV-90/275: an actual failed rename retains pending state until its latest desired values are durable. */
    @Test fun failedPersistenceKeepsItsActualErrorAndLatestDesiredStateUntilARealRetrySucceeds() {
        val state = open()
        state.name = "Durable fixture"
        state.persist()
        val obstruction = File(temp.root, "state-a")
        assertTrue(obstruction.mkdir())
        val keep = File(obstruction, "owned-obstruction").apply { writeText("test-only") }
        state.name = "Pending fixture"
        repeat(2) {
            try {
                state.persist()
                throw AssertionError("obstructed rename must not report durable success")
            } catch (e: java.io.IOException) {
                assertSame("preserve the actual failure", e, state.writeProblem)
            }
            assertEquals("older durable state remains readable", "Durable fixture", open().name)
            assertEquals("desired edit is retained", "Pending fixture", state.name)
        }
        state.name = "Latest fixture"
        assertTrue(keep.delete())
        assertTrue(obstruction.delete())
        state.persist()
        assertNull(state.writeProblem)
        assertEquals("Latest fixture", open().name)
        val saved = (store().load() as BbsStateStore.Load.Loaded).state
        assertFalse("failure observation is never serialized", saved.containsKey("writeProblem"))
    }

    @Test fun everyDecisionButKicksSurvivesARestart() {
        val first = open()
        first.trust.approve(fp(1), TrustStore.Length.ALWAYS)
        first.trust.approve(fp(2), TrustStore.Length.HOUR)
        assertTrue(first.trust.admit(fp(2))) // the hour starts now
        first.trust.block(fp(3))
        first.trust.decline(fp(4))
        first.trust.recordMissed(fp(5), "Mike", "123-456")
        first.trust.pause(fp(6))
        first.trust.kick(fp(7))
        first.persist()

        now += 30 * 60_000
        val again = open()
        assertTrue(again.notice == null)
        assertTrue("Always", again.trust.admit(fp(1)))
        assertTrue("half an hour into the hour", again.trust.admit(fp(2)))
        assertEquals(now - 30 * 60_000 + 3_600_000, again.trust.approvalEndsAt(fp(2)))
        assertTrue(again.trust.isBlocked(fp(3)))
        assertTrue(again.trust.recentlyDeclined(fp(4), 3_600_000))
        assertEquals("Mike", again.trust.missedCalls().single().name)
        assertTrue("paused stays paused", again.trust.refusesRedial(fp(6)))
        assertFalse("kicks last only while the BBS is on (INV-140)", again.trust.refusesRedial(fp(7)))
    }

    /** INV-289, found 2026-09-29: the friends-at-once limit and each decided device's name survive a restart. */
    @Test fun theFriendLimitAndTheNamesOfDecidedDevicesSurviveARestart() {
        val first = open()
        first.limit = 4
        first.trust.recordMissed(fp(5), "Mike", BbsNumber.of(fp(5)))
        first.trust.approve(fp(5), TrustStore.Length.DAY) // from the missed-calls list: his name is kept
        first.trust.approve(fp(6), TrustStore.Length.ALWAYS, "Sarah")
        first.trust.block(fp(7), "Test Node")
        first.trust.pause(fp(6))
        first.persist()
        val again = open()
        assertEquals(4, again.limit)
        val devices = again.trust.devices().associateBy { it.name }
        assertEquals(setOf("Mike", "Sarah", "Test Node"), devices.keys)
        assertEquals(BbsNumber.of(fp(5)), devices.getValue("Mike").number)
        assertEquals(TrustStore.Length.DAY, devices.getValue("Mike").length)
        assertTrue(devices.getValue("Sarah").paused)
        assertTrue(devices.getValue("Test Node").blocked)
        again.trust.unblock(fp(7))
        assertFalse("unblocking lets them ask, never in", again.trust.admit(fp(7)))
        assertFalse(again.trust.isBlocked(fp(7)))
    }

    /** Baseline 80: the Green screen look is kept; a save from before it loads as the 1990s look. */
    @Test fun theLookSurvivesARestart() {
        assertFalse(open().green)
        open().apply { green = true; persist() }
        assertTrue(open().green)
    }

    /** A save from before names and the limit were kept still loads: limit 1, devices shown by number. */
    @Test fun aStateSavedBeforeNamesAndTheLimitStillLoads() {
        val first = open()
        first.trust.approve(fp(8), TrustStore.Length.ALWAYS, "Dave")
        val old = first.trust.save() - "names"
        val restored = TrustStore.restore(clock, old)!!
        assertEquals("", restored.devices().single().name)
        assertEquals(BbsNumber.of(fp(8)), restored.devices().single().number)
        store().save(mapOf("version" to 1L, "trust" to old, "voice" to first.voice.save(), "boards" to first.boards.save(),
            "name" to null, "welcome" to null))
        assertEquals(1, open().limit)
    }

    @Test fun voiceMailSurvivesARestartAndDeletedAudioLeavesTheDisk() {
        val first = open()
        val greeting = files.voice(200)
        val message = files.voice(100)
        first.voice.setGreeting(greeting); first.voice.turnOn()
        assertEquals(VoiceMail.Result.KEPT, first.voice.leave(fp(1), "Mike", "1", message))
        first.persist()
        val again = open()
        assertTrue(again.voice.on)
        assertArrayEquals(greeting, again.voice.greeting)
        assertArrayEquals(message, again.voice.messages().single().audio)
        again.voice.delete(fp(1))
        again.persist()
        assertEquals("only the greeting's audio is left", 1, temp.root.listFiles()!!.count { it.name.startsWith("voice-") })
        now += VoiceMailbox.KEEP_MS
        assertTrue(open().voice.messages().isEmpty())
    }

    @Test fun boardsPostsTheNameAndTheWelcomeSurviveARestart() {
        val first = open()
        val general = first.boards.create("General", isPrivate = false)
        val secret = first.boards.create("Secret", isPrivate = true)
        first.boards.assign(secret.id, hex(fp(1)))
        first.boards.addPost(general.id, "Mike", hex(fp(1)), "first post")
        first.name = "Doug's BBS"; first.welcome = "Come on in"
        first.persist()
        val again = open()
        assertEquals(listOf("General", "Secret"), again.boards.all().map { it.name })
        assertTrue("the private board keeps its members", again.boards.open(secret.id, hex(fp(1))))
        assertFalse(again.boards.open(secret.id, hex(fp(2))))
        assertEquals("first post", again.boards.posts(general.id).single().text)
        assertEquals("Doug's BBS", again.name)
        assertEquals("Come on in", again.welcome)
        assertTrue(again.notices.isEmpty())
    }

    /** INV-283: the SYSOP's name and welcome are kept exactly as callers will read them; anything else is refused whole. */
    @Test fun aRenameIsCleanedAsCallersReadItAndARefusedOneChangesNothing() {
        val state = open()
        assertTrue(state.rename("  My \u202EBBS  ", "Hi"))
        assertEquals("the override Trojan Source uses is gone, as a caller would see it", "My BBS", state.name)
        assertEquals(CallFrame.cleanName("My \u202EBBS"), state.name)
        state.persist()
        assertFalse("empty", state.rename(" \u202E ", "Hi"))
        assertFalse("33 characters is refused, never cut", state.rename("B".repeat(CallFrame.MAX_NAME_CHARS + 1), "Hi"))
        assertTrue("32 characters is fine", open(temp.newFolder()).rename("B".repeat(CallFrame.MAX_NAME_CHARS), "Hi"))
        assertFalse("a too-long welcome is refused, never dropped", state.rename("Other", "w".repeat(SessionProtocol.MAX_TEXT + 1)))
        assertFalse("an empty welcome", state.rename("Other", "  "))
        assertEquals("My BBS", state.name)
        assertEquals("Hi", state.welcome)
        val again = open()
        assertEquals("My BBS", again.name)
        assertEquals("Hi", again.welcome)
    }

    @Test fun aDamagedBoardFileLosesOnlyThatBoardsPostsAndARemovedBoardLeavesTheDisk() {
        val first = open()
        val a = first.boards.create("A", isPrivate = false)
        val b = first.boards.create("B", isPrivate = false)
        first.boards.addPost(a.id, "Mike", hex(fp(1)), "in A")
        first.boards.addPost(b.id, "Ann", hex(fp(2)), "in B")
        first.persist()
        File(temp.root, "board-${a.id}.json").writeText("{broken")
        val again = open()
        assertEquals(1, (again.notices.single() as BbsState.Notice.BoardPostsLost).boards)
        assertTrue("board A is kept, empty", again.boards.posts(a.id).isEmpty())
        assertEquals("in B", again.boards.posts(b.id).single().text)
        again.boards.remove(b.id)
        again.persist()
        assertFalse("a removed board's posts leave the disk", File(temp.root, "board-${b.id}.json").exists())
    }

    /** INV-369: an ordinary save cannot forget skipped audio the SYSOP has never acknowledged. */
    @Test fun unseenAudioDamageSurvivesOrdinarySaveAndFreshOwner() {
        val first = open()
        first.voice.setGreeting(files.voice(200)); first.voice.turnOn()
        first.voice.leave(fp(1), "Mike", "1", files.voice(100))
        first.persist()
        val message = temp.root.listFiles()!!.first { it.name.startsWith("voice-") && it.readBytes().size < files.voice(200).size }
        val damaged = files.voice(120)
        message.writeBytes(damaged)
        val loaded = open()
        assertEquals(1, (loaded.notices.single() as BbsState.Notice.AudioSkipped).count)
        assertTrue(loaded.voice.messages().isEmpty())
        loaded.name = "Ordinary edit"
        loaded.persist()
        val again = open()
        assertEquals("Ordinary edit", again.name)
        assertTrue("the valid greeting survives", again.voice.on)
        assertTrue("damaged audio is retained byte-for-byte, including after relocation",
            temp.root.listFiles()!!.any { it.isFile && it.readBytes().contentEquals(damaged) })
        assertEquals("an unseen audio incident survives ordinary save and fresh ownership", 1,
            (again.notices.firstOrNull { it is BbsState.Notice.AudioSkipped } as? BbsState.Notice.AudioSkipped)?.count ?: 0)
    }

    /** INV-369: new valid posts do not acknowledge the earlier lost posts. */
    @Test fun unseenBoardDamageSurvivesNewPostAndFreshOwner() {
        val first = open()
        val board = first.boards.create("Owned board", isPrivate = false)
        first.boards.addPost(board.id, "Mike", hex(fp(1)), "Original post")
        first.persist()
        File(temp.root, "board-${board.id}.json").writeText("{damaged-owned-posts")
        val loaded = open()
        assertEquals(1, (loaded.notices.single() as BbsState.Notice.BoardPostsLost).boards)
        loaded.boards.addPost(board.id, "Ann", hex(fp(2)), "New valid post")
        loaded.persist()
        val again = open()
        assertEquals("New valid post", again.boards.posts(board.id).single().text)
        assertEquals("an unseen board incident survives replacement and fresh ownership", 1,
            (again.notices.firstOrNull { it is BbsState.Notice.BoardPostsLost } as? BbsState.Notice.BoardPostsLost)?.boards ?: 0)
    }

    /** INV-275/369: replacement is permitted only when the actual damaged original is retained. */
    @Test fun damagedBoardOriginalSurvivesReplacementByNewPosts() {
        val first = open()
        val board = first.boards.create("Owned board", isPrivate = false)
        first.boards.addPost(board.id, "Mike", hex(fp(1)), "Original post")
        first.persist()
        val damaged = "{owned-original-damage".toByteArray(Charsets.UTF_8)
        File(temp.root, "board-${board.id}.json").writeBytes(damaged)
        val loaded = open()
        assertEquals(1, (loaded.notices.single() as BbsState.Notice.BoardPostsLost).boards)
        loaded.boards.addPost(board.id, "Ann", hex(fp(2)), "Replacement post")
        loaded.persist()
        assertTrue("replacing board posts must retain the exact damaged original bytes",
            temp.root.listFiles()!!.any { it.isFile && it.readBytes().contentEquals(damaged) })
    }

    @Test fun onlyTheBoardThatChangedIsWrittenAgain() {
        val first = open()
        val a = first.boards.create("A", isPrivate = false)
        val b = first.boards.create("B", isPrivate = false)
        first.persist()
        val before = File(temp.root, "board-${b.id}.json").lastModified()
        Thread.sleep(20)
        File(temp.root, "board-${b.id}.json").setLastModified(before - 60_000)
        first.boards.addPost(a.id, "Mike", hex(fp(1)), "hello")
        first.persist()
        assertEquals("board B was not rewritten", before - 60_000, File(temp.root, "board-${b.id}.json").lastModified())
    }

    @Test fun aDamagedNewestCopyLosesOnlyTheLastChange() {
        val state = open()
        state.trust.approve(fp(1), TrustStore.Length.ALWAYS); state.persist()
        state.trust.approve(fp(2), TrustStore.Length.ALWAYS); state.persist()
        val newest = File(temp.root, BbsStateStore.SLOTS[0]) // sequence 2
        // Damage that is still valid JSON and a valid fingerprint: one hex digit of fp(2) — only the checksum sees it.
        val text = newest.readText()
        val digit = text.indexOf(hex(fp(2))) + 10
        val swapped = if (text[digit] == '0') '1' else '0'
        newest.writeText(text.substring(0, digit) + swapped + text.substring(digit + 1))
        val altered = hex(fp(2)).let { it.substring(0, 10) + swapped + it.substring(11) }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val again = open()
        assertTrue("the older copy", again.trust.admit(fp(1)))
        assertFalse("only the last change is lost", again.trust.admit(fp(2)))
        assertFalse("the damaged copy was never believed", again.trust.admit(altered))
    }

    @Test fun ofTwoGoodCopiesTheNewestIsLoaded() {
        val state = open()
        state.trust.approve(fp(1), TrustStore.Length.ALWAYS); state.persist()
        state.trust.revoke(fp(1)); state.trust.approve(fp(2), TrustStore.Length.ALWAYS); state.persist()
        val again = open()
        assertTrue(again.trust.admit(fp(2)))
        assertFalse("the older copy's approval is not back", again.trust.admit(fp(1)))
    }

    @Test fun dataIsOnTheDiskBeforeItIsRenamedIntoPlace() {
        val order = mutableListOf<String>()
        val store = BbsStateStore(temp.root, syncFolder = { order += "folder" },
            syncData = { out -> out.flush(); order += "data:" + (File(temp.root, BbsStateStore.SLOTS[1]).exists()) })
        store.save(mapOf("version" to 1L))
        assertEquals("the data is flushed while the slot does not exist yet, the folder after the rename",
            listOf("data:false", "folder"), order)
    }

    @Test fun anEmptyFileLeftByAPowerCutIsSurvived() {
        val state = open()
        state.trust.approve(fp(1), TrustStore.Length.ALWAYS); state.persist()
        state.trust.approve(fp(2), TrustStore.Length.ALWAYS); state.persist()
        File(temp.root, BbsStateStore.SLOTS[0]).writeBytes(ByteArray(0))
        assertTrue(open().trust.admit(fp(1)))
    }

    @Test fun whenNothingCanBeReadTheFilesAreKeptAsideAndTheSysopIsTold() {
        val state = open()
        state.trust.approve(fp(1), TrustStore.Length.ALWAYS); state.persist()
        state.trust.approve(fp(2), TrustStore.Length.ALWAYS); state.persist()
        BbsStateStore.SLOTS.forEach { File(temp.root, it).writeText("garbage") }
        val again = open()
        assertEquals(2, (again.notice as BbsState.Notice.Unreadable).keptAside)
        assertEquals("kept, not deleted", 2, temp.root.listFiles()!!.count { it.name.startsWith("unreadable-") })
        assertFalse(again.trust.admit(fp(1)))
        again.trust.approve(fp(3), TrustStore.Length.ALWAYS); again.persist()
        assertTrue("it carries on from empty", open().trust.admit(fp(3)))
    }

    @Test fun aCopyWithTheRightChecksumButWrongContentsIsKeptAsideToo() {
        // A complete, real form with one thing wrong: a blocked "fingerprint" that is not one.
        val real = TrustStore(clock).apply { block(fp(1)) }.save().toMutableMap()
        real["blocked"] = listOf("../not-a-fingerprint")
        val store = store()
        store.save(mapOf("version" to 1L, "trust" to real, "voice" to VoiceMailbox(clock).save()))
        val state = BbsState.open(store(), clock)
        assertTrue(state.notice is BbsState.Notice.Unreadable)
        state.trust.approve(fp(1), TrustStore.Length.ALWAYS); state.persist()
        state.trust.approve(fp(2), TrustStore.Length.ALWAYS); state.persist()
        assertEquals("the not-understood copy was never overwritten", 1, temp.root.listFiles()!!.count { it.name.startsWith("unreadable-") })
    }

    @Test fun audioThatIsNotTheOneSavedIsNotLoadedEvenWhenItIsValidVoice() {
        val first = open()
        first.voice.setGreeting(files.voice(200)); first.voice.turnOn()
        first.voice.leave(fp(1), "Mike", "1", files.voice(100))
        first.persist()
        // Another perfectly valid voice file under the message's name: only its SHA-256 shows it is not the one saved.
        val message = temp.root.listFiles()!!.first { it.name.startsWith("voice-") && it.readBytes().size < files.voice(200).size }
        message.writeBytes(files.voice(120))
        val again = open()
        assertEquals(1, (again.notice as BbsState.Notice.AudioSkipped).count)
        assertTrue(again.voice.messages().isEmpty())
    }

    @Test fun tamperedAudioIsNotLoadedAndIsReported() {
        val first = open()
        first.voice.setGreeting(files.voice(200)); first.voice.turnOn()
        first.voice.leave(fp(1), "Mike", "1", files.voice(100))
        first.persist()
        val message = temp.root.listFiles()!!.first { it.name.startsWith("voice-") && it.readBytes().size < files.voice(200).size }
        message.writeBytes(message.readBytes().also { it[40] = (it[40] + 1).toByte() })
        val again = open()
        assertEquals(1, (again.notice as BbsState.Notice.AudioSkipped).count)
        assertTrue(again.voice.messages().isEmpty())
        assertTrue("the greeting is fine", again.voice.on)
    }

    @Test fun nothingIsWrittenWhenNothingChangedAndEveryWriteFlushesTheFolder() {
        val state = open()
        state.trust.approve(fp(1), TrustStore.Length.ALWAYS)
        state.persist()
        val after = syncs.size
        assertTrue("the folder is flushed after the write", after >= 1)
        state.persist()
        assertEquals("unchanged: no write", after, syncs.size)
        val again = open()
        again.persist()
        assertEquals("unchanged after a restart: no write", after, syncs.size)
        assertTrue("the slot is in place when the folder is flushed", syncs.last().contains(BbsStateStore.SLOTS[1]))
    }

    @Test fun stateFileNamesCannotLeaveTheFolder() {
        val store = store()
        for (bad in listOf("../x", "/etc/x", "a/b", "", ".hidden", "UPPER")) {
            assertTrue(bad, runCatching { store.writeFile(bad, ByteArray(1)) }.isFailure)
        }
        assertNull(store.readFile("voice-${hex(fp(9))}.ogg"))
    }
}
