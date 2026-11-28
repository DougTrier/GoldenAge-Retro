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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Failure bound for every await and join; never a success premise and never an elapsed-time assumption. */
internal const val OWNER_BOUND_SECONDS = 10L

/** A test-owned Error, so identity (not a generic type) proves it was never converted. */
internal class OwnerInjectedError : Error("owner injected error")

/** Waits up to the failure bound; a false return is a failed prerequisite, never a pass. */
internal fun CountDownLatch.awaitBounded(): Boolean = await(OWNER_BOUND_SECONDS, TimeUnit.SECONDS)

/** A call that blocks until released: [entered] opens when the call arrives, [release] lets it continue. */
internal class OwnerGate {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)

    fun pass() {
        entered.countDown()
        check(release.awaitBounded()) { "gate was never released" }
    }
}

/** The result a transfer returned, or the throwable it threw; never both. */
internal fun outcomeOf(block: () -> CacheTransferOwnerResult): Any = runCatching(block).fold({ it }, { it })

/** The staged observation of [outcome], or null when it was anything else. */
internal fun stagedOf(outcome: Any): CacheTransferVerifiedStaging? =
    (outcome as? CacheTransferOwnerResult.Staged)?.staging

/** One owned test thread: its outcome or throwable is kept; [join] is bounded and must be called in finally. */
internal class OwnerThread(name: String, block: () -> Any?) {
    @Volatile var outcome: Any? = null
        private set
    private val thread = Thread({ outcome = runCatching(block).fold({ it }, { it }) }, name)

    val alive: Boolean get() = thread.isAlive

    fun start() = thread.start()

    /** Whether the thread has finished within the failure bound (an unstarted thread has nothing to join). */
    fun join(): Boolean {
        thread.join(TimeUnit.SECONDS.toMillis(OWNER_BOUND_SECONDS))
        return !thread.isAlive
    }
}

/** Thread-safe in-memory source; [OwnerStreams] owns its knobs. A read after close fails instead of returning data. */
internal class OwnerSource(private val content: ByteArray, private val label: String, private val knobs: OwnerStreams) :
    InputStream() {
    val reads = AtomicInteger()
    val closes = AtomicInteger()
    private val closedSignal = CountDownLatch(1)
    private var position = 0

    // JDK parameter names (b, off, len) so no renamed-parameter warning can arise.
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val number = reads.incrementAndGet()
        val failure = knobs.readFailure ?: IOException("read after close").takeIf { closes.get() > 0 }
        if (failure != null) throw failure
        if (number == knobs.blockReadNumber) blockUntilClosed()
        val available = content.size - position
        if (available == 0) return -1
        val count = minOf(len, available)
        content.copyInto(b, off, position, position + count)
        position += count
        return count
    }

    override fun read(): Int = throw UnsupportedOperationException("single-byte read")

    /** Blocks this read until a close releases it (bounded only as a failure), then fails it. */
    private fun blockUntilClosed(): Nothing {
        knobs.readEntered.countDown()
        check(closedSignal.awaitBounded()) { "the blocked read was never released" }
        throw knobs.releasedReadFailure
    }

    /** Close-releasable: closing releases a blocked read, which then fails. */
    override fun close() {
        closes.incrementAndGet()
        knobs.events += "close source $label"
        closedSignal.countDown()
        knobs.sourceCloseGate?.pass()
        knobs.sourceCloseFailure?.let { throw it }
    }

    /** Releases a still-blocked read during test cleanup. */
    fun release() = closedSignal.countDown()
}

/** Thread-safe staging output recording what was written, flushed and closed. */
internal class OwnerOutput(private val label: String, private val knobs: OwnerStreams) : OutputStream() {
    val written: ByteArrayOutputStream = ByteArrayOutputStream()
    val closes = AtomicInteger()

    override fun write(b: ByteArray, off: Int, len: Int) {
        knobs.onWrite()
        knobs.writeFailure?.let { throw it }
        synchronized(written) { written.write(b, off, len) }
    }

    override fun write(b: Int) = throw UnsupportedOperationException("single-byte write")

    override fun flush() = knobs.onFlush()

    override fun close() {
        closes.incrementAndGet()
        knobs.events += "close staging $label"
        knobs.outputCloseGate?.pass()
        knobs.outputCloseFailure?.let { throw it }
    }
}

/** Fresh streams per open; every knob is volatile so threads see what the test configured before starting. */
internal class OwnerStreams(private val contents: Map<UUID, ByteArray>) : CacheTransferStreams {
    val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val sources: MutableList<OwnerSource> = Collections.synchronizedList(mutableListOf())
    val outputs: MutableList<OwnerOutput> = Collections.synchronizedList(mutableListOf())
    val sourceOpens = AtomicInteger()
    val stagingOpens = AtomicInteger()
    val readEntered = CountDownLatch(1)
    @Volatile var blockReadNumber = 0
    @Volatile var releasedReadFailure: Throwable = IOException("source closed while a read was blocked")
    @Volatile var readFailure: Throwable? = null
    @Volatile var writeFailure: Throwable? = null
    @Volatile var sourceCloseFailure: Throwable? = null
    @Volatile var outputCloseFailure: Throwable? = null
    @Volatile var sourceCloseGate: OwnerGate? = null
    @Volatile var outputCloseGate: OwnerGate? = null
    @Volatile var onWrite: () -> Unit = {}
    @Volatile var onFlush: () -> Unit = {}
    @Volatile var beforeSourceReturn: () -> Unit = {}
    @Volatile var beforeStagingReturn: () -> Unit = {}

    override fun openSource(manifest: CacheTransferManifest, member: CacheTransferMember): InputStream {
        sourceOpens.incrementAndGet()
        val source = OwnerSource(contents.getValue(member.memberId), label(member), this)
        sources += source
        beforeSourceReturn()
        return source
    }

    override fun openStaging(manifest: CacheTransferManifest, member: CacheTransferMember): OutputStream {
        stagingOpens.incrementAndGet()
        val output = OwnerOutput(label(member), this)
        outputs += output
        beforeStagingReturn()
        return output
    }

    fun opens(): Int = sourceOpens.get() + stagingOpens.get()

    /** Every source's then every output's close count, in open order. */
    fun closeCounts(): List<Int> = sources.map { it.closes.get() } + outputs.map { it.closes.get() }

    /** Releases every gate and blocked read; called in finally so no owned thread can stay blocked. */
    fun releaseAll() {
        sourceCloseGate?.release?.countDown()
        outputCloseGate?.release?.countDown()
        sources.toList().forEach { it.release() }
    }

    private fun label(member: CacheTransferMember) = "m${member.memberId.leastSignificantBits}"

    companion object {
        val ABC: ByteArray = "abc".toByteArray(Charsets.UTF_8)

        /** One member "abc". */
        fun abc(): OwnerStreams = OwnerStreams(mapOf(TransferFixtures.id(1) to ABC))

        fun oneMember(): CacheTransferManifest =
            TransferFixtures.manifest(TransferFixtures.member(1, 3, TransferFixtures.ABC_SHA))

        /** "abc" then the 10-byte pattern. */
        fun twoMembers(): CacheTransferManifest = TransferFixtures.manifest(
            TransferFixtures.member(1, 3, TransferFixtures.ABC_SHA),
            TransferFixtures.member(2, 10, TransferFixtures.PATTERN_10_SHA),
        )

        fun twoStreams(): OwnerStreams = OwnerStreams(mapOf(TransferFixtures.id(1) to ABC,
            TransferFixtures.id(2) to TransferFixtures.pattern(10)))
    }
}
