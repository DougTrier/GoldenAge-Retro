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
 * Goldenage's own check of a voice message or greeting before any byte reaches Android's decoder (INV-212, INV-270;
 * IMPLEMENTATION-BASELINE-71). Audio files have been attack paths (Stagefright; CVE-2018-5146, a crafted Vorbis file
 * writing out of bounds in libvorbis), so only one shape is accepted: a single Ogg stream (RFC 3533) holding mono Opus
 * (RFC 7845), every page's CRC correct, pages in order with no gaps, at most [MAX_BYTES], and at most [MAX_MS] of audio.
 * The length is counted twice and must agree: from each packet's own table-of-contents byte (RFC 6716 §3.1) and from
 * the stream's final granule position. Every length the file states is bounded before it is used, nothing divides by a
 * value from the file, and any doubt is a refusal. It never decodes; it only says whether decoding may be offered.
 */
object VoiceCheck {
    const val MAX_BYTES = 64 * 1024
    /** 30 seconds (INV-212) plus one largest Opus packet (120 ms), since a recorder stops on a packet boundary. */
    const val MAX_MS = 30_000L + 120L
    private const val MAX_PAGES = 1_024
    /** A recorder's raw file, before [repack]: Android's writer puts one packet on each page (found 2026-09-29). */
    const val MAX_RAW_BYTES = 256 * 1024
    private const val MAX_RAW_PAGES = 4_096
    /** Audio packets per repacked page are limited by the 255 lacing values and by this many bytes. */
    private const val PAGE_BYTES = 4_096
    private const val SAMPLES_PER_MS = 48L
    private const val MAX_PACKET_SAMPLES = 5_760L

    sealed class Result {
        data class Accepted(val durationMs: Long, val bytes: Int) : Result()
        data class Refused(val reason: Reason) : Result()
    }

    enum class Reason {
        TooLarge, NotOgg, BadCrc, TooManyPages, BadPage, TwoStreams, OutOfOrder, NotOpus, NotMono, BadTags,
        BadPacket, TooLong, LengthsDisagree, Unfinished,
    }

    private class Stop(val reason: Reason) : Exception(null, null, false, false)

    private class Parsed(val serial: Long, val head: ByteArray, val tags: ByteArray, val audio: List<ByteArray>,
        val preSkip: Long, val lastGranule: Long, val ms: Long)

    fun check(bytes: ByteArray): Result = try {
        Result.Accepted(parse(bytes, MAX_BYTES, MAX_PAGES, requireEnd = true).ms, bytes.size)
    } catch (stop: Stop) {
        Result.Refused(stop.reason)
    }

    sealed class Repack {
        class Done(val bytes: ByteArray, val durationMs: Long) : Repack()
        data class Refused(val reason: Reason) : Repack()
    }

    /**
     * Goldenage's own recording, rewritten as the one shape [check] accepts: Android's Ogg writer puts every packet on
     * its own page (doubling the size) and never marks the last page as the end (found 2026-09-29 on API 30). The raw
     * file is read with every other rule kept — CRC, order, one mono Opus stream, agreeing lengths, 30 seconds — and
     * written again with packets packed into pages and the end marked; the result must pass [check] before it is used.
     * Only a recording made on this device is repacked; a file from anyone else is only ever [check]ed.
     */
    fun repack(raw: ByteArray): Repack = try {
        val parsed = parse(raw, MAX_RAW_BYTES, MAX_RAW_PAGES, requireEnd = false)
        val bytes = write(parsed)
        when (val result = check(bytes)) {
            is Result.Accepted -> Repack.Done(bytes, result.durationMs)
            is Result.Refused -> Repack.Refused(result.reason)
        }
    } catch (stop: Stop) {
        Repack.Refused(stop.reason)
    }

    private fun parse(bytes: ByteArray, maxBytes: Int, maxPages: Int, requireEnd: Boolean): Parsed {
        if (bytes.size > maxBytes) throw Stop(Reason.TooLarge)
        var head = ByteArray(0)
        var tagPacket = ByteArray(0)
        val audio = ArrayList<ByteArray>()
        var at = 0
        var pages = 0
        var serial = 0L
        var lastGranule = 0L
        var packet = java.io.ByteArrayOutputStream()
        var packetOpen = false
        var packets = 0
        var preSkip = 0L
        var samples = 0L
        var ended = false
        while (at < bytes.size) {
            if (ended) throw Stop(Reason.BadPage)
            if (++pages > maxPages) throw Stop(Reason.TooManyPages)
            if (bytes.size - at < 27) throw Stop(if (pages == 1) Reason.NotOgg else Reason.BadPage)
            if (bytes[at] != 'O'.code.toByte() || bytes[at + 1] != 'g'.code.toByte() || bytes[at + 2] != 'g'.code.toByte() ||
                bytes[at + 3] != 'S'.code.toByte()) throw Stop(if (pages == 1) Reason.NotOgg else Reason.BadPage)
            if (bytes[at + 4].toInt() != 0) throw Stop(Reason.BadPage)
            val flags = bytes[at + 5].toInt() and 0xFF
            if (flags and 0xF8 != 0) throw Stop(Reason.BadPage)
            val continued = flags and 1 != 0
            val first = flags and 2 != 0
            ended = flags and 4 != 0
            val granule = le(bytes, at + 6, 8)
            val pageSerial = le(bytes, at + 14, 4)
            val sequence = le(bytes, at + 18, 4)
            val crc = le(bytes, at + 22, 4)
            val segments = bytes[at + 26].toInt() and 0xFF
            val header = 27 + segments
            if (bytes.size - at < header) throw Stop(Reason.BadPage)
            var body = 0
            for (i in 0 until segments) body += bytes[at + 27 + i].toInt() and 0xFF
            if (bytes.size - at - header < body) throw Stop(Reason.BadPage)
            if (crc(bytes, at, header + body) != crc) throw Stop(Reason.BadCrc)
            if (pages == 1) {
                if (!first || continued) throw Stop(Reason.NotOpus)
                serial = pageSerial
            } else {
                if (first || pageSerial != serial) throw Stop(Reason.TwoStreams)
            }
            if (sequence != (pages - 1).toLong()) throw Stop(Reason.OutOfOrder)
            if (continued != packetOpen) throw Stop(Reason.BadPage)
            var data = at + header
            var packetEnded = false
            for (i in 0 until segments) {
                val lace = bytes[at + 27 + i].toInt() and 0xFF
                packet.write(bytes, data, lace)
                data += lace
                if (packet.size() > maxBytes) throw Stop(Reason.BadPacket)
                if (lace < 255) {
                    val done = packet.toByteArray()
                    packet = java.io.ByteArrayOutputStream()
                    when (packets++) {
                        0 -> {
                            preSkip = head(done)
                            head = done
                            // The identification header is alone on the first page, which has granule 0 (RFC 7845 §3).
                            if (i != segments - 1 || granule != 0L) throw Stop(Reason.NotOpus)
                        }
                        1 -> {
                            tags(done)
                            tagPacket = done
                            // The comment header ends its page, at granule 0; audio starts on a fresh page (RFC 7845 §3).
                            if (i != segments - 1 || granule != 0L) throw Stop(Reason.BadTags)
                        }
                        else -> { samples += duration(done); audio += done }
                    }
                    packetEnded = true
                }
            }
            packetOpen = segments > 0 && (bytes[at + 27 + segments - 1].toInt() and 0xFF) == 255
            // The identification header is the first page's one and only packet.
            if (pages == 1 && (packets != 1 || packetOpen)) throw Stop(Reason.NotOpus)
            if (packetEnded) {
                if (granule < lastGranule || granule < 0) throw Stop(Reason.OutOfOrder)
                lastGranule = granule
            } else if (granule != -1L) throw Stop(Reason.BadPage)
            at = data
        }
        if ((requireEnd && !ended) || packetOpen || packets < 3) throw Stop(Reason.Unfinished)
        // The final granule counts every sample including the pre-skip; the end may be trimmed by at most one packet.
        if (lastGranule < preSkip || lastGranule > samples || samples - lastGranule > MAX_PACKET_SAMPLES) throw Stop(Reason.LengthsDisagree)
        val ms = (lastGranule - preSkip) / SAMPLES_PER_MS
        if (ms > MAX_MS) throw Stop(Reason.TooLong)
        return Parsed(serial, head, tagPacket, audio, preSkip, lastGranule, ms)
    }

    /** Pages as RFC 7845 lays them out: the two headers alone, then audio packed, granules rising, the end marked. */
    private fun write(p: Parsed): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var sequence = 0L
        fun page(flags: Int, granule: Long, packets: List<ByteArray>) {
            val lacing = java.io.ByteArrayOutputStream()
            val body = java.io.ByteArrayOutputStream()
            for (packet in packets) {
                var left = packet.size
                while (left >= 255) { lacing.write(255); left -= 255 }
                lacing.write(left)
                body.write(packet)
            }
            val page = java.io.ByteArrayOutputStream()
            page.write("OggS".toByteArray()); page.write(0); page.write(flags)
            for (i in 0 until 8) page.write((granule ushr (8 * i)).toInt() and 0xFF)
            for (v in longArrayOf(p.serial, sequence++, 0)) for (i in 0 until 4) page.write((v ushr (8 * i)).toInt() and 0xFF)
            page.write(lacing.size()); page.write(lacing.toByteArray()); page.write(body.toByteArray())
            val bytes = page.toByteArray()
            val c = crc(bytes, 0, bytes.size)
            for (i in 0 until 4) bytes[22 + i] = ((c ushr (8 * i)) and 0xFF).toByte()
            out.write(bytes)
        }
        page(2, 0, listOf(p.head))
        page(0, 0, listOf(p.tags))
        var decoded = 0L
        var group = ArrayList<ByteArray>()
        var segments = 0
        var bytes = 0
        for ((index, packet) in p.audio.withIndex()) {
            val need = packet.size / 255 + 1
            if (need > 255) throw Stop(Reason.BadPacket)
            if (group.isNotEmpty() && (segments + need > 255 || bytes + packet.size > PAGE_BYTES)) {
                // A page's granule is the samples decoded by its end; never past the final one, which may be trimmed.
                page(0, minOf(decoded, p.lastGranule), group)
                group = ArrayList(); segments = 0; bytes = 0
            }
            group += packet; segments += need; bytes += packet.size
            decoded += duration(packet)
            if (index == p.audio.lastIndex) page(4, p.lastGranule, group)
        }
        return out.toByteArray()
    }

    /** OpusHead (RFC 7845 §5.1): version 0.x, one channel, mapping family 0, exactly 19 bytes. Returns the pre-skip. */
    private fun head(p: ByteArray): Long {
        if (p.size < 19 || !p.startsWith("OpusHead")) throw Stop(Reason.NotOpus)
        if ((p[8].toInt() and 0xF0) != 0) throw Stop(Reason.NotOpus)
        if ((p[9].toInt() and 0xFF) != 1) throw Stop(Reason.NotMono)
        if (p[18].toInt() != 0 || p.size != 19) throw Stop(Reason.NotOpus)
        return le(p, 10, 2)
    }

    /** OpusTags (RFC 7845 §5.2): every stated length fits inside the packet. */
    private fun tags(p: ByteArray) {
        if (p.size < 16 || !p.startsWith("OpusTags")) throw Stop(Reason.BadTags)
        var at = 8
        fun take(): Long {
            if (p.size - at < 4) throw Stop(Reason.BadTags)
            return le(p, at, 4).also { at += 4 }
        }
        val vendor = take()
        if (vendor > p.size - at) throw Stop(Reason.BadTags)
        at += vendor.toInt()
        val count = take()
        // Each comment needs at least its 4-byte length, so a count larger than that is a lie.
        if (count > (p.size - at) / 4) throw Stop(Reason.BadTags)
        repeat(count.toInt()) {
            val length = take()
            if (length > p.size - at) throw Stop(Reason.BadTags)
            at += length.toInt()
        }
    }

    /** One audio packet's length in 48 kHz samples from its table-of-contents byte (RFC 6716 §3.1–§3.2). */
    private fun duration(p: ByteArray): Long {
        if (p.isEmpty()) throw Stop(Reason.BadPacket)
        val toc = p[0].toInt() and 0xFF
        val config = toc shr 3
        val frame = when {
            config < 12 -> longArrayOf(480, 960, 1_920, 2_880)[config and 3]
            config < 16 -> longArrayOf(480, 960)[config and 1]
            else -> longArrayOf(120, 240, 480, 960)[config and 3]
        }
        val frames = when (toc and 3) {
            0 -> 1
            1 -> if ((p.size - 1) % 2 != 0) throw Stop(Reason.BadPacket) else 2
            2 -> if (p.size < 2) throw Stop(Reason.BadPacket) else 2
            else -> if (p.size < 2) throw Stop(Reason.BadPacket) else (p[1].toInt() and 0x3F)
        }
        val total = frames * frame
        if (frames == 0 || total > MAX_PACKET_SAMPLES) throw Stop(Reason.BadPacket)
        return total
    }

    private fun ByteArray.startsWith(text: String) = text.indices.all { this[it] == text[it].code.toByte() }

    private fun le(b: ByteArray, at: Int, n: Int): Long {
        var v = 0L
        for (i in n - 1 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    /** Ogg's CRC-32: polynomial 0x04C11DB7, no reflection, initial 0, no final xor, with the CRC field read as zero. */
    private fun crc(b: ByteArray, at: Int, length: Int): Long {
        var c = 0
        for (i in 0 until length) {
            val byte = if (i in 22..25) 0 else b[at + i].toInt() and 0xFF
            c = c xor (byte shl 24)
            repeat(8) { c = if (c and 0x80000000.toInt() != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
        }
        return c.toLong() and 0xFFFFFFFFL
    }
}
