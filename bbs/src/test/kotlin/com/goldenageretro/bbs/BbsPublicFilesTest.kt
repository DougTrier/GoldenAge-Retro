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

import com.goldenageretro.peer.meet.PublicFileRoute
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real BBS owners, approvals, encrypted signaling and disk publication; fake bounded public stream, no Internet claim. */
class BbsPublicFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private class Route(val host: Boolean) : PublicFileRoute {
        lateinit var peer: Route
        @Volatile override var ready = false
        @Volatile override var failed = false
        override val retired get() = !ready
        val input = ArrayBlockingQueue<PublicFileRoute.Frame>(3)
        var signal: ByteArray? = null
        @Volatile var holdInput = false
        @Volatile var sentControls = 0
        var requests = 0
        var receivedSignals = 0
        var lastSignal = 0L
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        private fun note(text: String) { if(events.size<12) events.add(text) }
        override fun request() { requests++; signal=byteArrayOf(1) }
        override fun receiveSignal(bytes: ByteArray) { receivedSignals++; if (host) { ready=true; signal=byteArrayOf(2) } else ready=true }
        override fun pollSignal(): ByteArray? {
            val now=System.nanoTime()/1_000_000
            if (now-lastSignal<100 || (!host && ready) || (host && peer.ready)) return null
            lastSignal=now; return signal
        }
        override fun pollFrame(): PublicFileRoute.Frame? = (if (holdInput) null else input.poll()).also { if(it!=null) note("receive:${it.channel}:${String(it.bytes)}") }
        override fun offer(channel: Int,bytes: ByteArray): Boolean {
            val accepted=ready && peer.ready && peer.input.offer(PublicFileRoute.Frame(channel,bytes.copyOf()))
            if (accepted && channel==0) sentControls++
            note("offer:$channel:$accepted:${String(bytes)}"); return accepted
        }
        override fun close() { ready=false; input.clear() }
    }
    @Test(timeout=60000) fun explicitFileListWaitsForHeldAreaRefreshWithoutAnotherUserAction() {
        val host=Route(true);val caller=Route(false);host.peer=caller;caller.peer=host
        SelectedActorsFixture(temp.newFolder(),configured=false,publicRoutes=Pair({host},{caller})).use { f ->
            f.approve();f.connected();f.call.listAreas()
            selectedAwait(10000,"initial explicit areas") { f.call.view.areas.any { it.id==f.area.id } }
            caller.holdInput=true;val before=caller.sentControls;f.call.listAreas()
            selectedAwait(3000,"refresh sent before selecting visible area") {caller.sentControls>before}
            f.call.listFiles(f.area.id)
            f.chatAndBoard(text="selected-while-refresh-held")
            assertNull(f.call.view.files[f.area.id]);caller.holdInput=false
            selectedAwait(5000,"selected list survives pending refresh without a second action") {
                f.call.view.files[f.area.id]?.any {it.id==f.entry.id}==true
            }
            f.assertNoPartials()
        }
    }
    @Test(timeout=60000) fun pendingPublicUploadHasVisibleProgressWithoutClaimingSaved() {
        val host=Route(true);val caller=Route(false);host.peer=caller;caller.peer=host
        SelectedActorsFixture(temp.newFolder(),configured=false,publicRoutes=Pair({host},{caller})).use { f ->
            f.approve();f.connected();f.call.listAreas()
            selectedAwait(10000,"public areas before upload") {f.call.view.areas.any {it.id==f.area.id}}
            caller.holdInput=true;val size=131072L
            val source=object: FileAreas.Source {
                override val size=131072L
                override fun read(offset: Long,into: ByteArray,length: Int): Int {java.util.Arrays.fill(into,0,length,3.toByte());return length}
            }
            val ticket=f.call.checkPickedUpload(f.area.id,"visible.bin",size) as BbsDialer.PickedUploadCheck.Selected
            assertTrue(f.call.submitPickedUpload(ticket.ticket,source,MessageDigest.getInstance("SHA-256").digest(ByteArray(size.toInt()){3})))
            selectedAwait(3000,"pending public upload appears in ordinary progress view") {f.call.view.sending!=null}
            val progress=checkNotNull(f.call.view.sending);assertEquals(f.area.id,progress.area);assertEquals(0L,progress.sent);assertEquals(size,progress.size)
            assertTrue(f.call.view.sent.isEmpty());f.call.close();assertNull(f.call.view.sending)
        }
    }
    @Test(timeout=180000) fun hundredMillionBytesRequiresExplicitFilesAndExactSavedReceipt() {
        val host = Route(true); val caller = Route(false); host.peer=caller; caller.peer=host
        SelectedActorsFixture(temp.newFolder(), configured=false, publicRoutes=Pair({host},{caller})).use { f ->
            f.approve(); f.connected()
            assertEquals(0,caller.requests); assertTrue(f.call.view.areas.isEmpty())
            f.call.listAreas()
            try {
                selectedAwait(10000,"public route and explicit areas") { f.call.view.areas.any { it.id==f.area.id } }
            } catch (problem: Throwable) {
                throw AssertionError("public725 view=${f.call.view} hostReady=${host.ready} callerReady=${caller.ready} requests=${caller.requests} signals=${host.receivedSignals}/${caller.receivedSignals} hostEnd=${f.hostRendezvous()?.fileEnd} callerEnd=${f.rendezvous()?.fileEnd} internals=${f.engine.inspect { _,h ->
                    val t=selectedField(h,"transfers")!!
                    val sessions=selectedField(t,"relaySessions") as Map<*,*>
                    val m=(selectedField(f.engine,"meetings") as List<*>).first()!!
                    listOf("approval="+selectedField(m,"approvalCurrent"),"active="+(selectedField(m,"admission") as BbsDesk.Admission).active,
                        "end="+selectedField(m,"pendingFileEnd"),sessions.values.map { v ->
                            val r=v as RelayFileSession; listOf(r.route,r.routeReason,selectedField(r,"maximum"),selectedField(r,"confirmed")) })
                }} eventsHost=${host.events} eventsCaller=${caller.events} hostState=${f.engine.inspect { _,h -> h.connected().map { listOf(it.channel.relayFileControlOnly,it.channel.relayFileLimit,h.fileRoutePending(it.fingerprint,it.channel),it.channel.publicStreamFiles) } }}",problem)
            }
            assertEquals(PublicFileRoute.MAX_FILE_BYTES,f.call.view.relayFileLimit)
            f.chatAndBoard(text="before-public")
            val size = 100_000_000L
            val source = object : FileAreas.Source {
                override val size = 100_000_000L
                override fun read(offset: Long,into: ByteArray,length: Int): Int {
                    val n = minOf(length.toLong(),size-offset).toInt()
                    if (n<=0) return -1
                    for (i in 0 until n) into[i]=((offset+i)%251).toByte()
                    return n
                }
            }
            val digest=MessageDigest.getInstance("SHA-256"); val buffer=ByteArray(8192); var at=0L
            while (at<size) { val n=source.read(at,buffer,minOf(buffer.size.toLong(),size-at).toInt()); digest.update(buffer,0,n); at+=n }
            val sha=digest.digest()
            val ticket=f.call.checkPickedUpload(f.area.id,"public100.bin",size) as BbsDialer.PickedUploadCheck.Selected
            assertEquals(PublicFileRoute.MAX_FILE_BYTES,ticket.maxFileBytes)
            assertTrue(f.call.submitPickedUpload(ticket.ticket,source,sha))
            selectedAwait(120000,"receiver verified 100MB and exact saved receipt") { f.call.view.sent.contains("public100.bin") }
            val saved=java.io.File(f.hostDirectory,"public100.bin"); assertEquals(size,saved.length())
            val disk=MessageDigest.getInstance("SHA-256")
            saved.inputStream().use { input -> while (true) { val n=input.read(buffer); if(n<0) break; disk.update(buffer,0,n) } }
            assertArrayEquals(sha,disk.digest())
            assertEquals(RelayFileDisposition.Result.SAVED_REMOTE,f.call.view.relayFileDispositions["upload"]?.result)
            f.chatAndBoard(text="after-public"); f.assertNoPartials()
        }
    }
    @Test fun largerHashAndReceiptAreExplicitWhileLegacyLimitRemains() {
        val size=65537L
        val source=object: FileAreas.Source {
            override val size=size
            override fun read(offset: Long,into: ByteArray,length: Int): Int { java.util.Arrays.fill(into,0,length,3.toByte()); return length }
        }
        assertTrue(PickedUpload.hash(source,size,{size},{true}) is PickedUpload.Result.Refused)
        val result=PickedUpload.hash(source,size,{size},{true},PublicFileRoute.MAX_FILE_BYTES)
        assertTrue(result is PickedUpload.Result.Hashed)
        assertEquals(size,PickedUpload.bounded(source,size,PublicFileRoute.MAX_FILE_BYTES).size)
        val fields=mapOf("request" to "0123456789abcdef", "transfer" to "fedcba9876543210", "direction" to "upload", "size" to size,
            "sha256" to "ab".repeat(32), "name" to "file.bin")
        val message=SessionProtocol.decode(SessionProtocol.encode(SessionProtocol.FILE_SAVED,fields),SessionProtocol.FILE_TYPES) as SessionProtocol.Decoded.Message
        assertNull(SessionProtocol.fileReceipt(message,PublicFileRoute.MAX_FILE_BYTES))
        assertNotNull(SessionProtocol.fileReceipt(message,PublicFileRoute.MAX_FILE_BYTES,PublicFileRoute.MAX_FILE_BYTES))
        assertEquals(65536L,RelayReceiveOwner(RelayReceiveOwner.Role.CALLER,{0L}).maxFileBytes)
        assertEquals(PublicFileRoute.MAX_FILE_BYTES,RelayReceiveOwner(RelayReceiveOwner.Role.CALLER,{0L},true).maxFileBytes)
    }
}
