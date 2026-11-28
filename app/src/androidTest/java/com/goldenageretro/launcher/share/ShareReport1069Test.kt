/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.share

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.transfer.Transfer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * INV-674 to INV-676 (baseline 1069): the report-back end to end on one device. This app's real nearby server, on
 * the device's own Wi-Fi address, serves this app's real installed file; the report screen, opened by the link the
 * download page offers, sends nothing until Tell it, and then the server says installed, because this copy was
 * installed from the very file it serves.
 */
@RunWith(AndroidJUnit4::class)
class ShareReport1069Test {
    @get:Rule val ui = createEmptyComposeRule()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var server: NearbyServer
    private val requests = AtomicInteger()

    @Before fun open() {
        val address = Transfer.localAddress(app)
        assertNotNull("the device needs Wi-Fi", address)
        val facts = AppPackage.facts(app)!!
        server = NearbyServer(address!!, facts, AppPackage.sha256(facts.file), app.packageName) { requests.incrementAndGet() }
        server.start()
    }

    @After fun close() { server.stop() }

    private fun text(id: Int, vararg args: Any) = app.getString(id, *args)

    /** A browser's pairing, as the page does it: the code's link answers with the session's address. */
    private fun session(): String {
        val host = server.origin.removePrefix("http://")
        Socket(host.substringBefore(':'), server.port).use { socket ->
            socket.getOutputStream().apply {
                write("GET /c/${server.code} HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray()); flush()
            }
            val reply = String(socket.getInputStream().readBytes(), Charsets.ISO_8859_1)
            return reply.lineSequence().first { it.startsWith("Location: ") }.removePrefix("Location: /s/").trimEnd('/')
        }
    }

    private fun launch(uri: String) = ActivityScenario.launch<ShareReportActivity>(
        Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setClassName(app, ShareReportActivity::class.java.name))

    @Test fun nothingIsSentUntilTellItThenTheServerSaysInstalled() {
        val token = session()
        val host = server.origin.removePrefix("http://")
        val before = requests.get()
        launch("goldenage-share://report?to=$host&s=$token").use {
            ui.waitUntil(10_000) { ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_tell))).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(text(R.string.share1069_ask, host.substringBefore(':'))).assertIsDisplayed()
            Thread.sleep(1_000)
            assertEquals("asking sends nothing", before, requests.get())
            assertEquals(0, server.installed)
            ui.onNodeWithText(text(R.string.share1069_tell)).performClick()
            ui.waitUntil(15_000) { ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_confirmed))).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, server.installed)
            assertEquals(0, server.different)
        }
    }

    @Test fun notNowSendsNothing() {
        val token = session()
        val host = server.origin.removePrefix("http://")
        val before = requests.get()
        launch("goldenage-share://report?to=$host&s=$token").use { scenario ->
            ui.waitUntil(10_000) { ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_not_now))).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(text(R.string.share1069_not_now)).performClick()
            ui.waitUntil(10_000) { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
        }
        assertEquals(before, requests.get())
        assertEquals(0, server.installed)
    }

    /** A link to anything but a private address is refused before anything is offered (TikTok, 2022). */
    @Test fun aLinkToAnywhereElseOffersNothing() {
        val before = requests.get()
        launch("goldenage-share://report?to=8.8.8.8:38727&s=${"A".repeat(22)}").use {
            ui.waitUntil(10_000) { ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_bad_link))).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_tell))).fetchSemanticsNodes().size)
        }
        assertEquals(before, requests.get())
    }
    /** Opaque Android URIs have no query API; refuse them before interpreting a remote destination. */
    @Test fun anOpaqueLinkIsRefusedWithoutCrashingOrSending() {
        val before = requests.get()
        launch("goldenage-share:report").use {
            ui.waitUntil(10_000) {
                ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_bad_link)))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0,
                ui.onAllNodes(androidx.compose.ui.test.hasText(text(R.string.share1069_tell)))
                    .fetchSemanticsNodes().size)
        }
        assertEquals(before, requests.get())
    }
}
