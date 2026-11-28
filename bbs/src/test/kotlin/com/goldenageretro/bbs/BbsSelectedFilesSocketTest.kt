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

import com.goldenageretro.peer.HandshakeOutcome
import com.goldenageretro.peer.PeerHandshake
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.VersionRange
import com.goldenageretro.peer.link.ReliableLink
import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.meet.Rendezvous
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Envelope
import com.goldenageretro.peer.relay.Sealed
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Actual actor/application proof, not standalone guest/channel transport. Default/direct controls stay separate. */
class BbsSelectedFilesSocketTest {
    @get:Rule val temp = TemporaryFolder()
    private data class Observation(val tag: String, val contentCharacters: Int, val firstObservedAt: Long)

    /** Pure encoding prerequisite only: independent real Sessions, actual reliable packets and existing outer encoders. */
    private fun controlAndBulkSizes(f: SelectedActorsFixture): Pair<Int,List<Int>> {
        val initiator = PeerHandshake.Initiator(SoftwareIdentity(),VersionRange(1,1))
        val responder = PeerHandshake.Responder(SoftwareIdentity(),VersionRange(1,1))
        val verified = initiator.receive(checkNotNull(responder.receive(initiator.start()))) as HandshakeOutcome.Verified
        val other = responder.finish(checkNotNull(verified.finalMessage)) as HandshakeOutcome.Verified
        val keys = P256Dh.generateKeyPair()
        val ephemeralRelayKey = Bip340.newSecretKey()
        fun contentSize(plain: ByteArray): Int {
            val cipher = verified.session.seal(plain)
            val frame = CallFrame.encode(CallFrame.SelectedAfter(ByteArray(CallFrame.ID_LEN),cipher))
            val sealed = Sealed.seal(keys.public,frame,CallFrame.TO_BBS)
            return Envelope.event(f.hostTag,sealed,ephemeralRelayKey,1).content.length
        }
        try {
            val request = "a".repeat(16); val transfer = "b".repeat(16)
            val hash = SessionProtocol.hex(selectedSha(f.downloadBytes))
            val tuple = SessionProtocol.FileReceipt(request,transfer,"download",65_536,hash)
            val shapes = listOf(
                SessionProtocol.encode(SessionProtocol.AREAS_GET),
                SessionProtocol.encode(SessionProtocol.AREAS,mapOf("areas" to listOf(mapOf("id" to f.area.id,"name" to "A","uploads" to true)))),
                SessionProtocol.encode(SessionProtocol.FILES_GET,mapOf("area" to f.area.id)),
                SessionProtocol.encode(SessionProtocol.FILES,mapOf("area" to f.area.id,"files" to listOf(mapOf("id" to f.entry.id,"name" to "download.bin","size" to 65_536L)))),
                SessionProtocol.encode(SessionProtocol.DOWNLOAD,mapOf("file" to f.entry.id,"offset" to 0L,"request" to request)),
                SessionProtocol.encode(SessionProtocol.UPLOAD,mapOf("area" to f.area.id,"name" to "upload.bin","size" to 65_536L,"sha256" to hash,"request" to request)),
                SessionProtocol.encode(SessionProtocol.DOWNLOAD_START,tuple.fields()+mapOf("file" to f.entry.id,"offset" to 0L,"name" to "download.bin")),
                SessionProtocol.encode(SessionProtocol.UPLOAD_READY,tuple.copy(direction = "upload").fields()+mapOf("area" to f.area.id)),
                SessionProtocol.encode(SessionProtocol.FILE_SAVED,tuple.copy(name = "download (2).bin").fields()),
                SessionProtocol.encode(SessionProtocol.FILE_SAVED_ACK,tuple.fields()),
                SessionProtocol.encode(SessionProtocol.FILE_SAVED,tuple.copy(direction = "upload",name = "upload (2).bin").fields()),
                SessionProtocol.encode(SessionProtocol.FILE_SAVED_ACK,tuple.copy(direction = "upload").fields()),
                SessionProtocol.encode(SessionProtocol.REFUSED,tuple.fields()+mapOf("reason" to "r".repeat(CallFrame.MAX_NAME_CHARS))),
                SessionProtocol.encode(SessionProtocol.FILE_METADATA_REFUSED,mapOf("operation" to "files","area" to f.area.id,"reason" to "too-large")),
                SessionProtocol.encode(SessionProtocol.NOT_FOUND,mapOf("area" to f.area.id,"file" to f.entry.id)),
            )
            val small = ArrayList<Int>()
            for (shape in shapes) {
                val packets = ArrayList<ByteArray>()
                val link = ReliableLink({ 0L },{ packets += it.copyOf() },{ _, _ -> },keepAlive = false)
                assertTrue(link.send(ReliableLink.CHAT,shape))
                assertEquals("every actual tiny-fixture control fits one reliable packet",1,packets.size)
                small += contentSize(byteArrayOf(4)+packets.single())
            }
            val offer = RelayFileCapability.offer(f.endpoint.hash,RelayFileCapability.Limits(),ByteArray(16))
            val accept = RelayFileCapability.accept(f.endpoint.hash,RelayFileCapability.Limits(),ByteArray(16),ByteArray(16))
            small += contentSize(offer); small += contentSize(accept)
            // Derived from actual padding output, not a different global frame/metadata cap.
            val smallMaximum = contentSize(byteArrayOf(4)+java.nio.ByteBuffer.allocate(25).put(2).putLong(-1).putLong(-1).putLong(0).array())
            assertTrue("all shapes,capability and reliable ACK stay in the same smallest padding class",small.all { it <= smallMaximum })
            assertEquals(792,smallMaximum)
            var now = 0L
            val wire = ArrayDeque<ByteArray>(); val acknowledgments = ArrayDeque<ByteArray>()
            val sizes = ArrayList<Int>()
            val sender = ReliableLink({ now },{ packet ->
                val view = checkNotNull(ReliableLink.inspect(packet))
                assertEquals(ReliableLink.PacketKind.DATA,view.kind)
                assertEquals(ReliableLink.BULK,view.channel)
                sizes += contentSize(byteArrayOf(4)+packet)
                wire.add(packet.copyOf())
            },{ _, _ -> },keepAlive = false)
            val receiver = ReliableLink({ now },{ acknowledgments.add(it.copyOf()) },{ _, _ -> },keepAlive = false)
            val first = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD,transfer,0L,f.downloadBytes,SessionProtocol.Bulk.CHUNK)
            val rest = f.downloadBytes.copyOfRange(SessionProtocol.Bulk.CHUNK,f.downloadBytes.size)
            val second = SessionProtocol.Bulk.encode(SessionProtocol.Bulk.DOWNLOAD,transfer,SessionProtocol.Bulk.CHUNK.toLong(),rest,rest.size)
            assertTrue(sender.send(ReliableLink.BULK,first)); assertTrue(sender.send(ReliableLink.BULK,second))
            repeat(1000) {
                while (wire.isNotEmpty()) receiver.receive(wire.removeFirst())
                now += 21; receiver.tick()
                while (acknowledgments.isNotEmpty()) sender.receive(acknowledgments.removeFirst())
                sender.tick()
                if (sizes.size == 58 && wire.isEmpty() && sender.bufferedSendBytes == 0L) {
                    assertTrue(sizes.first() > smallMaximum && sizes.last() > smallMaximum)
                    assertEquals(57,sizes.count { it > smallMaximum })
                    return smallMaximum to sizes
                }
            }
            throw AssertionError("bounded real reliable encoder fixture did not finish58DATA")
        } finally { verified.session.close(); other.session.close() }
    }

    @Test(timeout = 180_000) fun approvedSlowActorsTransfer64KiBEachWayWithShaSavedAndNoOverwrite() {
        SelectedActorsFixture(temp.newFolder()).use { f ->
            val (smallMaximum,expectedBulkSizes) = controlAndBulkSizes(f)
            f.approve(); f.connected(); f.metadata()
            assertEquals(Rendezvous.State.SLOW_LANE,checkNotNull(f.rendezvous()).state)
            assertEquals(65_536L,f.call.view.relayFileLimit)
            val fp = PeerIdentity.fingerprintOf(f.friend.publicKey)
            val channel = f.engine.inspect { _, host -> host.connected().single().channel }
            val observations = LinkedHashMap<String,Observation>()
            fun sample() {
                val now = System.nanoTime()
                for (event in f.relay.stored) {
                    val tag = selectedTagOf(event) ?: continue
                    if (tag != f.hostTag && tag != f.replyTag) continue
                    val id = event["id"] as String
                    if (!observations.containsKey(id)) observations[id] = Observation(tag,(event["content"] as String).length,now)
                }
                assertTrue("test observations bounded",observations.size <= 2048)
            }
            sample()
            val started = System.nanoTime()
            f.call.download(f.entry.id)
            f.call.upload(f.area.id,"upload.bin",f.source(f.guestSource),selectedSha(f.uploadBytes))
            selectedAwait(5_000,"both real sources active on selected BULK") { sample(); f.hostReads.get() > 0 && f.guestReads.get() > 0 }
            assertFalse("initial queued bytes are not a saved receipt",f.call.view.relayFileDispositions.values.any {
                it.result == RelayFileDisposition.Result.SAVED_LOCAL || it.result == RelayFileDisposition.Result.SAVED_REMOTE
            })
            f.chatAndBoard(text = "during-actual-bulk")
            assertTrue("chat/board finishes while some real file work remains",f.call.view.relayFileWorkPending)
            selectedAwait(130_000,"both SHA-verified local saves and remote SAVED receipts/ACK retirement") {
                sample()
                val caller = f.call.view.relayFileDispositions
                val host = f.engine.inspect { _, bbs -> bbs.fileRouteDispositions(fp,channel) }
                caller["download"]?.result == RelayFileDisposition.Result.SAVED_LOCAL &&
                    caller["upload"]?.result == RelayFileDisposition.Result.SAVED_REMOTE &&
                    host["download"]?.result == RelayFileDisposition.Result.SAVED_REMOTE &&
                    host["upload"]?.result == RelayFileDisposition.Result.SAVED_LOCAL &&
                    !f.call.view.relayFileWorkPending && !f.engine.inspect { _, bbs -> bbs.fileRoutePending(fp,channel) }
            }
            sample()
            assertArrayEquals(byteArrayOf(11,22,33),f.hostSentinel.readBytes())
            assertArrayEquals(byteArrayOf(44,55,66),f.guestSentinel.readBytes())
            assertArrayEquals(f.uploadBytes,File(f.hostDirectory,"upload (2).bin").readBytes())
            assertArrayEquals(f.downloadBytes,File(f.guestDirectory,"download (2).bin").readBytes())
            assertArrayEquals(selectedSha(f.uploadBytes),selectedSha(File(f.hostDirectory,"upload (2).bin").readBytes()))
            assertArrayEquals(selectedSha(f.downloadBytes),selectedSha(File(f.guestDirectory,"download (2).bin").readBytes()))
            assertArrayEquals(f.uploadBytes,f.guestSource.readBytes()); assertArrayEquals(f.downloadBytes,f.hostSource.readBytes())
            assertTrue(f.call.view.sent.contains("upload (2).bin")); assertTrue(f.call.view.saved.contains("download (2).bin"))
            assertTrue("spy received no selected subscription",f.spy.requests.none { it == "bbs-selected-in" || it == "reply-selected" })
            assertTrue("spy received zero selected-tag publication",f.spy.stored.none { selectedTagOf(it) == f.hostTag || selectedTagOf(it) == f.replyTag })
            val expectedLarge = expectedBulkSizes.count { it > smallMaximum }
            for (tag in listOf(f.hostTag,f.replyTag)) {
                val large = observations.values.filter { it.tag == tag && it.contentCharacters > smallMaximum }
                assertTrue("all large BULK publications observed; retransmissions may add",large.size >= expectedLarge)
                val first = large.minOf { it.firstObservedAt }; val last = large.maxOf { it.firstObservedAt }
                val span = TimeUnit.NANOSECONDS.toMillis(last-first)
                val histogram = observations.values.filter { it.tag == tag }.groupingBy { it.contentCharacters }.eachCount()
                println("SELECTED_FIRST_OBSERVATIONS tag=$tag large=${large.size} span_ms=$span histogram=$histogram timed_inference=${if (span >= 57_000) "SUPPORTED" else "NOT_QUALIFIED_SAMPLING"}")
            }
            println("SELECTED_APPLICATION action_to_saved_ms=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)} source_to_saved_not_emitter=true")
            f.assertNoPartials()
        }
    }

    @Test(timeout = 30_000) fun configuredDirectWinPreservesExistingFilesAndMetadata() {
        SelectedActorsFixture(temp.newFolder(),direct = true).use { f ->
            f.approve(); f.connected()
            assertEquals(RelayFileRoute.LEGACY,f.call.view.relayFileRoute)
            assertNullLimit(f.call.view.relayFileLimit)
            assertTrue(f.call.view.areas.any { it.id == f.area.id })
            f.metadata()
            f.call.download(f.entry.id)
            f.call.upload(f.area.id,"upload.bin",f.source(f.guestSource),selectedSha(f.uploadBytes))
            selectedAwait(10_000,"unchanged actual direct files both ways") {
                f.call.view.saved.contains("download (2).bin") && f.call.view.sent.contains("upload (2).bin")
            }
            assertArrayEquals(f.downloadBytes,File(f.guestDirectory,"download (2).bin").readBytes())
            assertArrayEquals(f.uploadBytes,File(f.hostDirectory,"upload (2).bin").readBytes())
            f.chatAndBoard()
        }
    }

    @Test(timeout = 40_000) fun nullPolicySlowFilesStayRefusedAndChatWorks() {
        SelectedActorsFixture(temp.newFolder(),configured = false).use { f ->
            f.approve(expectLive = false); f.connected(); f.metadata()
            f.call.download(f.entry.id)
            selectedAwait(5000,"original slow route needs-direct refusal") { f.call.view.refusals.contains("needs-direct") }
            assertEquals(RelayFileRoute.LEGACY,f.call.view.relayFileRoute)
            assertFalse(selectedField(checkNotNull(f.rendezvous()),"fileChildCreated") as Boolean)
            assertTrue(f.relay.requests.none { it == "bbs-selected-in" || it == "reply-selected" })
            assertTrue(f.spy.requests.none { it == "bbs-selected-in" || it == "reply-selected" })
            assertEquals(0,f.hostReads.get())
            f.chatAndBoard()
        }
    }

    private fun assertNullLimit(value: Long?) { assertEquals(null,value) }
}
