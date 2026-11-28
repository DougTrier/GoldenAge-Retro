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
import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.transfer.Transfer
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.Socket

/**
 * INV-677 to INV-679 (baseline 1070): the person's path on a disposable Android 13+ emulator with its Wi-Fi off.
 * Start sharing nearby says there is no Wi-Fi and offers Make a hotspot; that makes Android's local-only hotspot and
 * opens the page on it with the join code shown; Stop closes the page and the hotspot. Emulator only: it turns the
 * emulator's Wi-Fi off and on, which a person's device never has done to it (INV-569).
 */
@RunWith(AndroidJUnit4::class)
class NearbyHotspot1070Test {
    @get:Rule val ui = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).close()
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun shown(id: Int) = ui.onAllNodes(hasText(text(id))).fetchSemanticsNodes().isNotEmpty()
    private fun press(id: Int) = ui.onNodeWithText(text(id)).performScrollTo().performClick()

    @After fun restore() {
        NearbyShare.stop(context)
        ui.waitUntil(15_000) { NearbyShare.now.value !is Nearby.Open }
        shell("svc wifi enable")
    }

    @Test fun withNoWifiTheHotspotOpensThePageAndStopClosesBoth() {
        assumeTrue("Android 13+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        assumeTrue("a disposable emulator only", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, Manifest.permission.NEARBY_WIFI_DEVICES)
        runCatching { automation.grantRuntimePermission(context.packageName, "android.permission.ACCESS_LOCAL_NETWORK") }
        shell("svc wifi disable")
        val off = SystemClock.elapsedRealtime() + 20_000
        while (Transfer.localAddress(context) != null && SystemClock.elapsedRealtime() < off) Thread.sleep(250)
        assertTrue("Wi-Fi is off", Transfer.localAddress(context) == null)
        val before = LocalInterfaces.current().flatMap { it.second }.toSet<InetAddress>()

        ui.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { NearbyPanel(theme) } }
        press(R.string.share1063_start)
        ui.waitUntil(20_000) { NearbyShare.now.value == Nearby.NoNetwork }
        ui.waitUntil(5_000) { shown(R.string.share1063_no_network) && shown(R.string.share1070_make) }

        press(R.string.share1070_make)
        ui.waitUntil(40_000) { (NearbyShare.now.value as? Nearby.Open)?.join != null || NearbyShare.now.value is Nearby.HotspotFailed }
        val open = NearbyShare.now.value
        assertTrue("Android made the hotspot: $open", open is Nearby.Open)
        open as Nearby.Open
        val join = assertNotNullJoin(open)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(text(R.string.share1070_join_words, join.ssid, join.passphrase))).fetchSemanticsNodes().isNotEmpty() }
        val host = open.address.substringBefore(':')
        val address = InetAddress.getByName(host)
        assertFalse("the page is on the new hotspot, not an old network", address in before)
        Socket(host, open.address.substringAfter(':').toInt()).use { socket ->
            socket.soTimeout = 10_000
            socket.getOutputStream().apply {
                write("GET / HTTP/1.1\r\nHost: ${open.address}\r\nConnection: close\r\n\r\n".toByteArray()); flush()
            }
            assertTrue(String(socket.getInputStream().readBytes(), Charsets.UTF_8).startsWith("HTTP/1.1 200"))
        }

        press(R.string.share1063_stop)
        ui.waitUntil(15_000) { NearbyShare.now.value == Nearby.Off }
        val gone = SystemClock.elapsedRealtime() + 10_000
        while (LocalInterfaces.current().any { (_, list) -> address in list } && SystemClock.elapsedRealtime() < gone) Thread.sleep(250)
        assertFalse("Stop closed the hotspot", LocalInterfaces.current().any { (_, list) -> address in list })
    }

    private fun assertNotNullJoin(open: Nearby.Open): HotspotJoin { assertNotNull("the join code", open.join); return open.join!! }
}
