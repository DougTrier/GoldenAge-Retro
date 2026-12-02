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
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Actual engine, four independent direct calls, four disk-backed inboxes; no public relay or personal data. */
class BbsConcurrentDownloadsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun await(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < end) { "$what did not happen" }
            Thread.sleep(2)
        }
    }

    @Test fun fourFriendsReceiveTheSame50MiBFileAndCanStillChat() {
        val source = object : FileAreas.Source {
            override val size = 50L * 1024 * 1024
            val block = ByteArray(64 * 1024) { ((it * 31 + it / 127) % 251).toByte() }
            override fun read(offset: Long, into: ByteArray, length: Int): Int {
                if (offset >= size) return -1
                val n = minOf(length.toLong(), size - offset).toInt()
                var copied = 0
                while (copied < n) {
                    val at = ((offset + copied) % block.size).toInt()
                    val count = minOf(n - copied, block.size - at)
                    block.copyInto(into, copied, at, at + count)
                    copied += count
                }
                return n
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        repeat((source.size / source.block.size).toInt()) { digest.update(source.block) }
        val expectedHash = digest.digest()
        val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000,
            connectTimeoutMs = 1_000, idleTimeoutMs = 5_000, pingEveryMs = 1_000)
        val here = { socket: java.net.DatagramSocket -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(),
            socket.localPort)) }
        TestRelay().use { relay ->
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis),
                listOf(relay.uri), "Concurrent fixture", "Welcome", System::currentTimeMillis,
                candidates = here, allowLoopback = true, poolSettings = fast).also { it.start() }.use { host ->
                val area = host.sysop { _, bbs ->
                    bbs.limit = 4
                    bbs.createArea("Concurrent downloads", false).also {
                        bbs.share(it.id, "GoldenAge BBS Test File.zip", source, expectedHash, "fixture:shared-file")
                    }
                }
                val folders = (1..4).map { temp.newFolder("friend-$it") }
                val calls = mutableListOf<BbsDialer>()
                try {
                    repeat(4) { index ->
                        val identity = SoftwareIdentity()
                        host.approve(PeerIdentity.fingerprintOf(identity.publicKey), TrustStore.Length.HOUR)
                        val book = PhoneBook.open(BbsStateStore(temp.newFolder(), syncFolder = {}),
                            System::currentTimeMillis)
                        calls += BbsDialer(identity, listOf(relay.uri), "Friend ${index + 1}", book,
                            System::currentTimeMillis,
                            here, allowLoopback = true, poolSettings = fast, downloads = FileInbox(folders[index]))
                        calls.last().dial(host.number)
                    }
                    await("four connected callers") { calls.all { it.view.status == BbsDialer.Status.CONNECTED } }
                    calls.forEach { it.listFiles(area.id) }
                    await("same file visible to all four") { calls.all { it.view.files[area.id]?.size == 1 } }
                    val started = System.nanoTime()
                    calls.forEach { it.download(it.view.files.getValue(area.id).single().id) }
                    val completedAt = LongArray(4)
                    var mostActive = 0
                    fun observe() {
                        mostActive = maxOf(mostActive, calls.count { call ->
                            call.view.downloading?.let { it.written > 0 && it.written < it.size } == true
                        })
                        calls.forEachIndexed { i, c ->
                            check(c.view.notSaved == 0) { "friend ${i + 1} download failed" }
                            check(c.view.status == BbsDialer.Status.CONNECTED) { "friend ${i + 1} disconnected" }
                            if (c.view.saved.isNotEmpty() && completedAt[i] == 0L) completedAt[i] = (System
                                .nanoTime() - started) / 1_000_000
                        }
                    }
                    val marker = "chat-during-four-downloads"
                    calls.first().chat(marker)
                    await("chat while downloads run", 10_000) {
                        observe()
                        calls.all { c -> c.view.chat.any { it.text == marker } }
                    }
                    val chatMs = (System.nanoTime() - started) / 1_000_000
                    await("all four downloads confirmed", 90_000) {
                        observe()
                        completedAt.all { it > 0 }
                    }
                    assertEquals("all four made progress concurrently, rather than a serialized queue", 4, mostActive)
                    calls.forEachIndexed { i, c ->
                        assertEquals(listOf("GoldenAge BBS Test File.zip"), c.view.saved)
                        val saved = File(folders[i], "GoldenAge BBS Test File.zip")
                        assertEquals(source.size, saved.length())
                        val actual = MessageDigest.getInstance("SHA-256")
                        saved.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) { val n = input.read(buffer); if (n < 0) break; actual.update(buffer, 0, n) }
                        }
                        assertArrayEquals("friend ${i + 1} independently read file hash", expectedHash, actual.digest())
                    }
                    assertTrue("all friends remain connected",
                        calls.all { it.view.status == BbsDialer.Status.CONNECTED })
                    println("FOUR_DOWNLOADS bytesEach=${source.size} " +
                        "completionMs=${completedAt.joinToString(",")} " +
                        "chatMs=$chatMs mostActive=$mostActive route=direct-loopback")
                } finally { calls.asReversed().forEach { it.close() } }
            }
        }
    }
}
