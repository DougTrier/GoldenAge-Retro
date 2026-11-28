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

package com.goldenageretro.bbs.android.ui

import com.goldenageretro.bbs.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-869, INV-283: the BBS's name and welcome as typed on Manage, saved as soon as typing pauses. */
class BbsNameDraftTest {
    private val draft = BbsNameDraft("Night Owl", "Welcome in")

    /** A zero-width space: a format character the BBS removes from a name. */
    private val invisible = Char(0x200B)

    @Test
    fun aWriteIsDueOnlyWhenWhatIsTypedDiffersFromTheBbs() {
        assertNull(draft.status)
        assertFalse(draft.differsFrom("Night Owl", "Welcome in"))
        draft.editName("Night Owl BBS")
        assertTrue(draft.differsFrom("Night Owl", "Welcome in"))
        draft.editName("Night Owl")
        draft.editWelcome("Come in")
        assertTrue(draft.differsFrom("Night Owl", "Welcome in"))
    }

    @Test
    fun eachWriteSaysWhatItCameTo() {
        draft.saving()
        assertEquals(R.string.bbs_saving, draft.status)
        draft.wrote(NameWrite.SAVED)
        assertEquals(R.string.bbs_saved, draft.status)
        draft.wrote(NameWrite.NOT_SAVED)
        assertEquals(R.string.bbs_not_saved, draft.status)
        draft.wrote(NameWrite.FAILED)
        assertEquals(R.string.bbs_write_failed, draft.status)
    }

    @Test
    fun aFailedWriteIsSaidSavedOnceTheRetryHoldsThisDraftAsTheBbsAcceptsIt() {
        draft.editName("  Night Owl BBS$invisible  ")
        draft.wrote(NameWrite.FAILED)
        draft.observed(writeFailed = false, savedName = "Night Owl BBS", savedWelcome = "Welcome in")
        assertEquals(R.string.bbs_saved, draft.status)
    }

    @Test
    fun aFailedWriteStaysFailedWhileTheBbsStillMarksItOrHoldsAnotherDraft() {
        draft.editName("Night Owl BBS")
        draft.wrote(NameWrite.FAILED)
        draft.observed(writeFailed = true, savedName = "Night Owl BBS", savedWelcome = "Welcome in")
        assertEquals("still marked failed", R.string.bbs_write_failed, draft.status)
        draft.observed(writeFailed = false, savedName = "Night Owl", savedWelcome = "Welcome in")
        assertEquals("an older name is not this draft", R.string.bbs_write_failed, draft.status)
        draft.observed(writeFailed = false, savedName = "Night Owl BBS", savedWelcome = "Hello")
        assertEquals("another welcome is not this draft", R.string.bbs_write_failed, draft.status)
    }

    @Test
    fun anyOtherLineIsLeftAsItIs() {
        draft.saving()
        draft.observed(writeFailed = false, savedName = "Night Owl", savedWelcome = "Welcome in")
        assertEquals(R.string.bbs_saving, draft.status)
        draft.wrote(NameWrite.NOT_SAVED)
        draft.observed(writeFailed = false, savedName = "Night Owl", savedWelcome = "Welcome in")
        assertEquals(R.string.bbs_not_saved, draft.status)
    }
}
