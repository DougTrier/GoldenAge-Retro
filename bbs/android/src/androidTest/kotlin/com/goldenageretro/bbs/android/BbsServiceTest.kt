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

package com.goldenageretro.bbs.android

import android.app.NotificationManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.Announcement
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.TrustStore
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The BBS service on a real device (INV-140, INV-276; BBS-SERVICE.md): a local relay inside the test, never the public
 * ones. Goldenage is in front, as the SYSOP's screen is when the BBS is turned on.
 */
@RunWith(AndroidJUnit4::class)
class BbsServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val notifications = context.getSystemService(NotificationManager::class.java)

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }

    private fun ours() = notifications.activeNotifications.filter { it.id == BbsService.NOTIFICATION && it.packageName == context.packageName }

    /**
     * On Android 13+ the notification needs the permission the SYSOP allows when turning the BBS on; granted here as they
     * would. (Without it Android runs the service and hides the notification; revoking it mid-test ends the app's process,
     * so that case is not exercised here.)
     */
    private fun allowNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun inFront(block: () -> Unit) {
        // The BBS module's own test package has no launcher activity: these cases run in the launcher's test package
        // (app/build.gradle.kts adds this folder), and here say so as a prerequisite, never a crash (INV-509).
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        assumeTrue("prerequisite: an app with a launcher activity (the launcher's own test package)", launch != null)
        AndroidBbsTestStorage.requireNotHome(context)
        allowNotifications()
        ActivityScenario.launch<android.app.Activity>(launch!!).use { block() }
    }

    @After fun off() {
        BbsService.turnOff(context)
        BbsService.factory = null
        waitUntil(10_000, "the BBS off after the test") { BbsService.current == null && !BbsService.finishing }
    }

    @Test fun turningOnRunsTheBbsWithItsNotificationAndItsTurnOffEndsIt() = inFront {
        TestRelay().use { relay ->
            val dir = File(context.cacheDir, "bbs-service-test").apply { deleteRecursively() }
            BbsService.factory = { _ ->
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Test BBS", "Hello", System::currentTimeMillis,
                    candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true)
            }
            assertTrue("started by the screen in front", BbsService.turnOn(context))
            waitUntil(10_000, "the BBS on") { BbsService.current?.isOn == true }
            waitUntil(15_000, "the announcement on the relay") { relay.stored.any { it["kind"] == Announcement.KIND.toLong() } }
            val note = ours().single()
            assertTrue("one ongoing notification", note.isOngoing)
            assertEquals(BbsService.CHANNEL, note.notification.channelId)
            // The SYSOP turns it off from the notification itself.
            note.notification.actions.single().actionIntent.send()
            waitUntil(10_000, "the BBS off") { BbsService.current == null && !BbsService.finishing }
            waitUntil(10_000, "the notification gone") { ours().isEmpty() }
            dir.deleteRecursively()
        }
    }

    /**
     * INV-306: turning the BBS off ends its notice watcher, and a look that is stopped passes the stop on, so turning it on
     * again never leaves two watchers doubling every notice (found on the Flip 2, 2026-09-29).
     */
    @Test fun turningOffEndsTheNoticeWatcherAndAStoppedLookPassesTheStopOn() = inFront {
        TestRelay().use { relay ->
            val dir = File(context.cacheDir, "bbs-service-test").apply { deleteRecursively() }
            BbsService.factory = { _ ->
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Test BBS", "Hello", System::currentTimeMillis,
                    candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) }, allowLoopback = true)
            }
            fun watchers() = Thread.getAllStackTraces().keys.count { it.name == BbsService.WATCHER_NAME && it.isAlive }
            repeat(3) { round ->
                assertTrue(BbsService.turnOn(context))
                waitUntil(10_000, "on, round $round") { BbsService.current?.isOn == true }
                assertEquals("one watcher while on", 1, watchers())
                // A look stopped part-way through keeps the stop, so its watcher can end.
                val engine = checkNotNull(BbsService.current)
                Thread.currentThread().interrupt()
                BbsNotices(context).look(engine)
                assertTrue("the stop was passed on", Thread.interrupted())
                BbsService.turnOff(context)
                waitUntil(10_000, "off, round $round") { BbsService.current == null && !BbsService.finishing }
                waitUntil(10_000, "no watcher left after round $round") { watchers() == 0 }
            }
            dir.deleteRecursively()
        }
    }

    @Test fun withoutAUsableIdentityTheBbsStaysOffAndSaysWhy() = inFront {
        val app = BbsService.identity
        BbsService.identity = { null }
        try {
            assertTrue(BbsService.turnOn(context))
            waitUntil(10_000, "the reason") { BbsService.problem == BbsService.Problem.NO_IDENTITY }
            assertNull("not on", BbsService.current)
            waitUntil(10_000, "no notification left behind") { ours().isEmpty() }
        } finally {
            BbsService.identity = app
        }
    }

    /**
     * Doug, 2026-09-29: "GoldenAge Retro BBS" until the SYSOP renames it in Settings. A rename with the BBS off goes to the
     * saved state; with it on, through the engine, so callers see it at once and one copy never overwrites the other (INV-283).
     */
    @Test fun settingsRenamesTheBbsWhetherItIsOnOrOff() {
        // On owned fixture storage, taken before the app is in front and given back after: the app's own saved BBS and
        // the process's cached state are never touched, and the cache is what it was once the lease closes (INV-507;
        // baseline 571: moving the saved files aside and back left the cached state named "Night Owl" for every later
        // class in the same process).
        val lease = AndroidBbsTestStorage.open(context)
        try { inFront { renames(File(lease.directory, "bbs")) } } finally {
            lease.close()
            lease.directory.deleteRecursively()
        }
    }

    private fun renames(saved: File) {
        fun onDisk() = BbsState.open(BbsStateStore(saved, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
        assertEquals("GoldenAge Retro BBS", AndroidBbs.name(context))
        assertTrue(AndroidBbs.rename(context, "Doug's Arcade", "Come in"))
        assertEquals("Doug's Arcade", AndroidBbs.name(context))
        assertEquals("written before it returns", "Doug's Arcade", onDisk().name)
        assertFalse("an empty name is refused", AndroidBbs.rename(context, "  ", "Come in"))
        assertEquals("Doug's Arcade", AndroidBbs.name(context))
        TestRelay().use { relay ->
            BbsService.factory = { c ->
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), AndroidBbs.state(c), listOf(relay.uri), "Test BBS", "Hello",
                    System::currentTimeMillis, candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)) },
                    allowLoopback = true)
            }
            assertTrue(BbsService.turnOn(context))
            waitUntil(10_000, "the BBS on") { BbsService.current?.isOn == true }
            assertEquals("the SYSOP's name, not the default", "Doug's Arcade", BbsService.current?.host?.name)
            assertTrue(AndroidBbs.rename(context, "Night Owl", "Late games"))
            assertEquals("callers see it at once", "Night Owl", BbsService.current?.host?.name)
            BbsService.turnOff(context)
            waitUntil(10_000, "the BBS off") { BbsService.current == null && !BbsService.finishing }
        }
        assertEquals("Night Owl", AndroidBbs.name(context))
        assertEquals("Late games", AndroidBbs.welcome(context))
        assertEquals("Night Owl", onDisk().name)
    }

    /**
     * INV-858: turning the BBS off never holds Android's main thread, even while its worker is stuck in a slow turn; a
     * turn-on before that worker has finished is refused with its reason, and works once it has.
     */
    @Test fun turningOffNeverHoldsTheMainThreadAndATurnOnWaitsForTheOldWorker() = inFront {
        TestRelay().use { relay ->
            val dir = File(context.cacheDir, "bbs-stop-test").apply { deleteRecursively() }
            val holding = java.util.concurrent.atomic.AtomicBoolean(false)
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            BbsService.factory = { _ ->
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Test BBS", "Hello", {
                        if (holding.get()) {
                            entered.countDown()
                            val end = System.nanoTime() + 15_000_000_000L
                            while (System.nanoTime() < end) {
                                try { if (release.await(50, java.util.concurrent.TimeUnit.MILLISECONDS)) break }
                                catch (_: InterruptedException) { }
                            }
                        }
                        System.currentTimeMillis()
                    },
                    candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(),
                        s.localPort)) }, allowLoopback = true)
            }
            try {
                assertTrue(BbsService.turnOn(context))
                waitUntil(10_000, "the BBS on") { BbsService.current?.isOn == true }
                holding.set(true)
                assertTrue("the worker reached the held turn", entered.await(10, java.util.concurrent.TimeUnit.SECONDS))

                BbsService.turnOff(context)
                waitUntil(10_000, "the BBS off for the screens") { BbsService.current == null }
                val started = System.nanoTime()
                InstrumentationRegistry.getInstrumentation().runOnMainSync { }
                val mainMs = (System.nanoTime() - started) / 1_000_000
                assertTrue("the main thread answered at once ($mainMs ms)", mainMs < 1_000)
                assertTrue("the old worker is honestly still finishing", BbsService.finishing)

                assertTrue(BbsService.turnOn(context))
                waitUntil(10_000,
                    "a turn-on refused with its reason") { BbsService.problem == BbsService.Problem.STILL_STOPPING }
                assertNull("no second BBS beside the old worker", BbsService.current)

                release.countDown()
                waitUntil(10_000, "the old worker finished") { !BbsService.finishing }
                assertTrue(BbsService.turnOn(context))
                waitUntil(10_000, "on again once it finished") { BbsService.current?.isOn == true }
            } finally {
                release.countDown()
                dir.deleteRecursively()
            }
        }
    }

    /**
     * INV-885 (baseline 1175): turning the BBS off and a turn-on that must be refused never wait for a screen holding
     * the screens' lock. A status refresh holds it while it waits for the held worker; then the lock is held outright.
     */
    @Test fun turningOffAndARefusedTurnOnNeverWaitForAScreenHoldingTheLock() = inFront {
        TestRelay().use { relay ->
            val dir = File(context.cacheDir, "bbs-lock-test").apply { deleteRecursively() }
            val holding = java.util.concurrent.atomic.AtomicBoolean(false)
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val held = java.util.concurrent.CountDownLatch(1)
            val letGo = java.util.concurrent.CountDownLatch(1)
            BbsService.factory = { _ ->
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(),
                    BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis),
                    listOf(relay.uri), "Test BBS", "Hello", {
                        if (holding.get()) {
                            entered.countDown()
                            val end = System.nanoTime() + 20_000_000_000L
                            while (System.nanoTime() < end) {
                                try { if (release.await(50, java.util.concurrent.TimeUnit.MILLISECONDS)) break }
                                catch (_: InterruptedException) { }
                            }
                        }
                        System.currentTimeMillis()
                    },
                    candidates = { s -> listOf(InetSocketAddress(InetAddress.getLoopbackAddress(),
                        s.localPort)) }, allowLoopback = true)
            }
            try {
                assertTrue(BbsService.turnOn(context))
                waitUntil(10_000, "the BBS on") { BbsService.current?.isOn == true }
                holding.set(true)
                assertTrue("the worker reached the held turn", entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
                // A screen's status refresh: it holds the screens' lock while it waits for the held worker.
                val refresh = Thread { runCatching { AndroidBbs.view(context) } }.apply { start() }
                Thread.sleep(500)
                assertTrue("the refresh is waiting for the worker", refresh.isAlive)

                val off = System.nanoTime()
                BbsService.turnOff(context)
                waitUntil(10_000, "the BBS off for the screens") { BbsService.current == null }
                InstrumentationRegistry.getInstrumentation().runOnMainSync { }
                val offMs = (System.nanoTime() - off) / 1_000_000
                assertTrue("turned off at once while a screen held the lock ($offMs ms)", offMs < 2_000)
                refresh.join(5_000)

                // Now a screen holds the lock outright; a turn-on while the old worker still finishes is refused at
                // once.
                Thread {
                    synchronized(AndroidBbs.lock) {
                        held.countDown()
                        letGo.await(20, java.util.concurrent.TimeUnit.SECONDS)
                    }
                }.apply { isDaemon = true; start() }
                assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS))
                val on = System.nanoTime()
                assertTrue(BbsService.turnOn(context))
                waitUntil(10_000, "a turn-on refused with its reason") {
                    BbsService.problem == BbsService.Problem.STILL_STOPPING
                }
                InstrumentationRegistry.getInstrumentation().runOnMainSync { }
                val onMs = (System.nanoTime() - on) / 1_000_000
                assertTrue("refused at once while a screen held the lock ($onMs ms)", onMs < 2_000)
            } finally {
                letGo.countDown()
                release.countDown()
                dir.deleteRecursively()
            }
        }
    }

    @Test fun theStateIsWrittenWithThisDevicesOwnFolderFlush() {
        val dir = File(context.cacheDir, "bbs-sync-test").apply { deleteRecursively() }
        val friend = ByteArray(32) { 7 }
        BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis).apply {
            trust.approve(friend, TrustStore.Length.ALWAYS); persist()
        }
        assertTrue(BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis).trust.admit(friend))
        dir.deleteRecursively()
    }

    /**
     * INV-222, INV-322 (IMPLEMENTATION-BASELINE-530): on this device the BBS's timers run on Android's monotonic clock,
     * never the settable wall clock, and the times it keeps on a clock that never goes back.
     */
    @Test fun theBbsTimersRunOnTheMonotonicClockAndKeptTimesNeverGoBack() {
        val before = android.os.SystemClock.elapsedRealtime()
        val read = AndroidBbs.elapsed()
        val after = android.os.SystemClock.elapsedRealtime()
        assertTrue("elapsed realtime, not the wall clock: $read not in $before..$after", read in before..after)
        val kept = List(1_000) { AndroidBbs.steady() }
        assertTrue("never backwards", kept.zipWithNext().all { (a, b) -> b >= a })
    }
}
