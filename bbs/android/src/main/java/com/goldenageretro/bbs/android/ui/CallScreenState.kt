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

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Which of a connected call's screens is open. */
internal enum class CallTab { CHAT, BOARDS, FILES }

/**
 * The caller's Connect screen (baselines 85-90): the number being typed and whether Dial found it incomplete (INV-638),
 * the hotline in place of a call (IMP-25.09), whether the last dial was refused for want of an identity, the unsent
 * chat line, and which of the call's screens is open. The number, the line, the tab and the hotline are the screen's
 * saved state ([typed], [line], [tab], [hotline]), so a font, language, display-size or dark-mode change keeps them
 * (INV-324, baseline 552); only typed text and these choices are saved, never the caller, keys or chat (INV-368).
 */
internal class CallScreenState(
    private val typed: MutableState<String>,
    private val line: MutableState<String>,
    private val tab: MutableState<CallTab>,
    private val hotline: MutableState<Boolean>,
) {
    /** The number as typed. */
    val number: String get() = typed.value

    /** The unsent chat line. */
    val chatLine: String get() = line.value

    /** The call's screen open now. */
    val shown: CallTab get() = tab.value

    /** The hotline is open in place of a call. */
    val onHotline: Boolean get() = hotline.value

    /** Dial was pressed on a number that is not ten digits; the note goes once the person types again. */
    var incomplete by mutableStateOf(false)
        private set

    /** The last dial was refused: this device has no BBS number to call from yet. */
    var noIdentity by mutableStateOf(false)
        private set

    /** The person typed [text] as the number. */
    fun editNumber(text: String) {
        typed.value = text
        incomplete = false
    }

    /** Dial pressed on the typed number: the number to dial, or null and the incomplete note when not ten digits. */
    fun dialTyped(): String? {
        val dialable = bbsNumber(typed.value)
        if (dialable == null) incomplete = true
        return dialable
    }

    /**
     * A dial of a number, typed or from the list: the hotline opens in its place when it [isHotline], and the screen
     * moves on, so the incomplete note goes; true when the call should be placed instead.
     */
    fun dial(isHotline: Boolean): Boolean {
        if (!isHotline) return true
        hotline.value = true
        incomplete = false
        return false
    }

    /**
     * The BBS took the dial ([accepted]), and the screen moves on to the call, so the incomplete note goes; or refused
     * it for want of an identity, and the screen stays as it was. True when the call goes ahead.
     */
    fun dialed(accepted: Boolean): Boolean {
        noIdentity = !accepted
        if (accepted) incomplete = false
        return accepted
    }

    /** The hotline call closed. */
    fun hotlineEnded() {
        hotline.value = false
    }

    /** Opens the call's [screen]. */
    fun show(screen: CallTab) {
        tab.value = screen
    }

    /** The person typed [text] as the chat line. */
    fun editLine(text: String) {
        line.value = text
    }

    /** The chat line, trimmed, to send, and the field cleared; null when nothing but spaces. */
    fun takeLine(): String? {
        val text = line.value.trim()
        if (text.isEmpty()) return null
        line.value = ""
        return text
    }
}
