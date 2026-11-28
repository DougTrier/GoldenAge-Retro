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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-315 (IMPLEMENTATION-BASELINE-91): friends send files only into areas the SYSOP turned uploads on for, into a folder
 * on the SYSOP's device; what they send is never offered to anyone until the SYSOP shares it, cannot be hidden by its name,
 * and is not accepted when there is nowhere to put it. The switch is kept across restarts.
 */
class UploadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private val friendKey = ByteArray(32) { 7 }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private inner class Session(files: FileAreas) {
        val host = BbsHost("Doug's BBS", "hi", TrustStore { now }, BoardStore { now }, { now }, files)
        val control = ArrayDeque<ByteArray>()
        val bulk = ArrayDeque<ByteArray>()
        val guest = BbsGuest(FileInbox(tmp.newFolder()))
        init {
            assertTrue(host.join(friendKey, "Mike", object : BbsHost.Channel {
                override fun send(message: ByteArray): Boolean { control.addLast(message); return true }
                override fun sendBulk(message: ByteArray): Boolean { bulk.addLast(message); return true }
                override val canSendFiles get() = true
                override fun close() {}
            }))
            run()
        }
        fun say(bytes: ByteArray) { host.receive(friendKey, bytes); run() }
        fun run() {
            repeat(10_000) {
                host.pump()
                var moved = false
                while (control.isNotEmpty()) { guest.receive(control.removeFirst()); moved = true }
                while (bulk.isNotEmpty()) { guest.receiveBulk(bulk.removeFirst()); moved = true }
                guest.pump { b -> host.receiveBulk(friendKey, b); moved = true; true }
                if (!moved) return
            }
        }
        fun source(bytes: ByteArray) = FileAreas.LocalFile(tmp.newFile().apply { writeBytes(bytes) })
    }

    @Test fun uploadsAreOffUntilTheSysopTurnsThemOnAndTheSwitchIsKept() {
        val dir = tmp.newFolder("bbs")
        val drop = tmp.newFolder("Uploads from friends")
        val state = BbsState.open(BbsStateStore(dir, syncFolder = {}), { now })
        state.files.uploadFolder = { DirectoryFolder(drop) }
        val s = Session(state.files)
        val area = s.host.createArea("Saves", isPrivate = false)
        val bytes = "a save file".toByteArray()
        s.say(s.guest.upload(area.id, "mario.srm", s.source(bytes), sha(bytes)))
        assertTrue("off by default: nothing arrives", drop.list()!!.isEmpty())
        assertTrue(s.guest.uploaded.isEmpty())
        s.host.setAreaUploads(area.id, true)
        s.run()
        assertEquals("the friend is told at once", true, s.guest.areas.single().uploads)
        s.say(s.guest.upload(area.id, "mario.srm", s.source(bytes), sha(bytes)))
        assertEquals(listOf("mario.srm"), s.guest.uploaded)
        assertArrayEquals(bytes, File(drop, "mario.srm").readBytes())
        state.persist()
        assertTrue("kept across a restart", BbsState.open(BbsStateStore(dir, syncFolder = {}), { now }).files.all().single().acceptsUploads)
    }

    @Test fun anUploadIsNeverOfferedToAnyoneUntilTheSysopSharesIt() {
        val drop = tmp.newFolder("drop")
        val files = FileAreas().apply { uploadFolder = { DirectoryFolder(drop) } }
        val s = Session(files)
        val area = s.host.createArea("Swap", isPrivate = false)
        s.host.setAreaUploads(area.id, true)
        val bytes = ByteArray(5_000) { 3 }
        s.say(s.guest.upload(area.id, "game.zip", s.source(bytes), sha(bytes)))
        assertEquals(listOf("game.zip"), s.guest.uploaded)
        s.say(s.guest.listFiles(area.id))
        assertEquals("not a drop point: the area lists nothing", emptyList<String>(), s.guest.files[area.id].orEmpty().map { it.name })
    }

    @Test fun anUploadCannotHideByItsNameAndIsNotAcceptedWithNowhereToGo() {
        val drop = tmp.newFolder("drop")
        var folder: InboxFolder? = null
        val files = FileAreas().apply { uploadFolder = { folder } }
        val s = Session(files)
        val area = s.host.createArea("Swap", isPrivate = false)
        s.host.setAreaUploads(area.id, true)
        val bytes = "x".toByteArray()
        s.say(s.guest.upload(area.id, "a.bin", s.source(bytes), sha(bytes)))
        assertEquals("nowhere to put it: not accepted", listOf("not-accepted"), s.guest.refusals)
        folder = DirectoryFolder(drop)
        s.say(s.guest.upload(area.id, "..hidden", s.source(bytes), sha(bytes)))
        assertEquals("saved under a name that shows", listOf("hidden"), drop.list()!!.toList())
    }
}
