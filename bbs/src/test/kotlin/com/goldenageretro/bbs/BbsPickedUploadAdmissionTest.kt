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
import com.goldenageretro.peer.net.NetworkWatch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real actors/approval/Session/pool; no capability, route or clock override. */
class BbsPickedUploadAdmissionTest {
    @get:Rule val temp = TemporaryFolder()
    private fun ticket(f: SelectedActorsFixture, name: String = "picked.bin"): BbsDialer.PickedUploadTicket =
        (f.call.checkPickedUpload(f.area.id,name,65_536) as BbsDialer.PickedUploadCheck.Selected).ticket
    private fun refused(check: BbsDialer.PickedUploadCheck, reason: String) {
        assertTrue(check is BbsDialer.PickedUploadCheck.Refused)
        assertEquals(reason,(check as BbsDialer.PickedUploadCheck.Refused).reason)
    }
    @Test(timeout = 40_000) fun unreadyAndUnsupportedSlowNeverAuthorizeSource() {
        SelectedActorsFixture(temp.newFolder(),configured = false).use { f ->
            refused(f.call.checkPickedUpload(f.area.id,"picked.bin",1),"relay-unavailable")
            f.approve(); f.connected()
            refused(f.call.checkPickedUpload(f.area.id,"picked.bin",1),"needs-direct")
            assertEquals(0,f.hostReads.get()); assertEquals(0,f.guestReads.get())
        }
    }
    @Test(timeout = 40_000) fun selectedReadyChecksExactBoundsNameAndCurrentAreaWithoutReads() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected()
            refused(f.call.checkPickedUpload(f.area.id,"picked.bin",1),"area-unavailable")
            f.metadata()
            assertTrue(f.call.checkPickedUpload(f.area.id,"zero.bin",0) is BbsDialer.PickedUploadCheck.Selected)
            assertTrue(f.call.checkPickedUpload(f.area.id,"full.bin",65_536) is BbsDialer.PickedUploadCheck.Selected)
            refused(f.call.checkPickedUpload(f.area.id,"x",-1),"unknown-size")
            refused(f.call.checkPickedUpload(f.area.id,"x",65_537),"relay-too-large")
            refused(f.call.checkPickedUpload(f.area.id,"..",1),"malformed-request")
            refused(f.call.checkPickedUpload("absent","x",1),"area-unavailable")
            f.engine.sysop { _, host -> host.setAreaUploads(f.area.id,false) }
            f.call.listAreas()
            selectedAwait(5000,"actual refreshed area disables uploads") { f.call.view.areas.any { it.id == f.area.id && !it.uploads } }
            refused(f.call.checkPickedUpload(f.area.id,"x",1),"area-unavailable")
            assertEquals(0,f.hostReads.get()); assertEquals(0,f.guestReads.get())
        }
    }
    @Test(timeout = 50_000) fun dispatchIsOneShotAndFinalBusyIsVisibleRatherThanSaved() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata()
            val first = ticket(f,"first.bin"); val second = ticket(f,"second.bin")
            val source = f.source(f.guestSource)
            assertTrue(f.call.submitPickedUpload(first,source,selectedSha(f.uploadBytes)))
            assertFalse(f.call.submitPickedUpload(first,source,selectedSha(f.uploadBytes)))
            assertTrue(f.call.submitPickedUpload(second,source,selectedSha(f.uploadBytes)))
            selectedAwait(5000,"late actor busy refusal visible") { f.call.view.pickedUploadRefusal == "busy" }
            refused(f.call.checkPickedUpload(f.area.id,"third.bin",65_536),"busy")
            assertFalse(f.call.checkPickedUploadCurrent(first))
            assertTrue(f.call.view.sent.isEmpty())
        }
    }
    @Test(timeout = 60_000) fun ticketCannotAuthorizeAnotherActualCallOrRetiredOwner() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.engine.setLimit(2); f.approve(); f.connected(); f.metadata()
            val original = ticket(f)
            val otherId = SoftwareIdentity(); val other = f.newCaller(otherId)
            f.approve(other,otherId); f.connected(other)
            assertFalse(other.checkPickedUploadCurrent(original))
            assertFalse(other.submitPickedUpload(original,f.source(f.guestSource),selectedSha(f.uploadBytes)))
            assertTrue(f.call.checkPickedUploadCurrent(original))
            f.call.hangUp()
            assertFalse(f.call.checkPickedUploadCurrent(original))
            assertFalse(f.call.submitPickedUpload(original,f.source(f.guestSource),selectedSha(f.uploadBytes)))
            assertEquals(0,f.guestReads.get())
        }
    }
    @Test(timeout = 40_000) fun lostPinnedHandleRefusesExistingTicketWithoutSourceWork() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            f.approve(); f.connected(); f.metadata(); val original = ticket(f)
            f.relay.dropAll(); f.call.networkChanged(NetworkWatch.Event.AVAILABLE)
            selectedAwait(5000,"actual handle loss terminal") { f.call.view.relayFileRoute == RelayFileRoute.ENDED }
            assertFalse(f.call.checkPickedUploadCurrent(original))
            refused(f.call.checkPickedUpload(f.area.id,"x",1),"relay-unavailable")
            assertEquals(0,f.guestReads.get())
        }
    }
    @Test(timeout = 30_000) fun actualDirectPreservesUnrestrictedLegacyPreparation() {
        SelectedActorsFixture(temp.newFolder(),direct = true).use { f ->
            f.approve(); f.connected()
            assertSame(BbsDialer.PickedUploadCheck.Direct,f.call.checkPickedUpload(f.area.id,"x",65_537))
            assertSame(BbsDialer.PickedUploadCheck.Direct,f.call.checkPickedUpload(f.area.id,"x",-1))
            f.call.upload(f.area.id,"legacy.bin",f.source(f.guestSource),selectedSha(f.uploadBytes))
            selectedAwait(5000,"unchanged actual direct upload saved") { f.call.view.sent.contains("legacy.bin") }
        }
    }
    @Test(timeout = 30_000) fun timedOutReadOnlyQueryKeepsSingleSlotUntilActorConsumesIt() {
        SelectedActorsFixture(temp.newFolder(),direct = true).use { f ->
            f.approve(); f.connected()
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            val local = f.source(f.guestSource)
            val blocked = object : FileAreas.Source {
                override val size: Long get() = local.size
                override fun read(offset: Long, into: ByteArray, length: Int): Int {
                    entered.countDown(); check(release.await(10,TimeUnit.SECONDS))
                    return local.read(offset,into,length)
                }
            }
            try {
                f.call.upload(f.area.id,"blocked.bin",blocked,selectedSha(f.uploadBytes))
                assertTrue(entered.await(5,TimeUnit.SECONDS))
                refused(f.call.checkPickedUpload(f.area.id,"x",1),"preparation-busy")
                assertNotNull(selectedField(f.call,"pickedQuery").let { it as AtomicReference<*> }.get())
                val before = System.nanoTime()
                refused(f.call.checkPickedUpload(f.area.id,"x",1),"preparation-busy")
                assertTrue("second query cannot queue behind timed-out query",System.nanoTime()-before < TimeUnit.MILLISECONDS.toNanos(500))
                release.countDown()
                selectedAwait(5000,"actor consumes cancelled query slot") {
                    (selectedField(f.call,"pickedQuery") as AtomicReference<*>).get() == null
                }
                assertSame(BbsDialer.PickedUploadCheck.Direct,f.call.checkPickedUpload(f.area.id,"x",1))
            } finally { release.countDown() }
        }
    }
    @Test(timeout = 30_000) fun actorSelfWaitFailsFastAndCloseCancelsWaitingQueryIndependently() {
        SelectedActorsFixture(temp.newFolder(),direct = true).use { f ->
            f.approve(); f.connected()
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            val answer = AtomicReference<BbsDialer.PickedUploadCheck?>()
            val returnedAt = AtomicReference<Long?>()
            val queryFailure = AtomicReference<Throwable?>()
            val readHeld = java.util.concurrent.atomic.AtomicBoolean()
            val local = f.source(f.guestSource)
            val blocked = object : FileAreas.Source {
                override val size: Long get() = local.size
                override fun read(offset: Long, into: ByteArray, length: Int): Int {
                    refused(f.call.checkPickedUpload(f.area.id,"self",1),"preparation-busy")
                    val deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
                    var interrupted = false
                    readHeld.set(true)
                    entered.countDown()
                    try {
                        while (release.count != 0L) {
                            val remaining = deadline-System.nanoTime()
                            check(remaining > 0) { "owned source gate exceeded original10s budget" }
                            try { release.await(remaining,TimeUnit.NANOSECONDS) }
                            catch (_: InterruptedException) { interrupted = true }
                        }
                    } finally {
                        readHeld.set(false)
                        if (interrupted) Thread.currentThread().interrupt()
                    }
                    // Cancellation has no reason to perform new provider/file IO after release.
                    return if (interrupted) -1 else local.read(offset,into,length)
                }
            }
            var query: Thread? = null
            var primary: Throwable? = null
            try {
                f.call.upload(f.area.id,"closing.bin",blocked,selectedSha(f.uploadBytes))
                assertTrue(entered.await(5,TimeUnit.SECONDS))
                query = Thread {
                    try { answer.set(f.call.checkPickedUpload(f.area.id,"x",1)) }
                    catch (failure: Throwable) { queryFailure.set(failure) }
                    finally { returnedAt.set(System.nanoTime()) }
                }.also { it.start() }
                selectedAwait(1000,"single query admitted while actor held") {
                    (selectedField(f.call,"pickedQuery") as AtomicReference<*>).get() != null
                }
                val closingAt = System.nanoTime()
                f.call.close()
                query.join(1000); assertFalse(query.isAlive)
                queryFailure.get()?.let { throw it }
                refused(checkNotNull(answer.get()),"preparation-busy")
                assertTrue("query released independently of blocked actor retirement",checkNotNull(returnedAt.get())-closingAt < TimeUnit.SECONDS.toNanos(1))
                assertTrue("actual actor remains alive before explicit source release",(selectedField(f.call,"worker") as Thread).isAlive)
                assertTrue("actual source read remains held across close",readHeld.get())
                assertEquals(1L,release.count)
                assertNull((selectedField(f.call,"pickedQuery") as AtomicReference<*>).get())
            } catch (failure: Throwable) {
                primary = failure
                throw failure
            } finally {
                release.countDown()
                var cleanup: Throwable? = null
                try { query?.join(1000); check(query?.isAlive != true) { "owned query caller did not retire" } }
                catch (failure: Throwable) { cleanup = failure }
                queryFailure.get()?.let { failure ->
                    if (cleanup == null) cleanup = failure else if (cleanup !== failure) cleanup.addSuppressed(failure)
                }
                cleanup?.let { failure ->
                    val original = primary
                    if (original == null) throw failure else if (original !== failure) original.addSuppressed(failure)
                }
            }
        }
    }
}
