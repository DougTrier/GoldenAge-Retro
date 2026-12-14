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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies that read-only WAL transactions (`readTransaction`) proceed concurrently while a writer holds
 * `admission` and propagate coroutine cancellation promptly (DEF-01).
 */
@RunWith(AndroidJUnit4::class)
class DurableStoreWalReaderConcurrencyTest {

    @Test
    fun firstRolledBackWriterDoesNotPublishMetadataToReaders() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "wal-rollback-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val failure = IllegalStateException("roll back the first metadata insert")
            val rolledBack = runCatching { store.assetTransaction<Unit> { throw failure } }
            assertTrue(rolledBack.exceptionOrNull() === failure)
            val generation = withTimeout(5_000) { store.readTransaction { it.generation } }
            assertEquals(store.snapshot().generation.toString(), generation)
        } finally {
            store.close()
            DatabaseGenerations.directory(context, name).deleteRecursively()
        }
    }

    @Test
    fun firstSearchSnapshotPreparesTheActiveGeneration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "wal-search-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            val generation = store.librarySearchRead { meta, live -> live(); meta.generation }
            assertEquals(store.snapshot().generation.toString(), generation)
            assertEquals(generation, store.readTransaction { it.generation })
        } finally {
            store.close()
            DatabaseGenerations.directory(context, name).deleteRecursively()
        }
    }

    @Test
    fun readTransactionCompletesWhileWriterHoldsAdmission() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "wal-read-${UUID.randomUUID().toString().take(8)}.db"
        val store = DurableStore.open(context, name)
        try {
            val expectedGeneration = store.snapshot().generation.toString()
            store.holdWriterForTesting()
            try {
                assertTrue(store.writerHeldForTesting)
                val generations = withTimeout(5_000) {
                    coroutineScope {
                        (1..4).map {
                            async(Dispatchers.IO) {
                                store.readTransaction { meta -> meta.generation }
                            }
                        }.awaitAll()
                    }
                }
                assertEquals(List(4) { expectedGeneration }, generations)
                assertTrue(store.writerHeldForTesting)
            } finally {
                if (store.writerHeldForTesting) store.releaseWriterForTesting()
            }
        } finally {
            store.close()
            DatabaseGenerations.directory(context, name).deleteRecursively()
        }
    }

    @Test
    fun readTransactionPropagatesCancellation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "wal-cancel-${UUID.randomUUID().toString().take(8)}.db"
        val store = DurableStore.open(context, name)
        try {
            store.snapshot()
            var caught = false
            try {
                store.readTransaction {
                    throw CancellationException("caller cancelled")
                }
            } catch (_: CancellationException) {
                caught = true
            }
            assertTrue(caught)
        } finally {
            store.close()
            DatabaseGenerations.directory(context, name).deleteRecursively()
        }
    }
}
