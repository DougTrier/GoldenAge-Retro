/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-854: a small list kept whole in one file is never written over while it cannot be read, and every edit is a
 * serialized read-modify-write of what is on storage. Real files in a temporary folder; one row per line, and a line
 * reading "BAD" is malformed, as a corrupted row would be.
 */
class StoredListFileTest {
    private val folder: File = Files.createTempDirectory("stored-list").toFile()
    private val file = File(folder, "list.txt")
    private val lock = Any()
    private var failLoad = false
    private var failStore = false
    // The write lands, but its own read-back reports failure, as a denied verification read does.
    private var publishedButUnconfirmed = false
    private var failReadsAfterWrite = false
    private var written = false

    private fun list() = StoredListFile(lock,
        load = {
            if (failLoad || (failReadsAfterWrite && written)) throw IOException("storage unavailable")
            if (file.exists()) file.readBytes() else null
        },
        store = { bytes ->
            if (failStore) false else { file.writeBytes(bytes); written = true; !publishedButUnconfirmed }
        },
        decode = { bytes ->
            String(bytes, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
                .map { if (it == "BAD") throw IOException("malformed row") else it }
        },
        encode = { rows -> rows.joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8) })

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun aMissingFileIsAnEmptyListAndTheFirstEditCreatesIt() {
        assertEquals(StoredList.Missing, list().read())
        assertEquals(ListEdit.SAVED, list().edit { it + "moonlight" })
        assertEquals(listOf("moonlight"), list().read().rows)
    }

    @Test fun aListWithOneMalformedRowIsUnreadableAndAnEditLeavesItExactlyAsItWas() {
        file.writeText("moonlight\nBAD\nsteam\n")
        val before = file.readBytes()
        assertTrue(list().read() is StoredList.Unreadable)
        assertEquals("an add never writes over it", ListEdit.UNREADABLE, list().edit { it + "gamenative" })
        assertEquals("a remove never writes over it", ListEdit.UNREADABLE, list().edit { rows -> rows - "steam" })
        assertArrayEquals(before, file.readBytes())
    }

    @Test fun aFileThatCannotBeReadIsUnreadableNotEmpty() {
        file.writeText("moonlight\nsteam\n")
        failLoad = true
        assertTrue(list().read() is StoredList.Unreadable)
        assertEquals(ListEdit.UNREADABLE, list().edit { it + "gamenative" })
        failLoad = false
        assertEquals(listOf("moonlight", "steam"), list().read().rows)
    }

    @Test fun aDeclinedChangeWritesNothing() {
        file.writeText("moonlight\n")
        assertEquals(ListEdit.REFUSED, list().edit { null })
        assertEquals("moonlight\n", file.readText())
    }

    @Test fun aFailedWriteKeepsWhatTheFileHad() {
        file.writeText("moonlight\n")
        failStore = true
        assertEquals(ListEdit.NOT_SAVED, list().edit { it + "steam" })
        assertEquals(listOf("moonlight"), list().read().rows)
    }

    /**
     * Codex release re-audit 17, findings 17-06 and 17-07: a write that landed but whose own read-back failed is
     * decided by the list as it reads now: saved when it reads as written, unconfirmed while it cannot be read, never
     * "not saved" over a change that may be on storage.
     */
    @Test fun aWriteWhoseReadBackFailedIsDecidedByTheListAsItReadsNow() {
        file.writeText("moonlight\n")
        publishedButUnconfirmed = true
        assertEquals(ListEdit.SAVED, list().edit { it + "steam" })
        assertEquals(listOf("moonlight", "steam"), list().read().rows)
        failReadsAfterWrite = true
        written = false
        assertEquals(ListEdit.UNCONFIRMED, list().edit { it - "steam" })
        failReadsAfterWrite = false
        assertEquals("it did land", listOf("moonlight"), list().read().rows)
    }

    @Test fun concurrentEditsAreSerializedSoNoneIsLost() {
        val start = CountDownLatch(1)
        val writers = (0 until 4).map { w ->
            thread {
                start.await()
                repeat(100) { i -> assertEquals(ListEdit.SAVED, list().edit { it + "w$w-$i" }) }
            }
        }
        start.countDown()
        writers.forEach { it.join() }
        assertEquals(400, list().read().rows.toSet().size)
    }

    @Test fun aBoundedReadCountsTheBytesThatArriveNotASizeClaimedInAdvance() {
        assertEquals(16, BoundedRead.within(ByteArrayInputStream(ByteArray(16)), 16).size)
        val over = runCatching { BoundedRead.within(ByteArrayInputStream(ByteArray(17)), 16) }.exceptionOrNull()
        assertTrue("one byte over the bound is refused", over is IOException)
    }
}
