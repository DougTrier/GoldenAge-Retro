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

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 704: independent stream closure and partial cleanup; injected owned faults, not provider/runtime qualification. */
class InboxOutputCleanupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7)
    private val hash get() = MessageDigest.getInstance("SHA-256").digest(bytes)

    private class FaultOutput(private val delegate: OutputStream, private val failFlush: Boolean,
        private val failClose: Boolean) : OutputStream() {
        var flushAttempts = 0
            private set
        var closeAttempts = 0
            private set
        var delegateClosed = false
            private set
        override fun write(b: Int) = delegate.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)
        override fun flush() {
            flushAttempts++
            if (failFlush) throw IOException("owned injected flush failure")
            delegate.flush()
        }
        override fun close() {
            closeAttempts++
            retireDelegate()
            if (failClose) throw IOException("owned injected close failure after delegate retirement")
        }
        /** Fixture cleanup bypasses injected faults and does not count as a product close attempt. */
        fun retireDelegate() {
            if (!delegateClosed) { delegate.close(); delegateClosed = true }
        }
    }

    /** Kotlin use retires the actual delegate even when an original-red assertion interrupts the test. */
    private class FaultFolder(val dir: File, private val failFlush: Boolean = false,
        private val failClose: Boolean = false) : InboxFolder, Closeable {
        private val real = DirectoryFolder(dir)
        private var opened: FaultOutput? = null
        val output: FaultOutput get() = checkNotNull(opened)
        var publications = 0
            private set
        init { File(dir, "keep.srm").writeText("original saved bytes") }
        private class Part(val inner: InboxFolder.Partial, val openOutput: () -> OutputStream) : InboxFolder.Partial by inner {
            override fun output(): OutputStream = openOutput()
        }
        override fun names(): Set<String> = real.names()
        override fun createPartial(name: String): InboxFolder.Partial? = real.createPartial(name)?.let { own ->
            Part(own) {
                check(opened == null) { "fixture owns exactly one output" }
                FaultOutput(own.output(), failFlush, failClose).also { opened = it }
            }
        }
        override fun publish(partial: InboxFolder.Partial, name: String): Received? {
            publications++
            return real.publish((partial as Part).inner, name)
        }
        override fun freeBytes(): Long = real.freeBytes()
        override fun partials(): List<InboxFolder.Partial> = real.partials()
        override fun close() { opened?.retireDelegate() }
        fun assertOnlySentinelRemains() {
            assertEquals(setOf("keep.srm"), dir.list()!!.toSet())
            assertEquals("original saved bytes", File(dir, "keep.srm").readText())
        }
    }

    @Test fun finishFlushFailureStillAttemptsCloseAndNeverPublishes() {
        FaultFolder(tmp.newFolder(), failFlush = true).use { folder ->
            val incoming = checkNotNull(FileInbox(folder).begin("received.bin", bytes.size.toLong()))
            assertTrue(incoming.write(0, bytes))
            assertNull(incoming.finish(hash))
            assertEquals(1, folder.output.flushAttempts)
            assertEquals(0, folder.publications)
            assertEquals("original saved bytes", File(folder.dir, "keep.srm").readText())
            assertEquals("failed flush must not skip independent close", 1, folder.output.closeAttempts)
            assertTrue(folder.output.delegateClosed)
            folder.assertOnlySentinelRemains()
            assertTrue("flush failure does not make successful resource cleanup uncertain", incoming.relayCleanupComplete())
            incoming.abandon()
            assertEquals("ended incoming is idempotent", 1, folder.output.closeAttempts)
            assertNull(incoming.finish(hash))
            assertEquals(0, folder.publications)
        }
    }
    @Test fun finishCloseFailureRemainsUncleanAfterThePartialDisappears() {
        FaultFolder(tmp.newFolder(), failClose = true).use { folder ->
            val incoming = checkNotNull(FileInbox(folder).begin("received.bin", bytes.size.toLong()))
            assertTrue(incoming.write(0, bytes))
            assertNull(incoming.finish(hash))
            assertEquals(1, folder.output.flushAttempts)
            assertEquals(1, folder.output.closeAttempts)
            assertTrue("fault wrapper already retired its real delegate", folder.output.delegateClosed)
            assertEquals(0, folder.publications)
            folder.assertOnlySentinelRemains()
            assertFalse("partial absence must not conceal close failure", incoming.relayCleanupComplete())
            incoming.abandon()
            assertEquals(1, folder.output.closeAttempts)
            assertFalse("later abandon must not erase close uncertainty", incoming.relayCleanupComplete())
            assertNull(incoming.finish(hash))
            assertEquals(0, folder.publications)
        }
    }
    @Test fun abandonCloseFailureRemainsUncleanAfterThePartialDisappears() {
        FaultFolder(tmp.newFolder(), failClose = true).use { folder ->
            val incoming = checkNotNull(FileInbox(folder).begin("received.bin", bytes.size.toLong()))
            assertTrue(incoming.write(0, bytes))
            incoming.abandon()
            assertEquals(0, folder.output.flushAttempts)
            assertEquals(1, folder.output.closeAttempts)
            assertTrue("fault wrapper already retired its real delegate", folder.output.delegateClosed)
            assertEquals(0, folder.publications)
            folder.assertOnlySentinelRemains()
            assertFalse("partial absence must not conceal close failure", incoming.relayCleanupComplete())
            incoming.abandon()
            assertEquals(1, folder.output.closeAttempts)
            assertFalse(incoming.relayCleanupComplete())
            assertNull(incoming.finish(hash))
            assertEquals(0, folder.publications)
        }
    }
}
