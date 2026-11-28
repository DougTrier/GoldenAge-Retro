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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * INV-290 (the pre-release sweep before Codex release re-audit 13, and its finding 13-02): what a Forget says holds
 * when the book is opened again from the disk. A saved Forget is kept. A save that fails before its copy is renamed
 * into place says the number is still remembered, and it is, pin and all, after reopening. A save that fails after the
 * rename, or where the saved book cannot be read, says the forgetting could not be confirmed and promises no pin.
 */
class PhoneBookForgetTest {
    @get:Rule val temp = TemporaryFolder()

    private val number = "555-010-0001"
    private val key = ByteArray(32) { 7 }

    /** Whether the book's data flush or folder flush fails. */
    private class Faults {
        var data = false
        var folder = false
    }

    private fun store(dir: File, faults: Faults = Faults()) = BbsStateStore(dir,
        syncFolder = { if (faults.folder) throw IOException("folder flush failed") },
        syncData = { stream -> if (faults.data) throw IOException("data flush failed"); stream.fd.sync() })

    private fun reopened(dir: File) = PhoneBook.open(store(dir), System::currentTimeMillis)

    @Test fun aSavedForgetIsKept() {
        val dir = temp.newFolder("book")
        val book = PhoneBook.open(store(dir), System::currentTimeMillis)
        assertTrue(book.answered(number, key, "Board"))
        assertEquals(PhoneBook.Forgetting.FORGOTTEN, book.forget(number))
        assertNull(reopened(dir).pinned(number))
        assertEquals("a number never remembered is already forgotten", PhoneBook.Forgetting.FORGOTTEN,
            book.forget("555-010-0003"))
    }

    @Test fun aForgetThatFailsBeforeTheRenameIsStillRememberedAfterReopening() {
        val dir = temp.newFolder("book")
        val faults = Faults()
        val book = PhoneBook.open(store(dir, faults), System::currentTimeMillis)
        assertTrue(book.answered(number, key, "Board"))
        faults.data = true
        assertEquals(PhoneBook.Forgetting.KEPT, book.forget(number))
        assertNotNull("this book keeps the pin", book.pinned(number))
        assertTrue("the promise holds from the disk", reopened(dir).pinned(number)!!.contentEquals(key))
    }

    @Test fun aForgetThatFailsAfterTheRenameIsNotPromisedEitherWay() {
        val dir = temp.newFolder("book")
        val faults = Faults()
        val book = PhoneBook.open(store(dir, faults), System::currentTimeMillis)
        assertTrue(book.answered(number, key, "Board"))
        faults.folder = true
        assertEquals(PhoneBook.Forgetting.UNCONFIRMED, book.forget(number))
        // The forgetting reached the slot: this book shows it as the disk now holds it.
        assertNull(book.pinned(number))
        assertNull(reopened(dir).pinned(number))
        // A later save that succeeds is read back whole.
        faults.folder = false
        assertTrue(book.answered("555-010-0002", ByteArray(32) { 9 }, "Other"))
        val again = reopened(dir)
        assertNull(again.pinned(number))
        assertNotNull(again.pinned("555-010-0002"))
    }

    @Test fun aCopyLeftByAnUnconfirmedSaveIsNoGroundForStillRemembered() {
        val dir = temp.newFolder("book")
        val faults = Faults()
        val book = PhoneBook.open(store(dir, faults), System::currentTimeMillis)
        assertTrue(book.answered(number, key, "Board"))
        // A call's answer whose save reaches its slot but not a flushed folder.
        faults.folder = true
        try { book.answered("555-010-0002", ByteArray(32) { 9 }, "Other") } catch (_: IOException) { }
        faults.folder = false
        faults.data = true
        assertEquals(PhoneBook.Forgetting.UNCONFIRMED, book.forget(number))
        assertNotNull("this book keeps the pin while the disk cannot say", book.pinned(number))
    }

    @Test fun aForgetWhoseSavedBookCannotBeReadKeepsThePinHereAndIsNotPromised() {
        val dir = temp.newFolder("book")
        val book = PhoneBook.open(store(dir), System::currentTimeMillis)
        assertTrue(book.answered(number, key, "Board"))
        // The book's folder is gone and a file stands in its place: no save can be written and nothing can be read.
        assertTrue(dir.deleteRecursively())
        assertTrue(dir.createNewFile())
        assertEquals(PhoneBook.Forgetting.UNCONFIRMED, book.forget(number))
        assertNotNull("this book keeps the pin while the disk cannot say", book.pinned(number))
        assertTrue(book.all().any { it.number == number })
    }
}
