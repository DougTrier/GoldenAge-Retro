/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Positive and adversarial negative regression tests for GA-IND-006: SmbClient interim reply loops
 * (STATUS_PENDING and unsolicited messageId == -1L break notices) must enforce count cap, deadline, and cancellation.
 */
class SmbInterimBoundsTest {

    private fun smb2Header(command: Int, status: Long, flags: Long, messageId: Long): SmbReader {
        val w = SmbWriter()
            .u8(0xFE).u8('S'.code).u8('M'.code).u8('B'.code)
            .u16(64)
            .u16(0)
            .u32(status)
            .u16(command)
            .u16(1)
            .u32(flags)
            .u32(0)
            .u64(messageId)
            .u32(0).u32(0).u64(1).zeros(16)
        return SmbReader(w.done())
    }

    private fun checkReply(r: SmbReader, command: Int) {
        if (r.size < 64 || r.u32(0) != 0x424D53FEL || r.u16(4) != 64) throw SmbMalformed("header")
        if (r.u16(12) != command) throw SmbMalformed("reply to another command")
        if (r.u32(16) and 0x00000001L == 0L) throw SmbMalformed("not a reply")
    }

    @Test fun boundedInterimRepliesAndBreakNoticesStillAllowFinalReply() {
        val cmd = 5
        val queue = ArrayDeque(listOf(
            smb2Header(cmd, 0x00000103L, 0x00000003L, 42L), // STATUS_PENDING | ASYNC | SERVER_TO_REDIR
            smb2Header(cmd, 0L, 0x00000001L, -1L),          // break notice
            smb2Header(cmd, 0L, 0x00000001L, 42L),          // final OK reply
        ))
        var now = 0L
        val finalReply = SmbClient.awaitFinalReply(
            expectedId = 42L,
            checkHeader = { checkReply(it, cmd) },
            isCancelled = { false },
            nowNanos = { now += 1_000_000L; now },
            readNext = { queue.removeFirst() },
        )
        assertEquals(0L, finalReply.u32(8))
        assertEquals(42L, finalReply.u64(24))
    }

    @Test fun unboundedStatusPendingFramesFailClosedAtCap() {
        val cmd = 5
        var reads = 0
        try {
            SmbClient.awaitFinalReply(
                expectedId = 42L,
                checkHeader = { checkReply(it, cmd) },
                isCancelled = { false },
                nowNanos = { 0L },
                readNext = {
                    reads++
                    smb2Header(cmd, 0x00000103L, 0x00000003L, 42L)
                },
                maxInterimReplies = 4,
            )
            throw AssertionError("unbounded STATUS_PENDING must fail closed")
        } catch (malformed: SmbMalformed) {
            assertEquals(5, reads)
            assertEquals("Malformed SMB reply: too many STATUS_PENDING SMB replies", malformed.message)
        }
    }

    @Test fun unboundedBreakNoticesFailClosedAtCap() {
        val cmd = 5
        var reads = 0
        try {
            SmbClient.awaitFinalReply(
                expectedId = 42L,
                checkHeader = { checkReply(it, cmd) },
                isCancelled = { false },
                nowNanos = { 0L },
                readNext = {
                    reads++
                    smb2Header(cmd, 0L, 0x00000001L, -1L)
                },
                maxInterimReplies = 3,
            )
            throw AssertionError("unbounded break notices must fail closed")
        } catch (malformed: SmbMalformed) {
            assertEquals(4, reads)
            assertEquals("Malformed SMB reply: too many unsolicited SMB break notices", malformed.message)
        }
    }

    @Test fun monotonicDeadlineStopsSlowInterimDrip() {
        val cmd = 5
        var now = 0L
        try {
            SmbClient.awaitFinalReply(
                expectedId = 42L,
                checkHeader = { checkReply(it, cmd) },
                isCancelled = { false },
                nowNanos = { val t = now; now += 10_000_000_000L; t },
                readNext = { smb2Header(cmd, 0x00000103L, 0x00000003L, 42L) },
                maxInterimReplies = 100,
                deadlineNanos = 15_000_000_000L,
            )
            throw AssertionError("deadline must abort slow interim drip")
        } catch (failure: SmbFailure) {
            assertEquals(SmbProblem.TimedOut, failure.problem)
        }
    }

    @Test fun cancellationStopsLoopImmediately() {
        var reads = 0
        try {
            SmbClient.awaitFinalReply(
                expectedId = 42L,
                checkHeader = { checkReply(it, 5) },
                isCancelled = { true },
                nowNanos = { 0L },
                readNext = { reads++; smb2Header(5, 0L, 1L, 42L) },
            )
            throw AssertionError("cancelled call must stop before reading")
        } catch (failure: SmbFailure) {
            assertEquals(SmbProblem.Closed, failure.problem)
            assertEquals(0, reads)
        }
    }
}
