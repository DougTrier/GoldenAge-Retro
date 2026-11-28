/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expected digests were computed independently with Python hashlib (analysis/digests-229.txt), not by the engine. */
internal object TransferFixtures {
    const val EMPTY_SHA = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    const val ABC_SHA = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    const val SIDECAR_SHA = "b8d203ad89263842c57d5cabf4fc68f03d298327ecd15ba9d9c160ac724b2779"
    const val PATTERN_10_SHA = "49e62c55d4996b5c5092f67f3ca52e954e37310cd3e07a25be69d3f1b8d2fd98"
    const val PATTERN_65535_SHA = "91d0a03af0efeeb5568bbdcf2bd7fe1c9d932c4d22db3643c7586c1bd1afbeb1"
    const val PATTERN_65536_SHA = "ef4636928161808e87035fa51983821677527ccd9661991c5d0126a778b2268a"
    const val PATTERN_65537_SHA = "74f3260f4a9adaf7271c910ba2d111dbae7a176afb487e1b7f655897eadf1093"
    const val PATTERN_200000_SHA = "8f9d1bf454d63cd9fc6edbe8f3f2331cc1f9b195c7ec90533717bf243ae966c7"

    val source = CacheTransferSourceFence(id(500), 3, 4)
    val volume = CacheTransferVolumeFence(id(600), 2)
    val setSha = CacheTransferSha256("0123456789abcdef".repeat(4))

    fun id(value: Long) = UUID(0, value)

    /** Byte i is (i * 31 + 7) mod 256, the same generator the independent digests used. */
    fun pattern(size: Int) = ByteArray(size) { ((it * 31 + 7) % 256).toByte() }

    fun member(number: Long, length: Long, sha: String) =
        CacheTransferMember(id(number), length, CacheTransferSha256(sha))

    fun manifest(vararg members: CacheTransferMember): CacheTransferManifest {
        val admission = CacheTransferManifest.capture(id(700), source, volume, setSha, members.toList())
        assertTrue("fixture manifest is admitted: $admission", admission is CacheTransferAdmission.Admitted)
        return (admission as CacheTransferAdmission.Admitted).manifest
    }
}

/** Never cancelled unless [cancelled] is set by a stream event; the engine must not clear it. */
internal class TransferFlag : CacheTransferCancellation {
    var cancelled = false

    override fun isCancelled(): Boolean = cancelled
}

/**
 * Test-owned source over in-memory [content]: at most [chunk] bytes per read. [scripted] replaces the count reported
 * by the given 1-based read number. Shortcut APIs throw, so any use of them fails the transfer.
 */
internal class ScriptedSource(
    private val content: ByteArray,
    private val chunk: Int,
    private val label: String,
    private val events: MutableList<String>,
) : InputStream() {
    val requests = mutableListOf<Int>()
    val buffers = mutableListOf<ByteArray>()
    val scripted = mutableMapOf<Int, Int>()
    var closes = 0
    var readFailure: Throwable? = null
    var closeFailure: Throwable? = null
    var onRead: (Int) -> Unit = {}
    private var position = 0

    // Overrides keep the JDK parameter names (b, off, len) so no renamed-parameter warning can arise.
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        requests += len
        buffers += b
        readFailure?.let { throw it }
        val available = content.size - position
        val count = scripted[requests.size] ?: if (available == 0) -1 else minOf(len, chunk, available)
        if (count > 0 && count <= available) {
            content.copyInto(b, off, position, position + count)
            position += count
        }
        onRead(count)
        return count
    }

    override fun read(): Int = throw UnsupportedOperationException("single-byte read")

    override fun available(): Int = throw UnsupportedOperationException("available")

    override fun skip(n: Long): Long = throw UnsupportedOperationException("skip")

    override fun mark(readlimit: Int) = throw UnsupportedOperationException("mark")

    override fun reset() = throw UnsupportedOperationException("reset")

    override fun close() {
        closes++
        events += "close source $label"
        closeFailure?.let { throw it }
    }
}

/** Test-owned staging output recording exactly what was written, flushed and closed. */
internal class RecordingOutput(private val label: String, private val events: MutableList<String>) : OutputStream() {
    val written = ByteArrayOutputStream()
    var flushes = 0
    var closes = 0
    var writeFailure: Throwable? = null
    var flushFailure: Throwable? = null
    var closeFailure: Throwable? = null
    var onWrite: () -> Unit = {}
    var onClose: () -> Unit = {}

    override fun write(b: ByteArray, off: Int, len: Int) {
        writeFailure?.let { throw it }
        written.write(b, off, len)
        onWrite()
    }

    override fun write(b: Int) = throw UnsupportedOperationException("single-byte write")

    override fun flush() {
        flushes++
        events += "flush staging $label"
        flushFailure?.let { throw it }
    }

    override fun close() {
        closes++
        events += "close staging $label"
        onClose()
        closeFailure?.let { throw it }
    }
}

/** Records every open in order with the exact manifest and member it received; hooks configure each new stream. */
internal class RecordingStreams(private val contents: Map<UUID, ByteArray>, private val chunk: Int = Int.MAX_VALUE) :
    CacheTransferStreams {
    val events = mutableListOf<String>()
    val sources = linkedMapOf<UUID, ScriptedSource>()
    val outputs = linkedMapOf<UUID, RecordingOutput>()
    val manifestsSeen = mutableListOf<CacheTransferManifest>()
    val membersSeen = mutableListOf<CacheTransferMember>()
    var sourceOpenFailure: Throwable? = null
    var stagingOpenFailure: Throwable? = null
    var configureSource: (UUID, ScriptedSource) -> Unit = { _, _ -> }
    var configureOutput: (UUID, RecordingOutput) -> Unit = { _, _ -> }

    override fun openSource(manifest: CacheTransferManifest, member: CacheTransferMember): InputStream {
        manifestsSeen += manifest
        membersSeen += member
        events += "open source ${label(member)}"
        sourceOpenFailure?.let { throw it }
        val source = ScriptedSource(contents.getValue(member.memberId), chunk, label(member), events)
        configureSource(member.memberId, source)
        sources[member.memberId] = source
        return source
    }

    override fun openStaging(manifest: CacheTransferManifest, member: CacheTransferMember): OutputStream {
        manifestsSeen += manifest
        events += "open staging ${label(member)}"
        stagingOpenFailure?.let { throw it }
        val output = RecordingOutput(label(member), events)
        configureOutput(member.memberId, output)
        outputs[member.memberId] = output
        return output
    }

    private fun label(member: CacheTransferMember) = "m${member.memberId.leastSignificantBits}"
}

/** Successful whole-set copies. Model evidence over in-memory streams: no file, NAS or durability is involved. */
class CacheTransferEngineTest {
    private val fixtures = TransferFixtures

    @Test fun aMultiMemberSetIsCopiedVerifiedAndEchoedExactly() {
        val sidecar = "hello sidecar\n".toByteArray(Charsets.UTF_8)
        val large = fixtures.pattern(200_000)
        val members = listOf(
            fixtures.member(1, 3, TransferFixtures.ABC_SHA),
            fixtures.member(2, 0, TransferFixtures.EMPTY_SHA),
            fixtures.member(3, 14, TransferFixtures.SIDECAR_SHA),
            fixtures.member(4, 200_000, TransferFixtures.PATTERN_200000_SHA),
        )
        val manifest = fixtures.manifest(*members.toTypedArray())
        val streams = RecordingStreams(mapOf(fixtures.id(1) to "abc".toByteArray(Charsets.UTF_8),
            fixtures.id(2) to ByteArray(0), fixtures.id(3) to sidecar, fixtures.id(4) to large))
        val result = CacheTransferEngine.transfer(manifest, streams, TransferFlag())
        assertEquals("the verified staging echoes every fence and member exactly", CacheTransferVerifiedStaging(
            fixtures.id(700), TransferFixtures.source, TransferFixtures.volume, TransferFixtures.setSha,
            members.map { CacheTransferStagedMember(it.memberId, it.length, it.sha256) }, 200_017,
        ), result)
        assertArrayEquals("member 1 staged exactly", "abc".toByteArray(Charsets.UTF_8),
            streams.outputs.getValue(fixtures.id(1)).written.toByteArray())
        assertArrayEquals("the empty sidecar staged nothing", ByteArray(0),
            streams.outputs.getValue(fixtures.id(2)).written.toByteArray())
        assertArrayEquals("member 4 staged exactly", large,
            streams.outputs.getValue(fixtures.id(4)).written.toByteArray())
        assertEquals("each member opens, flushes and closes output before input, in order", listOf(
            "open source m1", "open staging m1", "flush staging m1", "close staging m1", "close source m1",
            "open source m2", "open staging m2", "flush staging m2", "close staging m2", "close source m2",
            "open source m3", "open staging m3", "flush staging m3", "close staging m3", "close source m3",
            "open source m4", "open staging m4", "flush staging m4", "close staging m4", "close source m4",
        ), streams.events)
    }

    @Test fun oneByteShortReadsAreAccumulatedAndOnlyRemainingBytesAreRequested() {
        val content = fixtures.pattern(10)
        val manifest = fixtures.manifest(fixtures.member(1, 10, TransferFixtures.PATTERN_10_SHA))
        val streams = RecordingStreams(mapOf(fixtures.id(1) to content), chunk = 1)
        val result = CacheTransferEngine.transfer(manifest, streams, TransferFlag())
        assertEquals("ten one-byte reads copy ten bytes", 10L, result.members.single().bytesCopied)
        assertEquals("each request asks only for the remaining bytes, then a one-byte EOF probe",
            listOf(10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 1), streams.sources.getValue(fixtures.id(1)).requests)
        assertArrayEquals("the short reads are staged in order", content,
            streams.outputs.getValue(fixtures.id(1)).written.toByteArray())
    }

    @Test fun bufferBoundariesAreExact() {
        val sizes = listOf(65_535, 65_536, 65_537)
        val digests = listOf(TransferFixtures.PATTERN_65535_SHA, TransferFixtures.PATTERN_65536_SHA,
            TransferFixtures.PATTERN_65537_SHA)
        val members = sizes.indices.map { fixtures.member(it + 1L, sizes[it].toLong(), digests[it]) }
        val streams = RecordingStreams(sizes.indices.associate { fixtures.id(it + 1L) to fixtures.pattern(sizes[it]) })
        CacheTransferEngine.transfer(fixtures.manifest(*members.toTypedArray()), streams, TransferFlag())
        assertEquals("65535 bytes need one read and a probe", listOf(65_535, 1),
            streams.sources.getValue(fixtures.id(1)).requests)
        assertEquals("65536 bytes need one full buffer and a probe", listOf(65_536, 1),
            streams.sources.getValue(fixtures.id(2)).requests)
        assertEquals("65537 bytes need a full buffer, one byte and a probe", listOf(65_536, 1, 1),
            streams.sources.getValue(fixtures.id(3)).requests)
        sizes.indices.forEach {
            assertArrayEquals("boundary member ${it + 1} staged exactly", fixtures.pattern(sizes[it]),
                streams.outputs.getValue(fixtures.id(it + 1L)).written.toByteArray())
        }
    }

    @Test fun oneFixedBufferIsSharedAcrossTheWholeSet() {
        val members = listOf(
            fixtures.member(1, 3, TransferFixtures.ABC_SHA),
            fixtures.member(2, 65_537, TransferFixtures.PATTERN_65537_SHA),
            fixtures.member(3, 0, TransferFixtures.EMPTY_SHA),
        )
        val streams = RecordingStreams(mapOf(fixtures.id(1) to "abc".toByteArray(Charsets.UTF_8),
            fixtures.id(2) to fixtures.pattern(65_537), fixtures.id(3) to ByteArray(0)))
        CacheTransferEngine.transfer(fixtures.manifest(*members.toTypedArray()), streams, TransferFlag())
        val buffers = streams.sources.values.flatMap { it.buffers }
        assertEquals("the buffer is 64 KiB", 65_536, buffers.first().size)
        assertTrue("every read uses the same buffer", buffers.all { it === buffers.first() })
        assertTrue("no request exceeds the buffer", streams.sources.values.flatMap { it.requests }.all { it <= 65_536 })
    }

    @Test fun factoriesReceiveTheExactManifestAndMembersInOrder() {
        val members = listOf(
            fixtures.member(9, 3, TransferFixtures.ABC_SHA),
            fixtures.member(2, 0, TransferFixtures.EMPTY_SHA),
        )
        val manifest = fixtures.manifest(*members.toTypedArray())
        val streams = RecordingStreams(mapOf(fixtures.id(9) to "abc".toByteArray(Charsets.UTF_8),
            fixtures.id(2) to ByteArray(0)))
        CacheTransferEngine.transfer(manifest, streams, TransferFlag())
        assertEquals("members are opened in manifest order, not ID order", members, streams.membersSeen)
        assertTrue("every factory call receives the admitted manifest itself",
            streams.manifestsSeen.size == 4 && streams.manifestsSeen.all { it === manifest })
    }

    @Test fun aZeroLengthSidecarStillRequiresEofAndTheEmptyDigest() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to ByteArray(0)))
        val result = CacheTransferEngine.transfer(fixtures.manifest(fixtures.member(1, 0, TransferFixtures.EMPTY_SHA)),
            streams, TransferFlag())
        assertEquals("the sidecar is probed once for EOF", listOf(1), streams.sources.getValue(fixtures.id(1)).requests)
        assertEquals("it is recorded with zero bytes", CacheTransferStagedMember(fixtures.id(1), 0,
            CacheTransferSha256(TransferFixtures.EMPTY_SHA)), result.members.single())
        assertEquals("its output is still flushed once", 1, streams.outputs.getValue(fixtures.id(1)).flushes)
    }

    @Test fun eachOwnedStreamClosesExactlyOnceOutputFirst() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to "abc".toByteArray(Charsets.UTF_8)))
        CacheTransferEngine.transfer(fixtures.manifest(fixtures.member(1, 3, TransferFixtures.ABC_SHA)), streams,
            TransferFlag())
        assertEquals("the source closes once", 1, streams.sources.getValue(fixtures.id(1)).closes)
        assertEquals("the staging output closes once", 1, streams.outputs.getValue(fixtures.id(1)).closes)
        assertEquals("output closes before input", listOf("close staging m1", "close source m1"),
            streams.events.filter { it.startsWith("close") })
    }

    @Test fun theResultIsImmutable() {
        val streams = RecordingStreams(mapOf(fixtures.id(1) to "abc".toByteArray(Charsets.UTF_8)))
        val result = CacheTransferEngine.transfer(fixtures.manifest(fixtures.member(1, 3, TransferFixtures.ABC_SHA)),
            streams, TransferFlag())
        val exposed = result.members as MutableList<CacheTransferStagedMember>
        val failure = runCatching { exposed.clear() }.exceptionOrNull()
        assertTrue("the staged member list rejects mutation", failure is UnsupportedOperationException)
        assertEquals("the operation identity is the manifest's", fixtures.id(700), result.operationId)
    }
}
