/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.bbs.android

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.peer.meet.PublicFileRoute
import java.security.KeyStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Native Android TLS/Keystore/public discovery only; does not establish normal BBS UI qualification. */
@RunWith(AndroidJUnit4::class)
class PublicBbsFileRouteTest {
    private fun route(host: Boolean): PublicFileRoute = Class.forName("com.goldenageretro.bbs.android.PublicBbsFileRoute")
        .getDeclaredConstructor(Boolean::class.javaPrimitiveType).apply { isAccessible=true }.newInstance(host) as PublicFileRoute
    private fun trust(pin: ByteArray): javax.net.ssl.X509TrustManager =
        Class.forName("com.goldenageretro.bbs.android.PublicBbsFileRoute\$PinnedTrust")
            .getDeclaredConstructor(ByteArray::class.java).apply { isAccessible=true }.newInstance(pin) as javax.net.ssl.X509TrustManager
    private fun aliases(): Set<String> = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().toSet()
    @Test(timeout=90000) fun explicitPublicStreamTransfersAndRetiresItsEphemeralIdentity() {
        val before=aliases(); val caller=route(false); val host=route(true)
        try {
            assertTrue(caller.retired); assertTrue(host.retired); assertFalse(caller.ready); assertNull(caller.pollSignal())
            assertEquals(before,aliases())
            caller.request()
            val end=SystemClock.elapsedRealtime()+65000
            while (!caller.ready || !host.ready) {
                caller.pollSignal()?.let(host::receiveSignal); host.pollSignal()?.let(caller::receiveSignal)
                assertFalse("caller public setup failed: ${caller.failureReason}; host=${host.failureReason}",caller.failed); assertFalse("host public setup failed: ${host.failureReason}; caller=${caller.failureReason}",host.failed)
                assertTrue("bounded setup",SystemClock.elapsedRealtime()<end); Thread.sleep(20)
            }
            val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val created=aliases()-before
            assertEquals(2,created.size)
            val certificate=store.getCertificate(created.first()) as java.security.cert.X509Certificate
            val fingerprint=java.security.MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            trust(fingerprint).checkServerTrusted(arrayOf(certificate),"RSA")
            try {
                trust(ByteArray(32)).checkServerTrusted(arrayOf(certificate),"RSA")
                fail("wrong certificate pin accepted")
            } catch (_: java.security.cert.CertificateException) { }
            try {
                trust(fingerprint).checkClientTrusted(emptyArray(),"RSA")
                fail("empty peer chain accepted")
            } catch (_: java.security.cert.CertificateException) { }
            val total=196608; var sent=0; var received=0; val deadline=SystemClock.elapsedRealtime()+10000
            while (received<total) {
                if(sent<total) {
                    val bytes=ByteArray(minOf(8192,total-sent)) { ((sent+it)%251).toByte() }
                    if(caller.offer(1,bytes)) sent+=bytes.size
                }
                host.pollFrame()?.let { frame ->
                    assertEquals(1,frame.channel); assertTrue(frame.bytes.size<=PublicFileRoute.MAX_FRAME_BYTES)
                    frame.bytes.forEachIndexed { i,b -> assertEquals(((received+i)%251).toByte(),b) }
                    received+=frame.bytes.size
                }
                assertFalse(caller.failed); assertFalse(host.failed)
                assertTrue("bounded data",SystemClock.elapsedRealtime()<deadline); Thread.sleep(1)
            }
            assertEquals(total,sent); assertEquals(total,received)
        } finally {
            caller.close(); host.close(); val end=SystemClock.elapsedRealtime()+12000
            while ((!caller.retired || !host.retired) && SystemClock.elapsedRealtime()<end) Thread.sleep(20)
            assertTrue("actual caller worker/key retirement",caller.retired); assertTrue("actual host worker/key retirement",host.retired)
            assertEquals(before,aliases())
        }
    }
    @Test(timeout=5000) fun malformedSignalFailsOnlyInertRouteWithoutCreatingKeys() {
        val before=aliases(); val route=route(true)
        route.receiveSignal("{}".toByteArray()); assertTrue(route.failed); assertFalse(route.ready); assertTrue(route.retired)
        route.close(); assertEquals(before,aliases())
    }
    @Test(timeout=230000) fun permanentControlSurvivesIdleThenTransfersBothWaysAndRetires() {
        val before=aliases();val caller=route(false);val host=route(true)
        try {
            caller.request()
            val setupEnd=SystemClock.elapsedRealtime()+65000
            while (!caller.ready || !host.ready) {
                caller.pollSignal()?.let(host::receiveSignal);host.pollSignal()?.let(caller::receiveSignal)
                assertFalse("idle caller setup: ${caller.failureReason}",caller.failed)
                assertFalse("idle host setup: ${host.failureReason}",host.failed)
                assertTrue("idle setup deadline",SystemClock.elapsedRealtime()<setupEnd);Thread.sleep(20)
            }
            val idleEnd=SystemClock.elapsedRealtime()+130000
            while (SystemClock.elapsedRealtime()<idleEnd) {
                assertTrue("caller remains ready: ${caller.failureReason}",caller.ready && !caller.failed)
                assertTrue("host remains ready: ${host.failureReason}",host.ready && !host.failed)
                Thread.sleep(1000)
            }
            assertNull("control never becomes application data",caller.pollFrame())
            assertNull("control never becomes application data",host.pollFrame())
            val upload=ByteArray(8192) { (it%251).toByte() };val reply=ByteArray(1024) { 7 }
            assertTrue(caller.offer(1,upload));assertTrue(host.offer(0,reply))
            var gotUpload=false;var gotReply=false;val dataEnd=SystemClock.elapsedRealtime()+10000
            while (!gotUpload || !gotReply) {
                host.pollFrame()?.let { assertFalse(gotUpload);assertEquals(1,it.channel);assertArrayEquals(upload,it.bytes);gotUpload=true }
                caller.pollFrame()?.let { assertFalse(gotReply);assertEquals(0,it.channel);assertArrayEquals(reply,it.bytes);gotReply=true }
                assertFalse("post-idle caller: ${caller.failureReason}",caller.failed)
                assertFalse("post-idle host: ${host.failureReason}",host.failed)
                assertTrue("post-idle data deadline",SystemClock.elapsedRealtime()<dataEnd);Thread.sleep(10)
            }
        } finally {
            caller.close();host.close();val end=SystemClock.elapsedRealtime()+12000
            while ((!caller.retired || !host.retired) && SystemClock.elapsedRealtime()<end) Thread.sleep(20)
            assertTrue("idle caller worker/key retirement",caller.retired)
            assertTrue("idle host control/writer/worker/key retirement",host.retired)
            assertEquals(before,aliases())
        }
    }
}
