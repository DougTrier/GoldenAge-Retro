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

import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * How fast a caller receives a file and a BBS receives one (IMPLEMENTATION-BASELINE-548). A caller's loop once took four
 * datagrams per turn and then slept 20 ms whatever was waiting, so a download ran at about 150 KB/s on the PC (baseline 541:
 * 8 MiB in 53 s). Each loop now takes what its socket holds, a bounded number per turn, and waits on the socket only when
 * nothing came. Real engine and dialer, relay inside the test, real loopback sockets, files owned by the test.
 *
 * Measured on the PC (2026-10-11): before, 4 MiB took 19.4 s down (211 KB/s) and, with the BBS's old eight datagrams per
 * turn, 5.2 s up (783 KB/s); after, 0.12 to 0.17 s down and 0.21 s up. [BOUND_MS] sits between, more than ten times the
 * measured time, so a loaded host passes and either old loop fails.
 */
class BbsThroughputTest {
    @get:Rule val temp = TemporaryFolder()
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    private val loopback = InetAddress.getLoopbackAddress()
    private val here = { s: DatagramSocket -> listOf(InetSocketAddress(loopback, s.localPort)) }

    /** A shared file made of a known pattern, read as fast as asked: the test measures the call, not storage. */
    private class Pattern(override val size: Long) : FileAreas.Source {
        override fun read(offset: Long, into: ByteArray, length: Int): Int {
            if (offset >= size) return -1
            val n = minOf(length.toLong(), size - offset).toInt()
            for (i in 0 until n) into[i] = byteAt(offset + i)
            return n
        }
        fun bytes(): ByteArray = ByteArray(size.toInt()) { byteAt(it.toLong()) }
        companion object { fun byteAt(at: Long): Byte = ((at * 31 + at / 4093) % 251).toByte() }
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(5) }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    /** A 4 MiB download arrives whole within [BOUND_MS] (at least about 1.6 MB/s, ten times the old rate). */
    @Test fun aCallerReceivesAFileAtFullSpeed() {
        TestRelay().use { relay ->
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis), listOf(relay.uri),
                "Doug's BBS", "Welcome to my BBS.", System::currentTimeMillis, candidates = here, allowLoopback = true,
                poolSettings = fast).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(PeerIdentity.fingerprintOf(mike.publicKey), TrustStore.Length.HOUR)
                val source = Pattern(4L * 1024 * 1024)
                val expected = source.bytes()
                val area = bbs.sysop { _, host ->
                    host.createArea("Homebrew", isPrivate = false).also { a -> host.share(a.id, "big.bin", source, sha256(expected), "test:big") }
                }
                val folder = temp.newFolder("Goldenage BBS")
                val book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
                BbsDialer(mike, listOf(relay.uri), "Mike", book, System::currentTimeMillis, here, allowLoopback = true,
                    poolSettings = fast, downloads = FileInbox(folder)).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    call.listFiles(area.id)
                    waitUntil(10_000, "the file listed") { call.view.files[area.id]?.size == 1 }
                    val started = System.nanoTime()
                    call.download(call.view.files.getValue(area.id).single().id)
                    waitUntil(60_000, "the download saved") { "big.bin" in call.view.saved || call.view.notSaved > 0 }
                    val ms = (System.nanoTime() - started) / 1_000_000
                    val kbPerSecond = expected.size / 1024 * 1000 / ms.coerceAtLeast(1)
                    println("4 MiB received in $ms ms ($kbPerSecond KB/s)")
                    assertTrue("saved whole: ${call.view.saved}, not saved ${call.view.notSaved}", "big.bin" in call.view.saved)
                    assertArrayEquals("the same bytes", expected, File(folder, "big.bin").readBytes())
                    assertTrue("4 MiB in $ms ms ($kbPerSecond KB/s); the bound is $BOUND_MS ms", ms <= BOUND_MS)
                }
            }
        }
    }

    /** A 4 MiB upload reaches the BBS whole within the same bound: the BBS's loop takes what each friend's socket holds too. */
    @Test fun aBbsReceivesAnUploadAtFullSpeed() {
        TestRelay().use { relay ->
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis), listOf(relay.uri),
                "Doug's BBS", "Welcome to my BBS.", System::currentTimeMillis, candidates = here, allowLoopback = true,
                poolSettings = fast).also { it.start() }.use { bbs ->
                val mike = SoftwareIdentity()
                bbs.approve(PeerIdentity.fingerprintOf(mike.publicKey), TrustStore.Length.HOUR)
                val drop = temp.newFolder("Uploads from friends")
                val area = bbs.sysop { _, host ->
                    host.files.uploadFolder = { DirectoryFolder(drop) }
                    host.createArea("Saves", isPrivate = false).also { host.setAreaUploads(it.id, true) }
                }
                val source = Pattern(4L * 1024 * 1024)
                val expected = source.bytes()
                val book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
                BbsDialer(mike, listOf(relay.uri), "Mike", book, System::currentTimeMillis, here, allowLoopback = true,
                    poolSettings = fast).use { call ->
                    call.dial(bbs.number)
                    waitUntil(20_000, "connected") { call.view.status == BbsDialer.Status.CONNECTED }
                    waitUntil(10_000, "the area takes uploads") { call.view.areas.singleOrNull()?.uploads == true }
                    val started = System.nanoTime()
                    call.upload(area.id, "big.srm", source, sha256(expected))
                    waitUntil(60_000, "the upload confirmed") { "big.srm" in call.view.sent || call.view.notSent > 0 }
                    val ms = (System.nanoTime() - started) / 1_000_000
                    println("4 MiB sent in $ms ms (${expected.size / 1024 * 1000 / ms.coerceAtLeast(1)} KB/s)")
                    assertTrue("confirmed: ${call.view.sent}, not sent ${call.view.notSent}", "big.srm" in call.view.sent)
                    assertArrayEquals("the same bytes", expected, drop.listFiles()!!.single().readBytes())
                    assertTrue("4 MiB in $ms ms; the bound is $BOUND_MS ms", ms <= BOUND_MS)
                }
            }
        }
    }

    companion object {
        /** About 1.6 MB/s for 4 MiB: half the old BBS loop's upload time, an eighth of the old caller loop's download time. */
        const val BOUND_MS = 2_500L
    }
}
