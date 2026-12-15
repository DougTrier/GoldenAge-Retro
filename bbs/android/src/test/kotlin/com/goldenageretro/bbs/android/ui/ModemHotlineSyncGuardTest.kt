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

import com.goldenageretro.bbs.android.HotlineVoice
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Permanent guards for Hotline/Smartmodem state ownership (GEM-AUDIT-014) and WAV fmt bounds (GEM-AUDIT-023). */
class ModemHotlineSyncGuardTest {
    @Test fun syncModemOutsideConnectSkipsConnectAndAbuseHotline() {
        assertFalse("CONNECT owns its own modem state", shouldSyncBbsModemOutsideConnect(Section.CONNECT))
        assertFalse("HOTLINE owns its own OH/RD LEDs and hang-up callback",
            shouldSyncBbsModemOutsideConnect(Section.HOTLINE))
        assertTrue("HOME still reflects background BBS call status",
            shouldSyncBbsModemOutsideConnect(Section.HOME))
        assertTrue("CHAT reflects background BBS call status",
            shouldSyncBbsModemOutsideConnect(Section.CHAT))
    }

    @Test fun malformedShortFmtChunkReturnsNullWithoutThrowing() {
        val wav = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(4) // Truncated fmt chunk (< 16 bytes)
            putInt(0)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(4)
            putInt(0)
        }.array()
        assertNull(HotlineVoice.parseWavBytes(wav))
    }

    @Test fun overflowChunkSizeZeroSamplesAndNonPcmWavReturnNull() {
        // Signed 32-bit Int overflow in chunk size (Int.MAX_VALUE) must fail closed without throwing.
        val overflowWav = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("JUNK".toByteArray(Charsets.US_ASCII)); putInt(Int.MAX_VALUE)
        }.array()
        assertNull(HotlineVoice.parseWavBytes(overflowWav))

        // Zero-sample data chunk must return null (prevents AudioTrack bufferSizeInBytes=0 IAE).
        val zeroDataWav = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(0)
        }.array()
        assertNull(HotlineVoice.parseWavBytes(zeroDataWav))

        // Non-PCM format (audioFormat=3 IEEE float) must return null.
        val nonPcmWav = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(40)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(3); putShort(1); putInt(16_000); putInt(32_000); putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(4); putInt(0)
        }.array()
        assertNull(HotlineVoice.parseWavBytes(nonPcmWav))
    }
}
