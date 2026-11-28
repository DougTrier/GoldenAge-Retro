/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorClosureReaderTest {
    private val receipt = ScanPublicationReceipt("root", UUID.randomUUID(), 1, 1)

    @Test fun actualPlaylistCueAndTracksProduceCompleteClosureWithoutOpeningBinary() = runBlocking {
        val fixture = Fixture(mapOf("entry" to listOf("disc.cue"), "disc.cue" to listOf("bin")))
        val result = fixture.read() as DescriptorClosureReadResult.Planned
        assertEquals(listOf("entry", "disc.cue"), fixture.calls)
        assertEquals("entry", result.plan.entryDescriptorDocumentId)
        val cue = result.plan.relationships.single { it.descriptorDocumentId == "disc.cue" }
        assertEquals(listOf(0L, 150L), cue.tracks.map { it.indexFrames })
        assertEquals(setOf("entry", "disc.cue", "bin"), result.observations.map { it.documentId }.toSet())
        assertFalse(result.observations.any { it.documentId == "directory" })
    }

    @Test fun singletonRetainsIdentityAndConsumedReaderCannotReplay() = runBlocking {
        val fixture = Fixture(mapOf("entry" to listOf("bin")))
        val bound = fixture.bound("entry")
        val declaration = ((bound.result as DescriptorReaderStreamBindingResult.ReaderResult).result as DescriptorRelationshipReadResult.Parsed).declaration
        val legacy = (DescriptorRelationshipPlanner(receipt, bound.readerRequest!!.observations).plan(listOf(declaration)) as DescriptorRelationshipPlanResult.Planned).plan
        val reader = DescriptorClosureReader(fixture)
        val planned = reader.read(receipt, "entry") as DescriptorClosureReadResult.Planned
        assertEquals(legacy, planned.plan)
        assertNull(planned.plan.entryDescriptorDocumentId)
        assertEquals(UnclassifiedLocalGameIdentity.candidate(legacy, 1), UnclassifiedLocalGameIdentity.candidate(planned.plan, 1))
        assertEquals(DescriptorClosureReadResult.Closed, reader.read(receipt, "entry"))
        assertEquals(listOf("entry"), fixture.calls)
    }

    @Test fun diamondReadsSharedChildOnlyOnceAndCycleNeverReturnsPartialPlan() = runBlocking {
        val fixture = Fixture(mapOf("entry" to listOf("left", "right"), "left" to listOf("child"),
            "right" to listOf("child"), "child" to listOf("bin")))
        assertEquals(4, (fixture.read() as DescriptorClosureReadResult.Planned).plan.relationships.size)
        assertEquals(listOf("entry", "left", "right", "child"), fixture.calls)
        val cycle = Fixture(mapOf("entry" to listOf("child"), "child" to listOf("entry")))
        assertEquals(DescriptorClosureReadResult.Rejected(DescriptorRelationshipPlanRejection.DescriptorCycle), cycle.read())
        assertEquals(2, cycle.calls.size)
    }

    @Test fun changedChildAndSharedMemberEvidenceAbortBeforeFurtherReads() = runBlocking {
        for (changedId in listOf("child", "bin")) {
            val fixture = Fixture(mapOf("entry" to listOf("child", "bin"), "child" to listOf("bin")))
            fixture.transform = { id, bound -> if (id != "child") bound else bound.copy(readerRequest = bound.readerRequest!!.let { input ->
                input.copy(observations = input.observations.map { if (it.documentId == changedId) it.copy(lastModifiedMillis = 2) else it })
            }) }
            assertEquals(DescriptorClosureReadResult.Changed, fixture.read())
            assertEquals(listOf("entry", "child"), fixture.calls)
        }
    }

    @Test fun wrongReceiptEntryGenerationAndDuplicateOrMissingRowsRefuse() = runBlocking {
        for (mode in 0..5) {
            val fixture = Fixture(mapOf("entry" to listOf("child"), "child" to listOf("bin")))
            fixture.transform = { _, bound -> bound.copy(readerRequest = bound.readerRequest!!.let { input -> when (mode) {
                0 -> input.copy(receipt = receipt.copy(receiptRevision = 2))
                1 -> input.copy(descriptorDocumentId = "wrong")
                2 -> input.copy(observations = input.observations.map { it.copy(generationId = UUID.randomUUID().toString()) })
                3 -> input.copy(observations = input.observations + input.observations.last())
                4 -> input.copy(observations = input.observations.filter { it.documentId != "child" })
                else -> input.copy(bytes = byteArrayOf(1))
            } }) }
            assertEquals(DescriptorClosureReadResult.Changed, fixture.read())
            assertEquals(listOf("entry"), fixture.calls)
        }
    }

    @Test fun bindingAndReaderFailureAtChildAreTerminal() = runBlocking {
        val failures = listOf(DescriptorReaderStreamBindingResult.ProviderUnavailable, DescriptorReaderStreamBindingResult.DurableFenceChanged,
            DescriptorReaderStreamBindingResult.DeadlineExceeded, DescriptorReaderStreamBindingResult.ReaderResult(DescriptorRelationshipReadResult.InvalidStructure))
        for (failure in failures) {
            val fixture = Fixture(mapOf("entry" to listOf("child"), "child" to listOf("bin")))
            fixture.transform = { id, bound -> if (id == "child") bound.copy(result = failure) else bound }
            val result = fixture.read()
            assertTrue(result is DescriptorClosureReadResult.BindingRefused || result is DescriptorClosureReadResult.ReaderRefused)
            assertEquals(listOf("entry", "child"), fixture.calls)
        }
    }

    @Test fun depthEightPassesNineRefusesBeforeNinthOpenAndSharedLongPathRefuses() = runBlocking {
        fun chain(size: Int) = (1..size).associate { (if (it == 1) "entry" else "n$it") to listOf(if (it == size) "bin" else "n${it + 1}") }
        assertEquals(8, (Fixture(chain(8)).read() as DescriptorClosureReadResult.Planned).plan.relationships.size)
        val deep = Fixture(chain(9))
        assertEquals(DescriptorClosureReadResult.Rejected(DescriptorRelationshipPlanRejection.ClosureDepthExceeded), deep.read())
        assertEquals(8, deep.calls.size)
        val graph = mapOf("entry" to listOf("shared", "b1"), "shared" to listOf("tail"), "tail" to listOf("bin")) +
            (1..6).associate { "b$it" to listOf(if (it == 6) "shared" else "b${it + 1}") }
        assertEquals(DescriptorClosureReadResult.Rejected(DescriptorRelationshipPlanRejection.ClosureDepthExceeded), Fixture(graph).read())
    }

    @Test fun exact128NodesPassAnd129RefusesWithBoundedCalls() = runBlocking {
        fun graph(extra: Boolean) = mapOf("entry" to (1..64).map { "b$it" }) +
            (1..64).associate { "b$it" to listOf(if (it == 64 && !extra) "bin" else "c$it") } +
            (1..(if (extra) 64 else 63)).associate { "c$it" to listOf("bin") }
        val exact = Fixture(graph(false))
        assertEquals(128, (exact.read() as DescriptorClosureReadResult.Planned).plan.relationships.size)
        assertEquals(128, exact.calls.size)
        val over = Fixture(graph(true))
        assertEquals(DescriptorClosureReadResult.CapacityRefused, over.read())
        assertTrue(over.calls.size <= 128)
    }

    @Test fun totalTrackAndLogicalStringBudgetsApplyAcrossNodes() = runBlocking {
        for (extra in listOf(0, 1)) {
            val fixture = Fixture(mapOf("entry" to listOf("a.cue", "b.cue"), "a.cue" to listOf("bin"), "b.cue" to listOf("bin")))
            fixture.transform = { id, bound -> if (!id.endsWith(".cue")) bound else {
                val parsed = (bound.result as DescriptorReaderStreamBindingResult.ReaderResult).result as DescriptorRelationshipReadResult.Parsed
                val track = parsed.declaration.tracks.first()
                bound.copy(result = DescriptorReaderStreamBindingResult.ReaderResult(parsed.copy(declaration = parsed.declaration.copy(
                    tracks = (1..(2048 + if (id == "b.cue") extra else 0)).map { track.copy(trackNumber = it, indexFrames = it.toLong()) }))))
            } }
            val result = fixture.read()
            if (extra == 0) assertTrue(result is DescriptorClosureReadResult.Planned) else assertEquals(DescriptorClosureReadResult.CapacityRefused, result)
        }
        val branches = (1..20).map { "b$it" }
        val oversized = Fixture(mapOf("entry" to branches) + branches.associateWith { branch -> (1..64).map { "$branch-$it-" + "x".repeat(4000) } })
        assertEquals(DescriptorClosureReadResult.CapacityRefused, oversized.read())
        assertTrue(oversized.calls.size < 21)
    }

    @Test fun closeCancellationBusyAndConsumedNeverStartAnotherRead() = runBlocking {
        val graph = mapOf("entry" to listOf("child"), "child" to listOf("bin"))
        val closed = Fixture(graph)
        val closedReader = DescriptorClosureReader(closed)
        closedReader.close()
        assertEquals(DescriptorClosureReadResult.Closed, closedReader.read(receipt, "entry"))
        assertTrue(closed.calls.isEmpty())
        val mid = Fixture(graph)
        val midReader = DescriptorClosureReader(mid)
        mid.beforeReturn = { midReader.close() }
        assertEquals(DescriptorClosureReadResult.Cancelled, midReader.read(receipt, "entry"))
        assertEquals(listOf("entry"), mid.calls)
        val job = Job()
        val cancelled = Fixture(graph)
        cancelled.beforeReturn = { job.cancel() }
        try { withContext(job) { assertEquals(DescriptorClosureReadResult.Cancelled, cancelled.read()) } }
            catch (_: kotlinx.coroutines.CancellationException) { /* Original cancelled context remains cancelled. */ }
        assertEquals(listOf("entry"), cancelled.calls)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val fixture = Fixture(graph)
        fixture.beforeReturn = { entered.complete(Unit); release.await() }
        val reader = DescriptorClosureReader(fixture)
        val first = async { reader.read(receipt, "entry") }
        entered.await()
        assertEquals(DescriptorClosureReadResult.Busy, reader.read(receipt, "entry"))
        release.complete(Unit)
        assertTrue(first.await() is DescriptorClosureReadResult.Planned)
        assertEquals(DescriptorClosureReadResult.Closed, reader.read(receipt, "entry"))
        assertEquals(listOf("entry", "child"), fixture.calls)
    }

    private inner class Fixture(private val graph: Map<String, List<String>>) : DescriptorReaderForegroundBinding {
        val calls = mutableListOf<String>()
        var transform: (String, DescriptorReaderForegroundBoundRead) -> DescriptorReaderForegroundBoundRead = { _, value -> value }
        var beforeReturn: suspend () -> Unit = {}
        private val ids = (graph.keys + graph.values.flatten()).distinct()
        private val names = ids.withIndex().associate { (index, id) -> id to when {
            id.endsWith(".cue") -> id
            id in graph -> "n$index.m3u"
            else -> "f$index.bin"
        } }
        private val directory = ScanObservationRow(receipt.generationId.toString(), "directory", null, "vnd.android.document/directory", "library", null, null, null)
        private fun text(id: String): String = if (id.endsWith(".cue"))
            "FILE \"${names.getValue(graph.getValue(id).single())}\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n TRACK 02 AUDIO\n INDEX 01 00:02:00\n"
            else graph.getValue(id).joinToString("\n", postfix = "\n") { names.getValue(it) }
        private fun row(id: String) = ScanObservationRow(receipt.generationId.toString(), id, "directory", null, names.getValue(id),
            if (id in graph) text(id).toByteArray().size.toLong() else 4096, 1, 0)
        fun bound(id: String): DescriptorReaderForegroundBoundRead {
            val observations = listOf(directory) + (listOf(id) + graph.getValue(id)).distinct().map(::row)
            val input = DescriptorReadRequest(receipt, id, ByteArray(0), observations)
            val parsed = DescriptorRelationshipReader.read(input.copy(bytes = text(id).toByteArray()))
            check(parsed is DescriptorRelationshipReadResult.Parsed) { parsed.toString() }
            return DescriptorReaderForegroundBoundRead(input, DescriptorReaderStreamBindingResult.ReaderResult(parsed))
        }
        override suspend fun bind(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundBoundRead {
            assertEquals(receipt, request.receipt); assertNull(request.provenance)
            calls += request.descriptorDocumentId
            val result = transform(request.descriptorDocumentId, bound(request.descriptorDocumentId))
            beforeReturn()
            return result
        }
        suspend fun read() = DescriptorClosureReader(this).read(receipt, "entry")
    }
}
