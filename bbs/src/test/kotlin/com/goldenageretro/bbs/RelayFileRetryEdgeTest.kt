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

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** INV-238 forced edges: timestamps near Long.MAX_VALUE, with real enqueue attempts counted. */
class RelayFileRetryEdgeTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun decoded(bytes: ByteArray) = SessionProtocol.decode(bytes, SessionProtocol.FILE_TYPES) as SessionProtocol.Decoded.Message
    private inner class Fixture(start: Long = Long.MAX_VALUE - 1_000) {
        var now = start
        val bytes = byteArrayOf(7)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
        val files = FileAreas()
        val area = files.createArea("Test", false)
        val source = object : FileAreas.Source {
            override val size = 1L
            override fun read(offset: Long, into: ByteArray, length: Int): Int { into[0] = 7; return 1 }
        }
        val entry = files.publish(area.id, "a.bin", source, sha)
        val folder = tmp.newFolder()
        val inbox = FileInbox(DirectoryFolder(folder), clock = { now }, relayPermit = { "fixed-generation" })
        val host = RelayFileSession(files, "friend", { null }, { now }, { now }, { 65_536L }).apply { waiting() }
        val guest = RelayFileSession(null, "", { inbox }, { now }, { now }, { 65_536L }).apply { waiting() }
        fun controls(session: RelayFileSession): List<ByteArray> = ArrayList<ByteArray>().also { out -> session.pumpControl { out += it; true } }
        fun start() {
            assertTrue(guest.queueDownload(entry.id, 0))
            controls(guest).forEach { host.receive(decoded(it)) }
            controls(host).forEach { guest.receive(decoded(it)) }
        }
        fun publish() {
            val out = ArrayList<ByteArray>(); host.pumpBulk { out += it; true }; out.forEach(guest::receiveBulk)
            assertEquals(RelayFileDisposition.Result.SAVED_LOCAL, guest.dispositions["download"]!!.result)
        }
        fun saved(): ByteArray = controls(guest).single().also { assertEquals(SessionProtocol.FILE_SAVED, decoded(it).type) }
    }

    @Test fun nearMaximumRequestBackpressureCountsOneActualAttemptWithoutEarlyRetries() {
        val f = Fixture(); assertTrue(f.guest.queueDownload(f.entry.id, 0)); var attempts = 0
        f.guest.pumpControl { attempts++; false }; repeat(20) { f.guest.pumpControl { attempts++; false } }
        assertEquals(1, attempts)
        f.now = Long.MAX_VALUE; repeat(20) { f.guest.pumpControl { attempts++; false } }
        assertEquals(1, attempts); assertTrue(f.guest.pending)
    }
    @Test fun nearMaximumAuxiliaryBackpressureCountsOneActualAttemptWithoutEarlyRetries() {
        val f = Fixture(); assertTrue(f.guest.queueAreaRequest()); var attempts = 0
        f.guest.pumpControl { attempts++; false }; repeat(20) { f.guest.pumpControl { attempts++; false } }
        assertEquals(1, attempts)
        f.now = Long.MAX_VALUE; f.guest.pumpControl { attempts++; false }
        assertEquals(1, attempts); assertTrue(f.guest.pending)
    }
    @Test fun nearMaximumSavedControlIsImmediateButFalseEnqueueDoesNotRetryEarly() {
        val f = Fixture(); f.start(); f.publish(); var attempts = 0
        f.guest.pumpControl { assertEquals(SessionProtocol.FILE_SAVED, decoded(it).type); attempts++; false }
        assertEquals("new saved control is eligible immediately despite prior request attempt", 1, attempts)
        repeat(20) { f.guest.pumpControl { attempts++; false } }; assertEquals(1, attempts)
        f.now = Long.MAX_VALUE; f.guest.pumpControl { attempts++; false }; assertEquals(1, attempts)
        assertEquals(RelayFileDisposition.Result.SAVED_LOCAL, f.guest.dispositions["download"]!!.result)
    }
    @Test fun firstAckIsImmediateAndDuplicateSavedCannotResetNearMaximumSpacing() {
        val f = Fixture(); f.start(); f.publish(); val saved = f.saved(); f.host.receive(decoded(saved)); var attempts = 0
        f.host.pumpControl { assertEquals(SessionProtocol.FILE_SAVED_ACK, decoded(it).type); attempts++; false }
        assertEquals("new ACK is eligible immediately despite prior start attempt", 1, attempts)
        repeat(20) { f.host.receive(decoded(saved)); f.host.pumpControl { attempts++; false } }
        assertEquals(1, attempts)
        f.now = Long.MAX_VALUE; f.host.receive(decoded(saved)); f.host.pumpControl { attempts++; false }
        assertEquals(1, attempts); assertTrue(f.host.pending)
    }
    @Test fun acceptedAckDuplicateAndFalseRetryKeepSpacingAndAcceptedCreditRules() {
        val f = Fixture(Long.MAX_VALUE - 10_000); val origin = f.now
        f.start(); f.publish(); val saved = f.saved(); f.host.receive(decoded(saved))
        val ack = f.controls(f.host).single(); assertEquals(SessionProtocol.FILE_SAVED_ACK, decoded(ack).type)
        assertFalse(f.host.pending)
        var tries = 0
        f.host.receive(decoded(saved)); f.host.pumpControl { tries++; true }; assertEquals(0, tries)
        f.now = origin + 1_999; f.host.receive(decoded(saved)); f.host.pumpControl { tries++; true }; assertEquals(0, tries)
        f.now = origin + 2_000; f.host.pumpControl { tries++; false }; assertEquals(1, tries)
        repeat(10) { f.host.receive(decoded(saved)); f.host.pumpControl { tries++; true } }; assertEquals(1, tries)
        f.now = origin + 3_999; f.host.pumpControl { tries++; true }; assertEquals(1, tries)
        f.now = origin + 4_000; assertArrayEquals(ack, f.controls(f.host).single())
        assertFalse(f.host.pending)
        f.guest.receive(decoded(ack)); assertFalse(f.guest.pending)
    }
    @Test fun newControlKindsResetEligibilityWithoutResettingOriginalDeadline() {
        val f = Fixture(100_000); f.start(); f.publish()
        val saved = f.saved(); f.host.receive(decoded(saved))
        val ack = f.controls(f.host).single()
        assertEquals(SessionProtocol.FILE_SAVED_ACK, decoded(ack).type)
        f.guest.receive(decoded(ack)); assertFalse(f.host.pending); assertFalse(f.guest.pending)
        assertTrue(f.guest.queueDownload(f.entry.id, 0)); val next = f.controls(f.guest).single()
        assertEquals(SessionProtocol.DOWNLOAD, decoded(next).type)
        assertNotEquals(decoded(next).fields["request"], decoded(saved).fields["request"])
        f.now = 400_000; f.guest.maintain()
        assertEquals(RelayFileDisposition.Result.FAILED, f.guest.dispositions["download"]!!.result)
        assertFalse(f.guest.pending)
    }
}
