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
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real owned files and controlled fault streams; no Android/provider/worker/actor qualification. */
class FileInboxRelayPublicationTest {
    @get:Rule val temp = TemporaryFolder()
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private class TrackedFolder(val directory: File) : InboxFolder, RelayPublicationFolder, Closeable {
        val real = DirectoryFolder(directory)
        var listings = 0
        var partialListings = 0
        var presenceObservations = 0
        var indeterminatePresence = false
        var creations = 0
        var selectedCalls = 0
        var legacyCalls = 0
        var flushes = 0
        var closes = 0
        var inputOpens = 0
        var inputCloses = 0
        var inputBytes = 0
        var largestRead = 0
        var deletes = 0
        var writes = 0
        var outputBytes = 0
        var retiredOutputs = 0
        var failWriteAfter: Int? = null
        var retainPartialOnDelete = false
        var beforeClose: (() -> Unit)? = null
        var freeCalls = 0
        var freeOverride: Long? = null
        var freeFailure: Exception? = null
        var sweepFailure: Exception? = null
        var creationMode = "normal"
        val creationFailure = IOException("owned create refusal")
        var beforeCreate: ((String) -> Unit)? = null
        var outputOpens = 0
        var beforeOutput: (() -> Unit)? = null
        var afterOutputIdentity: (() -> Unit)? = null
        var identityMode = "normal"
        val identityFailure = IOException("owned identity observation refusal")
        val assemblyFailure = IOException("owned post-output identity refusal")
        var failAssembly = false
        var hiddenOutputFailure = false
        val outputFailure = IOException("owned unreturned output refusal")
        var hiddenOutputRetired = false
        private var hiddenOutput: OutputStream? = null
        var observeSweepDeletes = false
        var sweepDeleteAttempts = 0
        var failFlush = false
        var failClose = false
        var failDelete = false
        var failListing = false
        var failPartialListing = false
        var failInputClose = false
        var failInputOpen = false
        var readGate: (() -> Unit)? = null
        var transform: (InputStream) -> InputStream = { it }
        var selected: ((InboxFolder.Partial, String) -> RelayPublicationFolder.Result)? = null
        var deletePublishedIdentity: File? = null
        private val outputs = ArrayList<OwnedOutput>()
        val totalPublications: Int get() = selectedCalls + legacyCalls
        private inner class OwnedOutput(private val actual: OutputStream) : OutputStream() {
            private var retired = false
            override fun write(value: Int) = actual.write(value)
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                writes++
                val prefix = failWriteAfter
                if (prefix != null) {
                    val accepted = minOf(prefix, length)
                    actual.write(bytes, offset, accepted)
                    outputBytes += accepted
                    throw IOException("owned partial output refusal after actual prefix")
                }
                actual.write(bytes, offset, length)
                outputBytes += length
            }
            override fun flush() {
                flushes++
                if (failFlush) throw IOException("owned flush refusal")
                actual.flush()
            }
            override fun close() {
                val observer = beforeClose
                beforeClose = null
                observer?.invoke()
                closes++
                retire()
                if (failClose) throw IOException("owned close refusal after real delegate retirement")
            }
            fun retire() { if (!retired) { actual.close(); retired = true; retiredOutputs++ } }
        }
        private inner class Part(val actual: InboxFolder.Partial) : InboxFolder.Partial by actual {
            override val name: String get() {
                if (identityMode == "mismatch") return "unowned.bin"
                if (identityMode == "unreadable") throw identityFailure
                if (outputOpens > 0) {
                    val observer = afterOutputIdentity
                    afterOutputIdentity = null
                    observer?.invoke()
                    if (failAssembly) throw assemblyFailure
                }
                return actual.name
            }
            override fun output(): OutputStream {
                outputOpens++
                beforeOutput?.invoke()
                if (hiddenOutputFailure) {
                    hiddenOutput = object : OutputStream() {
                        override fun write(value: Int) = Unit
                        override fun close() { hiddenOutputRetired = true }
                    }
                    throw outputFailure
                }
                return OwnedOutput(actual.output()).also { outputs += it }
            }
            override fun input(): InputStream {
                inputOpens++
                if (failInputOpen) throw IOException("owned input open refusal")
                return object : FilterInputStream(transform(actual.input())) {
                    override fun read(bytes: ByteArray): Int = read(bytes, 0, bytes.size)
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        largestRead = maxOf(largestRead, length)
                        readGate?.invoke()
                        val count = super.read(bytes, offset, length)
                        if (count > 0) inputBytes += count
                        return count
                    }
                    override fun close() {
                        inputCloses++
                        super.close()
                        if (failInputClose) throw IOException("owned input close refusal after delegate retirement")
                    }
                }
            }
            override fun delete() {
                deletes++
                if (failDelete) throw IOException("owned delete refusal")
                if (retainPartialOnDelete) return
                val published = deletePublishedIdentity
                if (published != null) published.delete() else actual.delete()
            }
        }
        override fun names(): Set<String> {
            listings++
            if (failListing) throw IOException("owned names refusal")
            return real.names()
        }
        override fun relayNames(): Set<String>? {
            listings++
            if (failListing) throw IOException("owned selected names refusal")
            return real.relayNames()
        }
        override fun createPartial(name: String): InboxFolder.Partial? {
            creations++
            beforeCreate?.invoke(name)
            if (creationMode == "null") return null
            if (creationMode == "throw") throw creationFailure
            val owned = real.createPartial(name)?.let { Part(it) }
            if (creationMode == "created-null") return null
            if (creationMode == "created-throw") throw creationFailure
            return owned
        }
        override fun publish(partial: InboxFolder.Partial, name: String): Received? {
            legacyCalls++
            return real.publish((partial as Part).actual, name)
        }
        override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result {
            selectedCalls++
            val actual = (partial as Part).actual
            return selected?.invoke(actual, name) ?: real.publishRelay(actual, name)
        }
        override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence {
            presenceObservations++
            if (failPartialListing) throw IOException("owned selected presence observation refusal")
            if (indeterminatePresence) return RelayPublicationFolder.PartialPresence.UNKNOWN
            return real.relayPartialPresence((partial as Part).actual)
        }
        override fun freeBytes(): Long {
            freeCalls++
            freeFailure?.let { throw it }
            return freeOverride ?: real.freeBytes()
        }
        override fun partials(): List<InboxFolder.Partial> {
            partialListings++
            sweepFailure?.let { throw it }
            if (failPartialListing) throw IOException("owned partial listing refusal")
            return real.partials().map { owned ->
                if (!observeSweepDeletes) owned else object : InboxFolder.Partial by owned {
                    override fun delete() { sweepDeleteAttempts++; owned.delete() }
                }
            }
        }
        override fun close() { try { outputs.forEach { it.retire() } } finally { hiddenOutput?.close() } }
    }

    private fun incoming(folder: InboxFolder, bytes: ByteArray, declared: Long = bytes.size.toLong(), name: String = "received.bin"): FileInbox.Incoming {
        val value = checkNotNull(FileInbox(folder).beginRelay(name, declared).incoming)
        assertTrue(value.write(0, bytes))
        return value
    }
    private fun ready(result: FileInbox.RelayPreparation): FileInbox.Incoming.PreparedPublication {
        assertTrue("all selected preparation obligations completed", result is FileInbox.RelayPreparation.Ready)
        return (result as FileInbox.RelayPreparation.Ready).publication
    }
    private fun failed(result: FileInbox.RelayPreparation): FileInbox.RelayAbandon {
        assertTrue("invalid preparation must fail before publication", result is FileInbox.RelayPreparation.Failed)
        return (result as FileInbox.RelayPreparation.Failed).cleanup
    }
    private fun candidate(prepared: FileInbox.Incoming.PreparedPublication) = checkNotNull(prepared.nextCandidate())
    private fun published(result: RelayPublicationFolder.Result): Received {
        assertTrue("backend must report actual checked publication", result is RelayPublicationFolder.Result.Published)
        return (result as RelayPublicationFolder.Result.Published).received
    }

    private fun streamWritten(result: FileInbox.RelayWrite): Long {
        assertTrue("normal selected write reports actual stream progress", result is FileInbox.RelayWrite.Written)
        return (result as FileInbox.RelayWrite.Written).actualWritten
    }

    private fun writeRefused(result: FileInbox.RelayWrite): FileInbox.RelayAbandon {
        assertTrue("invalid or failed selected write must be Refused", result is FileInbox.RelayWrite.Refused)
        return (result as FileInbox.RelayWrite.Refused).cleanup
    }

    private fun opened(result: FileInbox.RelayBeginResult): FileInbox.Incoming {
        assertTrue("selected begin must return actual opened ownership", result is FileInbox.RelayBeginResult.Opened)
        return (result as FileInbox.RelayBeginResult.Opened).incoming
    }

    private fun beginFailed(result: FileInbox.RelayBeginResult): FileInbox.RelayBeginResult.Failed {
        assertTrue("issued setup uncertainty must retain Failed ownership", result is FileInbox.RelayBeginResult.Failed)
        return result as FileInbox.RelayBeginResult.Failed
    }

    private fun withHeldBegin(attempt: FileInbox.RelayBeginAttempt, entered: CountDownLatch, release: CountDownLatch,
        body: (() -> FileInbox.RelayBeginResult) -> Unit,
    ) {
        val result = AtomicReference<FileInbox.RelayBeginResult?>(null)
        val failure = AtomicReference<Throwable?>(null)
        val worker = Thread({ try { result.set(attempt.begin()) } catch (problem: Throwable) { failure.set(problem) } }, "owned-selected-begin")
        var primary: Throwable? = null
        try {
            worker.start()
            assertTrue("actual setup IO boundary entered", entered.await(2, TimeUnit.SECONDS))
            body {
                release.countDown(); worker.join(2000)
                assertFalse("owned begin caller retired", worker.isAlive)
                failure.get()?.let { throw it }
                checkNotNull(result.get())
            }
        } catch (problem: Throwable) { primary = problem; throw problem }
        finally {
            release.countDown()
            try {
                worker.join(2000)
                assertFalse("owned begin caller retired before fixture close", worker.isAlive)
                val resolved = result.get()
                if (resolved is FileInbox.RelayBeginResult.Opened) {
                    val clean = resolved.incoming.abandonRelay()
                    assertTrue("opened fixture ownership actually settled", clean === FileInbox.RelayAbandon.Removed || clean is FileInbox.RelayAbandon.Published)
                } else attempt.settle()
                failure.get()?.let { throw it }
            } catch (cleanup: Throwable) {
                val original = primary
                if (original == null) throw cleanup else if (original !== cleanup) original.addSuppressed(cleanup)
            }
        }
    }

    @Test(timeout = 10_000) fun zeroAnd65536RequireWholeHashAndOneListingBeforePublication() {
        for (size in listOf(0, 65_536)) TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = ByteArray(size) { (it % 251).toByte() }
            val value = incoming(folder, bytes)
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            assertEquals(1, folder.flushes); assertEquals(1, folder.closes)
            assertEquals(1, folder.inputOpens); assertEquals(1, folder.inputCloses)
            assertEquals(size, folder.inputBytes)
            assertEquals("selected hashing scratch request is exactly8KiB", 8192, folder.largestRead)
            assertEquals(1, folder.listings)
            assertEquals("preparation never publishes", 0, folder.totalPublications)
            val exact = candidate(prepared)
            assertSame(exact, prepared.nextCandidate())
            val kept = published(prepared.publishRelay(exact))
            assertArrayEquals(bytes, kept.readBytes())
            assertEquals(1, folder.selectedCalls); assertEquals(0, folder.legacyCalls)
            assertEquals(1, folder.listings)
        }
    }

    @Test(timeout = 10_000) fun wrongHashAndShortWrittenCountRemoveOnlyOwnedPartial() {
        for (short in listOf(false, true)) TrackedFolder(temp.newFolder()).use { folder ->
            val sentinel = File(folder.directory, "keep.srm").also { it.writeText("original") }
            val bytes = byteArrayOf(7)
            val value = incoming(folder, bytes, if (short) 2 else 1)
            val expected = if (short) sha(bytes) else sha(byteArrayOf(8))
            assertSame(FileInbox.RelayAbandon.Removed, failed(value.prepareRelayFinish(expected)))
            assertEquals(0, folder.totalPublications); assertEquals(0, folder.listings)
            assertEquals(setOf("keep.srm"), folder.directory.list()!!.toSet())
            assertEquals("original", sentinel.readText())
            if (short) assertEquals("written count checked before hash IO", 0, folder.inputOpens)
        }
    }

    @Test(timeout = 10_000) fun flushFailureStillClosesAndCloseFailureStaysUnknown() {
        for (closeFault in listOf(false, true)) TrackedFolder(temp.newFolder()).use { folder ->
            folder.failFlush = !closeFault; folder.failClose = closeFault
            val bytes = byteArrayOf(1)
            val value = incoming(folder, bytes)
            val outcome = failed(value.prepareRelayFinish(sha(bytes)))
            assertEquals(1, folder.flushes)
            assertEquals("close is independently attempted after flush failure", 1, folder.closes)
            assertEquals(0, folder.inputOpens); assertEquals(0, folder.totalPublications)
            assertTrue(folder.directory.list()!!.isEmpty())
            assertSame(if (closeFault) FileInbox.RelayAbandon.Unknown else FileInbox.RelayAbandon.Removed, outcome)
            assertSame("later cleanup cannot hide a close failure", outcome, value.abandonRelay())
            assertEquals("no second close attempt", 1, folder.closes)
        }
    }

    @Test(timeout = 10_000) fun inputCloseFailureRemainsUnknownAfterPartialAbsence() {
        TrackedFolder(temp.newFolder()).use { folder ->
            folder.failInputClose = true
            val bytes = byteArrayOf(1)
            val value = incoming(folder, bytes)
            assertSame(FileInbox.RelayAbandon.Unknown, failed(value.prepareRelayFinish(sha(bytes))))
            assertEquals(1, folder.inputCloses); assertEquals(0, folder.totalPublications)
            assertTrue(folder.directory.list()!!.isEmpty())
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertEquals(1, folder.inputCloses)
        }
    }

    @Test(timeout = 10_000) fun inputOpenFailureCannotClaimKnownResourceCleanup() {
        TrackedFolder(temp.newFolder()).use { folder ->
            folder.failInputOpen = true
            val value = incoming(folder, byteArrayOf(7))
            assertSame(FileInbox.RelayAbandon.Unknown, failed(value.prepareRelayFinish(sha(byteArrayOf(7)))))
            assertEquals(1, folder.inputOpens); assertEquals(0, folder.inputCloses)
            assertEquals(0, folder.totalPublications)
            assertTrue(folder.directory.list()!!.isEmpty())
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
        }
    }

    @Test(timeout = 10_000) fun failedPreparationListingCleansOwnedPartialWithoutRelistingOrPublication() {
        TrackedFolder(temp.newFolder()).use { folder ->
            folder.failListing = true
            val value = incoming(folder, byteArrayOf(7))
            assertSame(FileInbox.RelayAbandon.Removed, failed(value.prepareRelayFinish(sha(byteArrayOf(7)))))
            assertEquals(1, folder.listings); assertEquals(1, folder.inputCloses)
            assertEquals(0, folder.totalPublications)
            assertSame(FileInbox.RelayAbandon.Removed, value.abandonRelay())
            assertEquals(1, folder.listings); assertEquals(1, folder.deletes)
        }
    }

    @Test(timeout = 15_000) fun heldHashProducesNoEarlyPreparationOrPublicationAndCopiesExpectedDigest() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            folder.readGate = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) { "owned hash gate expired" } }
            val bytes = byteArrayOf(7)
            val expected = sha(bytes)
            val value = incoming(folder, bytes)
            val result = AtomicReference<FileInbox.RelayPreparation?>(null)
            val failure = AtomicReference<Throwable?>(null)
            val worker = Thread({ try { result.set(value.prepareRelayFinish(expected)) } catch (problem: Throwable) { failure.set(problem) } }, "owned-selected-hash")
            var primary: Throwable? = null
            try {
                worker.start()
                assertTrue("actual selected hash read entered", entered.await(3, TimeUnit.SECONDS))
                assertNull("held hash is not prepared", result.get())
                assertEquals("held hash cannot publish", 0, folder.totalPublications)
                expected.fill(0)
                release.countDown(); worker.join(3000)
                assertFalse("actual owned preparation caller retired", worker.isAlive)
                failure.get()?.let { throw it }
                val prepared = ready(checkNotNull(result.get()))
                assertArrayEquals(bytes, published(prepared.publishRelay(candidate(prepared))).readBytes())
            } catch (problem: Throwable) { primary = problem; throw problem }
            finally {
                release.countDown()
                try {
                    worker.join(3000)
                    assertFalse("owned hashing caller retired before fixture close", worker.isAlive)
                    value.abandonRelay()
                } catch (cleanup: Throwable) {
                    val original = primary
                    if (original == null) throw cleanup else if (original !== cleanup) original.addSuppressed(cleanup)
                }
            }
        }
    }

    @Test(timeout = 10_000) fun collisionsUseOneListingAndOneSeparatelyResolvedAttemptPerName() {
        TrackedFolder(temp.newFolder()).use { folder ->
            File(folder.directory, "received.bin").writeText("first")
            folder.selected = { partial, name ->
                if (folder.selectedCalls == 1) File(folder.directory, name).writeText("raced sentinel")
                folder.real.publishRelay(partial, name)
            }
            val bytes = byteArrayOf(7)
            val prepared = ready(incoming(folder, bytes).prepareRelayFinish(sha(bytes)))
            val first = candidate(prepared)
            assertEquals("received (2).bin", first.name)
            assertSame(RelayPublicationFolder.Result.Collision, prepared.publishRelay(first))
            assertEquals("one authorized attempt only", 1, folder.selectedCalls)
            val second = candidate(prepared)
            assertEquals("received (3).bin", second.name)
            assertSame(second, prepared.nextCandidate())
            assertEquals(1, folder.selectedCalls)
            assertSame(RelayPublicationFolder.Result.Refused, prepared.publishRelay(first))
            assertEquals("resolved old candidate cannot issue again", 1, folder.selectedCalls)
            assertEquals(1, folder.listings); assertEquals(1, folder.inputOpens)
            assertArrayEquals(bytes, published(prepared.publishRelay(second)).readBytes())
            assertEquals("first", File(folder.directory, "received.bin").readText())
            assertEquals("raced sentinel", File(folder.directory, first.name).readText())
            assertEquals(2, folder.selectedCalls); assertEquals(1, folder.listings)
        }
    }

    @Test(timeout = 10_000) fun unownedPreparedInstanceCannotChoosePublishOrAbandonOwnedPartial() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            val value = incoming(folder, bytes)
            val unowned = value.PreparedPublication(mutableSetOf())
            assertNull("constructor is not prepared ownership", unowned.nextCandidate())
            assertSame(RelayPublicationFolder.Result.Refused, unowned.publishRelay(FileInbox.PublicationCandidate("received.bin")))
            assertSame(FileInbox.RelayAbandon.Unknown, unowned.abandon())
            assertEquals("unowned wrapper cannot delete the live incoming partial", 0, folder.deletes)
            assertEquals(0, folder.totalPublications)
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            assertArrayEquals(bytes, published(prepared.publishRelay(candidate(prepared))).readBytes())
        }
    }

    @Test(timeout = 10_000) fun mismatchedCandidateCannotIssueOrStealCurrentAttempt() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            val first = incoming(folder, bytes, name = "shared.bin")
            val second = incoming(folder, bytes, name = "shared.bin")
            val a = ready(first.prepareRelayFinish(sha(bytes)))
            val b = ready(second.prepareRelayFinish(sha(bytes)))
            val exact = candidate(a)
            assertSame(RelayPublicationFolder.Result.Refused, a.publishRelay(candidate(b)))
            assertEquals(0, folder.selectedCalls)
            assertSame("wrong candidate does not steal original", exact, a.nextCandidate())
            assertArrayEquals(bytes, published(a.publishRelay(exact)).readBytes())
            assertSame(FileInbox.RelayAbandon.Removed, second.abandonRelay())
        }
    }

    @Test(timeout = 10_000) fun unsupportedBackendIsPurelyDetectableAndNeverAdaptedThroughLegacyPublish() {
        val real = DirectoryFolder(temp.newFolder())
        var touches = 0
        val unsupported = object : InboxFolder by real {
            override fun names(): Set<String> { touches++; return real.names() }
            override fun partials(): List<InboxFolder.Partial> { touches++; return real.partials() }
            override fun publish(partial: InboxFolder.Partial, name: String): Received? { touches++; return real.publish(partial, name) }
        }
        val inbox = FileInbox(unsupported)
        assertFalse(inbox.relayPublicationSupported())
        assertEquals("capability inspection does no IO", 0, touches)
        assertTrue(FileInbox(real).relayPublicationSupported())
        val value = checkNotNull(inbox.beginRelay("received.bin", 0).incoming)
        val before = touches
        assertSame(FileInbox.RelayAbandon.Unknown, failed(value.prepareRelayFinish(sha(byteArrayOf()))))
        assertEquals("unsupported legacy list cannot certify selected absence", before, touches)
    }

    @Test(timeout = 10_000) fun knownRefusalNeverRetriesOrChoosesAnotherName() {
        TrackedFolder(temp.newFolder()).use { folder ->
            folder.selected = { _, _ -> RelayPublicationFolder.Result.Refused }
            val value = incoming(folder, byteArrayOf(7))
            val prepared = ready(value.prepareRelayFinish(sha(byteArrayOf(7))))
            val exact = candidate(prepared)
            assertSame(RelayPublicationFolder.Result.Refused, prepared.publishRelay(exact))
            assertNull(prepared.nextCandidate())
            assertSame(RelayPublicationFolder.Result.Refused, prepared.publishRelay(exact))
            assertEquals("noncollision refuses without retry", 1, folder.selectedCalls)
            assertSame(FileInbox.RelayAbandon.Removed, value.abandonRelay())
            assertTrue(folder.directory.list()!!.isEmpty())
        }
    }

    @Test(timeout = 10_000) fun unknownIssuedPublicationNeverDeletesPossiblyRenamedIdentity() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            folder.deletePublishedIdentity = File(folder.directory, "received.bin")
            folder.selected = { partial, name ->
                assertTrue(folder.real.publishRelay(partial, name) is RelayPublicationFolder.Result.Published)
                RelayPublicationFolder.Result.Unknown
            }
            val value = incoming(folder, bytes)
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            val exact = candidate(prepared)
            assertSame(RelayPublicationFolder.Result.Unknown, prepared.publishRelay(exact))
            assertNull(prepared.nextCandidate())
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertSame(RelayPublicationFolder.Result.Unknown, prepared.publishRelay(exact))
            assertEquals("issued uncertainty cannot blindly delete a provider identity", 0, folder.deletes)
            assertEquals("no issued unknown retry", 1, folder.selectedCalls)
            assertArrayEquals(bytes, File(folder.directory, "received.bin").readBytes())
        }
    }

    @Test(timeout = 10_000) fun backendExceptionAfterIssueIsUnknownWithoutCleanupOrRetry() {
        TrackedFolder(temp.newFolder()).use { folder ->
            folder.selected = { partial, name ->
                assertTrue(folder.real.publishRelay(partial, name) is RelayPublicationFolder.Result.Published)
                throw IOException("owned issued operation uncertainty after actual move")
            }
            val value = incoming(folder, byteArrayOf(7))
            val prepared = ready(value.prepareRelayFinish(sha(byteArrayOf(7))))
            val exact = candidate(prepared)
            assertSame(RelayPublicationFolder.Result.Unknown, prepared.publishRelay(exact))
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertSame(RelayPublicationFolder.Result.Unknown, prepared.publishRelay(exact))
            assertEquals(0, folder.deletes); assertEquals(1, folder.selectedCalls)
            assertArrayEquals(byteArrayOf(7), File(folder.directory, "received.bin").readBytes())
        }
    }

    @Test(timeout = 10_000) fun deleteAndPresenceObservationFailuresStayUncertainWithoutRetry() {
        for (deletion in listOf(false, true)) TrackedFolder(temp.newFolder()).use { folder ->
            val value = incoming(folder, byteArrayOf(7))
            folder.failDelete = deletion; folder.failPartialListing = !deletion
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            val deletes = folder.deletes; val lists = folder.partialListings; val observations = folder.presenceObservations
            folder.failDelete = false; folder.failPartialListing = false
            assertSame("uncertain cleanup is not silently retried", FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertEquals(deletes, folder.deletes); assertEquals(lists, folder.partialListings); assertEquals(observations, folder.presenceObservations)
            if (deletion) {
                val partial = folder.directory.listFiles()!!.single { FileInbox.isPartial(it.name) }
                assertTrue(partial.setLastModified(1))
                FileInbox(folder.real, clock = { 3 * FileInbox.STALE_MS }).sweep()
                assertTrue("unresolved owned partial stays registered live", partial.exists())
            }
        }
    }

    @Test(timeout = 10_000) fun indeterminatePresenceNeverBecomesKnownCleanupEvenWhenDeleteReturns() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val value = incoming(folder, byteArrayOf(7))
            folder.indeterminatePresence = true
            assertSame("indeterminate is not observed absence", FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertEquals(1, folder.presenceObservations)
            assertTrue("real fixture deletion happened but backend certainty is still required", folder.directory.list()!!.isEmpty())
            folder.indeterminatePresence = false
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertEquals("no blind certainty refresh/retry", 1, folder.presenceObservations)
        }
    }

    @Test(timeout = 10_000) fun duplicatePrepareAndAbandonAfterKnownPublicationPreserveFinalContent() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            val value = incoming(folder, bytes)
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            val exact = candidate(prepared)
            assertSame(FileInbox.RelayPreparation.Unavailable, value.prepareRelayFinish(sha(bytes)))
            assertSame(exact, prepared.nextCandidate())
            val kept = published(prepared.publishRelay(exact))
            assertSame(FileInbox.RelayPreparation.Unavailable, value.prepareRelayFinish(sha(bytes)))
            val outcome = value.abandonRelay()
            assertTrue(outcome is FileInbox.RelayAbandon.Published)
            assertSame(kept, (outcome as FileInbox.RelayAbandon.Published).received)
            assertSame(kept, published(prepared.publishRelay(exact)))
            assertArrayEquals(bytes, kept.readBytes())
            assertEquals(0, folder.deletes); assertEquals(1, folder.inputOpens); assertEquals(1, folder.selectedCalls)
        }
    }

    @Test(timeout = 10_000) fun preparedLivePartialCannotBeSweptByAnotherInbox() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val value = incoming(folder, byteArrayOf(7))
            val prepared = ready(value.prepareRelayFinish(sha(byteArrayOf(7))))
            val partial = folder.directory.listFiles()!!.single()
            assertTrue(partial.setLastModified(1))
            FileInbox(folder.real, clock = { 3 * FileInbox.STALE_MS }).sweep()
            assertTrue("prepared ownership remains live until resolved", partial.exists())
            assertArrayEquals(byteArrayOf(7), published(prepared.publishRelay(candidate(prepared))).readBytes())
        }
    }

    @Test(timeout = 10_000) fun directoryRefusesForeignPartialAndEscapingNameButClassifiesKnownCollision() {
        val firstDir = temp.newFolder(); val secondDir = temp.newFolder()
        val first = DirectoryFolder(firstDir); val second = DirectoryFolder(secondDir)
        val partial = checkNotNull(first.createPartial(FileInbox.PART_PREFIX + "0123456789abcdef"))
        partial.output().use { it.write(7) }
        assertSame(RelayPublicationFolder.PartialPresence.PRESENT, first.relayPartialPresence(partial))
        val alias = DirectoryFolder(firstDir)
        assertSame(RelayPublicationFolder.PartialPresence.UNKNOWN, alias.relayPartialPresence(partial))
        assertSame(RelayPublicationFolder.Result.Refused, alias.publishRelay(partial, "alias.bin"))
        assertSame(RelayPublicationFolder.PartialPresence.UNKNOWN, second.relayPartialPresence(partial))
        assertSame(RelayPublicationFolder.Result.Refused, second.publishRelay(partial, "foreign.bin"))
        assertSame(RelayPublicationFolder.Result.Refused, first.publishRelay(partial, "../escape.bin"))
        File(firstDir, "keep.bin").writeText("original")
        assertSame(RelayPublicationFolder.Result.Collision, first.publishRelay(partial, "keep.bin"))
        assertEquals("original", File(firstDir, "keep.bin").readText())
        assertTrue(firstDir.list()!!.any(FileInbox::isPartial))
        assertTrue(secondDir.list()!!.isEmpty())
        partial.delete()
        assertSame(RelayPublicationFolder.PartialPresence.ABSENT, first.relayPartialPresence(partial))
    }

    @Test(timeout = 10_000) fun allHundredTakenCandidatesExhaustWithoutAnotherListingOrPublication() {
        TrackedFolder(temp.newFolder()).use { folder ->
            for (number in 1..FileInbox.MAX_COPIES) {
                val name = if (number == 1) "received.bin" else "received ($number).bin"
                File(folder.directory, name).writeText("sentinel-$number")
            }
            val value = incoming(folder, byteArrayOf(7))
            val prepared = ready(value.prepareRelayFinish(sha(byteArrayOf(7))))
            assertNull(prepared.nextCandidate())
            assertEquals(1, folder.listings); assertEquals(0, folder.totalPublications)
            assertSame(FileInbox.RelayAbandon.Removed, value.abandonRelay())
            assertEquals(FileInbox.MAX_COPIES, folder.directory.list()!!.size)
            assertEquals("sentinel-100", File(folder.directory, "received (100).bin").readText())
        }
    }

    @Test(timeout = 10_000) fun longOriginalUsesExactExistingNumberedSuffixAndPreservesSentinel() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val original = "x".repeat(96) + ".bin"
            assertEquals(100, original.length)
            File(folder.directory, original).writeText("original")
            for (number in 2 until FileInbox.MAX_COPIES) File(folder.directory, "${"x".repeat(96)} ($number).bin").writeText("taken-$number")
            val value = incoming(folder, byteArrayOf(7), name = original)
            val prepared = ready(value.prepareRelayFinish(sha(byteArrayOf(7))))
            val exact = candidate(prepared)
            assertEquals("x".repeat(96) + " (100).bin", exact.name)
            assertEquals("existing generator keeps the exact100th suffix", 106, exact.name.length)
            assertArrayEquals(byteArrayOf(7), published(prepared.publishRelay(exact)).readBytes())
            assertEquals("original", File(folder.directory, original).readText())
        }
    }

    @Test(timeout = 10_000) fun invalidDigestExtraInputZeroReadAndOverCapCannotPrepareOrPublish() {
        for (mode in 0..3) TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = if (mode == 3) ByteArray(65_537) { 7 } else byteArrayOf(7)
            val value = incoming(folder, bytes)
            if (mode == 1) folder.directory.listFiles()!!.single().appendBytes(byteArrayOf(8))
            if (mode == 2) folder.transform = { actual -> object : FilterInputStream(actual) {
                private var zero = true
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    if (zero) { zero = false; return 0 }
                    return super.read(bytes, offset, length)
                }
            } }
            val expected = when (mode) { 0 -> ByteArray(31); 1 -> sha(byteArrayOf(7, 8)); else -> sha(bytes) }
            assertSame(FileInbox.RelayAbandon.Removed, failed(value.prepareRelayFinish(expected)))
            assertEquals(0, folder.totalPublications); assertEquals(0, folder.listings)
            assertTrue(folder.directory.list()!!.isEmpty())
        }
    }

    @Test(timeout = 10_000) fun reentrantBackendCannotIssueTheSameCandidateTwice() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            val value = incoming(folder, bytes)
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            val exact = candidate(prepared)
            var nested: RelayPublicationFolder.Result? = null
            folder.selected = { partial, name ->
                if (folder.selectedCalls == 1) {
                    nested = prepared.publishRelay(exact)
                    folder.real.publishRelay(partial, name)
                } else RelayPublicationFolder.Result.Refused
            }
            assertArrayEquals(bytes, published(prepared.publishRelay(exact)).readBytes())
            assertSame("issued ownership is unknown during backend callback", RelayPublicationFolder.Result.Unknown, nested)
            assertEquals("one backend issuance even under reentrant callback", 1, folder.selectedCalls)
        }
    }

    @Test(timeout = 10_000) fun mismatchedBackendPublishedNameStaysUnknownAndNeverDeletesIdentity() {
        TrackedFolder(temp.newFolder()).use { folder ->
            folder.selected = { _, _ -> RelayPublicationFolder.Result.Published(Received("wrong.bin", "owned:fixture") { byteArrayOf(7).inputStream() }) }
            val value = incoming(folder, byteArrayOf(7))
            val prepared = ready(value.prepareRelayFinish(sha(byteArrayOf(7))))
            assertSame(RelayPublicationFolder.Result.Unknown, prepared.publishRelay(candidate(prepared)))
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertEquals(0, folder.deletes); assertEquals(1, folder.selectedCalls)
        }
    }

    @Test(timeout = 10_000) fun directoryNullNamingSnapshotRefusesBeforePreparedWithoutLegacyFallback() {
        val ownedDirectory = temp.newFolder()
        var attemptedListings = 0
        // Controlled File adapter input into the actual DirectoryFolder implementation; no OS failure claim.
        val unavailableList = object : File(ownedDirectory.path) {
            override fun list(): Array<String>? { attemptedListings++; return null }
        }
        val folder = DirectoryFolder(unavailableList)
        assertEquals("legacy unavailable-list behavior stays unchanged", emptySet<String>(), folder.names())
        assertEquals(1, attemptedListings)
        assertNull("selected unavailable snapshot remains explicit", folder.relayNames())
        assertEquals(2, attemptedListings)
        val value = incoming(folder, byteArrayOf(7))
        attemptedListings = 0 // Isolate preparation from unchanged begin/sweep behavior.
        assertSame(FileInbox.RelayAbandon.Removed, failed(value.prepareRelayFinish(sha(byteArrayOf(7)))))
        assertEquals("exactly one selected listing attempt and no legacy fallback", 1, attemptedListings)
        assertTrue("failed naming preparation publishes nothing and removes only its partial", ownedDirectory.list()!!.isEmpty())
        assertSame(FileInbox.RelayPreparation.Unavailable, value.prepareRelayFinish(sha(byteArrayOf(7))))
        assertSame(FileInbox.RelayAbandon.Removed, value.abandonRelay())
        assertEquals("no hidden retry after refused snapshot", 1, attemptedListings)
    }

    @Test(timeout = 10_000) fun selectedWritesZeroAnd65536ReportActualProgressBeforeVerifiedPublication() {
        for (size in listOf(0, 65_536)) TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = ByteArray(size) { (it % 251).toByte() }
            val value = checkNotNull(FileInbox(folder).beginRelay("written.bin", size.toLong()).incoming)
            if (size == 0) assertEquals(0L, streamWritten(value.writeRelay(0, bytes)))
            else {
                val half = size / 2
                assertEquals(half.toLong(), streamWritten(value.writeRelay(0, bytes, half)))
                assertEquals(half.toLong(), value.written)
                assertEquals(size.toLong(), streamWritten(value.writeRelay(half.toLong(), bytes.copyOfRange(half, size))))
            }
            assertEquals(size.toLong(), value.written)
            assertEquals(if (size == 0) 1 else 2, folder.writes)
            assertEquals(size, folder.outputBytes)
            assertEquals("stream progress is not publication", 0, folder.totalPublications)
            assertEquals(0, folder.listings); assertEquals(0, folder.inputOpens)
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            assertEquals(1, folder.retiredOutputs)
            assertArrayEquals(bytes, published(prepared.publishRelay(candidate(prepared))).readBytes())
            assertEquals(1, folder.listings); assertEquals(1, folder.selectedCalls)
        }
    }

    @Test(timeout = 10_000) fun selectedPartialWriteFailureClosesAndRemovesWithoutFalseAdvanceOrSentinelLoss() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val sentinel = File(folder.directory, "keep.srm").also { it.writeText("original") }
            val value = checkNotNull(FileInbox(folder).beginRelay("broken.bin", 6).incoming)
            assertEquals(2L, streamWritten(value.writeRelay(0, byteArrayOf(1, 2))))
            folder.failWriteAfter = 1
            var closeReentry: FileInbox.RelayWrite? = null
            folder.beforeClose = { closeReentry = value.writeRelay(Long.MAX_VALUE, byteArrayOf(8), -1) }
            assertSame(FileInbox.RelayAbandon.Removed, writeRefused(value.writeRelay(2, byteArrayOf(3, 4, 5, 6))))
            assertSame("terminal ownership is installed before actual close", FileInbox.RelayWrite.Unavailable, closeReentry)
            assertEquals("failed output never advances beyond prior completed writes", 2L, value.written)
            assertEquals("fixture performed one real prefix before refusal", 3, folder.outputBytes)
            assertEquals(2, folder.writes); assertEquals(1, folder.closes); assertEquals(1, folder.retiredOutputs)
            assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            assertEquals(setOf("keep.srm"), folder.directory.list()!!.toSet())
            assertEquals("original", sentinel.readText())
            assertEquals(0, folder.listings); assertEquals(0, folder.inputOpens); assertEquals(0, folder.totalPublications)
            assertSame(FileInbox.RelayWrite.Unavailable, value.writeRelay(2, byteArrayOf(8)))
            assertSame(FileInbox.RelayAbandon.Removed, value.abandonRelay())
            assertEquals("terminal refusal is never silently retried", 2, folder.writes)
            assertEquals(1, folder.closes); assertEquals(1, folder.deletes)
        }
    }

    @Test(timeout = 10_000) fun selectedWriteCleanupCloseDeleteAndPresenceUncertaintyStaysOwned() {
        for (fault in listOf("close", "delete", "present", "unknown", "observer")) TrackedFolder(temp.newFolder()).use { folder ->
            val sentinel = File(folder.directory, "keep.srm").also { it.writeText("original") }
            val value = checkNotNull(FileInbox(folder).beginRelay("broken.bin", 2).incoming)
            folder.failWriteAfter = 1
            folder.failClose = fault == "close"
            folder.failDelete = fault == "delete"
            folder.retainPartialOnDelete = fault == "present"
            folder.indeterminatePresence = fault == "unknown"
            folder.failPartialListing = fault == "observer"
            assertSame("uncertain selected write cleanup remains Unknown: $fault", FileInbox.RelayAbandon.Unknown,
                writeRefused(value.writeRelay(0, byteArrayOf(1, 2))))
            assertEquals(0L, value.written); assertEquals(1, folder.outputBytes)
            assertEquals(1, folder.writes); assertEquals(1, folder.closes)
            assertEquals("real delegate retires even when close reports failure", 1, folder.retiredOutputs)
            assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            folder.failClose = false; folder.failDelete = false; folder.retainPartialOnDelete = false
            folder.indeterminatePresence = false; folder.failPartialListing = false
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertSame(FileInbox.RelayWrite.Unavailable, value.writeRelay(0, byteArrayOf(7)))
            assertEquals("uncertain cleanup has no blind retry", 1, folder.deletes)
            assertEquals(1, folder.closes); assertEquals(1, folder.presenceObservations)
            if (fault == "present" || fault == "delete") {
                val partial = folder.directory.listFiles()!!.single { FileInbox.isPartial(it.name) }
                assertTrue(partial.setLastModified(1))
                FileInbox(folder.real, clock = { 3 * FileInbox.STALE_MS }).sweep()
                assertTrue("unresolved failed-write partial remains registered live", partial.exists())
            }
            assertEquals("original", sentinel.readText())
            assertEquals(0, folder.listings); assertEquals(0, folder.inputOpens); assertEquals(0, folder.totalPublications)
        }
    }

    @Test(timeout = 10_000) fun selectedInvalidRangesRefuseBeforeStreamWriteAndPreserveOriginalContent() {
        data class Invalid(val size: Long, val offset: Long, val length: Int, val prefill: Boolean = false)
        val cases = listOf(Invalid(2, 1, 1), Invalid(2, Long.MAX_VALUE, 1), Invalid(2, Long.MIN_VALUE, 1),
            Invalid(2, 0, -1), Invalid(2, 0, 3), Invalid(2, 0, Int.MAX_VALUE), Invalid(0, 0, 1),
            Invalid(1, 0, 2), Invalid(65_537, 0, 1), Invalid(1, 1, 1, prefill = true))
        for (invalid in cases) TrackedFolder(temp.newFolder()).use { folder ->
            val sentinel = File(folder.directory, "keep.srm").also { it.writeText("original") }
            val value = checkNotNull(FileInbox(folder).beginRelay("invalid.bin", invalid.size).incoming)
            if (invalid.prefill) assertEquals(1L, streamWritten(value.writeRelay(0, byteArrayOf(1))))
            val before = folder.writes
            assertSame(FileInbox.RelayAbandon.Removed,
                writeRefused(value.writeRelay(invalid.offset, byteArrayOf(7, 8), invalid.length)))
            assertEquals("invalid selected input issues no stream write", before, folder.writes)
            assertEquals(if (invalid.prefill) 1L else 0L, value.written)
            assertEquals(1, folder.closes); assertEquals(1, folder.retiredOutputs)
            assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            assertEquals(setOf("keep.srm"), folder.directory.list()!!.toSet())
            assertEquals("original", sentinel.readText())
            assertEquals(0, folder.listings); assertEquals(0, folder.inputOpens); assertEquals(0, folder.totalPublications)
            assertSame(FileInbox.RelayWrite.Unavailable, value.writeRelay(0, byteArrayOf(7)))
            assertEquals(before, folder.writes)
        }
    }

    @Test(timeout = 10_000) fun selectedWritesAfterPreparationAndPublicationNeverStealExistingResult() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            val value = checkNotNull(FileInbox(folder).beginRelay("kept.bin", 1).incoming)
            assertEquals(1L, streamWritten(value.writeRelay(0, bytes)))
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            val exact = candidate(prepared)
            assertSame("ended ownership precedes even invalid input", FileInbox.RelayWrite.Unavailable,
                value.writeRelay(Long.MAX_VALUE, byteArrayOf(8), -1))
            assertSame(exact, prepared.nextCandidate())
            assertEquals(1, folder.writes); assertEquals(1, folder.closes); assertEquals(0, folder.deletes)
            val kept = published(prepared.publishRelay(exact))
            assertSame(FileInbox.RelayWrite.Unavailable, value.writeRelay(1, byteArrayOf(9)))
            val outcome = value.abandonRelay()
            assertTrue(outcome is FileInbox.RelayAbandon.Published)
            assertSame(kept, (outcome as FileInbox.RelayAbandon.Published).received)
            assertSame(kept, published(prepared.publishRelay(exact)))
            assertArrayEquals(bytes, kept.readBytes())
            assertEquals(1, folder.writes); assertEquals(1, folder.closes); assertEquals(0, folder.deletes)
            assertEquals(1, folder.inputOpens); assertEquals(1, folder.listings); assertEquals(1, folder.selectedCalls)
        }
    }

    @Test(timeout = 10_000) fun selectedWritePreservesLegacyFailedWriteTerminalAmbiguity() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val value = checkNotNull(FileInbox(folder).beginRelay("legacy.bin", 2).incoming)
            folder.failWriteAfter = 1
            assertFalse("legacy failed-write behavior stays unchanged", value.write(0, byteArrayOf(1, 2)))
            assertEquals(0L, value.written); assertEquals(1, folder.writes); assertEquals(1, folder.outputBytes)
            assertEquals(1, folder.closes); assertEquals(1, folder.retiredOutputs); assertEquals(1, folder.deletes)
            assertTrue("legacy cleanup boolean is not a selected ownership certificate", value.relayCleanupComplete())
            assertSame(FileInbox.RelayWrite.Unavailable, value.writeRelay(0, byteArrayOf(8)))
            assertSame(FileInbox.RelayAbandon.Unknown, value.abandonRelay())
            assertSame(FileInbox.RelayPreparation.Unavailable, value.prepareRelayFinish(sha(byteArrayOf(1, 2))))
            assertEquals(1, folder.writes); assertEquals(1, folder.closes); assertEquals(1, folder.deletes)
            assertEquals("selected path never reobserves ambiguous legacy ownership", 0, folder.presenceObservations)
            assertEquals(0, folder.listings); assertEquals(0, folder.inputOpens); assertEquals(0, folder.totalPublications)
            assertTrue(folder.directory.list()!!.isEmpty())
        }
    }

    @Test(timeout = 10_000) fun selectedBeginPreparationAndStaticRefusalPerformNoBackendIo() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val inbox = FileInbox(folder)
            val canceled = inbox.prepareRelayBegin("ready.bin", 1)
            val invalid = listOf(inbox.prepareRelayBegin("", 1), inbox.prepareRelayBegin("bad.bin", -1),
                inbox.prepareRelayBegin("large.bin", 65_537), FileInbox(folder, maxSize = 0).prepareRelayBegin("limited.bin", 1))
            val unsupported = FileInbox(object : InboxFolder by folder {}).prepareRelayBegin("unsupported.bin", 1)
            assertEquals(0, folder.creations); assertEquals(0, folder.partialListings); assertEquals(0, folder.freeCalls)
            assertSame(FileInbox.RelayBeginResult.Refused, canceled.settle())
            assertSame(FileInbox.RelayBeginResult.Unavailable, canceled.begin())
            for (attempt in invalid + unsupported) {
                assertSame(FileInbox.RelayBeginResult.Refused, attempt.begin())
                assertSame(FileInbox.RelayBeginResult.Refused, attempt.settle())
                assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
            }
            assertEquals(0, folder.creations); assertEquals(0, folder.partialListings); assertEquals(0, folder.freeCalls)
            assertEquals(0, folder.outputOpens); assertEquals(0, folder.deletes); assertEquals(0, folder.presenceObservations)
        }
    }

    @Test(timeout = 10_000) fun selectedBeginPrecreateFailureIsRefusedWithoutClaimingObservedCleanup() {
        for (fault in listOf("space", "free", "sweep")) TrackedFolder(temp.newFolder()).use { folder ->
            File(folder.directory, "keep.srm").writeText("original")
            folder.freeOverride = if (fault == "space") 0 else null
            folder.freeFailure = if (fault == "free") IOException("owned free-space failure") else null
            folder.sweepFailure = if (fault == "sweep") IOException("owned sweep failure") else null
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
            assertSame(FileInbox.RelayBeginResult.Refused, attempt.begin())
            assertSame(FileInbox.RelayBeginResult.Refused, attempt.settle())
            assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
            assertEquals(0, folder.creations); assertEquals(0, folder.outputOpens)
            assertEquals(0, folder.deletes); assertEquals(0, folder.presenceObservations)
            assertEquals("original", File(folder.directory, "keep.srm").readText())
            assertEquals(setOf("keep.srm"), folder.directory.list()!!.toSet())
        }
    }

    @Test(timeout = 10_000) fun selectedBeginNullOrThrowingCreateRetainsUnknownOwnerWithoutGuessingIdentity() {
        for (mode in listOf("null", "throw", "created-null", "created-throw", "mismatch", "unreadable"))
            TrackedFolder(temp.newFolder()).use { folder ->
                folder.creationMode = if (mode in listOf("mismatch", "unreadable")) "normal" else mode
                folder.identityMode = if (mode in listOf("mismatch", "unreadable")) mode else "normal"
                val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
                val failed = beginFailed(attempt.begin())
                assertSame(attempt, failed.owner)
                assertSame("unreturned or unverified identity is not known cleanup: $mode", FileInbox.RelayAbandon.Unknown, failed.cleanup)
                when (mode) {
                    "throw", "created-throw" -> assertSame(folder.creationFailure, failed.cause)
                    "unreadable" -> assertSame(folder.identityFailure, failed.cause)
                    else -> assertNull(failed.cause)
                }
                assertEquals(1, folder.creations); assertEquals(0, folder.outputOpens)
                assertEquals(0, folder.deletes); assertEquals(0, folder.presenceObservations); assertEquals(0, folder.listings)
                assertSame(failed, attempt.settle())
                assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
                val partial = folder.directory.listFiles()!!.singleOrNull()
                if (partial != null) {
                    assertTrue(partial.setLastModified(1))
                    FileInbox(folder.real, clock = { 3 * FileInbox.STALE_MS }).sweep()
                    assertTrue("unresolved requested partial remains live", partial.exists())
                }
                assertEquals(1, folder.creations); assertEquals(0, folder.outputOpens); assertEquals(0, folder.deletes)
            }
    }

    @Test(timeout = 10_000) fun selectedBeginUnreturnedOutputRemainsUnknownDespiteObservedPartialAbsence() {
        val folder = TrackedFolder(temp.newFolder())
        folder.use {
            folder.hiddenOutputFailure = true // Owned memory stream witness, not an OS-descriptor leak claim.
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
            val failed = beginFailed(attempt.begin())
            assertSame(attempt, failed.owner); assertSame(folder.outputFailure, failed.cause)
            assertSame("absence cannot establish unreturned stream closure", FileInbox.RelayAbandon.Unknown, failed.cleanup)
            assertEquals(1, folder.outputOpens); assertEquals(0, folder.closes); assertEquals(0, folder.retiredOutputs)
            assertFalse("product has no handle to the deliberately hidden output", folder.hiddenOutputRetired)
            assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            assertTrue("real owned partial absence was observed", folder.directory.list()!!.isEmpty())
            assertSame(failed, attempt.settle()); assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
            assertEquals(1, folder.outputOpens); assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
        }
        assertTrue("fixture independently retires hidden memory output", folder.hiddenOutputRetired)
    }

    @Test(timeout = 10_000) fun selectedBeginReturnedOutputAssemblyFailureClosesExactStreamAndRemovesOwnedPartial() {
        TrackedFolder(temp.newFolder()).use { folder ->
            File(folder.directory, "keep.srm").writeText("original")
            folder.failAssembly = true
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
            val nested = ArrayList<FileInbox.RelayBeginResult>()
            folder.beforeClose = { nested += attempt.begin(); nested += attempt.settle() }
            val failed = beginFailed(attempt.begin())
            assertSame(attempt, failed.owner); assertSame(folder.assemblyFailure, failed.cause)
            assertEquals(1, folder.outputOpens); assertEquals(1, folder.closes); assertEquals(1, folder.retiredOutputs)
            assertSame(FileInbox.RelayAbandon.Removed, failed.cleanup)
            assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            assertEquals(listOf(FileInbox.RelayBeginResult.Unavailable, FileInbox.RelayBeginResult.Unavailable), nested)
            assertSame(failed, attempt.settle()); assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
            assertEquals(1, folder.closes); assertEquals(1, folder.deletes)
            assertEquals(setOf("keep.srm"), folder.directory.list()!!.toSet())
            assertEquals("original", File(folder.directory, "keep.srm").readText())
        }
    }

    @Test(timeout = 10_000) fun selectedBeginCleanupUncertaintyRetainsOwnerAndNeverRetries() {
        for (fault in listOf("close", "delete", "present", "unknown", "observer")) TrackedFolder(temp.newFolder()).use { folder ->
            folder.failAssembly = true
            folder.failClose = fault == "close"; folder.failDelete = fault == "delete"
            folder.retainPartialOnDelete = fault == "present"; folder.indeterminatePresence = fault == "unknown"
            // Initial sweep must remain valid; inject observation failure only after the output has returned.
            folder.afterOutputIdentity = { folder.failPartialListing = fault == "observer" }
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
            val failed = beginFailed(attempt.begin())
            assertSame(attempt, failed.owner); assertSame(folder.assemblyFailure, failed.cause)
            assertSame("setup close/delete/presence uncertainty remains owned: $fault", FileInbox.RelayAbandon.Unknown, failed.cleanup)
            assertEquals(1, folder.outputOpens); assertEquals(1, folder.closes); assertEquals(1, folder.retiredOutputs)
            assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            assertEquals(if (fault in listOf("close", "delete", "observer")) 1 else 0, folder.assemblyFailure.suppressed.size)
            folder.failClose = false; folder.failDelete = false; folder.retainPartialOnDelete = false
            folder.indeterminatePresence = false; folder.failPartialListing = false
            assertSame(failed, attempt.settle()); assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
            assertEquals(1, folder.closes); assertEquals(1, folder.deletes); assertEquals(1, folder.presenceObservations)
            val partial = folder.directory.listFiles()!!.singleOrNull()
            if (partial != null) {
                assertTrue(partial.setLastModified(1))
                FileInbox(folder.real, clock = { 3 * FileInbox.STALE_MS }).sweep()
                assertTrue("uncertain setup stays registered live", partial.exists())
            }
        }
    }

    @Test(timeout = 10_000) fun selectedBeginLiveRegistrationProtectsPartialWhileOutputIsHeld() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            folder.beforeOutput = { entered.countDown(); check(release.await(3, TimeUnit.SECONDS)) { "owned output gate expired" } }
            folder.observeSweepDeletes = true
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
            withHeldBegin(attempt, entered, release) { awaitResult ->
                val partial = folder.directory.listFiles()!!.single()
                assertTrue(partial.setLastModified(1))
                FileInbox(folder, clock = { 3 * FileInbox.STALE_MS }).sweep()
                assertEquals("held setup must exclude sweep delete attempts", 0, folder.sweepDeleteAttempts)
                assertTrue("actual held-startup partial survives", partial.exists())
                val value = opened(awaitResult())
                assertEquals(1L, streamWritten(value.writeRelay(0, byteArrayOf(7))))
            }
        }
    }

    @Test(timeout = 10_000) fun selectedBeginRegistrationTransferHasNoGapBeforeIncomingOwnsPartial() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            folder.afterOutputIdentity = { entered.countDown(); check(release.await(3, TimeUnit.SECONDS)) { "owned registration gate expired" } }
            folder.observeSweepDeletes = true
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", 1)
            withHeldBegin(attempt, entered, release) { awaitResult ->
                val partial = folder.directory.listFiles()!!.single()
                assertTrue(partial.setLastModified(1))
                FileInbox(folder, clock = { 3 * FileInbox.STALE_MS }).sweep()
                assertEquals("setup registration survives until actual Incoming init", 0, folder.sweepDeleteAttempts)
                assertTrue(partial.exists())
                val value = opened(awaitResult())
                FileInbox(folder, clock = { 3 * FileInbox.STALE_MS }).sweep()
                assertEquals("Incoming owns live protection after transfer", 0, folder.sweepDeleteAttempts)
                assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.settle())
                val bytes = byteArrayOf(7)
                assertEquals(1L, streamWritten(value.writeRelay(0, bytes)))
                val prepared = ready(value.prepareRelayFinish(sha(bytes)))
                assertArrayEquals(bytes, published(prepared.publishRelay(candidate(prepared))).readBytes())
            }
        }
    }

    @Test(timeout = 10_000) fun selectedBeginZeroAnd65536OpenOnceAndTransferOnlyToExactIncoming() {
        for (size in listOf(0, 65_536)) TrackedFolder(temp.newFolder()).use { folder ->
            val attempt = FileInbox(folder).prepareRelayBegin("received.bin", size.toLong())
            val nested = ArrayList<FileInbox.RelayBeginResult>()
            folder.beforeCreate = { nested += attempt.begin(); nested += attempt.settle() }
            folder.beforeOutput = { nested += attempt.begin(); nested += attempt.settle() }
            val value = opened(attempt.begin())
            assertEquals("reentrant issued operations cannot steal setup", List(4) { FileInbox.RelayBeginResult.Unavailable }, nested)
            assertEquals(1, folder.creations); assertEquals(1, folder.outputOpens)
            assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.begin())
            assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.settle())
            assertEquals(0, folder.closes); assertEquals(0, folder.deletes)
            val bytes = ByteArray(size) { (it % 251).toByte() }
            assertEquals(size.toLong(), streamWritten(value.writeRelay(0, bytes)))
            val prepared = ready(value.prepareRelayFinish(sha(bytes)))
            val kept = published(prepared.publishRelay(candidate(prepared)))
            assertArrayEquals(bytes, kept.readBytes())
            assertSame(FileInbox.RelayBeginResult.Unavailable, attempt.settle())
            assertEquals(1, folder.outputOpens); assertEquals(1, folder.closes); assertEquals(0, folder.deletes)
        }
    }

    @Test(timeout = 10_000) fun selectedBeginKeepsLegacyThreeArgumentSetupBehaviorAndUnknownCertificateSeparate() {
        TrackedFolder(temp.newFolder()).use { folder ->
            val bytes = byteArrayOf(7)
            val direct = checkNotNull(FileInbox(folder).begin("direct.bin", 1))
            assertEquals(1, folder.outputOpens)
            assertTrue(direct.write(0, bytes))
            assertArrayEquals(bytes, checkNotNull(direct.finish(sha(bytes))).readBytes())
            assertEquals(1, folder.outputOpens); assertEquals(1, folder.legacyCalls)
        }
        val legacyFolder = TrackedFolder(temp.newFolder())
        legacyFolder.use { folder ->
            folder.hiddenOutputFailure = true
            val legacy = FileInbox(folder).beginRelay("legacy.bin", 1)
            assertNull(legacy.incoming)
            assertFalse("historical legacy boolean behavior remains unchanged", legacy.cleanupError)
            assertEquals(1, folder.outputOpens); assertEquals(0, folder.closes)
            assertTrue(folder.directory.list()!!.isEmpty())
        }
        assertTrue(legacyFolder.hiddenOutputRetired)
        val selectedFolder = TrackedFolder(temp.newFolder())
        selectedFolder.use { folder ->
            folder.hiddenOutputFailure = true
            val attempt = FileInbox(folder).prepareRelayBegin("selected.bin", 1)
            val failed = beginFailed(attempt.begin())
            assertSame(attempt, failed.owner)
            assertSame("legacy cleanupError=false cannot certify selected cleanup", FileInbox.RelayAbandon.Unknown, failed.cleanup)
            assertTrue(folder.directory.list()!!.isEmpty())
            assertEquals(1, folder.outputOpens); assertEquals(0, folder.closes)
        }
        assertTrue(selectedFolder.hiddenOutputRetired)
    }
}
