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

import com.goldenageretro.peer.noise.SymmetricState
import java.math.BigInteger

/** The BBS number: SHA-256("goldenage-bbs-number-v1" ‖ fingerprint) as a number, modulo 10¹⁰, shown XXX-XXX-XXXX. */
object BbsNumber {
    private val TEN_DIGITS = BigInteger.TEN.pow(10)

    fun of(fingerprint: ByteArray): String {
        val hash = SymmetricState.sha256("goldenage-bbs-number-v1".toByteArray(Charsets.US_ASCII) + fingerprint)
        val digits = BigInteger(1, hash).mod(TEN_DIGITS).toString().padStart(10, '0')
        return "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
    }
}
