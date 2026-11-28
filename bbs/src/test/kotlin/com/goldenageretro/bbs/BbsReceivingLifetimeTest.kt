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

import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.noise.P256Dh
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A known idle receiving owner must not permanently reserve its state registry. No Engine is started. */
class BbsReceivingLifetimeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test(timeout = 15_000) fun engineCloseBeforeStartAllowsKnownReceivingReplacement() {
        val state = BbsState.open(BbsStateStore(temp.newFolder("state"), syncFolder = {}), System::currentTimeMillis)
        val inbox = temp.newFolder("inbox")
        val sentinelBytes = byteArrayOf(7, 19, 43, 91)
        val sentinel = File(inbox, "keep.bin").also { it.writeBytes(sentinelBytes) }
        val folder = DirectoryFolder(inbox)
        val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(URI("wss://receiving-lifetime.example.invalid")))
        val elapsed = AtomicLong(1000L)
        val engines = ArrayList<BbsEngine>(2)
        var primary: Throwable? = null
        fun construct(): BbsEngine = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), state,
            listOf(endpoint.uri), "Lifetime fixture", "Welcome", elapsed::get,
            candidates = { throw AssertionError("unstarted Engine must not gather network candidates") },
            openSocket = { throw AssertionError("unstarted Engine must not open a socket") },
            wall = System::currentTimeMillis, stamps = System::currentTimeMillis, selectedEndpoint = endpoint)
            .also { check(engines.size < 2); engines += it }
        try {
            val first = construct()
            assertNotNull("first configured Engine must own its actual receiving registry",
                first.host.prepareRelayReceivingTarget(folder, "lifetime-first"))
            assertFalse("constructor must not start a receiving worker", first.receivingRetirement.workerStarted)
            first.close()
            val retired = first.receivingRetirement
            assertFalse("unused receiving worker was never started", retired.workerStarted)
            assertTrue("unused receiving owner actually finalized", retired.workerFinalized)
            assertTrue("unused receiving worker actually ended", retired.workerThreadEnded)
            assertTrue("unused receiving owner has known cleanup", retired.cleanupKnown)
            assertFalse("unused receiving owner is not quarantined", retired.quarantined)
            assertArrayEquals("close preserves existing owned-folder content", sentinelBytes, sentinel.readBytes())
            assertEquals(setOf("keep.bin"), folder.names())

            val next = construct()
            assertSame("replacement uses the exact original FileAreas registry", first.state.files, next.state.files)
            assertNotNull("next configured Engine must acquire the known-retired receiving registry",
                next.host.prepareRelayReceivingTarget(folder, "lifetime-next"))
            assertFalse("replacement construction remains inert", next.receivingRetirement.workerStarted)
            assertArrayEquals(sentinelBytes, sentinel.readBytes())
            assertEquals(setOf("keep.bin"), folder.names())
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            var cleanup: Throwable? = null
            for (engine in engines.asReversed()) try { engine.close() } catch (failure: Throwable) {
                val before = cleanup
                if (before == null) cleanup = failure else if (before !== failure) before.addSuppressed(failure)
            }
            cleanup?.let { failure ->
                val before = primary
                if (before == null) throw failure else if (before !== failure) before.addSuppressed(failure)
            }
        }
    }

    @Test(timeout = 15_000) fun poolConstructionFailurePreservesCauseAndReleasesKnownReceivingRegistry() {
        val state = BbsState.open(BbsStateStore(temp.newFolder("start-state"), syncFolder = {}), System::currentTimeMillis)
        val inbox = temp.newFolder("start-inbox")
        val sentinelBytes = byteArrayOf(3, 17, 61, 97)
        val sentinel = File(inbox, "keep.bin").also { it.writeBytes(sentinelBytes) }
        val folder = DirectoryFolder(inbox)
        val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(URI("wss://receiving-start.example.invalid")))
        val elapsed = AtomicLong(1000L)
        val original = IllegalArgumentException("owned relay configuration retrieval failed")
        val reads = AtomicInteger()
        val failingRelays = object : AbstractList<URI>() {
            override val size = 1
            override fun get(index: Int): URI {
                assertEquals("only the bounded configured relay is requested", 0, index)
                reads.incrementAndGet()
                throw original
            }
        }
        val engines = ArrayList<BbsEngine>(2)
        var primary: Throwable? = null
        fun construct(relays: List<URI>): BbsEngine = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), state,
            relays, "Start lifetime fixture", "Welcome", elapsed::get,
            candidates = { throw AssertionError("failed pool construction must not gather candidates") },
            openSocket = { throw AssertionError("failed pool construction must not open a meeting socket") },
            wall = System::currentTimeMillis, stamps = System::currentTimeMillis, selectedEndpoint = endpoint)
            .also { check(engines.size < 2); engines += it }
        try {
            val first = construct(failingRelays)
            assertNotNull("first configured Engine owns registry before pool construction",
                first.host.prepareRelayReceivingTarget(folder, "start-first"))
            assertEquals("Engine construction has not read relay input", 0, reads.get())
            val observed = try { first.start(); null } catch (failure: Exception) { failure }
            assertSame("failed RelayPool construction preserves the exact original exception", original, observed)
            assertEquals("real RelayPool consumed the one failing configured input", 1, reads.get())
            assertFalse("failed start no longer claims running", first.isOn)
            val retired = first.receivingRetirement
            assertFalse("failed constructor never started receiving IO", retired.workerStarted)
            assertTrue("failed-start receiving owner finalized", retired.workerFinalized)
            assertTrue("failed-start receiving worker ended", retired.workerThreadEnded)
            assertTrue("failed-start receiving cleanup known", retired.cleanupKnown)
            assertFalse("failed-start receiving owner not quarantined", retired.quarantined)

            // No first.close here: replacement must depend on failed-start cleanup itself.
            val next = construct(listOf(endpoint.uri))
            assertSame(first.state.files, next.state.files)
            assertNotNull("next configured Engine must acquire registry retired by failed pool construction",
                next.host.prepareRelayReceivingTarget(folder, "start-next"))
            assertFalse("replacement Engine is still unstarted", next.receivingRetirement.workerStarted)
            assertArrayEquals(sentinelBytes, sentinel.readBytes())
            assertEquals(setOf("keep.bin"), folder.names())
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            var cleanup: Throwable? = null
            for (engine in engines.asReversed()) try { engine.close() } catch (failure: Throwable) {
                val before = cleanup
                if (before == null) cleanup = failure else if (before !== failure) before.addSuppressed(failure)
            }
            cleanup?.let { failure ->
                val before = primary
                if (before == null) throw failure else if (before !== failure) before.addSuppressed(failure)
            }
        }
    }
}
