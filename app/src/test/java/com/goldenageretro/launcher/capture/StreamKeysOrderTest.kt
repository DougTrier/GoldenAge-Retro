/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import com.goldenageretro.launcher.storage.StoredList
import com.goldenageretro.launcher.storage.StoredListFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-855: a stream destination and its key never drift apart after a failure. The list is a real file in a temporary
 * folder; the vault stands in as a set of destination IDs that can be told to refuse, as the Android vault can, and the
 * record of keys to forget (PendingKeyRemovals) as another set.
 */
class StreamKeysOrderTest {
    private val folder: File = Files.createTempDirectory("stream-keys").toFile()
    private val file = File(folder, "destinations.txt")
    private val vault = mutableSetOf<String>()
    private val recorded = mutableSetOf<String>()
    private var listFails = false
    private var readBackFails = false
    private var listUnreadableAfter = false
    private var recordFails = false
    private var vaultRefusesSave = false
    private var vaultRefusesForget = false

    // A write whose read-back fails is on storage but reported not saved, as BoundedRead.replaceChecked reports it.
    private var written = false

    private val list = StoredListFile(Any(),
        load = {
            if (listUnreadableAfter && written) throw IOException("read denied")
            if (file.exists()) file.readBytes() else null
        },
        store = { bytes -> if (listFails) false else { file.writeBytes(bytes); written = true; !readBackFails } },
        decode = { bytes ->
            String(bytes, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
                .map { if (it == "BAD") throw IOException("malformed row") else it }
        },
        encode = { rows -> rows.joinToString("") { "$it\n" }.toByteArray(Charsets.UTF_8) })

    private fun add(id: String, max: Int = 8) = runBlocking {
        addKeyed(list.read(), max, { if (vaultRefusesSave) false else vault.add(id) || true },
            { list.edit { current -> if (current.size >= max) null else current + id } },
            { if (vaultRefusesForget) false else { vault.remove(id); true } },
            { if (recordFails) false else recorded.add(id) || true }, { recorded.remove(id) },
            {
                when (val now = list.read()) {
                    is StoredList.Read -> id in now.rows
                    StoredList.Missing -> false
                    is StoredList.Unreadable -> null
                }
            })
    }

    private fun remove(id: String) = runBlocking {
        removeKeyed(list.read(), { if (vaultRefusesForget) false else { vault.remove(id); true } },
            { list.edit { current -> current - id } })
    }

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun anAddedDestinationHasItsKeyAndItsEntry() {
        assertEquals(StreamEdit.SAVED, add("twitch"))
        assertEquals(setOf("twitch"), vault)
        assertEquals(listOf("twitch"), list.read().rows)
        assertTrue("a kept destination's key is no longer recorded to forget", recorded.isEmpty())
    }

    @Test fun whenTheListCannotTakeItTheKeyIsTakenBackOut() {
        listFails = true
        assertEquals(StreamEdit.NOT_SAVED, add("twitch"))
        assertTrue("no key is left without a destination", vault.isEmpty())
        assertEquals(StoredList.Missing, list.read())
        assertTrue(recorded.isEmpty())
    }

    /**
     * 14-02, 15-02 and 16-01: a key that cannot be taken back out after the list refused its destination is said,
     * never hidden, and stays recorded to be forgotten before the next change; nothing at all is kept for a key that
     * could not be recorded first.
     */
    @Test fun aKeyThatCannotBeTakenBackOutIsSaid() {
        listFails = true
        vaultRefusesForget = true
        recordFails = true
        assertEquals(StreamEdit.PENDING_UNREADABLE, add("twitch"))
        assertTrue("nothing is kept for a key that could not be recorded", vault.isEmpty())
        recordFails = false
        assertEquals(StreamEdit.KEY_LEFT, add("twitch"))
        assertEquals(setOf("twitch"), vault)
        assertEquals(setOf("twitch"), recorded)
        assertEquals(StoredList.Missing, list.read())
    }

    /** 16-01: the record is there before the key is kept, so a process stopped after the vault leaves it. */
    @Test fun theKeyIsRecordedBeforeTheVaultIsAsked() = runBlocking {
        var recordedFirst = false
        addKeyed(list.read(), 8, { recordedFirst = "twitch" in recorded; vault.add("twitch") },
            { list.edit { it + "twitch" } }, { vault.remove("twitch"); true },
            { recorded.add("twitch") }, { recorded.remove("twitch") }, { "twitch" in list.read().rows })
        assertTrue(recordedFirst)
    }

    /** 16-05: the list is on storage and only its read-back failed; the key stays with its destination. */
    @Test fun aDestinationOnStorageAfterAFailedReadBackKeepsItsKey() {
        readBackFails = true
        assertEquals(StreamEdit.SAVED, add("twitch"))
        assertEquals(setOf("twitch"), vault)
        assertEquals(listOf("twitch"), list.read().rows)
        assertTrue(recorded.isEmpty())
    }

    /** 16-05: while the list cannot be read, the key and its record both stay, and that is said. */
    @Test fun aListThatCannotBeReadBackKeepsTheKeyAndItsRecord() {
        readBackFails = true
        listUnreadableAfter = true
        assertEquals(StreamEdit.UNCONFIRMED, add("twitch"))
        assertEquals(setOf("twitch"), vault)
        assertEquals(setOf("twitch"), recorded)
    }

    /** 17-07: a removal written but not read back is said as unconfirmed, never as not done. */
    @Test fun aRemovalThatCannotBeReadBackIsSaidAsUnconfirmed() {
        assertEquals(StreamEdit.SAVED, add("twitch"))
        readBackFails = true
        listUnreadableAfter = true
        written = false
        assertEquals(StreamEdit.UNCONFIRMED, remove("twitch"))
        assertTrue("its key is gone", vault.isEmpty())
        listUnreadableAfter = false
        assertTrue("the removal did land", list.read().rows.isEmpty())
    }

    @Test fun anUnreadableOrFullListNeverReachesTheVault() {
        file.writeText("youtube\nBAD\n")
        assertEquals(StreamEdit.UNREADABLE, add("twitch"))
        file.writeText("youtube\n")
        assertEquals(StreamEdit.FULL, add("twitch", max = 1))
        assertTrue(vault.isEmpty())
        assertTrue(recorded.isEmpty())
        assertEquals("youtube\n", file.readText())
    }

    @Test fun aKeyThatCannotBeForgottenKeepsItsDestination() {
        assertEquals(StreamEdit.SAVED, add("twitch"))
        vaultRefusesForget = true
        assertEquals(StreamEdit.KEY_NOT_FORGOTTEN, remove("twitch"))
        assertEquals(listOf("twitch"), list.read().rows)
        assertEquals(setOf("twitch"), vault)
    }

    @Test fun anEntryThatCannotBeRemovedIsShownWithoutAKeyAndRemoveAgainFinishesIt() {
        assertEquals(StreamEdit.SAVED, add("twitch"))
        listFails = true
        assertEquals(StreamEdit.NOT_SAVED, remove("twitch"))
        assertEquals(listOf("twitch"), list.read().rows)
        assertTrue(vault.isEmpty())
        listFails = false
        assertEquals(StreamEdit.SAVED, remove("twitch"))
        assertTrue(list.read().rows.isEmpty())
    }
}
