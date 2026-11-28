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
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Pure forwarding only, without a receiving operation or Android/provider compatibility claim. */
class BbsReceivingFactoryTest {
    @get:Rule val temp = TemporaryFolder()

    private class NoIoFolder : InboxFolder, RelayPublicationFolder {
        val calls = AtomicInteger()
        private fun io(): Nothing { calls.incrementAndGet(); throw AssertionError("717 factory performed target folder IO") }
        override fun names(): Set<String> = io()
        override fun freeBytes(): Long = io()
        override fun partials(): List<InboxFolder.Partial> = io()
        override fun createPartial(name: String): InboxFolder.Partial? = io()
        override fun publish(partial: InboxFolder.Partial, name: String): Received? = io()
        override fun relayNames(): Set<String>? = io()
        override fun publishRelay(partial: InboxFolder.Partial, name: String): RelayPublicationFolder.Result = io()
        override fun relayPartialPresence(partial: InboxFolder.Partial): RelayPublicationFolder.PartialPresence = io()
    }

    private class Actor(val engine: BbsEngine, val configured: Boolean) {
        val thread = selectedField(engine, "worker") as Thread
        var pool: RelayPool? = null
        var poolThreads: List<Thread> = emptyList()
    }

    private inner class Room(mode: TestRelay.Mode = TestRelay.Mode.NORMAL) {
        val relay = TestRelay(mode)
        private val actors = ArrayList<Actor>(2)
        fun state(): BbsState = BbsState.open(BbsStateStore(temp.newFolder(), syncFolder = {}), System::currentTimeMillis)
        fun make(state: BbsState = state(), configured: Boolean = true): Actor {
            check(actors.size < 2)
            val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(relay.uri, allowLoopbackTest = true))
            val engine = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), state, listOf(relay.uri),
                "Factory fixture", "Welcome", { System.nanoTime() / 1_000_000 },
                candidates = { throw AssertionError("717 factory fixture has no meeting") },
                openSocket = { throw AssertionError("717 factory fixture must not open meeting socket") },
                poolSettings = RelayPool.Settings(connectTimeoutMs = 1_000, idleTimeoutMs = 60_000, pingEveryMs = 25_000),
                wall = System::currentTimeMillis, stamps = System::currentTimeMillis,
                selectedEndpoint = endpoint.takeIf { configured })
            return Actor(engine, configured).also { actors += it }
        }
        fun start(actor: Actor) {
            try { actor.engine.start() } finally {
                val pool = selectedField(actor.engine, "pool") as? RelayPool
                actor.pool = pool
                if (pool != null) actor.poolThreads = (selectedField(pool, "relays") as List<*>).map { relay ->
                    selectedField(checkNotNull(relay), "thread") as Thread
                }
            }
        }
        fun close() {
            var failure: Throwable? = null
            fun attempt(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val first = failure
                    if (first == null) failure = problem else if (first !== problem) first.addSuppressed(problem)
                }
            }
            for (actor in actors.asReversed()) {
                attempt { actor.engine.close() }
                attempt { actor.pool?.close() }
                attempt {
                    actor.thread.join(2_000)
                    assertFalse("717 exact Engine actor retired", actor.thread.isAlive)
                    val receiving = actor.engine.receivingRetirement
                    assertFalse("717 no receiving IO worker ever started", receiving.workerStarted)
                    assertTrue("717 receiving owner finalized", receiving.workerFinalized)
                    assertTrue("717 receiving worker ended", receiving.workerThreadEnded)
                    assertTrue("717 receiving cleanup known", receiving.cleanupKnown)
                    assertFalse("717 no receiving quarantine", receiving.quarantined)
                }
                if (actor.configured && actor.pool != null) attempt {
                    val retired = checkNotNull(actor.pool?.awaitSelectedRetirement(2_000))
                    assertEquals("717 actual selected pool retired", RelayPool.SelectedLifetime.RETIRED, retired.lifetime)
                    assertFalse("717 selected pool not quarantined", retired.quarantined)
                }
                for (thread in actor.poolThreads) attempt {
                    thread.join(2_000)
                    assertFalse("717 retained actual pool worker retired", thread.isAlive)
                }
            }
            attempt { relay.close() }
            attempt { assertTrue("717 relay-owned threads retired", relay.awaitOwnedThreads(2_000)) }
            failure?.let { throw it }
        }
    }

    private fun owned(mode: TestRelay.Mode = TestRelay.Mode.NORMAL, body: (Room) -> Unit) {
        val room = Room(mode)
        var primary: Throwable? = null
        try { body(room) } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            try { room.close() } catch (cleanup: Throwable) {
                val first = primary
                if (first == null) throw cleanup else if (first !== cleanup) first.addSuppressed(cleanup)
            }
        }
    }

    @Test(timeout = 30_000) fun offActorIsRejected() = owned { room ->
        val folder = NoIoFolder()
        val actor = room.make()
        val stopped = try { actor.engine.prepareRelayReceivingTarget(folder, "before-start"); null }
            catch (failure: IllegalStateException) { failure }
        assertNotNull("717 off-actor stopped call must be rejected before availability checks", stopped)
        assertEquals("receiving target preparation requires the BBS actor", stopped?.message)
        room.start(actor)
        val running = try { actor.engine.prepareRelayReceivingTarget(folder, "while-running"); null }
            catch (failure: IllegalStateException) { failure }
        assertNotNull("717 running off-actor call must be rejected", running)
        assertEquals("receiving target preparation requires the BBS actor", running?.message)
        assertEquals("717 off-actor attempts never access folder", 0, folder.calls.get())
        assertFalse(actor.engine.receivingRetirement.workerStarted)
    }

    @Test(timeout = 30_000) fun actualActorCanPrepareWithoutIo() = owned { room ->
        val folder = NoIoFolder()
        val actor = room.make()
        assertEquals("717 constructor leaves target untouched", 0, folder.calls.get())
        assertFalse("717 constructor leaves receiving worker lazy", actor.engine.receivingRetirement.workerStarted)
        room.start(actor)
        val target = actor.engine.inspect { _, _ ->
            assertSame("717 forward runs on actual retained actor", actor.thread, Thread.currentThread())
            actor.engine.prepareRelayReceivingTarget(folder, "exact-factory-label")
        }
        assertNotNull("717 actual actor prepares supported owned capability", target)
        val exact = checkNotNull(target)
        assertSame(folder, exact.folder)
        assertNotNull("717 capability has actual owned inbox", exact.ownedRelayInbox())
        assertEquals("exact-factory-label", exact.permit())
        assertEquals("717 actor factory performs zero folder IO", 0, folder.calls.get())
        assertFalse("717 pure factory never starts receiving worker", actor.engine.receivingRetirement.workerStarted)
    }

    @Test(timeout = 45_000) fun defaultOrBlockedRegistryRefuses() {
        // Real default actor, but silent local handshake never creates a legacy pinger.
        owned(TestRelay.Mode.SILENT) { room ->
            val folder = NoIoFolder()
            val actor = room.make(configured = false)
            room.start(actor)
            assertNull("717 default actual actor has no selected receiving factory", actor.engine.inspect { _, _ ->
                actor.engine.prepareRelayReceivingTarget(folder, "default")
            })
            assertEquals(0, folder.calls.get())
            assertFalse(actor.engine.receivingRetirement.workerStarted)
        }
        owned { room ->
            val folder = NoIoFolder()
            val state = room.state()
            val first = room.make(state)
            val retained = checkNotNull(first.engine.host.prepareRelayReceivingTarget(folder, "foreign-retained"))
            assertFalse("717 retaining first Engine is genuinely unstarted", first.thread.isAlive)
            val second = room.make(state)
            assertSame(first.engine.state.files, second.engine.state.files)
            room.start(second)
            assertNull("717 actual actor cannot bypass retained foreign registry", second.engine.inspect { _, _ ->
                second.engine.prepareRelayReceivingTarget(folder, "blocked")
            })
            assertEquals("717 refusal preserves foreign capability", "foreign-retained", retained.permit())
            assertEquals("717 default/blocked paths perform zero folder IO", 0, folder.calls.get())
            assertFalse(first.engine.receivingRetirement.workerStarted)
            assertFalse(second.engine.receivingRetirement.workerStarted)
            assertFalse("717 only second shared-state Engine actor runs", first.thread.isAlive)
        }
    }
}
