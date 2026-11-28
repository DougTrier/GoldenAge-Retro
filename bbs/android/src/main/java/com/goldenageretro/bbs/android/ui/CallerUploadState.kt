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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job

/** A file picked to send: the call it was chosen on and the area it goes to, bound before Android opens the picker. */
internal data class PickedFile<O : Any>(val owner: O, val area: String)

/**
 * The caller's files on one call (baseline 90, INV-311, INV-312): the area open, the file being picked to send, whether
 * a picked file is being prepared, and the refusal to show. Every action is checked against the call still live, [O]
 * being the screen's call (`BbsDialer`): one made on a call that has since ended or changed is refused as
 * [CALL_CHANGED], never sent on another. Only one picked file is prepared at a time. Memory only, kept per call.
 */
internal class CallerUploadState<O : Any>(private val owner: O) {
    /** The area whose files are shown, or null for the list of areas. */
    var area by mutableStateOf<String?>(null)
        private set

    /** The file being picked, bound to its call and area before the picker opened, or null. */
    var choosing by mutableStateOf<PickedFile<O>?>(null)
        private set

    /** A picked file is being prepared to send. */
    var preparing by mutableStateOf(false)
        private set

    /** Why the last action on this call was refused, as the BBS's reason, or null. */
    var refusal by mutableStateOf<String?>(null)
        private set

    private var preparation: Job? = null

    /** True while Send file may open the picker: nothing is being picked or prepared. */
    val canSend: Boolean get() = !preparing && choosing == null

    /** True when [live] is still this call; otherwise the action is refused as [CALL_CHANGED]. */
    fun admits(live: O?): Boolean {
        if (live === owner) return true
        refusal = CALL_CHANGED
        return false
    }

    /** Opens [id]'s files when [live] is still this call; true when the screen should list them. */
    fun openArea(id: String, live: O?): Boolean {
        if (!admits(live)) return false
        area = id
        return true
    }

    /** Back to the list of areas. */
    fun closeArea() {
        area = null
    }

    /** Send file in [areaId]: bound to this call before the picker opens; true when the picker should open. */
    fun choose(areaId: String, live: O?): Boolean {
        if (!admits(live)) return false
        refusal = null
        choosing = PickedFile(owner, areaId)
        return true
    }

    /** The picker closed with nothing picked. */
    fun pickerClosed() {
        choosing = null
    }

    /**
     * The picker returned a file while [live] is the call: what it was picked for, now being prepared, or null when it
     * is refused (the call changed, or another file is still being prepared).
     */
    fun picked(live: O?): PickedFile<O>? {
        val chosen = choosing
        choosing = null
        if (chosen == null || chosen.owner !== owner || live !== chosen.owner) {
            refusal = CALL_CHANGED
            return null
        }
        if (preparing) {
            refusal = PREPARATION_BUSY
            return null
        }
        preparing = true
        refusal = null
        return chosen
    }

    /** The preparation of a picked file runs as [job], cancelled if the screen goes. */
    fun preparingIn(job: Job) {
        preparation = job
    }

    /**
     * [sending]'s preparation ended, [refused] by the BBS or not (a submission is only dispatched, never a sent claim);
     * the call changed meanwhile if [live] is no longer its call.
     */
    fun prepared(sending: PickedFile<O>, live: O?, refused: String?) {
        refusal = if (live !== sending.owner) CALL_CHANGED else refused
    }

    /** The preparation is over, whatever came of it. */
    fun preparationEnded() {
        preparing = false
        preparation = null
    }

    /** The screen goes: a preparation still running stops. */
    fun dispose() {
        preparation?.cancel()
    }

    companion object {
        /** The call the action was made on has ended or changed. */
        const val CALL_CHANGED = "call-changed"

        /** Another picked file is still being prepared. */
        const val PREPARATION_BUSY = "preparation-busy"
    }
}
