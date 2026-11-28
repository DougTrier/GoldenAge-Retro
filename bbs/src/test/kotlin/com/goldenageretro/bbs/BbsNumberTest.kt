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

import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The BBS number (contract §2): derived from the identity, never registered. */
class BbsNumberTest {
    @Test fun theBbsNumberHasTenDigits() {
        val number = BbsNumber.of(PeerIdentity.fingerprintOf(SoftwareIdentity().publicKey))
        assertTrue(number, Regex("\\d{3}-\\d{3}-\\d{4}").matches(number))
    }

    @Test fun theSameIdentityAlwaysHasTheSameNumber() {
        val id = SoftwareIdentity()
        assertEquals(BbsNumber.of(PeerIdentity.fingerprintOf(id.publicKey)), BbsNumber.of(PeerIdentity.fingerprintOf(id.publicKey)))
    }
}
