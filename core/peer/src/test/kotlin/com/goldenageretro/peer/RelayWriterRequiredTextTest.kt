/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.RelayWriter
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Additive prepared required-text tests; every original V3 and702V1 test stays unchanged. */
class RelayWriterRequiredTextTest {
    private fun refusal(action: () -> Unit): Throwable {
        try { action() } catch (problem: Throwable) { return problem }
        throw AssertionError("expected refusal")
    }
    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2_800)
        while (!condition()) { assertTrue(what, System.nanoTime() < until); Thread.sleep(5) }
    }
    private class Frames {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val sent = CopyOnWriteArrayList<String>()
        @Volatile var stopped = false
        @Volatile var releaseOnAbort = true
        @Volatile var acceptLate = false
        fun emit(text: String) {
            entered.countDown()
            var interrupted = false
            while (true) try { release.await(); break } catch (_: InterruptedException) { interrupted = true }
            if (interrupted) Thread.currentThread().interrupt()
            if (stopped && !acceptLate) throw IOException("owned frame aborted")
            sent += text
        }
        fun abort() { stopped = true; if (releaseOnAbort) release.countDown() }
        fun finish(writer: RelayWriter) { release.countDown(); writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test fun invalidPreparedTextRejectsStrictEncodingWithoutWriterOrQueue() {
        assertTrue(refusal { RelayWriter.prepareRequiredText("\uD800") } is IllegalArgumentException)
        assertTrue(refusal { RelayWriter.prepareRequiredText("x".repeat(RelayWriter.MAX_FRAME_BYTES + 1)) } is IllegalArgumentException)
        assertTrue(refusal { RelayWriter.prepareRequiredText("界".repeat(6_000)) } is IllegalArgumentException)
    }

    @Test(timeout = 8_000) fun submissionIsPromptAndReceiptWaitsForActualEmissionOutsideCallerMonitor() {
        val frames = Frames(); val monitor = Any()
        val writer = RelayWriter({ text -> synchronized(monitor) { frames.emit(text) } }, frames::abort)
        val submitted = AtomicReference<RelayWriter.RequiredTextReceipt>()
        val error = AtomicReference<Throwable>(); val completed = CountDownLatch(1)
        val waiter = Thread { try { writer.awaitRequiredText(submitted.get()); completed.countDown() } catch (t: Throwable) { error.set(t) } }.apply { isDaemon = true }
        try {
            submitted.set(synchronized(monitor) { writer.submitRequiredText(RelayWriter.prepareRequiredText("required")) })
            assertTrue(frames.entered.await(1, TimeUnit.SECONDS))
            waiter.start(); assertEquals(1L, completed.count)
            assertEquals(1, writer.state().controlFrames)
            frames.release.countDown(); waiter.join(1_000)
            assertFalse(waiter.isAlive); assertNull(error.get()); assertEquals(0L, completed.count)
            assertEquals(listOf("required"), frames.sent.toList())
        } finally { frames.release.countDown(); waiter.join(1_000); frames.finish(writer) }
    }

    @Test(timeout = 8_000) fun preparedAndReceiptAreOneShotAndCrossOwnerRejectionDoesNotConsumeOriginalAwait() {
        val a = CopyOnWriteArrayList<String>(); val b = CopyOnWriteArrayList<String>()
        val first = RelayWriter({ a += it }, { }); val second = RelayWriter({ b += it }, { })
        try {
            val prepared = RelayWriter.prepareRequiredText("once")
            val receipt = first.submitRequiredText(prepared)
            assertTrue(refusal { second.submitRequiredText(prepared) } is IllegalArgumentException)
            assertTrue(refusal { second.awaitRequiredText(receipt) } is IllegalArgumentException)
            first.awaitRequiredText(receipt)
            assertTrue(refusal { first.awaitRequiredText(receipt) } is IllegalArgumentException)
            assertEquals(listOf("once"), a.toList()); assertTrue(b.isEmpty())
            assertEquals(RelayWriter.Phase.OPEN, first.state().phase)
            assertEquals(RelayWriter.Phase.OPEN, second.state().phase)
        } finally { first.close(); second.close(); assertTrue(first.awaitTermination()); assertTrue(second.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun delayedAwaitUsesOriginalSubmissionDeadlineInsteadOfASecondTwoSeconds() {
        val entered = Array(2) { CountDownLatch(1) }; val release = Array(2) { CountDownLatch(1) }
        val stopped = java.util.concurrent.atomic.AtomicBoolean()
        val writer = RelayWriter({ text ->
            val index = if (text == "first") 0 else 1
            entered[index].countDown()
            var interrupted = false
            while (true) try { release[index].await(); break } catch (_: InterruptedException) { interrupted = true }
            if (interrupted) Thread.currentThread().interrupt()
            if (stopped.get()) throw IOException("owned frame aborted")
        }, { stopped.set(true); release.forEach { it.countDown() } })
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("first"))
            assertTrue(entered[0].await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("second"))
            val started = System.nanoTime()
            val receipt = writer.submitRequiredText(RelayWriter.prepareRequiredText("required"))
            Thread.sleep(1_100) // Semantic delay: second active write gets its own later deadline.
            release[0].countDown(); assertTrue(entered[1].await(500, TimeUnit.MILLISECONDS))
            val awaiting = System.nanoTime()
            assertTrue(refusal { writer.awaitRequiredText(receipt) } is IOException)
            assertTrue("remaining receipt budget rather than refreshed2s", System.nanoTime() - awaiting < TimeUnit.MILLISECONDS.toNanos(1_700))
            assertTrue("single original submission total", System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(2_800))
            assertTrue(writer.state().closed)
        } finally { release.forEach { it.countDown() }; writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun lateSuccessfulIoCannotTurnExpiredReceiptIntoWrittenSuccess() {
        val frames = Frames().apply { releaseOnAbort = false; acceptLate = true }
        val writer = RelayWriter(frames::emit, frames::abort)
        try {
            val receipt = writer.submitRequiredText(RelayWriter.prepareRequiredText("late"))
            assertTrue(frames.entered.await(1, TimeUnit.SECONDS))
            waitFor("watchdog expired original receipt") { writer.state().closed }
            frames.release.countDown(); assertTrue(writer.awaitTermination())
            assertEquals(listOf("late"), frames.sent.toList())
            assertTrue(refusal { writer.awaitRequiredText(receipt) } is IOException)
        } finally { frames.finish(writer) }
    }

    @Test(timeout = 8_000) fun stopDropsQueuedReceiptAndWakesActualCompletionWaiter() {
        val frames = Frames(); val writer = RelayWriter(frames::emit, frames::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("active"))
            assertTrue(frames.entered.await(1, TimeUnit.SECONDS))
            val receipt = writer.submitRequiredText(RelayWriter.prepareRequiredText("queued"))
            writer.close()
            assertTrue(refusal { writer.awaitRequiredText(receipt) } is IOException)
            assertTrue(writer.awaitTermination())
            assertTrue(frames.sent.none { it == "queued" })
        } finally { frames.finish(writer) }
    }

    @Test(timeout = 8_000) fun requiredWriteFailureRetainsExactOriginalException() {
        val original = IOException("required output failure")
        val writer = RelayWriter({ throw original }, { })
        try {
            val receipt = writer.submitRequiredText(RelayWriter.prepareRequiredText("required"))
            assertSame(original, refusal { writer.awaitRequiredText(receipt) })
            assertTrue(writer.awaitTermination())
            assertSame(original, writer.state().failure!!.cause)
        } finally { writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun writerThreadCannotAwaitItsOwnPreparedRequiredReceipt() {
        val caught = AtomicReference<Throwable>()
        lateinit var writer: RelayWriter
        writer = RelayWriter({
            val receipt = writer.submitRequiredText(RelayWriter.prepareRequiredText("nested"))
            caught.set(refusal { writer.awaitRequiredText(receipt) })
        }, { })
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("outer"))
            assertTrue(writer.awaitTermination())
            assertTrue(caught.get() is IOException)
            assertEquals("writer cannot await its own output", caught.get().message)
        } finally { writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun requiredQueueRejectionIsTerminalAndDoesNotSilentlyDropControl() {
        val frames = Frames(); val writer = RelayWriter(frames::emit, frames::abort)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("active"))
            assertTrue(frames.entered.await(1, TimeUnit.SECONDS))
            repeat(7) { assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("pending$it")) }
            assertTrue(refusal { writer.submitRequiredText(RelayWriter.prepareRequiredText("required9")) } is IOException)
            assertEquals(RelayWriter.FailureKind.CONTROL_REJECTED, writer.state().failure!!.kind)
            assertTrue(writer.awaitTermination()); assertEquals(0, writer.state().retainedUtf8Bytes)
        } finally { frames.finish(writer) }
    }
}
