/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.R as BbsR

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.DirectoryFolder
import com.goldenageretro.bbs.FileAreas
import com.goldenageretro.bbs.FileInbox
import com.goldenageretro.bbs.PhoneBook
import com.goldenageretro.bbs.TrustStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.AndroidNetworkWatch
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.peer.PeerIdentity
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.net.DirectConnection
import com.goldenageretro.peer.net.NetworkWatch
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.net.DatagramSocket
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/**
 * AV-10 network on a device (IMPLEMENTATION-BASELINE-541; QA-09.16; INV-220, INV-223, INV-230, INV-246, INV-250): Android's
 * real default-network callback, airplane mode and a Wi-Fi to mobile switch made by this test through the shell, the real
 * app's BBS page, a BBS engine and a caller on relays inside the test (never a public one), with the direct link on this
 * device's real network addresses so that losing the network really cuts it.
 *
 * Changes the network only on a disposable emulator, or on a device the run names with `-e bbsNetworkDevice <Build.DEVICE>`;
 * every test puts Wi-Fi, mobile data and airplane mode back afterwards. On API 37 it grants Goldenage local network access
 * for the direct link; the run's host steps take it back afterwards (revoking it here would end this process).
 */
@RunWith(AndroidJUnit4::class)
class BbsNetworkChangeTest {
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var storageLease: AndroidBbsTestStorage.Lease? = null
    /** Owns real cache storage before the activity starts, as BbsPageTest does; personal BBS files are never used. */
    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() { storageLease = AndroidBbsTestStorage.open(context) }
        override fun after() {
            waitUntil(10_000, "BBS fixture quiescent") { !AndroidBbs.inFront && BbsService.current == null && AndroidBbs.call == null }
            storageLease?.close()
        }
    }
    private val fast = RelayPool.Settings(baseBackoffMs = 100, maxBackoffMs = 2_000, stableMs = 1_000, connectTimeoutMs = 1_000,
        idleTimeoutMs = 5_000, pingEveryMs = 1_000)
    /** The BBS's relays wait 2.5 to 5 minutes after a failure: only the network's return can bring them back within the test. */
    private val slowRelays = RelayPool.Settings(baseBackoffMs = 300_000, maxBackoffMs = 300_000, stableMs = 60_000,
        connectTimeoutMs = 1_000, idleTimeoutMs = 60_000, pingEveryMs = 10_000)
    /** This device's own addresses on its networks: the direct link goes over them, so airplane mode cuts it. */
    private val realAddresses = { s: DatagramSocket -> DirectConnection.hostCandidates(s) }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }
    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }
    private fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().toString(Charsets.UTF_8) }
    private fun log(message: String) { Log.i(TAG, message) }
    private fun fp(identity: SoftwareIdentity) = PeerIdentity.fingerprintOf(identity.publicKey)
    private fun defaultIs(transport: Int): Boolean =
        connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it)?.hasTransport(transport) } == true

    /** Network changes only where the run allows them: a disposable emulator, or the device it names. */
    private fun mayChangeTheNetwork() {
        val named = InstrumentationRegistry.getArguments().getString("bbsNetworkDevice")
        assertTrue("network changes run only on a disposable emulator or a device named by the run",
            Build.MODEL.contains("sdk_gphone") || (named != null && named == Build.DEVICE))
    }

    private fun networkBack() {
        shell("cmd connectivity airplane-mode disable")
        shell("svc wifi enable")
        shell("svc data enable")
        waitUntil(120_000, "the network back") { connectivity.activeNetwork != null }
        // Back is not settled: mobile data often returns first and Wi-Fi replaces it moments later, which the next
        // test's watch then sees as a change at its start (root's device finding, baseline 541 F1). Wait until one
        // validated default network has held for STEADY_MS.
        var held: Any? = null
        var since = 0L
        waitUntil(120_000, "the network settled") {
            val now = connectivity.activeNetwork
            val validated = now != null && connectivity.getNetworkCapabilities(now)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val clock = android.os.SystemClock.elapsedRealtime()
            if (!validated || now != held) { held = now; since = clock }
            validated && clock - since >= STEADY_MS
        }
    }

    private var dataBefore: Map<String, String> = emptyMap()
    private fun personalData(): Map<String, String> = listOf("bbs", "bbs-calls")
        .flatMap { name -> File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList() }
        .associate { it.relativeTo(context.noBackupFilesDir).path to com.goldenageretro.peer.relay.NostrEvent.hex(
            java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes())) }

    @Before fun startOnline() {
        dataBefore = personalData()
        ui.activityRule.scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        if (Build.MODEL.contains("sdk_gphone")) networkBack()
        assertTrue("start with a network", connectivity.activeNetwork != null)
    }

    @After fun everythingBack() {
        AndroidBbs.hangUp()
        AndroidBbs.callFactory = null
        BbsService.turnOff(context)
        waitUntil(10_000, "the BBS off") { BbsService.current == null }
        BbsService.factory = null
        if (Build.MODEL.contains("sdk_gphone") || InstrumentationRegistry.getArguments().getString("bbsNetworkDevice") == Build.DEVICE) networkBack()
        assertEquals("the device's own BBS data changed", dataBefore, personalData())
    }

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** The direct link on real addresses needs local network access on Android 17 (INV-328); granted, never asked. */
    private fun localAccess() {
        if (!LocalNetworkAccess.allowed(context)) instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            LocalNetworkAccess.PERMISSION)
        assertTrue(LocalNetworkAccess.allowed(context))
    }

    private fun useRelays(relays: List<TestRelay>) {
        val dir = File(context.cacheDir, "bbs-network-test").apply { deleteRecursively() }
        BbsService.factory = { _ ->
            BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder),
                System::currentTimeMillis), relays.map { it.uri }, "Network test BBS", "Welcome to the network test.",
                System::currentTimeMillis, candidates = realAddresses, allowLoopback = false, poolSettings = slowRelays)
        }
    }

    private fun turnedOn(): BbsEngine {
        press(text(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_off)) || present(text(BbsR.string.bbs_state_on)) }
        press(text(BbsR.string.bbs_turn_on))
        ui.waitUntil(15_000) { present(text(BbsR.string.bbs_state_on)) }
        AndroidBbs.setSounds(context, false)
        return checkNotNull(BbsService.current)
    }

    // ---- the watch itself ------------------------------------------------------------------------------------------------

    /** One callback for the process, given back each time: Android's per-app limit is never reached (coil #2567, flutter #68265). */
    @Test fun subscribingAndClosingManyTimesNeverRunsOutOfCallbacks() {
        repeat(150) { round ->
            val subscription = AndroidNetworkWatch.subscribe(context) { }
            assertEquals("registered on round $round", 1, AndroidNetworkWatch.registrations)
            subscription.close()
            subscription.close()
            assertEquals("given back on round $round", 0, AndroidNetworkWatch.registrations)
        }
    }

    /** Android's real reports, read through the watch: a Wi-Fi to mobile switch ends online; airplane mode is lost, then back. */
    @Test fun theWatchFollowsAWifiSwitchAndAirplaneMode() {
        mayChangeTheNetwork()
        val heard = CopyOnWriteArrayList<NetworkWatch.Event>()
        val first = AndroidNetworkWatch.subscribe(context) { heard += it }
        val second = AndroidNetworkWatch.subscribe(context) { }
        try {
            assertEquals("one callback for the process", 1, AndroidNetworkWatch.registrations)
            waitUntil(30_000, "Wi-Fi the default") { defaultIs(NetworkCapabilities.TRANSPORT_WIFI) }
            Thread.sleep(2_000)
            assertTrue(AndroidNetworkWatch.online)
            assertEquals("the starting point is no change", emptyList<NetworkWatch.Event>(), heard.toList())

            shell("svc wifi disable")
            waitUntil(60_000, "mobile the default") { defaultIs(NetworkCapabilities.TRANSPORT_CELLULAR) }
            waitUntil(15_000, "told the network moved") { heard.lastOrNull() == NetworkWatch.Event.AVAILABLE }
            assertTrue("online on mobile", AndroidNetworkWatch.online)
            log("Wi-Fi to mobile: $heard")
            heard.clear()

            shell("svc wifi enable")
            waitUntil(60_000, "Wi-Fi the default again") { defaultIs(NetworkCapabilities.TRANSPORT_WIFI) }
            waitUntil(15_000, "told the network moved back") { heard.lastOrNull() == NetworkWatch.Event.AVAILABLE }
            assertTrue(AndroidNetworkWatch.online)
            log("mobile to Wi-Fi: $heard")
            heard.clear()

            shell("cmd connectivity airplane-mode enable")
            waitUntil(30_000, "told the network is lost") { NetworkWatch.Event.LOST in heard }
            assertFalse(AndroidNetworkWatch.online)
            shell("cmd connectivity airplane-mode disable")
            waitUntil(120_000, "told the network is back") { heard.lastOrNull() == NetworkWatch.Event.AVAILABLE && AndroidNetworkWatch.online }
            log("airplane mode: $heard")
        } finally {
            first.close()
            second.close()
        }
        assertEquals("the callback given back", 0, AndroidNetworkWatch.registrations)
    }

    // ---- the SYSOP's BBS -------------------------------------------------------------------------------------------------

    /**
     * The BBS on with a friend connected; airplane mode: the page says there is no network and lists nobody as connected;
     * on return the line goes, the relay it lost rejoins at once (not after its minutes of backoff), and the friend is either
     * still connected or was told the network ended the call.
     */
    @Test fun aRunningBbsSaysItHasNoNetworkListsNobodyAndRejoinsItsRelaysOnReturn() {
        mayChangeTheNetwork()
        allowNotifications()
        localAccess()
        TestRelay().use { shared -> TestRelay().use { own ->
            useRelays(listOf(shared, own))
            val bbs = turnedOn()
            val mike = SoftwareIdentity()
            bbs.approve(fp(mike), TrustStore.Length.HOUR)
            val book = PhoneBook.open(BbsStateStore(File(context.cacheDir, "bbs-network-friend").apply { deleteRecursively() },
                syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
            BbsDialer(mike, listOf(shared.uri), "Mike", book, System::currentTimeMillis, realAddresses, allowLoopback = false,
                poolSettings = fast).use { friend ->
                AndroidNetworkWatch.subscribe(context, friend::networkChanged).use {
                    friend.dial(bbs.number)
                    waitUntil(30_000, "the friend connected") { friend.view.status == BbsDialer.Status.CONNECTED }
                    ui.waitUntil(10_000) { present("● Mike") }
                    waitUntil(5_000, "the BBS on its own relay") { own.connections.get() == 1 }
                    shell("cmd connectivity airplane-mode enable")
                    // Its own relay's connection goes with the network: from here it would wait minutes to try again.
                    own.dropAll()
                    ui.waitUntil(30_000) { present(text(BbsR.string.bbs_network_lost)) && !present("● Mike") }
                    Thread.sleep(3_000)
                    assertTrue("still said while offline", present(text(BbsR.string.bbs_network_lost)))
                    shell("cmd connectivity airplane-mode disable")
                    waitUntil(120_000, "the network back") { connectivity.activeNetwork != null }
                    val back = System.currentTimeMillis()
                    ui.waitUntil(20_000) { !present(text(BbsR.string.bbs_network_lost)) }
                    waitUntil(20_000, "the BBS's own relay rejoined at once") { own.connections.get() >= 2 }
                    log("own relay rejoined ${System.currentTimeMillis() - back} ms after the network returned")
                    waitUntil(60_000, "the friend's call went on or ended saying why: ${friend.view}") {
                        val f = friend.view
                        (f.status == BbsDialer.Status.CONNECTED && present("● Mike")) ||
                            (f.status == BbsDialer.Status.ENDED && f.endReason == BbsDialer.NETWORK)
                    }
                    log("friend after the spell: ${friend.view.status} ${friend.view.endReason}")
                }
            }
        } }
    }

    // ---- a call with a download ------------------------------------------------------------------------------------------

    private class Call(val dialer: BbsDialer, val folder: File, val sha256: ByteArray, val size: Long)

    /** The BBS on with a 4 MiB shared file; this device calls it from the page and the download is under way. */
    private fun downloading(relay: TestRelay, use: (Call) -> Unit) {
        val file = File(context.cacheDir, "bbs-network-big.bin")
        val folder = File(context.cacheDir, "bbs-network-downloads").apply { deleteRecursively(); mkdirs() }
        try {
            file.writeBytes(kotlin.random.Random(541).nextBytes(4 * 1024 * 1024))
            val sha = FileInbox.hash(file)
            useRelays(listOf(relay))
            val bbs = turnedOn()
            val area = bbs.sysop { _, host ->
                host.createArea("Homebrew", isPrivate = false).also { host.share(it.id, "big.bin", FileAreas.LocalFile(file), sha, file.path) }
            }
            val mike = SoftwareIdentity()
            bbs.approve(fp(mike), TrustStore.Length.HOUR)
            AndroidBbs.callFactory = { c ->
                BbsDialer(mike, listOf(relay.uri), "Mike", AndroidBbs.book(c), System::currentTimeMillis, realAddresses,
                    allowLoopback = false, poolSettings = fast, downloads = FileInbox(DirectoryFolder(folder)))
            }
            press(text(BbsR.string.bbs_connect))
            ui.waitUntil(10_000) { present(text(BbsR.string.bbs_dial_label)) }
            assertTrue(AndroidBbs.dial(context, bbs.number))
            ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_connected)) }
            val dialer = checkNotNull(AndroidBbs.call)
            dialer.listFiles(area.id)
            waitUntil(10_000, "the file listed") { dialer.view.files[area.id]?.size == 1 }
            dialer.download(dialer.view.files.getValue(area.id).single().id)
            waitUntil(30_000, "the download under way") { (dialer.view.downloading?.written ?: 0) > 0 }
            use(Call(dialer, folder, sha, file.length()))
        } finally {
            AndroidBbs.hangUp()
            AndroidBbs.callFactory = null
            AndroidBbs.book(context).all().forEach { AndroidBbs.book(context).forget(it.number) }
            file.delete()
            folder.deleteRecursively()
        }
    }

    private fun partials(folder: File) = folder.listFiles()!!.filter { FileInbox.isPartial(it.name) }

    /** The call ended because of the network: said on the page, the file reported, nothing half-written left. */
    private fun endedSayingSo(call: Call) {
        val v = call.dialer.view
        assertEquals(BbsDialer.Status.ENDED, v.status)
        assertEquals(BbsDialer.NETWORK, v.endReason)
        assertEquals("the download reported as not saved", 1, v.notSaved)
        assertEquals("nothing half-written left", emptyList<File>(), partials(call.folder))
        assertEquals("nothing published", 0, call.folder.list()!!.size)
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_call_ended_network)) && present(text(BbsR.string.bbs_not_saved_file)) }
    }

    /**
     * A short spell of airplane mode mid-download (about the time a network switch takes): the call goes on and the file
     * arrives whole and checked, or the call ends saying the network is why, with the file reported. Never a damaged file.
     */
    @Test fun aDownloadAcrossAShortAirplaneSpellArrivesWholeOrIsReported() {
        mayChangeTheNetwork()
        allowNotifications()
        localAccess()
        TestRelay().use { relay ->
            downloading(relay) { call ->
                shell("cmd connectivity airplane-mode enable")
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_network_lost)) }
                Thread.sleep(5_000)
                shell("cmd connectivity airplane-mode disable")
                waitUntil(180_000, "kept or ended: ${call.dialer.view}") {
                    val v = call.dialer.view
                    v.saved == listOf("big.bin") || v.status == BbsDialer.Status.ENDED
                }
                val v = call.dialer.view
                log("short spell: ${v.status} ${v.endReason} saved=${v.saved} notSaved=${v.notSaved}")
                if (v.status == BbsDialer.Status.ENDED) endedSayingSo(call)
                else {
                    assertEquals(BbsDialer.Status.CONNECTED, v.status)
                    val kept = File(call.folder, "big.bin")
                    assertEquals(call.size, kept.length())
                    assertArrayEquals("whole, byte for byte", call.sha256, FileInbox.hash(kept))
                    assertEquals(emptyList<File>(), partials(call.folder))
                    ui.waitUntil(20_000) { !present(text(BbsR.string.bbs_call_network_lost)) }
                }
            }
        }
    }

    /** Airplane mode longer than the 30 seconds a silent link is given (INV-230): the call ends saying so, the file reported. */
    @Test fun aLongAirplaneSpellEndsTheCallSayingSoAndReportsTheFile() {
        mayChangeTheNetwork()
        allowNotifications()
        localAccess()
        TestRelay().use { relay ->
            downloading(relay) { call ->
                shell("cmd connectivity airplane-mode enable")
                ui.waitUntil(30_000) { present(text(BbsR.string.bbs_call_network_lost)) }
                waitUntil(60_000, "the call ends within the consent limit: ${call.dialer.view}") {
                    call.dialer.view.status == BbsDialer.Status.ENDED
                }
                assertFalse("ended while offline", call.dialer.view.network)
                endedSayingSo(call)
                shell("cmd connectivity airplane-mode disable")
                waitUntil(120_000, "the network back") { connectivity.activeNetwork != null }
                Thread.sleep(5_000)
                assertEquals("never redialled unseen", BbsDialer.Status.ENDED, call.dialer.view.status)
                log("long spell: ${call.dialer.view.status} ${call.dialer.view.endReason}")
            }
        }
    }

    private companion object {
        const val TAG = "BbsNetworkChangeTest"

        /** How long one validated default network must hold before the network counts as back (baseline 541 F1). */
        const val STEADY_MS = 3_000L
    }
}
