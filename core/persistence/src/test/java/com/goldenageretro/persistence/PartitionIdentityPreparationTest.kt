/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartitionIdentityPreparationTest {
    @Test fun orderedIdsKeepEveryRawBindingEvenWithDuplicateAndAlreadyBoundKeys() = runBlocking {
        val keys = (2050 downTo 1).map { "r${it % 2}" to "cart/界${it / 2}" }
        val prepared = PartitionIdentityPreparation.prepare(keys.asSequence() + keys.asSequence()) { false }
        val sha = MessageDigest.getInstance("SHA-256")
        var last = ""
        for ((index, key) in keys.withIndex()) {
            if (index == 1200) continue // The live lookup found an existing binding.
            val (root, document) = key
            val candidate = checkNotNull(prepared.take(root, document))
            val id = UUID.fromString(candidate.gameId)
            assertEquals(4, id.version())
            assertEquals(2, id.variant())
            assertEquals(id.toString(), candidate.gameId)
            assertTrue(last < candidate.gameId)
            last = candidate.gameId
            val bytes = "warp-v1\n$root\n$document".toByteArray(Charsets.UTF_8)
            assertEquals(document, candidate.documentId)
            assertArrayEquals(bytes, candidate.origin)
            assertEquals(sha.digest(bytes).toHexString(), candidate.digest)
            assertNull(prepared.take(root, document))
        }
        val (root, document) = keys[1200]
        assertNotNull(prepared.take(root, document))
    }

    @Test fun stopDuringOrderingNeverReturnsPartiallyReassignedIds() = runBlocking {
        val keys = (0 until 2048).map { "root" to it.toString() }
        var checks = 0
        val prepared = PartitionIdentityPreparation.prepare(keys.asSequence()) { ++checks > keys.size + 12 }
        assertTrue(checks > keys.size + 12)
        for ((root, document) in keys) assertNull(prepared.take(root, document))
    }

    @Test fun largeScanHintOnlyCountsDistinctRetainedKeys() = runBlocking {
        val small = (0 until 2047).asSequence().map { "root" to it.toString() }
        assertFalse(PartitionIdentityPreparation.prepare(small + small) { false }.largeInitialScan)
        val large = small + sequenceOf("other" to "0")
        assertTrue(PartitionIdentityPreparation.prepare(large) { false }.largeInitialScan)
    }

    @Test fun rawRootAndDocumentSelectOneCandidateWithTheOriginalEncoding() = runBlocking {
        val document = "A\nŌ界"
        val key = "root" to document
        val prepared = PartitionIdentityPreparation.prepare(sequenceOf(key, key, "other" to document)) { false }
        assertNull(prepared.take("root\nA", "Ō界"))
        assertNull(prepared.take("root", "A\nO\u0304界"))
        val candidate = checkNotNull(prepared.take("root", document))
        assertNull(prepared.take("root", document))
        assertNotNull(prepared.take("other", document))
        val bytes = "warp-v1\nroot\nA\nŌ界".toByteArray(Charsets.UTF_8)
        for (value in listOf(candidate, PartitionIdentityCandidate.create("root", document))) {
            val id = UUID.fromString(value.gameId)
            assertEquals(4, id.version())
            assertEquals(2, id.variant())
            assertEquals(document, value.documentId)
            assertArrayEquals(bytes, value.origin)
            assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(), value.digest)
        }
    }

    @Test fun attemptsAndPayloadAreBoundedAndOversizedKeysRemainEligibleForTheWriter() = runBlocking {
        var attempts = 0
        val repeated = generateSequence { attempts++; "r" to "duplicate" }.take(9_000)
        PartitionIdentityPreparation.prepare(repeated) { false }
        assertEquals(8_192, attempts)
        val long = "x".repeat(8_193)
        val prefix = "界".repeat(8_000)
        val keys = sequenceOf("r" to long) + (0..150).asSequence().map { "r" to prefix + it }
        val prepared = PartitionIdentityPreparation.prepare(keys) { false }
        assertNull(prepared.take("r", long))
        assertEquals(long, PartitionIdentityCandidate.create("r", long).documentId)
        assertNotNull(prepared.take("r", prefix + 0))
        assertNull(prepared.take("r", prefix + 150))
    }

    @Test fun stopAndCancellationInterruptPreparation() = runBlocking {
        var stopped = false
        val keys = sequence {
            yield("r" to "first")
            stopped = true
            yield("r" to "second")
            error("Read after Stop")
        }
        val prepared = PartitionIdentityPreparation.prepare(keys) { stopped }
        assertNotNull(prepared.take("r", "first"))
        assertNull(prepared.take("r", "second"))
        var completed = false
        val child = launch {
            val caller = this
            val cancelling = sequence {
                yield("r" to "first")
                caller.cancel()
                yield("r" to "second")
            }
            PartitionIdentityPreparation.prepare(cancelling) { false }
            completed = true
        }
        child.join()
        assertTrue(child.isCancelled)
        assertFalse(completed)
    }
}
