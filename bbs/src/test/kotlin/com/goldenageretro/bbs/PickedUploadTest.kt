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

import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class PickedUploadTest {
    @Test fun publicHundredMillionByteHashBoundsBodyReadsAndFreshGuards() {
        val size=100_000_000L;var reads=0;var sizes=0;var owners=0
        val source=object: FileAreas.Source {
            override val size: Long get()=error("explicit fresh metadata only")
            override fun read(offset: Long,into: ByteArray,length: Int): Int {
                assertTrue(length in 1..1024*1024);assertTrue(into.size<=1024*1024);reads++
                for(i in 0 until length) into[i]=((offset+i)%251).toByte()
                return length
            }
        }
        val result=PickedUpload.hash(source,size,{sizes++;size},{owners++;true},com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES)
        assertTrue(result is PickedUpload.Result.Hashed)
        assertEquals("b736eb4f696a0f5f7df764258137852674817095d20f2adb9aba29758540efce",SessionProtocol.hex((result as PickedUpload.Result.Hashed).sha256))
        assertEquals("bounded public preparation round trips",96,reads)
        assertEquals(reads*2+2,sizes);assertEquals(sizes,owners)
    }
    @Test fun publicBlockRetainsPostReadOwnerAndFreshSizeRefusals() {
        for(ownerLost in listOf(true,false)) {
            var reads=0;val size=2L*1024*1024
            val source=object: FileAreas.Source {
                override val size: Long get()=error("fresh only")
                override fun read(offset: Long,into: ByteArray,length: Int): Int {reads++;java.util.Arrays.fill(into,0,length,1.toByte());return length}
            }
            refusal(PickedUpload.hash(source,size,{if(!ownerLost && reads>0) size+1 else size},{!ownerLost || reads==0},
                com.goldenageretro.peer.meet.PublicFileRoute.MAX_FILE_BYTES),if(ownerLost) "call-changed" else "source-changed")
            assertEquals(1,reads)
        }
    }

    private class Source(val bytes: ByteArray) : FileAreas.Source {
        var reads = 0
        val lengths = mutableListOf<Int>()
        override val size: Long get() = error("helper must use explicit fresh metadata")
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            reads++; lengths += length
            val n = minOf(length,bytes.size-offset.toInt())
            if (n <= 0) return -1
            bytes.copyInto(into,0,offset.toInt(),offset.toInt()+n)
            return n
        }
    }
    private fun refusal(result: PickedUpload.Result, reason: String) {
        assertTrue(result is PickedUpload.Result.Refused)
        assertEquals(reason,(result as PickedUpload.Result.Refused).reason)
    }
    @Test fun rejectsUnknownAndOversizeBeforeAnyBodyOrMetadata() {
        val s = Source(byteArrayOf(1))
        refusal(PickedUpload.hash(s,-1,{ error("metadata") },{ error("owner") }),"unknown-size")
        refusal(PickedUpload.hash(s,65_537,{ error("metadata") },{ error("owner") }),"relay-too-large")
        assertEquals(0,s.reads)
    }
    @Test fun zeroHashesEmptyWithoutBodyRead() {
        val s = Source(byteArrayOf())
        val r = PickedUpload.hash(s,0,{ 0 },{ true }) as PickedUpload.Result.Hashed
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(),r.sha256)
        assertEquals(0,s.reads)
    }
    @Test fun fullLimitHashesInAtMostEightKiBReads() {
        val bytes = ByteArray(65_536) { it.toByte() }; val s = Source(bytes)
        val r = PickedUpload.hash(s,bytes.size.toLong(),{ bytes.size.toLong() },{ true }) as PickedUpload.Result.Hashed
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(bytes),r.sha256)
        assertEquals(8,s.reads); assertTrue(s.lengths.all { it in 1..8192 })
    }
    @Test fun boundedAdapterHasFixedMetadataAndRejectsInvalidRanges() {
        val s = Source(byteArrayOf(1,2,3)); val bounded = PickedUpload.bounded(s,3)
        assertEquals(3L,bounded.size)
        val bytes = ByteArray(4)
        assertEquals(-1,bounded.read(-1,bytes,1)); assertEquals(-1,bounded.read(3,bytes,1))
        assertEquals(-1,bounded.read(2,bytes,2)); assertEquals(-1,bounded.read(0,bytes,5))
        assertEquals(-1,bounded.read(0,bytes,0)); assertEquals(0,s.reads)
        assertEquals(3,bounded.read(0,bytes,3)); assertArrayEquals(byteArrayOf(1,2,3,0),bytes)
    }
    @Test fun ownerLossBeforeReadDoesNotTouchSource() {
        val s = Source(byteArrayOf(1))
        refusal(PickedUpload.hash(s,1,{ 1 },{ false }),"call-changed"); assertEquals(0,s.reads)
    }
    @Test fun ownerLossAfterReturnedChunkStopsFurtherReads() {
        val s = Source(ByteArray(16_384))
        refusal(PickedUpload.hash(s,16_384,{ 16_384 },{ s.reads == 0 }),"call-changed")
        assertEquals(1,s.reads)
    }
    @Test fun freshSizeDriftAfterChunkStopsBeforeNextRead() {
        val s = Source(ByteArray(16_384))
        refusal(PickedUpload.hash(s,16_384,{ if (s.reads == 0) 16_384 else 16_385 },{ true }),"source-changed")
        assertEquals(1,s.reads)
    }
    @Test fun eofAndExcessReturnedCountAreUnreadable() {
        for (answer in listOf(-1,0,2)) {
            val source = object : FileAreas.Source {
                override val size = 1L
                override fun read(offset: Long, into: ByteArray, length: Int) = answer
            }
            refusal(PickedUpload.hash(source,1,{ 1 },{ true }),"unreadable")
        }
    }
    @Test fun operationalReadAndMetadataErrorsAreLocalRefusals() {
        val s = object : FileAreas.Source {
            override val size = 1L
            override fun read(offset: Long, into: ByteArray, length: Int): Int = throw IOException("owned fixture")
        }
        refusal(PickedUpload.hash(s,1,{ 1 },{ true }),"unreadable")
        refusal(PickedUpload.hash(s,1,{ throw IOException("owned metadata") },{ true }),"unreadable")
        val authority = IOException("owned authority")
        try { PickedUpload.hash(s,1,{ 1 },{ throw authority }); fail("authority exception must propagate") }
        catch (actual: IOException) { assertSame(authority,actual) }
        val fatal = AssertionError("owned fatal metadata")
        try { PickedUpload.hash(s,1,{ throw fatal },{ true }); fail("VM/programming error must propagate") }
        catch (actual: AssertionError) { assertSame(fatal,actual) }
    }
    @Test fun finalGuardCannotReturnHashAfterLastChunkAuthorityLoss() {
        val s = Source(byteArrayOf(1)); var checks = 0
        refusal(PickedUpload.hash(s,1,{ 1 },{ ++checks < 4 }),"call-changed")
        assertEquals(1,s.reads); assertEquals(4,checks)
    }
}
