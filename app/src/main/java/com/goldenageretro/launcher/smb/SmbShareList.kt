/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

/**
 * A server's shares, as Windows Explorer lists them for \\server (Doug, 2026-11-05: "What cant we browse for Share and add
 * that way"): MS-SRVS NetrShareEnum (opnum 15) at level 1, over DCE/RPC on the server's srvsvc pipe (INV-825). Only
 * folder shares are kept; IPC$, ADMIN$, C$ and the like (special) and printers are left out.
 *
 * Every count and length in the reply is checked against the bytes received before use, in Long arithmetic, with the
 * count bounded: libsmb2 before 6.3 let a NetrShareEnum reply's wrapping actual_count or max_count corrupt its heap
 * (CVE-2026-115505).
 */
internal object SmbShareList {
    /** srvsvc 4b324fc8-1670-01d3-1278-5a47bf6ee188 v3.0 and NDR 8a885d04-1ceb-11c9-9fe8-08002b104860 v2, on the wire. */
    private val SRVSVC = byteArrayOf(0xc8.toByte(), 0x4f, 0x32, 0x4b, 0x70, 0x16, 0xd3.toByte(), 0x01, 0x12, 0x78, 0x5a,
        0x47, 0xbf.toByte(), 0x6e, 0xe1.toByte(), 0x88.toByte())
    private val NDR = byteArrayOf(0x04, 0x5d, 0x88.toByte(), 0x8a.toByte(), 0xeb.toByte(), 0x1c, 0xc9.toByte(), 0x11,
        0x9f.toByte(), 0xe8.toByte(), 0x08, 0x00, 0x2b, 0x10, 0x48, 0x60)
    private const val PTYPE_REQUEST = 0
    private const val PTYPE_RESPONSE = 2
    private const val PTYPE_FAULT = 3
    private const val PTYPE_BIND = 11
    private const val PTYPE_BIND_ACK = 12
    private const val FIRST_FRAG = 0x01
    private const val LAST_FRAG = 0x02
    private const val FRAG = 4280
    const val MAX_SHARES = 1024
    private const val MAX_NAME_CHARS = 1024
    private const val STYPE_MASK = 0x0000FFFFL
    private const val STYPE_DISKTREE = 0L
    private const val STYPE_SPECIAL = 0x80000000L

    private fun header(type: Int, length: Int, callId: Int) = SmbWriter().u8(5).u8(0).u8(type).u8(FIRST_FRAG or LAST_FRAG)
        .u8(0x10).u8(0).u8(0).u8(0).u16(length).u16(0).u32(callId)

    fun bind(): ByteArray = SmbWriter().bytes(header(PTYPE_BIND, 72, 1).done()).u16(FRAG).u16(FRAG).u32(0)
        .u8(1).zeros(3).u16(0).u8(1).u8(0).bytes(SRVSVC).u16(3).u16(0).bytes(NDR).u32(2).done()

    /** The bind's answer must accept the one context offered. */
    fun checkBindAck(reply: ByteArray) {
        val r = SmbReader(reply)
        if (r.u8(0) != 5 || r.u8(2) != PTYPE_BIND_ACK) throw SmbMalformed("not a bind acknowledgement")
        val secondary = r.u16(24)
        var at = 26 + secondary
        at = (at + 3) / 4 * 4
        if (r.u8(at) < 1) throw SmbMalformed("no bind result")
        if (r.u16(at + 4) != 0) throw SmbFailure(SmbProblem.NoSuchShare, "share list refused")
    }

    /** NetrShareEnum(\\host, level 1, no limit, resume 0). */
    fun request(host: String): ByteArray {
        val name = "\\\\$host"
        val chars = name.length + 1
        val stub = SmbWriter().u32(0x00020000).u32(chars.toLong()).u32(0).u32(chars.toLong()).bytes(utf16(name)).u16(0).padTo(4)
            .u32(1).u32(1).u32(0x00020004).u32(0).u32(0) // InfoStruct: level 1, container with no entries
            .u32(0xFFFFFFFFL) // PreferedMaximumLength
            .u32(0x00020008).u32(0) // ResumeHandle
            .done()
        val length = 24 + stub.size
        return SmbWriter().bytes(header(PTYPE_REQUEST, length, 2).done()).u32(stub.size.toLong()).u16(0).u16(15).bytes(stub).done()
    }

    /**
     * The response's stub from its fragments in [pdus] (each a whole PDU); a fault, a missing last fragment or any
     * length outside what was received is refused.
     */
    fun stub(pdus: List<ByteArray>): ByteArray {
        val out = SmbWriter()
        for ((index, pdu) in pdus.withIndex()) {
            val r = SmbReader(pdu)
            if (r.u8(0) != 5) throw SmbMalformed("not DCE/RPC")
            if (r.u8(2) == PTYPE_FAULT) throw SmbFailure(SmbProblem.NoSuchShare, "share list fault")
            if (r.u8(2) != PTYPE_RESPONSE) throw SmbMalformed("not a response")
            val flags = r.u8(3)
            if ((index == 0) != (flags and FIRST_FRAG != 0)) throw SmbMalformed("fragment order")
            val length = r.u16(8)
            if (length != pdu.size || r.u16(10) != 0) throw SmbMalformed("fragment length")
            out.bytes(r.copy(24, length - 24))
            if (flags and LAST_FRAG != 0) { if (index != pdus.size - 1) throw SmbMalformed("data after the last fragment"); return out.done() }
        }
        throw SmbMalformed("no last fragment")
    }

    /** How long the PDU starting at [at] in [bytes] is, from its own header; null until its header has arrived. */
    fun pduLength(bytes: ByteArray, at: Int): Int? = if (bytes.size - at < 10) null
        else (bytes[at + 8].toInt() and 0xff) or ((bytes[at + 9].toInt() and 0xff) shl 8)

    /** Whether the PDU at [at] is a response's last fragment. */
    fun last(bytes: ByteArray, at: Int): Boolean = bytes[at + 3].toInt() and LAST_FRAG != 0

    /** The folder shares in a NetrShareEnum level 1 stub, every count and offset checked (INV-825). */
    fun shares(stub: ByteArray): List<String> {
        val r = SmbReader(stub)
        var at = 0
        fun u32(): Long { val v = r.u32(at); at += 4; return v }
        fun align() { at = (at + 3) / 4 * 4 }
        fun string(): String {
            val max = r.bounded(u32(), MAX_NAME_CHARS, "string max")
            if (u32() != 0L) throw SmbMalformed("string offset")
            val actual = r.bounded(u32(), max, "string length")
            if (actual == 0) throw SmbMalformed("empty string")
            val text = r.utf16(at, actual * 2)
            at += actual * 2
            align()
            if (text.last() != '\u0000') throw SmbMalformed("unterminated string")
            return text.dropLast(1)
        }
        if (u32() != 1L || u32() != 1L) throw SmbMalformed("not level 1")
        if (u32() == 0L) throw SmbMalformed("no container")
        val count = r.bounded(u32(), MAX_SHARES, "entries")
        val buffer = u32()
        if (count == 0) return emptyList()
        if (buffer == 0L) throw SmbMalformed("entries without a buffer")
        if (r.bounded(u32(), MAX_SHARES, "array size") != count) throw SmbMalformed("array size")
        // The fixed part of every entry must fit in what is left before any is read.
        r.bounded(count.toLong() * 12, r.size - at, "entries")
        class Fixed(val name: Long, val type: Long, val remark: Long)
        val fixed = (0 until count).map { Fixed(u32(), u32(), u32()) }
        val result = ArrayList<String>()
        for (entry in fixed) {
            val name = if (entry.name != 0L) string() else throw SmbMalformed("share without a name")
            if (entry.remark != 0L) string()
            if (entry.type and STYPE_MASK == STYPE_DISKTREE && entry.type and STYPE_SPECIAL == 0L) result += SmbPaths.plainName(name)
        }
        return result.sortedBy { it.lowercase(java.util.Locale.ROOT) }
    }
}
