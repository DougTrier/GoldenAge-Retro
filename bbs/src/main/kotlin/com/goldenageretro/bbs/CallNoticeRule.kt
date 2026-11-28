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

/**
 * What a call notice may do, and when the BBS turns itself on (IMPLEMENTATION-BASELINE-653; INV-45, INV-286 and INV-296 as
 * amended October 14, 2026). Doug: "the reciever should not need to open BBS in advanced. They should get a notification
 * that they can accept or decline", "Not something that needs to nag, just notify".
 */
object CallNoticeRule {
    /**
     * How long a call notice is kept: as long as the caller can still be waiting at the desk, never longer. Android shows it
     * as a pop-up for a few seconds and then keeps it quietly in the notification shade; it is withdrawn at once when the
     * caller stops waiting ([withdrawn]). Found October 14, 2026 on the Thor (baseline 655): removed after six seconds,
     * a notice missed in that glance left no trace (Doug: "if the android setting page is open you do not see a
     * notification on the thor").
     */
    val KEPT_MS: Long = BbsDesk.Limits().liveWaitMs

    /** The call notices to withdraw: callers who were waiting at the last look and are not now (let in, declined, gone). */
    fun withdrawn(before: Set<String>, now: Set<String>): Set<String> = before - now

    /**
     * Whether a notice's answer is carried out: Decline always, letting in only on an unlocked device, so a locked
     * handheld's notice never lets anyone in (Android 11 has no per-action unlock; INV-286). Whether the caller is still
     * waiting is decided by the desk itself ([BbsDesk.answerWaiting]).
     */
    fun carriedOut(letIn: Boolean, deviceLocked: Boolean): Boolean = !letIn || !deviceLocked

    /**
     * Whether Goldenage turns the BBS on as it starts: only when the person chose Keep my BBS on, once a run, and never
     * when it is already on. Turned off during the run, it stays off until the next start (INV-45 as amended).
     */
    fun turnOnAtStart(keptOn: Boolean, alreadyOn: Boolean, triedThisRun: Boolean): Boolean = keptOn && !alreadyOn && !triedThisRun
}
