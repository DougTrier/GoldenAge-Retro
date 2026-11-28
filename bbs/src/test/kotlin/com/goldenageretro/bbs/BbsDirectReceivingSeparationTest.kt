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

import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.meet.RelayFileCapability
import java.net.URI
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BbsDirectReceivingSeparationTest {
    @get:Rule val temp = TemporaryFolder()
    private fun call(selected: FileInbox?, direct: FileInbox?, configured: Boolean = true): BbsDialer {
        val book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
        return BbsDialer(SoftwareIdentity(), emptyList(), "separation718", book,
            { System.nanoTime() / 1_000_000 }, { emptyList() }, downloads = selected,
            selectedEndpoint = if (configured) checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(
                URI("ws://127.0.0.1:9187/"), allowLoopbackTest = true)) else null,
            directDownloads = direct)
    }
    private fun selected(): FileInbox = checkNotNull(FileInbox.forRelayTarget(
        DirectoryFolder(temp.newFolder()), "selected718"))
    private fun direct(): FileInbox = FileInbox(DirectoryFolder(temp.newFolder()))
    private fun guest(call: BbsDialer) = selectedField(call, "guest") as BbsGuest

    @Test(timeout = 5000) fun selectedDirectUsesSeparateInbox() {
        val selected = selected(); val direct = direct()
        call(selected, direct).use { call ->
            assertSame("DIRECT must use its own original authority", direct, guest(call).downloads)
            assertSame(selected, selectedField(call, "receivingInbox"))
            assertEquals(BbsReceivingTargetState.ATTACHED, call.receivingTargetState)
            assertFalse(call.receivingRetirement.workerStarted)
        }
    }

    @Test(timeout = 5000) fun defaultStillUsesOriginalInbox() {
        val original = direct()
        val book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
        BbsDialer(SoftwareIdentity(), emptyList(), "default718", book,
            { System.nanoTime() / 1_000_000 }, { emptyList() }, downloads = original).use { call ->
            assertSame(original, guest(call).downloads)
            assertEquals(BbsReceivingTargetState.UNAVAILABLE, call.receivingTargetState)
        }
    }

    @Test(timeout = 5000) fun directReplacementCannotRetargetSelectedOwner() {
        val selected = selected()
        call(selected, direct()).use { call ->
            val replacement = direct()
            guest(call).downloads = replacement
            assertSame(replacement, guest(call).downloads)
            assertSame("legacy field updates cannot replace the attached selected target", selected,
                selectedField(call, "receivingInbox"))
            assertNotNull(selected.relayTargetIdentity())
            selected.revokeRelayTarget()
            assertSame("relay revocation cannot remove the DIRECT destination", replacement, guest(call).downloads)
            assertEquals(BbsReceivingTargetState.REVOKED, call.receivingTargetState)
        }
    }
}
