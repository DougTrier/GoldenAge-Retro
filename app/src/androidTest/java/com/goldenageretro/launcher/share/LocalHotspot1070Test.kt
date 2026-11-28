/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.Manifest
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ConnectException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * INV-677, INV-679 (baseline 1070): on a real Android 13+ device, Android's local-only hotspot starts with a name and
 * password, its access point's address appears and is a private one, the page answers on it, and closing it takes
 * the address and the port away. A refusal by the device is reported with Android's reason, never passed.
 */
@RunWith(AndroidJUnit4::class)
class LocalHotspot1070Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    @Test fun aHotspotStartsServesThePageAndClosesCompletely() {
        assumeTrue("local-only hotspot by nearby Wi-Fi access is Android 13+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.NEARBY_WIFI_DEVICES)
        val thread = HandlerThread("hotspot1070").apply { start() }
        val hotspot = LocalHotspot(app, Handler(thread.looper))
        val before = LocalInterfaces.current().flatMap { it.second }.toSet<InetAddress>()
        val done = CountDownLatch(1)
        var join: HotspotJoin? = null
        var failure: Int? = null
        hotspot.start(started = { join = it; done.countDown() }, failed = { failure = it; done.countDown() }, stopped = { })
        try {
            assertTrue("Android answered within 30 s", done.await(30, TimeUnit.SECONDS))
            assertEquals("Android refused the hotspot with reason $failure", null, failure)
            val credentials = join!!
            assertTrue(credentials.ssid, credentials.ssid.isNotEmpty())
            assertTrue("a WPA password", credentials.passphrase.length >= 8)
            assertTrue(credentials.qr, credentials.qr.startsWith("WIFI:T:WPA;S:") && credentials.qr.endsWith(";;"))
            var address: java.net.Inet4Address? = null
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (address == null && SystemClock.elapsedRealtime() < deadline) {
                address = LocalInterfaces.appeared(before, LocalInterfaces.current())
                if (address == null) Thread.sleep(250)
            }
            assertNotNull("the access point's address came up: ${LocalInterfaces.current()}", address)
            assertTrue("$address", address!!.isSiteLocalAddress)
            val facts = AppPackage.facts(app)!!
            val server = NearbyServer(address, facts, AppPackage.sha256(facts.file), app.packageName) { }
            server.start()
            val port = server.port
            try {
                Socket(address, port).use { socket ->
                    socket.soTimeout = 10_000
                    socket.getOutputStream().apply {
                        write("GET / HTTP/1.1\r\nHost: ${address.hostAddress}:$port\r\nConnection: close\r\n\r\n".toByteArray()); flush()
                    }
                    val reply = String(socket.getInputStream().readBytes(), Charsets.UTF_8)
                    assertTrue(reply.take(200), reply.startsWith("HTTP/1.1 200"))
                    assertTrue("the code form", "Type the six-digit code" in reply)
                }
            } finally { server.stop() }
            val refused = runCatching { Socket(address, port).use { } }.exceptionOrNull()
            assertTrue("$refused", refused is ConnectException)
            hotspot.close()
            val gone = SystemClock.elapsedRealtime() + 10_000
            while (LocalInterfaces.current().any { (_, list) -> address in list } && SystemClock.elapsedRealtime() < gone) Thread.sleep(250)
            assertNotEquals("the hotspot's address went away", true, LocalInterfaces.current().any { (_, list) -> address in list })
        } finally {
            hotspot.close()
            thread.quitSafely()
        }
    }
}
