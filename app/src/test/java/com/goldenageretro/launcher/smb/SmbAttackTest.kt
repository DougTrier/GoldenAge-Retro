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
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Attack vectors for the SMB client (INV-821, INV-822): a relay between the client and the disposable Samba changes
 * one message on the way, and a fake server sends replies that lie about their own lengths. Each ends as a refusal
 * the person can read; none is read past, believed or turned into a session.
 */
class SmbAttackTest {
    private val password: String by lazy { TestSamba.secret() }

    private fun sambaUp() = TestSamba.assumeUp()

    private companion object {
        const val FAKE_SECRET = "not-a-real-password"
    }

    /** A relay to Samba that hands each server-to-client frame to [change] (by its index) before passing it on. */
    private fun relay(change: (Int, ByteArray) -> ByteArray): ServerSocket {
        val listener = ServerSocket(0)
        thread(isDaemon = true) {
            listener.accept().use { client ->
                Socket("127.0.0.1", 4445).use { server ->
                    thread(isDaemon = true) { pump(DataInputStream(client.getInputStream()), DataOutputStream(server.getOutputStream())) { _, b -> b } }
                    pump(DataInputStream(server.getInputStream()), DataOutputStream(client.getOutputStream()), change)
                }
            }
        }
        return listener
    }

    private fun pump(from: DataInputStream, to: DataOutputStream, change: (Int, ByteArray) -> ByteArray) {
        var index = 0
        try {
            while (true) {
                val length = from.readInt() and 0xffffff
                val frame = ByteArray(length).also(from::readFully)
                val out = change(index++, frame)
                to.writeInt(out.size); to.write(out); to.flush()
            }
        } catch (_: Exception) { }
    }

    // A fake server refuses during negotiation, before any password is used; it needs no Samba login. Reading the real
    // one there made these tests fail, not skip, on a machine without the disposable Samba (a clean public checkout).
    private fun through(listener: ServerSocket, secret: String = password): SmbProblem? = try {
        SmbClient.connect("127.0.0.1", listener.localPort, "games", "gatest", "", secret).close(); null
    } catch (f: SmbFailure) { f.problem } finally { listener.close() }

    @Test fun aChangedNegotiateReplyIsCaughtBySignIn() {
        sambaUp()
        // Frame 0 is the NEGOTIATE reply; flipping a bit of its server GUID changes nothing the client uses directly,
        // so only the pre-authentication hash can see it: the signed sign-in reply must then fail its check.
        val problem = through(relay { index, frame -> if (index == 0) frame.copyOf().also { it[64 + 8] = (it[64 + 8].toInt() xor 1).toByte() } else frame })
        assertEquals(SmbProblem.Tampered, problem)
    }

    @Test fun aStrippedSignatureOnTheSignInReplyIsRefused() {
        sambaUp()
        // Frame 2 is the final SESSION_SETUP reply; clearing its signed flag must not pass as an ordinary reply.
        val problem = through(relay { index, frame -> if (index == 2) frame.copyOf().also { it[16] = (it[16].toInt() and 0xF7).toByte() } else frame })
        assertEquals(SmbProblem.Tampered, problem)
    }

    @Test fun aChangedSealedReplyIsRefused() {
        sambaUp()
        // Frame 3 is the sealed TREE_CONNECT reply: one changed ciphertext byte must fail its GCM tag.
        val problem = through(relay { index, frame -> if (index == 3) frame.copyOf().also { it[60] = (it[60].toInt() xor 1).toByte() } else frame })
        assertEquals(SmbProblem.Tampered, problem)
    }

    @Test fun aFailedRequestClosesTheConnectionSoNoLaterOneReadsItsReply() {
        sambaUp()
        // Frame 4 is the first sealed reply after sign-in (to the first stat). Corrupted, that request fails; the
        // connection must then be closed, never reused with replies out of step (found on the emulator 2026-11-05).
        val listener = relay { index, frame -> if (index == 4) frame.copyOf().also { it[60] = (it[60].toInt() xor 1).toByte() } else frame }
        SmbClient.connect("127.0.0.1", listener.localPort, "games", "gatest", "", password).use { client ->
            val first = try { client.stat(""); null } catch (f: SmbFailure) { f.problem }
            assertEquals(SmbProblem.Tampered, first)
            assertEquals("closed after the failure", false, client.isOpen)
            val next = try { client.stat("gb"); null } catch (f: SmbFailure) { f.problem }
            assertEquals(SmbProblem.Closed, next)
        }
        listener.close()
    }

    /** A fake server that answers the first request with [reply] as one frame. */
    private fun fake(reply: ByteArray): ServerSocket {
        val listener = ServerSocket(0)
        thread(isDaemon = true) {
            try {
                listener.accept().use { s ->
                    val input = DataInputStream(s.getInputStream())
                    input.readFully(ByteArray(input.readInt() and 0xffffff))
                    DataOutputStream(s.getOutputStream()).apply { writeInt(reply.size); write(reply); flush() }
                    Thread.sleep(200)
                }
            } catch (_: Exception) { }
        }
        return listener
    }

    private fun negotiateReply(dialect: Int, contextOffset: Long, contextCount: Int): ByteArray {
        val w = SmbWriter().u8(0xFE).u8('S'.code).u8('M'.code).u8('B'.code).u16(64).u16(0).u32(0).u16(0).u16(1).u32(1).u32(0)
            .u64(0).u32(0).u32(0).u64(0).zeros(16)
        w.u16(65).u16(1).u16(dialect).u16(contextCount).zeros(16).u32(0x44).u32(65536).u32(65536).u32(65536).u64(0).u64(0)
            .u16(128).u16(0).u32(contextOffset)
        return w.done()
    }

    @Test fun anOlderDialectIsRefusedNotFallenBackTo() {
        assertEquals(SmbProblem.NeedsSmb3Encryption, through(fake(negotiateReply(0x0210, 0, 0)), FAKE_SECRET))
    }

    @Test fun aReplyThatLiesAboutItsContextsIsMalformedNotReadPast() {
        // Says three contexts start far past the end of the reply.
        assertEquals(SmbProblem.Malformed, through(fake(negotiateReply(0x0311, 0x7fff_0000, 3)), FAKE_SECRET))
    }

    @Test fun aTruncatedReplyIsMalformed() {
        assertEquals(SmbProblem.Malformed, through(fake(negotiateReply(0x0311, 128, 1).copyOf(70)), FAKE_SECRET))
    }

    @Test fun aServerOffThePersonsOwnNetworkIsRefusedBeforeAnyConnection() {
        for (public in listOf("8.8.8.8", "1.1.1.1", "2001:4860:4860::8888")) {
            val problem = try { SmbClient.connect(public, 445, "games", "u", "", "p").close(); null } catch (f: SmbFailure) { f.problem }
            assertEquals("$public refused", SmbProblem.NotLocal, problem)
        }
        for (local in listOf("127.0.0.1", "10.0.0.5", "192.168.1.20", "172.16.0.9", "169.254.1.1", "fd00::1",
            "fe80::1", "::1")) {
            assertEquals("$local is local", true, SmbClient.isLocal(java.net.InetAddress.getByName(local)))
        }
    }

    @Test fun hostileNamesAreRefused() {
        for (bad in listOf("", ".", "..", "a/b", "a\\b", "C:", "nul\u0000", "rtl\u202Eexe", "tab\there")) {
            val refused = try { SmbPaths.plainName(bad); false } catch (_: SmbMalformed) { true }
            assertEquals("'$bad' refused", true, refused)
        }
        assertEquals("Pokémon – Édition Rouge (France).gb", SmbPaths.plainName("Pokémon – Édition Rouge (France).gb"))
    }

    @Test fun backwardOrOversizedDirectoryEntryOffsetIsRefusedImmediately() {
        // 0xFFFFFFB8L truncates to -72 as signed Int and would jump backward in a 144-byte reply (INV-821).
        for (bad in listOf(0xFFFF_FFB8L, 0x8000_0000L, 152L, 76L, 64L)) {
            val refused = try {
                SmbClient.validatedNextEntryOffset(bad, 10, 72)
                false
            } catch (_: SmbMalformed) {
                true
            }
            assertEquals("offset 0x${java.lang.Long.toHexString(bad)} must be refused", true, refused)
        }
        assertEquals(80, SmbClient.validatedNextEntryOffset(80L, 10, 144))
    }
}
