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

import com.goldenageretro.bbs.VoiceCheck.Reason
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * INV-212 and INV-270 (IMPLEMENTATION-BASELINE-71): voice files are checked by Goldenage before any decoder sees them.
 * The files here are written by this test's own Ogg writer, with a table-driven CRC separate from the checker's, so a
 * shared mistake cannot make both agree.
 */
class VoiceCheckTest {
    /** One Ogg page as written: its flags, granule, serial, sequence and the lacing of its packets. */
    private class Page(val flags: Int, val granule: Long, val serial: Int, val sequence: Int, val packets: List<ByteArray>,
        val openEnd: Boolean = false)

    private val table = IntArray(256) { n ->
        var c = n shl 24
        repeat(8) { c = if (c and 0x80000000.toInt() != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
        c
    }

    private fun crc(bytes: ByteArray): Int {
        var c = 0
        for (b in bytes) c = (c shl 8) xor table[((c ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
        return c
    }

    private fun page(p: Page): ByteArray {
        val lacing = ByteArrayOutputStream()
        val body = ByteArrayOutputStream()
        p.packets.forEachIndexed { index, packet ->
            var left = packet.size
            while (left >= 255) { lacing.write(255); left -= 255 }
            if (!(p.openEnd && index == p.packets.lastIndex)) lacing.write(left)
            body.write(packet)
        }
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray()); out.write(0); out.write(p.flags)
        for (i in 0 until 8) out.write((p.granule ushr (8 * i)).toInt() and 0xFF)
        for (v in intArrayOf(p.serial, p.sequence, 0)) for (i in 0 until 4) out.write((v ushr (8 * i)) and 0xFF)
        out.write(lacing.size()); out.write(lacing.toByteArray()); out.write(body.toByteArray())
        val bytes = out.toByteArray()
        val c = crc(bytes)
        for (i in 0 until 4) bytes[22 + i] = ((c ushr (8 * i)) and 0xFF).toByte()
        return bytes
    }

    private fun head(channels: Int = 1, preSkip: Int = 312) = ByteArrayOutputStream().apply {
        write("OpusHead".toByteArray()); write(1); write(channels); write(preSkip and 0xFF); write(preSkip shr 8)
        write(byteArrayOf(0x80.toByte(), 0xBB.toByte(), 0, 0)); write(0); write(0); write(0)
    }.toByteArray()

    private fun tags(vendor: String = "Goldenage test", count: Int = 0, vendorLength: Int = vendor.length) = ByteArrayOutputStream().apply {
        write("OpusTags".toByteArray())
        for (i in 0 until 4) write((vendorLength ushr (8 * i)) and 0xFF)
        write(vendor.toByteArray())
        for (i in 0 until 4) write((count ushr (8 * i)) and 0xFF)
    }.toByteArray()

    /** A 20 ms fullband CELT packet (config 31, one frame): 960 samples. */
    private fun audio() = byteArrayOf(0xF8.toByte(), 1, 2, 3, 4, 5, 6, 7)

    /** A whole voice file of [packets] 20 ms packets, 50 to a page, as a recorder writes it. */
    /** Also used by [VoiceMailTest] for real-shaped files. */
    internal fun voice(packets: Int, preSkip: Int = 312, granuleShift: Long = 0, headPacket: ByteArray = head(preSkip = preSkip),
        tagPacket: ByteArray = tags(), audioPacket: () -> ByteArray = ::audio, eos: Boolean = true, perPage: Int = 50): ByteArray {
        val pages = mutableListOf(Page(2, 0, 7, 0, listOf(headPacket)), Page(0, 0, 7, 1, listOf(tagPacket)))
        var done = 0
        while (done < packets) {
            val n = minOf(perPage, packets - done)
            done += n
            val last = done == packets
            // The granule counts every decoded sample, the pre-skip included (RFC 7845 §4).
            pages += Page(if (last && eos) 4 else 0, done * 960L + (if (last) granuleShift else 0), 7, pages.size, List(n) { audioPacket() })
        }
        return pages.fold(ByteArray(0)) { all, p -> all + page(p) }
    }

    private fun refused(bytes: ByteArray) = (VoiceCheck.check(bytes) as? VoiceCheck.Result.Refused)?.reason

    @Test fun theWritersCrcIsOggsCrc() {
        // CRC-32 with polynomial 0x04C11DB7, initial 0, no reflection or final xor: the check value of "123456789".
        assertEquals(0x89A1897F.toInt(), crc("123456789".toByteArray()))
    }

    @Test fun aRecordedMessageIsAcceptedWithItsLength() {
        val two = voice(100)
        // 100 packets of 960 samples less the 312-sample pre-skip, at 48 per millisecond.
        assertEquals(VoiceCheck.Result.Accepted((96_000L - 312) / 48, two.size), VoiceCheck.check(two))
        val thirty = voice(1_500)
        assertEquals((1_440_000L - 312) / 48, (VoiceCheck.check(thirty) as VoiceCheck.Result.Accepted).durationMs)
    }

    @Test fun overThirtySecondsIsRefused() {
        assertEquals(Reason.TooLong, refused(voice(1_507)))
    }

    @Test fun overSixtyFourKilobytesIsRefusedBeforeReading() {
        assertEquals(Reason.TooLarge, refused(voice(100) + ByteArray(VoiceCheck.MAX_BYTES)))
    }

    @Test fun anythingButOggIsRefused() {
        assertEquals(Reason.NotOgg, refused("RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray() + ByteArray(40)))
        assertEquals(Reason.NotOgg, refused(ByteArray(0) + ByteArray(10)))
    }

    @Test fun aChangedByteFailsTheCrc() {
        val file = voice(100)
        file[file.size - 3] = (file[file.size - 3] + 1).toByte()
        assertEquals(Reason.BadCrc, refused(file))
    }

    @Test fun vorbisOrAnyOtherCodecIsRefused() {
        val vorbis = byteArrayOf(1) + "vorbis".toByteArray() + ByteArray(23)
        assertEquals(Reason.NotOpus, refused(voice(10, headPacket = vorbis)))
        assertEquals(Reason.NotOpus, refused(voice(10, headPacket = head() + byteArrayOf(0))))
    }

    @Test fun onlyMonoIsAccepted() {
        assertEquals(Reason.NotMono, refused(voice(10, headPacket = head(channels = 2))))
    }

    @Test fun lyingTagLengthsAreRefused() {
        assertEquals(Reason.BadTags, refused(voice(10, tagPacket = tags(vendorLength = 0x7FFFFFFF))))
        assertEquals(Reason.BadTags, refused(voice(10, tagPacket = tags(count = 1_000_000))))
        // Lengths over 2^31 turn negative as an Int: a vendor length that would send the reader backwards out of the
        // packet, and a count that would loop zero times and accept a lying header.
        assertEquals(Reason.BadTags, refused(voice(10, tagPacket = tags(vendorLength = 0xC0000000.toInt()))))
        assertEquals(Reason.BadTags, refused(voice(10, tagPacket = tags(count = 0xC0000000.toInt()))))
    }

    @Test fun malformedAudioPacketsAreRefused() {
        // Code 3 with no frames; code 3 claiming 63 frames of 20 ms (1.26 s, over the 120 ms a packet may hold); empty.
        assertEquals(Reason.BadPacket, refused(voice(10, audioPacket = { byteArrayOf(0xFB.toByte(), 0) })))
        assertEquals(Reason.BadPacket, refused(voice(10, audioPacket = { byteArrayOf(0xFB.toByte(), 63) })))
        assertEquals(Reason.BadPacket, refused(voice(10, audioPacket = { ByteArray(0) })))
    }

    @Test fun theGranuleMustAgreeWithThePackets() {
        assertEquals(Reason.LengthsDisagree, refused(voice(100, granuleShift = 960)))
        assertEquals(Reason.LengthsDisagree, refused(voice(100, granuleShift = -5_761)))
        assertEquals(Reason.LengthsDisagree, refused(voice(1, preSkip = 3_000)))
        // Trimming the end by less than one packet is how a recorder marks a partial last frame.
        assertTrue(VoiceCheck.check(voice(100, granuleShift = -500)) is VoiceCheck.Result.Accepted)
    }

    @Test fun aSecondStreamIsRefused() {
        val pages = listOf(Page(2, 0, 7, 0, listOf(head())), Page(0, 0, 7, 1, listOf(tags())), Page(2, 0, 9, 2, listOf(head())),
            Page(4, 960, 7, 3, listOf(audio())))
        assertEquals(Reason.TwoStreams, refused(pages.fold(ByteArray(0)) { all, p -> all + page(p) }))
    }

    @Test fun pagesMustBeInOrderWithNoGaps() {
        val pages = listOf(Page(2, 0, 7, 0, listOf(head())), Page(0, 0, 7, 1, listOf(tags())), Page(4, 960, 7, 3, listOf(audio())))
        assertEquals(Reason.OutOfOrder, refused(pages.fold(ByteArray(0)) { all, p -> all + page(p) }))
        val backwards = listOf(Page(2, 0, 7, 0, listOf(head())), Page(0, 0, 7, 1, listOf(tags())),
            Page(0, 1_920, 7, 2, listOf(audio(), audio())), Page(4, 960, 7, 3, listOf(audio())))
        assertEquals(Reason.OutOfOrder, refused(backwards.fold(ByteArray(0)) { all, p -> all + page(p) }))
    }

    @Test fun theStreamMustEndAndNothingMayFollow() {
        assertEquals(Reason.Unfinished, refused(voice(10, eos = false)))
        assertEquals(Reason.BadPage, refused(voice(10) + page(Page(0, 10_560, 7, 3, listOf(audio())))))
    }

    @Test fun theHeaderIsAloneOnTheFirstPageAndAudioStartsOnAFreshPage() {
        val shared = listOf(Page(2, 0, 7, 0, listOf(head(), tags())), Page(4, 960, 7, 1, listOf(audio())))
        assertEquals(Reason.NotOpus, refused(shared.fold(ByteArray(0)) { all, p -> all + page(p) }))
        val mixed = listOf(Page(2, 0, 7, 0, listOf(head())), Page(4, 960, 7, 1, listOf(tags(), audio())))
        assertEquals(Reason.BadTags, refused(mixed.fold(ByteArray(0)) { all, p -> all + page(p) }))
    }

    /**
     * Android's own writer (found on API 30, 2026-09-29): one packet per page and no end mark. Goldenage repacks its own
     * recording into the strict shape, the same audio and length in fewer bytes; a file that breaks any other rule is
     * refused, and the strict check still refuses the raw file.
     */
    @Test fun androidsLayoutIsRepackedIntoTheStrictShape() {
        val raw = voice(1_500, perPage = 1, eos = false, granuleShift = -500)
        assertEquals("the raw file itself is refused: a page per packet", Reason.TooManyPages, refused(raw))
        assertEquals("and no end mark", Reason.Unfinished, refused(voice(10, perPage = 1, eos = false)))
        val done = VoiceCheck.repack(raw) as VoiceCheck.Repack.Done
        val strict = VoiceCheck.check(done.bytes) as VoiceCheck.Result.Accepted
        assertEquals("the same length, the end trim kept", (1_440_000L - 500 - 312) / 48, strict.durationMs)
        assertEquals(strict.durationMs, done.durationMs)
        assertTrue("fewer pages, fewer bytes: ${raw.size} to ${done.bytes.size}", done.bytes.size < raw.size * 2 / 3)
        val again = VoiceCheck.repack(done.bytes) as VoiceCheck.Repack.Done
        assertTrue("repacking is stable", again.bytes.contentEquals(done.bytes))
        val damaged = raw.copyOf().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }
        assertEquals(VoiceCheck.Repack.Refused(Reason.BadCrc), VoiceCheck.repack(damaged))
        assertEquals(VoiceCheck.Repack.Refused(Reason.TooLong), VoiceCheck.repack(voice(1_507, perPage = 1, eos = false)))
        assertEquals(VoiceCheck.Repack.Refused(Reason.NotMono), VoiceCheck.repack(voice(10, headPacket = head(channels = 2), perPage = 1, eos = false)))
    }

    /** Seeded, so every run checks the same 5,000 damaged files (INV-265): each must end in a verdict, never a crash. */
    @Test fun damagedFilesAlwaysGetAVerdictNeverACrash() {
        val base = voice(200)
        val random = Random(20260929)
        repeat(5_000) { round ->
            val file = base.copyOf(if (round % 7 == 0) random.nextInt(base.size) else base.size)
            repeat(1 + random.nextInt(8)) { if (file.isNotEmpty()) file[random.nextInt(file.size)] = random.nextInt(256).toByte() }
            try { VoiceCheck.check(file) } catch (t: Throwable) { fail("round $round crashed the check: $t") }
        }
    }
}
