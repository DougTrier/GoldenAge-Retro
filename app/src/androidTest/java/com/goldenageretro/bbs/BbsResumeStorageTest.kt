/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.bbs

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Actual Android directory/fsync/atomic replacement/digest/locking; isolated own cache only. */
class BbsResumeStorageTest {
    private fun invoke(target: Any, name: String, vararg args: Any?): Any? {
        val method = target.javaClass.methods.single { (it.name == name || it.name.startsWith(name + "$")) && it.parameterCount == args.size }
        return method.invoke(target, *args)
    }
    private fun withRoot(block: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "resume726-" + java.util.UUID.randomUUID()).also { check(it.mkdir()) }
        try { block(root) } finally { check(root.deleteRecursively()) }
    }
    private fun inbox(root: File) = checkNotNull(FileInbox.forPublicRelayTarget(DirectoryFolder(root), "native-fixed-root"))
    private fun begin(inbox: FileInbox, data: ByteArray): FileInbox.Incoming {
        val sha = MessageDigest.getInstance("SHA-256").digest(data)
        val attempt = checkNotNull(invoke(inbox, "prepareRelayBegin", "native.bin", data.size.toLong(), "verified-peer:download:file", sha))
        val opened = checkNotNull(invoke(attempt, "begin"))
        return invoke(opened, "getIncoming") as FileInbox.Incoming
    }
    private fun write(incoming: FileInbox.Incoming, bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            val chunk = bytes.copyOfRange(offset, minOf(bytes.size, offset + 65536))
            val result = checkNotNull(invoke(incoming, "writeRelay", incoming.written, chunk, chunk.size))
            assertEquals("Written", result.javaClass.simpleName); offset += chunk.size
        }
    }
    @Test fun nativeCheckpointReopensNonzeroTruncatesTailAndPublishesOneVerifiedCopy() = withRoot { root ->
        val data = ByteArray(2 * 1024 * 1024 + 17) { (it * 31).toByte() }; val n = 1200000
        val sentinel = File(root, "native.bin").also { it.writeBytes(byteArrayOf(7, 9)) }
        val first = begin(inbox(root), data); write(first, data.copyOfRange(0, n))
        assertEquals("Checkpointed", checkNotNull(invoke(first, "pauseRelay")).javaClass.simpleName)
        val part = root.listFiles()!!.single { FileInbox.isPartial(it.name) }; part.appendBytes(byteArrayOf(4, 5, 6))
        val next = begin(inbox(root), data); assertEquals(n.toLong(), next.written); assertEquals(n.toLong(), part.length())
        write(next, data.copyOfRange(n, data.size))
        val prep = checkNotNull(invoke(next, "prepareRelayFinish", MessageDigest.getInstance("SHA-256").digest(data)))
        val publication = checkNotNull(invoke(prep, "getPublication")); val candidate = checkNotNull(invoke(publication, "nextCandidate"))
        val published = invoke(publication, "publishRelay", candidate) as RelayPublicationFolder.Result.Published
        assertArrayEquals(data, published.received.readBytes()); assertArrayEquals(byteArrayOf(7, 9), sentinel.readBytes())
        assertTrue(root.listFiles()!!.none { FileInbox.isPartial(it.name) || it.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) })
    }
    @Test fun nativeCorruptionAndLiveWriterCannotBeAdopted() = withRoot { root ->
        val data = ByteArray(1024 * 1024 + 3) { it.toByte() }; val first = begin(inbox(root), data)
        write(first, data.copyOfRange(0, 100000))
        assertTrue(runCatching { begin(inbox(root), data) }.isFailure)
        assertEquals("Checkpointed", checkNotNull(invoke(first, "pauseRelay")).javaClass.simpleName)
        val part = root.listFiles()!!.single { FileInbox.isPartial(it.name) }
        java.io.RandomAccessFile(part, "rw").use { it.write(7) }; val before = part.readBytes()
        assertTrue(runCatching { begin(inbox(root), data) }.isFailure)
        assertArrayEquals(before, part.readBytes()); assertFalse(File(root, "native.bin").exists())
    }
    @Test fun nativeAndroidAdapterRetainsCheckpointAndNeverRetargets() = withRoot { root ->
        val resolutions = java.util.concurrent.atomic.AtomicInteger()
        val permitted = java.util.concurrent.atomic.AtomicBoolean(true)
        fun adapter(): InboxFolder {
            val constructor = Class.forName("com.goldenageretro.bbs.android.DirectoryRelayInboxFolder")
                .declaredConstructors.single { it.parameterTypes.size == 2 }.also { it.isAccessible = true }
            val resolve: () -> DirectoryFolder? = { resolutions.incrementAndGet(); DirectoryFolder(root) }
            val authorized: () -> Boolean = { permitted.get() }
            return constructor.newInstance(resolve, authorized) as InboxFolder
        }
        fun selected(folder: InboxFolder) = checkNotNull(FileInbox.forPublicRelayTarget(folder, "native-adapter-root"))
        val data = ByteArray(1024 * 1024 + 17) { (it * 13).toByte() }; val offset = 100000
        val folder = adapter(); assertEquals(0, resolutions.get())
        val first = begin(selected(folder), data); write(first, data.copyOfRange(0, offset))
        assertEquals("Checkpointed", checkNotNull(invoke(first, "pauseRelay")).javaClass.simpleName)
        assertEquals(1, root.listFiles()!!.count { it.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) })
        val next = begin(selected(folder), data); assertEquals(offset.toLong(), next.written)
        assertEquals(1, resolutions.get())
        write(next, data.copyOfRange(offset, data.size))
        val prep = checkNotNull(invoke(next, "prepareRelayFinish", MessageDigest.getInstance("SHA-256").digest(data)))
        val publication = checkNotNull(invoke(prep, "getPublication"))
        val published = invoke(publication, "publishRelay", checkNotNull(invoke(publication, "nextCandidate"))) as RelayPublicationFolder.Result.Published
        assertArrayEquals(data, published.received.readBytes())
        permitted.set(false)
        assertTrue("revoked adapter cannot open another writer", runCatching { begin(selected(folder), data) }.isFailure)
        permitted.set(true)
        assertTrue("restoring preference cannot revive old authorization", runCatching { begin(selected(folder), data) }.isFailure)
        assertEquals(1, resolutions.get())
        assertTrue(root.listFiles()!!.none { FileInbox.isPartial(it.name) || it.name.matches(Regex("\\.bbs-resume-[0-9a-f]{64}")) })
    }

}
