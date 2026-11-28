/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.SyncthingRelayWire as Wire
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class SyncthingRelayWireTest {
    @Test fun responsesExposeOnlyNumericDispositionWithoutUntrustedServerText() {
        fun response(code: Int, trailing: Boolean = false): Wire.Message = Wire.Message(4, ByteArrayOutputStream().also {
            DataOutputStream(it).apply { writeInt(code); writeInt(4); write(byteArrayOf(80,87,78,33)); if (trailing) writeInt(7) }
        }.toByteArray())
        Wire.success(response(0))
        for ((message,expected) in listOf(response(1) to "relay refused code=1", response(0,true) to "relay response trailing=4")) {
            try { Wire.success(message); fail("invalid response accepted") }
            catch (problem: IllegalArgumentException) { assertEquals(expected,problem.message); assertFalse(problem.message.orEmpty().contains("PWN!")) }
        }
    }

    @Test fun permanentControlSendsPingAndAnswersCrossedPingsBeforePong() {
        val input=ByteArrayInputStream(frame(0,0)+frame(0,0)+frame(1,0))
        val output=ByteArrayOutputStream()
        Wire.controlRound(input,output)
        val sent=ByteArrayInputStream(output.toByteArray())
        assertEquals(0,Wire.read(sent).type)
        assertEquals(1,Wire.read(sent).type)
        assertEquals(1,Wire.read(sent).type)
        assertEquals(0,sent.available());assertEquals(0,input.available())
    }
    @Test fun permanentControlRejectsWrongFramesMalformedBodyAndPingFlood() {
        for (bytes in listOf(frame(6,0),frame(7,0),frame(0,1)+byteArrayOf(1),frame(1,1)+byteArrayOf(1),
            ByteArrayOutputStream().also { out -> repeat(8) { out.write(frame(0,0)) };out.write(frame(1,0)) }.toByteArray())) {
            bad { Wire.controlRound(ByteArrayInputStream(bytes),ByteArrayOutputStream()) }
        }
    }
    @Test fun permanentControlTruncationNeverCompletesRound() {
        try { Wire.controlRound(ByteArrayInputStream(frame(1,0).dropLast(1).toByteArray()),ByteArrayOutputStream());fail("truncated control accepted") }
        catch (_: java.io.EOFException) { }
    }
    private fun bad(action: () -> Unit) { try { action(); fail("accepted malformed input") } catch (_: IllegalArgumentException) { } }
    private fun frame(type: Int, size: Int, magic: Int = -1636189120): ByteArray = ByteArrayOutputStream().also {
        DataOutputStream(it).apply { writeInt(magic); writeInt(type); writeInt(size) }
    }.toByteArray()
    @Test fun boundedHeadersRejectNegativeOversizeWrongMagicAndUnexpectedBody() {
        listOf(frame(6,-1), frame(6,4097), frame(8,0), frame(0,1), frame(6,0,0)).forEach {
            bad { Wire.read(ByteArrayInputStream(it)) }
        }
        val output = ByteArrayOutputStream(); Wire.write(output, 0)
        assertEquals(0, Wire.read(ByteArrayInputStream(output.toByteArray())).type)
    }
    @Test fun deviceIdChecksumAndCanonicalPublicEndpoint() {
        val id = "S6XZMAO-C2B2UKA-UKRH7UC-AZFPOG3-RE6GQN6-WYKWK7T-LJGXDQT-IPYR5QL"
        val endpoint = checkNotNull(Wire.endpoint(URI("relay://184.82.141.140:1237/?id=$id")))
        assertEquals(32, Wire.deviceId(id).size)
        assertEquals(Wire.hex(Wire.deviceId(id)), endpoint.pin)
        bad { Wire.deviceId(id.dropLast(1)+"A") }
        val pin = "ab".repeat(32)
        listOf("127.0.0.1","10.0.0.1","100.64.0.1","169.254.1.2","172.16.0.1","192.168.1.1",
            "198.18.1.1","192.0.2.1","203.0.113.1","224.0.0.1","0.1.1.1","example.com","1.02.3.4").forEach {
            assertNull(it, Wire.endpoint(it,443,pin))
        }
        assertNull(Wire.endpoint("8.8.8.8",0,pin)); assertNull(Wire.endpoint("8.8.8.8",443,pin.uppercase()))
    }
    @Test fun invitationsBindPeerKeyEndpointPortRoleAndExactLength() {
        val endpoint = checkNotNull(Wire.endpoint("8.8.8.8",443,"ab".repeat(32)))
        val peer = ByteArray(32) { 1 }; val key = ByteArray(32) { 2 }
        fun invitation(from: ByteArray = peer, token: ByteArray = key, address: ByteArray = endpoint.address,
            port: Int = 443, role: Int = 1, extra: Boolean = false): Wire.Message = Wire.Message(6, ByteArrayOutputStream().also {
            it.write(Wire.vector(from)); it.write(Wire.vector(token)); it.write(Wire.vector(address))
            DataOutputStream(it).apply { writeInt(port); writeInt(role); if (extra) writeInt(0) }
        }.toByteArray())
        assertArrayEquals(key, Wire.invitation(invitation(),peer,endpoint).key)
        bad { Wire.invitation(invitation(from=ByteArray(32)),peer,endpoint) }
        bad { Wire.invitation(invitation(token=ByteArray(32)),peer,endpoint) }
        bad { Wire.invitation(invitation(address=byteArrayOf(127,0,0,1)),peer,endpoint) }
        bad { Wire.invitation(invitation(port=80),peer,endpoint) }
        bad { Wire.invitation(invitation(role=2),peer,endpoint) }
        bad { Wire.invitation(invitation(extra=true),peer,endpoint) }
    }
    @Test fun independentMembershipUsesFullDirectoryInsteadOfAnotherRandomSample() {
        val id="S6XZMAO-C2B2UKA-UKRH7UC-AZFPOG3-RE6GQN6-WYKWK7T-LJGXDQT-IPYR5QL"
        val one="relay://8.8.8.8:443/?id=$id"; val two="relay://8.8.4.4:443/?id=$id"
        fun rows(urls: List<String>) = com.goldenageretro.peer.relay.Json.write(mapOf("relays" to urls.map { mapOf("url" to it,"stats" to emptyMap<String,Any>()) })).toByteArray()
        val selected=Wire.catalog(rows(listOf(one))).single()
        assertFalse("absence from another random sample is not nonmembership", Wire.catalog(rows(listOf(two))).contains(selected))
        val full=rows(List(1039) { if(it==1000) one else two })
        bad { Wire.catalog(full) }
        val admitted=Wire.catalog(full,full=true)
        assertTrue(admitted.contains(selected))
        assertFalse(admitted.contains(selected.copy(pin="cd".repeat(32))))
        assertFalse(admitted.contains(selected.copy(port=80)))
    }
    @Test fun catalogByteEntryDepthAndUtf8BoundsRemainEnforced() {
        fun refused(bytes: ByteArray, full: Boolean=true) { try { Wire.catalog(bytes,full); fail("unsafe catalog accepted") } catch (_: Exception) { } }
        refused(ByteArray(1024*1024+1)); refused(byteArrayOf(0xc3.toByte(),0x28))
        refused("""{"relays":[]}""".toByteArray())
        val rows=com.goldenageretro.peer.relay.Json.write(mapOf("relays" to List(2049) { mapOf("url" to "invalid") })).toByteArray()
        refused(rows)
        var nested: Any = 1L
        repeat(9) { nested = listOf(nested) }
        refused(com.goldenageretro.peer.relay.Json.write(mapOf("relays" to listOf(mapOf("url" to "invalid", "nested" to nested)))).toByteArray())
    }
    @Test fun fullMetadataFractionsAndLargeNumbersDoNotRelaxSignedWireJson() {
        val id="S6XZMAO-C2B2UKA-UKRH7UC-AZFPOG3-RE6GQN6-WYKWK7T-LJGXDQT-IPYR5QL"
        val url="relay://8.8.8.8:443/?id=$id"
        val quoted=com.goldenageretro.peer.relay.Json.write(url)
        val full="""{"relays":[{"url":$quoted,"location":{"latitude":12.345,"longitude":-5.6e1},"stats":{"bytesProxied":999999999999999999999}}]}"""
        assertEquals(checkNotNull(Wire.endpoint(URI(url))),Wire.catalog(full.toByteArray(),full=true).single())
        try { com.goldenageretro.peer.relay.Json.parse(full); fail("signed-wire fractions accepted") } catch (_: Exception) { }
    }
    @Test fun projectionRejectsDuplicatesMalformedNumbersAndEveryMetadataBudget() {
        val url="relay://8.8.8.8:443/?id=S6XZMAO-C2B2UKA-UKRH7UC-AZFPOG3-RE6GQN6-WYKWK7T-LJGXDQT-IPYR5QL"
        val quoted=com.goldenageretro.peer.relay.Json.write(url)
        fun refused(text: String) { try { Wire.catalog(text.toByteArray(),true); fail("unsafe projection accepted") } catch (_: Exception) { } }
        fun row(fields: Map<String,Any?>) = com.goldenageretro.peer.relay.Json.write(mapOf("relays" to listOf(fields)))
        refused("""{"relays":[{"url":$quoted,"u\u0072l":$quoted}]}""")
        for (number in listOf("01","1.","1e+","NaN","9".repeat(1025)))
            refused("""{"relays":[{"url":$quoted,"ignored":$number}]}""")
        refused(row(mapOf("url" to url,"ignored" to "x".repeat(16385))))
        refused(row(mapOf("url" to "x".repeat(2049))))
        refused(row(mapOf("url" to url,"x".repeat(257) to 1L)))
        refused(row(mapOf("url" to url,"ignored" to (0..128).associate { "k$it" to 0L })))
        refused(row(mapOf("url" to url,"ignored" to List(100001) { 0L })))
    }
    @Test fun responseRejectsNonzeroPaddingTrailingBytesAndRefusal() {
        fun response(code: Int, padding: Int = 0, extra: Boolean = false) = Wire.Message(4, ByteArrayOutputStream().also {
            DataOutputStream(it).apply { writeInt(code); writeInt(1); writeByte(65); writeByte(padding); writeShort(0); if (extra) writeInt(0) }
        }.toByteArray())
        Wire.success(response(0))
        bad { Wire.success(response(1)) }; bad { Wire.success(response(0,1)) }; bad { Wire.success(response(0,extra=true)) }
    }
}
