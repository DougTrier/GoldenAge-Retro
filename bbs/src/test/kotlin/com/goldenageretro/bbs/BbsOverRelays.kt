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

import com.goldenageretro.peer.IdentityKey
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.noise.DhKeyPair
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Test harness: a BBS desk and a caller wired to real relay pools (IMPLEMENTATION-BASELINE-65). The app's own wiring,
 * with its service lifecycle, comes with the BBS screens; this is the same flow for tests on the PC and the devices.
 */
class RelayedBbs(relays: List<URI>, val desk: BbsDesk, private val identity: IdentityKey, private val sealKeys: DhKeyPair,
                 private val settings: RelayPool.Settings = RelayPool.Settings()) : AutoCloseable {
    val number = BbsNumber.of(PeerIdentity.fingerprintOf(identity.publicKey))
    val topic = Announcement.topicOf(number)
    private val lock = Any()
    val pool: RelayPool = RelayPool(relays, { _, e -> onEnvelope(e) }, settings)

    init { pool.subscribe("bbs-in", Envelope.filter(topic)) }

    fun announce(nowS: Long = System.currentTimeMillis() / 1000) =
        pool.publish(Announcement.create(identity, sealKeys.public, nowS, 600, Bip340.newSecretKey()))

    fun publish(out: List<BbsDesk.Outgoing>) = out.forEach { o ->
        pool.publish(Envelope.event(o.tag, o.sealed, Bip340.newSecretKey(), System.currentTimeMillis() / 1000))
    }

    private fun onEnvelope(e: NostrEvent) {
        val sealed = Envelope.sealedOf(e) ?: return
        publish(synchronized(lock) { desk.receive(sealed) })
    }

    fun <T> sysop(action: BbsDesk.() -> T): T = synchronized(lock) { desk.action() }

    override fun close() = pool.close()
}

/** Test harness: a caller dialing a number through relay pools. */
class RelayedCaller(relays: List<URI>, private val identity: IdentityKey, private val name: String,
                    private val settings: RelayPool.Settings = RelayPool.Settings()) : AutoCloseable {
    val announcements = CopyOnWriteArrayList<NostrEvent>()
    @Volatile var call: BbsCall? = null
    private val relayKey = Bip340.newSecretKey()
    private val lock = Any()
    val pool: RelayPool = RelayPool(relays, { sub, e -> if (sub == "announce") announcements += e else onReply(e) }, settings)

    private val ticker = Thread {
        try {
            while (true) {
                Thread.sleep(500)
                val again = synchronized(lock) { call?.tick() }
                if (again != null) pool.publish(Envelope.event(again.tag, again.sealed, relayKey, System.currentTimeMillis() / 1000))
            }
        } catch (_: InterruptedException) { }
    }.apply { isDaemon = true; start() }

    fun lookUp(number: String) = pool.subscribe("announce", mapOf("kinds" to listOf(Announcement.KIND), "#d" to listOf(Announcement.topicOf(number))))

    /** Checks the announcements found for [number]; dials the first valid one. */
    fun dial(number: String, remembered: ByteArray? = null): Announcement.Check {
        val nowS = System.currentTimeMillis() / 1000
        val checks = announcements.map { Announcement.check(it, number, nowS, remembered) }
        val valid = checks.filterIsInstance<Announcement.Check.Valid>().firstOrNull() ?: return checks.firstOrNull()
            ?: Announcement.Check.Refused(Announcement.Refusal.EXPIRED)
        val c = BbsCall(identity, valid, Announcement.topicOf(number), name, System::currentTimeMillis)
        call = c
        pool.subscribe("reply", Envelope.filter(c.replyTag))
        val first = c.start()
        pool.publish(Envelope.event(first.tag, first.sealed, relayKey, System.currentTimeMillis() / 1000))
        return valid
    }

    private fun onReply(e: NostrEvent) {
        val sealed = Envelope.sealedOf(e) ?: return
        val next = synchronized(lock) { call?.receive(sealed) } ?: return
        pool.publish(Envelope.event(next.tag, next.sealed, relayKey, System.currentTimeMillis() / 1000))
    }

    override fun close() { ticker.interrupt(); pool.close() }
}
