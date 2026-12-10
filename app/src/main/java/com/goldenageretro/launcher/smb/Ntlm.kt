/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.smb

import java.security.SecureRandom

/**
 * NTLMv2 sign-in for a share (MS-NLMP), client side only (INV-823). Only NTLMv2: no LM or NTLMv1 response is ever
 * computed. No key exchange is requested, so the AUTHENTICATE message carries no session key at all: jCIFS once sent
 * one in the clear when key exchange was stripped (Bechler, 2017). The MIC binds all three messages.
 */
internal object Ntlm {
    private val SIGNATURE = "NTLMSSP\u0000".toByteArray(Charsets.US_ASCII)
    private const val UNICODE = 0x00000001L
    private const val REQUEST_TARGET = 0x00000004L
    private const val SIGN = 0x00000010L
    private const val NTLM = 0x00000200L
    private const val ALWAYS_SIGN = 0x00008000L
    private const val EXTENDED_SECURITY = 0x00080000L
    private const val TARGET_INFO = 0x00800000L
    private const val VERSION = 0x02000000L
    private const val BITS_128 = 0x20000000L
    private const val BITS_56 = 0x80000000L
    const val FLAGS = UNICODE or REQUEST_TARGET or SIGN or NTLM or ALWAYS_SIGN or EXTENDED_SECURITY or TARGET_INFO or
        VERSION or BITS_128 or BITS_56
    private val OUR_VERSION = byteArrayOf(10, 0, 0x63, 0x45, 0, 0, 0, 15)
    private const val AV_EOL = 0
    private const val AV_TIMESTAMP = 7
    private const val AV_FLAGS = 6
    private const val MIC_PRESENT = 0x2L
    private const val MAX_MESSAGE = 4096

    fun negotiate(): ByteArray = SmbWriter().bytes(SIGNATURE).u32(1).u32(FLAGS)
        .u16(0).u16(0).u32(0) // domain
        .u16(0).u16(0).u32(0) // workstation
        .bytes(OUR_VERSION).done()

    /** The server's CHALLENGE, every field checked against the bytes received (INV-821). */
    class Challenge(val raw: ByteArray, val serverChallenge: ByteArray, val flags: Long, val targetInfo: ByteArray,
        val timestamp: Long?)

    fun challenge(raw: ByteArray): Challenge {
        if (raw.size > MAX_MESSAGE) throw SmbMalformed("challenge too long")
        val r = SmbReader(raw)
        if (!r.copy(0, 8).contentEquals(SIGNATURE) || r.u32(8) != 2L) throw SmbMalformed("not an NTLM challenge")
        val flags = r.u32(20)
        val server = r.copy(24, 8)
        val infoLength = r.u16(40)
        val info = r.copy(r.bounded(r.u32(44), raw.size, "target info offset"), infoLength)
        if (flags and TARGET_INFO == 0L || info.isEmpty()) throw SmbMalformed("no target info for NTLMv2")
        var timestamp: Long? = null
        val pairs = SmbReader(info)
        var at = 0
        while (true) {
            val id = pairs.u16(at)
            val length = pairs.u16(at + 2)
            if (id == AV_EOL) { if (length != 0) throw SmbMalformed("EOL with data"); break }
            if (id == AV_TIMESTAMP) { if (length != 8) throw SmbMalformed("timestamp size"); timestamp = pairs.u64(at + 4) }
            pairs.copy(at + 4, length)
            at += 4 + length
        }
        if (at + 4 != info.size) throw SmbMalformed("bytes after the AV list")
        return Challenge(raw, server, flags, info, timestamp)
    }

    /** NTOWFv2 (MS-NLMP 3.3.2): HMAC-MD5 keyed with MD4 of the password, over the upper-case user and the domain. */
    fun ntowfv2(password: String, user: String, domain: String): ByteArray {
        val passwordBytes = utf16(password)
        val nt = try { Md4.digest(passwordBytes) } finally { passwordBytes.fill(0) }
        try { return SmbCrypto.hmacMd5(nt, utf16(user.uppercase(java.util.Locale.ROOT) + domain)) } finally { nt.fill(0) }
    }

    /** The "temp" blob of MS-NLMP 3.3.2: version, time, client challenge and the target info, as the spec lays it out. */
    fun temp(time: Long, clientChallenge: ByteArray, targetInfo: ByteArray): ByteArray =
        SmbWriter().u8(1).u8(1).zeros(6).u64(time).bytes(clientChallenge).zeros(4).bytes(targetInfo).zeros(4).done()

    /** The NTLMv2 proof over the server challenge and [temp]. */
    fun proof(responseKey: ByteArray, serverChallenge: ByteArray, temp: ByteArray): ByteArray =
        SmbCrypto.hmacMd5(responseKey, serverChallenge, temp)

    /** The target info as sent back: the server's pairs, with the MIC-present flag added before the end. */
    fun withMicFlag(targetInfo: ByteArray): ByteArray {
        val r = SmbReader(targetInfo)
        val out = SmbWriter()
        var at = 0
        var flagged = false
        while (true) {
            val id = r.u16(at); val length = r.u16(at + 2)
            if (id == AV_EOL) break
            if (id == AV_FLAGS && length == 4) {
                out.u16(AV_FLAGS).u16(4).u32(r.u32(at + 4) or MIC_PRESENT); flagged = true
            } else out.bytes(r.copy(at, 4 + length))
            at += 4 + length
        }
        if (!flagged) out.u16(AV_FLAGS).u16(4).u32(MIC_PRESENT)
        return out.u16(AV_EOL).u16(0).done()
    }

    /** The AUTHENTICATE message and the session key both sides now share (MS-NLMP 3.1.5.1.2), for one sign-in. */
    class Authenticated(val message: ByteArray, val sessionKey: ByteArray)

    fun authenticate(negotiate: ByteArray, challenge: Challenge, user: String, domain: String, password: String,
        random: SecureRandom = SecureRandom(), now: Long = windowsTime()): Authenticated {
        val key = ntowfv2(password, user, domain)
        try {
            val client = ByteArray(8).also(random::nextBytes)
            val info = withMicFlag(challenge.targetInfo)
            val blob = temp(challenge.timestamp ?: now, client, info)
            val proof = proof(key, challenge.serverChallenge, blob)
            val nt = proof + blob
            val sessionKey = SmbCrypto.hmacMd5(key, proof)
            // A timestamp from the server means the LM response is all zeros (MS-NLMP 3.1.5.1.2); otherwise LMv2.
            val lm = if (challenge.timestamp != null) ByteArray(24)
                else SmbCrypto.hmacMd5(key, challenge.serverChallenge, client) + client
            val domainBytes = utf16(domain)
            val userBytes = utf16(user)
            val workstation = utf16("GOLDENAGE")
            val header = 88
            var offset = header
            fun field(w: SmbWriter, length: Int) { w.u16(length).u16(length).u32(offset); offset += length }
            val w = SmbWriter().bytes(SIGNATURE).u32(3)
            field(w, lm.size); field(w, nt.size); field(w, domainBytes.size); field(w, userBytes.size); field(w, workstation.size)
            w.u16(0).u16(0).u32(offset) // no encrypted session key: none is ever sent (INV-823)
            w.u32(FLAGS).bytes(OUR_VERSION).zeros(16)
            w.bytes(lm).bytes(nt).bytes(domainBytes).bytes(userBytes).bytes(workstation)
            val message = w.done()
            val mic = SmbCrypto.hmacMd5(sessionKey, negotiate, challenge.raw, message)
            mic.copyInto(message, 72)
            return Authenticated(message, sessionKey)
        } finally { key.fill(0) }
    }

    /** Now, in Windows FILETIME units (100 ns since 1601). */
    fun windowsTime(): Long = (System.currentTimeMillis() + 11_644_473_600_000L) * 10_000L
}
