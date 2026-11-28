/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Derived session ciphertext bounds must agree with actual encryption and replay admission (baseline703). */
class SessionPacketBoundsTest {
    private fun sessions(): Pair<Session, Session> {
        val caller = PeerHandshake.Initiator(SoftwareIdentity(), VersionRange(1, 1))
        val host = PeerHandshake.Responder(SoftwareIdentity(), VersionRange(1, 1))
        val welcome = checkNotNull(host.receive(caller.start()))
        val verifiedCaller = caller.receive(welcome) as HandshakeOutcome.Verified
        val verifiedHost = host.finish(checkNotNull(verifiedCaller.finalMessage)) as HandshakeOutcome.Verified
        return verifiedCaller.session to verifiedHost.session
    }

    @Test fun derivedBoundsMatchActualEmptyAndMaximumCiphertext() {
        val (caller, host) = sessions()
        try {
            val empty = caller.seal(byteArrayOf())
            assertEquals(Session.MIN_PACKET, empty.size)
            assertArrayEquals(byteArrayOf(), host.open(empty))
            val payload = ByteArray(Session.MAX_PLAINTEXT) { (it % 127).toByte() }
            val maximum = caller.seal(payload)
            assertEquals(Session.MAX_PACKET, maximum.size)
            assertArrayEquals(payload, host.open(maximum))
        } finally { caller.close(); host.close() }
    }

    @Test fun outsideBoundsCannotConsumeTheNextGenuinePacket() {
        val (caller, host) = sessions()
        try {
            val payload = ByteArray(Session.MAX_PLAINTEXT) { 3 }
            val genuine = caller.seal(payload)
            assertNull(host.open(genuine.copyOf(Session.MIN_PACKET - 1)))
            assertNull(host.open(genuine.copyOf(Session.MAX_PACKET + 1)))
            assertEquals(2L, host.rejected)
            assertArrayEquals("size refusals did not poison replay", payload, host.open(genuine))
        } finally { caller.close(); host.close() }
    }
}
