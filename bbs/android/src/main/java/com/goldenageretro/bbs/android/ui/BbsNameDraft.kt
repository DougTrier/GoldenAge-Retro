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

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.bbs.CallFrame
import com.goldenageretro.bbs.SessionProtocol
import com.goldenageretro.bbs.android.R

/** What one write of the BBS's name and welcome came to. */
internal enum class NameWrite { SAVED, NOT_SAVED, FAILED }

/**
 * The BBS's name and welcome as the SYSOP types them on Manage, saved as soon as typing pauses (INV-283, automatic
 * persistence), and the line that says what happened: saving, saved, not saved, or the write failed. A failed write
 * is said saved later only when the BBS's own retry has stored exactly what was typed, as the BBS accepts it; never an
 * older or unrelated draft. Memory only; the screen times and makes the write.
 */
internal class BbsNameDraft(name: String, welcome: String) {
    /** The name as typed. */
    var name by mutableStateOf(name)
        private set

    /** The welcome as typed. */
    var welcome by mutableStateOf(welcome)
        private set

    /** What the last write came to, as its words, or null before any. */
    @get:StringRes
    var status by mutableStateOf<Int?>(null)
        private set

    /** The SYSOP typed [typed] as the name. */
    fun editName(typed: String) {
        name = typed
    }

    /** The SYSOP typed [typed] as the welcome. */
    fun editWelcome(typed: String) {
        welcome = typed
    }

    /** True when what is typed is not what the BBS holds: a write is due. */
    fun differsFrom(savedName: String, savedWelcome: String): Boolean = name != savedName || welcome != savedWelcome

    /** A write is waiting for typing to pause. */
    fun saving() {
        status = R.string.bbs_saving
    }

    /** The write came to [result]. */
    fun wrote(result: NameWrite) {
        status = when (result) {
            NameWrite.SAVED -> R.string.bbs_saved
            NameWrite.NOT_SAVED -> R.string.bbs_not_saved
            NameWrite.FAILED -> R.string.bbs_write_failed
        }
    }

    /**
     * The BBS's state changed: after a failed write, it is said saved once the BBS's own retry has cleared its failed
     * mark ([writeFailed] false) holding exactly this draft as it accepts it. Any other line stays as it is.
     */
    fun observed(writeFailed: Boolean, savedName: String, savedWelcome: String) {
        if (status != R.string.bbs_write_failed || writeFailed) return
        val acceptedName = CallFrame.stripUnsafe(name).trim()
        val acceptedWelcome = SessionProtocol.cleanText(welcome)
        if (acceptedName == savedName && acceptedWelcome == savedWelcome) status = R.string.bbs_saved
    }
}
