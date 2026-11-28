/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import android.content.Intent
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.FrontWindow
import com.goldenageretro.launcher.MainActivity
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLServerSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Operator-owned fixtures; the original API37 duplicate test requires the reviewed receipt schema.
 * Real local listener; no TLS bypass, HTTP, authentication or upload. See each method for admission.
 * Host MUST retire this disposable app process after every outcome; never reuse a cleanupERROR fixture.
 */
@RunWith(AndroidJUnit4::class)
class TransferRealServiceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val component get() = "${context.packageName}/${TransferService::class.java.name}"
    private val receiptReaders = CopyOnWriteArrayList<ExecutorService>()
    private data class ObservedTransferReceiver692(val server: TransferServer, val state: Receiving.Open)
    private class FixtureBlocked(message: String) : AssertionError("TRANSFER_REAL_FIXTURE_BLOCKED: $message")
    private class CleanupError(message: String) : AssertionError("TRANSFER_REAL_CLEANUP_ERROR: $message; HOST_PROCESS_RETIREMENT_REQUIRED")
    private data class ServiceReceipt(val absent: Boolean, val startsFinished: Boolean)

    /** Real accepted TCP readers; no TLS bypass, authenticated request or upload is attempted. */
    @Test fun stopClosesHeldAcceptedClientsAndRetiresWorkersWithinTheBound() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("transfer_clients839"))
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertTrue(Build.VERSION.SDK_INT in setOf(30, 33))
        assertTrue(Transfer.now.value === Receiving.Off && Transfer.server == null)
        assertTrue(acceptThreads().isEmpty())
        val address = checkNotNull(Transfer.localAddress(context))
        var scenario: ActivityScenario<MainActivity>? = null
        var owner: TransferServer? = null
        val clients = mutableListOf<Socket>()
        try {
            val activity = ActivityScenario.launch(MainActivity::class.java)
            scenario = activity
            activity.onActivity { Transfer.start(it) }
            waitFor("held-client receiver opens") { Transfer.now.value is Receiving.Open && Transfer.server != null }
            val server = checkNotNull(Transfer.server)
            owner = server
            fun connect(): Socket = Socket().also {
                clients += it
                it.soTimeout = 2_000
                it.connect(InetSocketAddress(address, server.port), 1_000)
            }
            repeat(4) { connect() }
            waitFor("all four readers are admitted and active") {
                openClients(server).get() == 4 && pool(server).activeCount == 4
            }
            val extra = connect()
            val refused = try { extra.getInputStream().read() == -1 } catch (_: java.net.SocketException) { true }
            assertTrue("fifth accepted connection is refused", refused)
            clients.first().close()
            waitFor("normal reader retirement releases one slot") {
                openClients(server).get() == 3 && pool(server).activeCount == 3
            }
            connect()
            waitFor("released slot can be reused") { openClients(server).get() == 4 && pool(server).activeCount == 4 }
            activity.onActivity { Transfer.stop(it) }
            waitFor("Stop closes the listener and session") {
                Transfer.server == null && Transfer.now.value === Receiving.Off && socket(server).isClosed
            }
            assertTrue("Stop must close accepted readers, not wait for their socket timeout",
                pool(server).awaitTermination(2, TimeUnit.SECONDS))
            assertEquals(0, openClients(server).get())
            assertTrue(acceptThreads().isEmpty())
            server.stop()
            assertEquals("repeated Stop cannot decrement twice", 0, openClients(server).get())
        } finally {
            clients.forEach { it.close() }
            context.stopService(Intent(context, TransferService::class.java))
            owner?.stop()
            waitFor("own held-client fixture retires") { Transfer.server == null && acceptThreads().isEmpty() }
            assertTrue(owner?.let { pool(it).awaitTermination(5, TimeUnit.SECONDS) } != false)
            instrumentation.runOnMainSync { Transfer.set(Receiving.Off) }
            scenario?.close()
        }
    }

    /** Real time and actual interface loss, with only the already-enabled Wi-Fi restored on every exit. */
    @Test fun actualIdleExpiryAndNetworkLossCloseWithoutRestartingOnReconnection() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("transfer_boundary838"))
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertTrue(Build.VERSION.SDK_INT in setOf(30, 33))
        assertTrue(Transfer.now.value === Receiving.Off && Transfer.server == null)
        assertTrue(acceptThreads().isEmpty())
        assertTrue("Wi-Fi must already be enabled", wifi838("settings get global wifi_on") == "1")
        assertTrue("own local receiving network required", Transfer.localAddress(context) != null)
        if (Build.VERSION.SDK_INT >= 33) assertEquals(PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission("android.permission.POST_NOTIFICATIONS"))
        var scenario: ActivityScenario<MainActivity>? = null
        var changedWifi = false
        val owned = mutableListOf<TransferServer>()
        try {
            val activity = ActivityScenario.launch(MainActivity::class.java)
            scenario = activity
            activity.onActivity { Transfer.start(it) }
            waitFor("idle receiver opens") { Transfer.now.value is Receiving.Open && Transfer.server != null }
            val first = checkNotNull(Transfer.server).also { owned += it }
            val opened = SystemClock.elapsedRealtime()
            waitFor("actual five-minute idle expiry", 335_000) { Transfer.server == null }
            val elapsed = SystemClock.elapsedRealtime() - opened
            assertTrue("no premature idle expiry", elapsed >= 298_000)
            assertTrue("bounded idle expiry", elapsed <= 330_000)
            assertTrue(Transfer.now.value === Receiving.Off && socket(first).isClosed)
            waitFor("idle accept thread retires") { acceptThreads().isEmpty() }
            println("TRANSFER838_ACTUAL_IDLE_MS=$elapsed")
            activity.onActivity { Transfer.start(it) }
            waitFor("explicit network-test session opens") {
                Transfer.server != null && Transfer.now.value is Receiving.Open
            }
            val second = checkNotNull(Transfer.server).also { owned += it }
            assertTrue(second !== first)
            changedWifi = true
            wifi838("svc wifi disable")
            waitFor("actual local interface becomes unavailable", 30_000) { Transfer.localAddress(context) == null }
            waitFor("network-loss watchdog closes receiving", 25_000) {
                Transfer.server == null && Transfer.now.value === Receiving.Off
            }
            assertTrue(socket(second).isClosed)
            waitFor("network-loss accept thread retires") { acceptThreads().isEmpty() }
            wifi838("svc wifi enable")
            waitFor("original Wi-Fi receiving network restored", 60_000) { Transfer.localAddress(context) != null }
            assertTrue("reconnection never grants receiving",
                Transfer.server == null && Transfer.now.value === Receiving.Off)
            assertTrue(owned.all { pool(it).isShutdown })
        } finally {
            if (changedWifi) wifi838("svc wifi enable")
            context.stopService(Intent(context, TransferService::class.java))
            waitFor("own boundary-test service retires") { Transfer.server == null && acceptThreads().isEmpty() }
            waitFor("Wi-Fi restored after any outcome", 60_000) {
                Transfer.localAddress(context) != null
            }
            assertEquals("1", wifi838("settings get global wifi_on"))
            instrumentation.runOnMainSync { Transfer.set(Receiving.Off) }
            scenario?.close()
        }
    }

    /** Closed fixed command set; no caller-supplied shell, credentials, saved-network or cellular changes. */
    private fun wifi838(command: String): String {
        require(command in setOf("settings get global wifi_on", "svc wifi disable", "svc wifi enable"))
        val fd = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).reader().use { it.readText().trim() }
    }

    /** Actual Android service lifecycle, separately admitted from the older API37 receipt fixture. */
    @Test fun frameworkDestructionReturnsOffThenExplicitRestartAndNotificationStopWork() {
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("transfer_lifecycle837"))
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertTrue(Build.VERSION.SDK_INT in setOf(30, 33))
        assertEquals(context.applicationInfo.uid, android.os.Process.myUid())
        assertTrue(Transfer.now.value === Receiving.Off && Transfer.server == null)
        assertTrue(acceptThreads().isEmpty())
        assertTrue("local receiving network required", Transfer.localAddress(context) != null)
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue(manager.activeNotifications.none { it.id == 1601 })
        val owned = mutableListOf<TransferServer>()
        var scenario: ActivityScenario<MainActivity>? = null
        try {
            val activity = ActivityScenario.launch(MainActivity::class.java)
            scenario = activity
            activity.onActivity { Transfer.start(it) }
            waitFor("first actual receiver opens") { Transfer.now.value is Receiving.Open && Transfer.server != null }
            val first = checkNotNull(Transfer.server).also { owned += it }
            val state = Transfer.now.value
            assertTrue(first.port > 0 && !socket(first).isClosed)
            assertTrue(manager.activeNotifications.single { it.id == 1601 }.notification.actions.isNotEmpty())
            activity.recreate()
            activity.onActivity {
                assertTrue("Activity recreation retains exact receiver", Transfer.server === first)
                assertTrue("Activity recreation retains current session", Transfer.now.value === state)
            }
            assertTrue(context.stopService(Intent(context, TransferService::class.java)))
            waitFor("framework destroys listener") { Transfer.server == null && acceptThreads().isEmpty() }
            assertTrue("framework destruction must leave receiving Off", Transfer.now.value === Receiving.Off)
            assertTrue(socket(first).isClosed)
            waitFor("destroyed foreground notification removed") { manager.activeNotifications.none { it.id == 1601 } }
            activity.onActivity { Transfer.start(it) }
            waitFor("explicit fresh Start opens a new session") {
                Transfer.server != null && Transfer.server !== first && Transfer.now.value is Receiving.Open
            }
            val second = checkNotNull(Transfer.server).also { owned += it }
            assertTrue(second.port > 0 && !socket(second).isClosed)
            manager.activeNotifications.single { it.id == 1601 }.notification.actions.single().actionIntent.send()
            waitFor("notification Stop closes receiver") {
                Transfer.server == null && Transfer.now.value === Receiving.Off && acceptThreads().isEmpty()
            }
            assertTrue(socket(second).isClosed)
            waitFor("stopped notification removed") { manager.activeNotifications.none { it.id == 1601 } }
            assertTrue(owned.all { pool(it).isShutdown })
        } finally {
            // Exact own sandbox only. Cleanup of original stale Open is not a product success assertion.
            assertTrue(Transfer.server == null || owned.any { it === Transfer.server })
            context.stopService(Intent(context, TransferService::class.java))
            waitFor("own service cleanup") { Transfer.server == null && acceptThreads().isEmpty() }
            instrumentation.runOnMainSync { Transfer.set(Receiving.Off) }
            scenario?.close()
        }
    }

    private fun waitFor(message: String, millis: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + millis
        while (!condition()) {
            assertTrue(message, SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(25)
        }
    }

    /** Scope is the exact own component; close FD, cancel read and confirm the read executor retires on every exit. */
    private fun receipt(): String {
        var fd: ParcelFileDescriptor? = null
        var reader: ExecutorService? = null
        var future: Future<String>? = null
        var primary: Throwable? = null
        var result: String? = null
        try {
            val ownedFd = instrumentation.uiAutomation.executeShellCommand("dumpsys activity services $component")
            fd = ownedFd
            val ownedReader = Executors.newSingleThreadExecutor()
            reader = ownedReader
            receiptReaders += ownedReader
            val ownedFuture = ownedReader.submit(Callable {
                ParcelFileDescriptor.AutoCloseInputStream(ownedFd).reader().use { input ->
                    val output = StringBuilder()
                    val buffer = CharArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.length + count > 131_072) throw FixtureBlocked("service receipt exceeded bound")
                        output.append(buffer, 0, count)
                    }
                    output.toString()
                }
            })
            future = ownedFuture
            result = ownedFuture.get(5, TimeUnit.SECONDS)
        } catch (failure: Throwable) { primary = failure }
        val errors = mutableListOf<Throwable>()
        try { fd?.close() } catch (failure: Throwable) { errors += failure }
        try { future?.cancel(true) } catch (failure: Throwable) { errors += failure }
        try { reader?.shutdownNow() } catch (failure: Throwable) { errors += failure }
        try {
            if (reader?.awaitTermination(2, TimeUnit.SECONDS) == false) errors += CleanupError("receipt reader did not retire")
        } catch (failure: Throwable) { errors += failure }
        val first = primary
        if (first != null) { errors.forEach { if (it !== first) first.addSuppressed(it) }; throw first }
        if (errors.isNotEmpty()) {
            val failure = CleanupError("receipt cleanup failed"); errors.forEach(failure::addSuppressed); throw failure
        }
        return checkNotNull(result).also {
            // Scoped own-service receipt; no pairing code, destination key or private file is printed by the fixture.
            println("TRANSFER_REAL_SERVICE_DUMP_BEGIN")
            println(it)
            println("TRANSFER_REAL_SERVICE_DUMP_END")
        }
    }

    /**
     * AOSP-shaped schema only AFTER Root validates the actual API37 image/fingerprint and sampled raw receipt.
     * In that schema executeNesting=0 and empty Pending/Delivered lists are omitted, never guessed in unknown dumps.
     */
    private fun parseReceipt(dump: String, dispatch: Boolean = false): ServiceReceipt {
        val lines = dump.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.firstOrNull() != "ACTIVITY MANAGER SERVICES (dumpsys activity services)")
            throw FixtureBlocked("unrecognized service dump header")
        if (lines == listOf(lines.first(), "(nothing)")) return ServiceReceipt(absent = true, startsFinished = false)
        if (dump.contains("Permission Denial") || dump.contains("Exception") || dump.contains("Last ANR"))
            throw FixtureBlocked("service dump error or unrelated diagnostic section")
        val records = lines.filter { it.contains("ServiceRecord{") }
        val knownPrefixes = listOf("* ServiceRecord{", "* Destroy ServiceRecord{", "* Pending ServiceRecord{", "* Restarting ServiceRecord{")
        if (records.size != 1 || knownPrefixes.none { records.single().startsWith(it) } || !records.single().contains(" u0 ") ||
            !Regex("\\b" + Regex.escape(component) + "(?:\\s|\\})").containsMatchIn(records.single()))
            throw FixtureBlocked("expected one exact own known ServiceRecord; unknown record is not absent")
        val packages = Regex("(?:^|\\s)packageName=(\\S*)(?=\\s|$)")
            .findAll(dump).map { it.groupValues[1] }.toList()
        if (packages != listOf(context.packageName)) throw FixtureBlocked("missing/duplicate/wrong package identity")
        if (!dump.contains("createTime=") ||
            !dump.contains("lastActivity=") || !dump.contains("createdFromFg="))
            throw FixtureBlocked("incomplete ServiceRecord structural fields")
        // Presence/termination checks never require the pre-Stop startId2: actual ACTION_STOP has startId3.
        // Known destroying/pending/restarting records are still present and can only wait, never count as absent.
        if (!dispatch || !records.single().startsWith("* ServiceRecord{"))
            return ServiceReceipt(absent = false, startsFinished = false)
        fun tokens(name: String): List<String> = Regex("(?:^|\\s)${Regex.escape(name)}=(\\S*)(?=\\s|$)")
            .findAll(dump).map { it.groupValues[1] }.toList()
        fun one(name: String): Int {
            val values = tokens(name)
            if (values.size != 1 || !Regex("-?\\d+").matches(values.single()))
                throw FixtureBlocked("missing/duplicate/malformed numeric field $name")
            return values.single().toIntOrNull() ?: throw FixtureBlocked("numeric field overflow")
        }
        for (field in listOf("startRequested", "delayedStop", "stopIfKilled", "callStart")) {
            val values = Regex("\\b$field=(\\S+)").findAll(dump).map { it.groupValues[1] }.toList()
            if (values.size != 1 || values.single() !in listOf("true", "false"))
                throw FixtureBlocked("missing/duplicate/unknown start flag $field")
        }
        val id = one("lastStartId")
        val result = one("startCommandResult")
        if (id !in 1..2 || result !in 0..3) throw FixtureBlocked("unexpected start identity/result")
        val nestingTokens = tokens("executeNesting")
        if (nestingTokens.size > 1 || nestingTokens.any { !Regex("\\d+").matches(it) } ||
            (dump.contains("executeNesting=") && nestingTokens.isEmpty()))
            throw FixtureBlocked("unknown/duplicate execution nesting")
        val nesting = nestingTokens.map { it.toIntOrNull() ?: throw FixtureBlocked("numeric field overflow") }
        val lists = Regex("(?im)^\\s*(Pending|Delivered) Starts:\\s*$").findAll(dump).toList()
        if (Regex("(?i)(pending|delivered)\\s+starts").findAll(dump).count() != lists.size)
            throw FixtureBlocked("unrecognized start-list section")
        val pending = lists.isNotEmpty() || nesting.any { it != 0 }
        return ServiceReceipt(absent = false, startsFinished = id == 2 && result == 2 && !pending &&
            Regex("\\bstartRequested=true\\b").containsMatchIn(dump) &&
            Regex("\\bdelayedStop=false\\b").containsMatchIn(dump))
    }

    private fun acceptThreads(): Set<Thread> = Thread.getAllStackTraces().keys.filterTo(mutableSetOf()) {
        it.isAlive && it.name == "goldenage-transfer"
    }
    private fun socket(server: TransferServer): SSLServerSocket = TransferServer::class.java
        .getDeclaredField("server").apply { isAccessible = true }.get(server) as SSLServerSocket
    private fun pool(server: TransferServer): ThreadPoolExecutor = TransferServer::class.java
        .getDeclaredField("pool").apply { isAccessible = true }.get(server) as? ThreadPoolExecutor
        ?: throw FixtureBlocked("server worker executor is not the reviewed ThreadPoolExecutor")
    private fun openClients(server: TransferServer): AtomicInteger = TransferServer::class.java
        .getDeclaredField("open").apply { isAccessible = true }.get(server) as AtomicInteger
    private fun poolIdle(server: TransferServer): Boolean = pool(server).let {
        openClients(server).get() == 0 && it.activeCount == 0 && it.queue.isEmpty()
    }
    private fun tcpConnectsAndDrains(server: TransferServer, host: String, port: Int): Boolean {
        val executor = pool(server)
        val completed = executor.completedTaskCount
        val connected = try {
            Socket().use { it.connect(InetSocketAddress(host, port), 300) }; true
        } catch (_: java.io.IOException) { false }
        // A successful connect/close must be accepted and finish its own server task before declaring idle.
        if (connected) waitFor("TCP-only probe must complete its worker before Stop/alias cleanup", 5_000) {
            executor.completedTaskCount > completed && poolIdle(server)
        }
        else waitFor("failed-connect probe leaves no server work", 5_000) { poolIdle(server) }
        return connected
    }

    @Test fun duplicateQueuedStartsKeepOneActualListenerAndStopClosesEveryObservedPort() {
        assertEquals("Root-owned fixture opt-in", "fresh-api37-transfer-v2",
            InstrumentationRegistry.getArguments().getString("transfer_real_fixture"))
        assertEquals("bounded reviewed API", 37, Build.VERSION.SDK_INT)
        assertTrue("disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        if (InstrumentationRegistry.getArguments().getString("transfer_receipt_schema") != "root-reviewed-aosp-service-record-v1" ||
            InstrumentationRegistry.getArguments().getString("transfer_receipt_fingerprint") != Build.FINGERPRINT)
            throw FixtureBlocked("actual API37 ServiceRecord schema/fingerprint not reviewed by Root")
        assertEquals("host-granted local-network permission", PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK"))
        assertTrue("no existing server", Transfer.server == null)
        assertTrue("fresh Off state", Transfer.now.value === Receiving.Off)
        assertTrue("no existing accept threads", acceptThreads().isEmpty())
        assertTrue("no pre-existing registered transfer service", parseReceipt(receipt()).absent)
        val address = checkNotNull(Transfer.localAddress(context)) { "fixture needs own private Wi-Fi/Ethernet IPv4" }
        assertTrue(address.isSiteLocalAddress && !address.isLoopbackAddress)
        val host = checkNotNull(address.hostAddress)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = TransferServer::class.java.getDeclaredField("ALIAS").apply { isAccessible = true }.get(null) as String
        assertFalse("fresh fixture must not reuse an existing transfer identity", keys.containsAlias(alias))
        assertFalse("fresh fixture must not read prior remembered trust", File(context.filesDir, "transfer-remembered.json").exists())
        var scratch: File? = null
        var scratchOwned = false
        var journalField: Field? = null
        var previousJournal: Any? = null
        var journalReplaced = false
        var mayHaveStarted = false
        val observed = CopyOnWriteArrayList<ObservedTransferReceiver692>()
        val observerFailure = AtomicReference<Throwable?>()
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Unconfined)
        var preflightJob: Job? = null
        var observerJob: Job? = null
        var primary: Throwable? = null
        var scenario: ActivityScenario<MainActivity>? = null
        var scenarioLaunchAttempted = false
        try {
            val owned = File(context.cacheDir, "real-transfer-${UUID.randomUUID()}")
            assertEquals(context.cacheDir.canonicalFile, owned.canonicalFile.parentFile)
            scratch = owned; scratchOwned = owned.mkdir(); assertTrue(scratchOwned)
            val journal = File(owned, "journal.jsonl").apply { writeBytes(byteArrayOf()) }
            val field = Transfer::class.java.getDeclaredField("journal").apply { isAccessible = true }
            journalField = field; previousJournal = field.get(Transfer)
            val store = TransferStore(context, journal)
            field.set(Transfer, store); journalReplaced = true
            val preflight = MutableStateFlow(0)
            val sequence = CopyOnWriteArrayList<Int>()
            val preflightObserver = scope.launch(start = CoroutineStart.UNDISPATCHED) { preflight.collect { sequence += it } }
            preflightJob = preflightObserver
            instrumentation.runOnMainSync { preflight.value = 1; preflight.value = 2 }
            runBlocking { withTimeout(5_000) { preflightObserver.cancelAndJoin() } }
            assertEquals("observer must not conflate this main-thread fixture", listOf(0, 1, 2), sequence.toList())
            observerJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                Transfer.now.collect { state ->
                    if (state is Receiving.Open) try {
                        val server = checkNotNull(Transfer.server)
                        if (observed.none { it.server === server }) observed += ObservedTransferReceiver692(server, state)
                    } catch (failure: Throwable) { observerFailure.compareAndSet(null, failure) }
                }
            }
            scenarioLaunchAttempted = true
            val launched = ActivityScenario.launch(MainActivity::class.java)
            scenario = launched
            val activity = AtomicReference<MainActivity>()
            launched.onActivity { activity.set(it) }
            FrontWindow.require(checkNotNull(activity.get()), "real receiving service fixture")
            mayHaveStarted = true // ownership protects even an exception after only the first queued request.
            instrumentation.runOnMainSync {
                assertTrue("both requests queued before any service callback", Transfer.now.value === Receiving.Off)
                Transfer.start(context)
                Transfer.start(context)
                assertTrue("main runnable has not delivered service callbacks", Transfer.now.value === Receiving.Off)
            }
            waitFor("both real START callbacks must finish, not merely time out waiting for another Open") {
                observerFailure.get()?.let { throw FixtureBlocked("receiver observer failed: ${it.javaClass.name}") }
                parseReceipt(receipt(), dispatch = true).startsFinished
            }
            instrumentation.waitForIdleSync()
            assertTrue("at least one actual opened server observed", observed.isNotEmpty())
            val liveThreads = acceptThreads()
            assertEquals("observer must retain every actual listener for teardown, otherwise fixture is inconclusive",
                liveThreads.size, observed.size)
            val ports = observed.map { opened ->
                assertEquals(host, socket(opened.server).inetAddress.hostAddress)
                assertTrue("actual bound listener", opened.server.port > 0 && !socket(opened.server).isClosed)
                assertTrue("publication matches live server metadata without logging credentials",
                    opened.state.address == opened.server.origin && opened.state.code == opened.server.code &&
                        opened.state.fingerprint == opened.server.fingerprint)
                assertTrue("TCP reaches own actual listener before Stop", tcpConnectsAndDrains(opened.server, host, opened.server.port))
                opened.server.port
            }
            assertTrue("all own probe work drained before Stop", observed.all { poolIdle(it.server) })
            instrumentation.runOnMainSync { Transfer.stop(context) }
            waitFor("actual Stop must retire service state and registered component") {
                Transfer.server == null && Transfer.now.value === Receiving.Off && parseReceipt(receipt()).absent
            }
            val connectedAfterStop = observed.mapIndexed { index, opened -> tcpConnectsAndDrains(opened.server, host, ports[index]) }
            val closed = observed.mapIndexed { index, opened -> socket(opened.server).isClosed && !connectedAfterStop[index] }
            val retired = liveThreads.all { thread -> thread.join(1_000); !thread.isAlive }
            println("TRANSFER_REAL_RECEIPT starts=2 listeners=${observed.size} afterStopConnected=$connectedAfterStop acceptThreadsRetired=$retired")
            assertTrue("all actual listener sockets must close before fixture emergency cleanup", closed.all { it })
            assertTrue("all actual accept threads retire on Stop", retired)
            assertEquals("exactly one receiver for two queued START commands", 1, observed.size)
            assertTrue("no transfer request modified the owned journal", journal.readBytes().isEmpty())
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            val cleanup = mutableListOf<Throwable>()
            fun attempt(label: String, block: () -> Unit): Boolean = try { block(); true }
                catch (failure: Throwable) { cleanup += CleanupError(label).also { if (it !== failure) it.addSuppressed(failure) }; false }
            if (mayHaveStarted) attempt("request own service termination") { context.stopService(Intent(context, TransferService::class.java)) }
            val serviceTerminated = attempt("confirm real registered service terminated before synthetic restoration") {
                waitFor("fixture service active/destroying records must retire", 8_000) { parseReceipt(receipt()).absent }
                instrumentation.waitForIdleSync()
                if (!parseReceipt(receipt()).absent) throw CleanupError("service reappeared after main idle")
            }
            val observerRetired = attempt("bounded cancelAndJoin of all fixture collectors") {
                runBlocking { withTimeout(5_000) {
                    preflightJob?.cancelAndJoin(); observerJob?.cancelAndJoin(); parent.cancelAndJoin()
                } }
            }
            var servers = emptyList<TransferServer>()
            val referencesKnown = attempt("freeze observed/current owned server references after observer retirement") {
                servers = observed.map { it.server }.plus(listOfNotNull(Transfer.server)).distinct()
                if (!observerRetired) throw CleanupError("observer still live; cannot prove complete server ownership")
                observerFailure.get()?.let { throw CleanupError("observer reference capture failed") }
            }
            servers.forEach { server -> attempt("emergency close known listener") { server.stop() } }
            val acceptRetired = attempt("all known and censused accept threads retired") {
                val deadline = SystemClock.elapsedRealtime() + 5_000
                for (thread in acceptThreads()) {
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left > 0) thread.join(left)
                    if (thread.isAlive) throw CleanupError("listener thread remains")
                }
                if (acceptThreads().isNotEmpty()) throw CleanupError("uncensused listener remains")
            }
            val workersRetired = attempt("TCP probes and worker executors terminated before key/journal cleanup") {
                if (!referencesKnown) throw CleanupError("unknown server references")
                val deadline = SystemClock.elapsedRealtime() + 5_000
                for (server in servers) {
                    val executor = pool(server)
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left <= 0 || !executor.awaitTermination(left, TimeUnit.MILLISECONDS) ||
                        !executor.isTerminated || !poolIdle(server)) throw CleanupError("worker pool/open clients not retired")
                    if (!socket(server).isClosed) throw CleanupError("known listener remains open")
                }
            }
            val readersRetired = attempt("every receipt reader terminated") {
                if (receiptReaders.any { !it.isTerminated }) throw CleanupError("receipt reader remains live")
            }
            val activityRetired = attempt("close owned activity before restoring journal") {
                if (scenarioLaunchAttempted && scenario == null) throw CleanupError("activity launch ownership uncertain")
                scenario?.close()
            }
            val safeToRestore = serviceTerminated && observerRetired && referencesKnown && acceptRetired &&
                workersRetired && readersRetired && activityRetired
            if (safeToRestore) {
                val globalsRestored = attempt("restore globals/journal only after actual service and workers retired") {
                    Transfer.server = null
                    Transfer.set(Receiving.Off)
                    if (journalReplaced) checkNotNull(journalField).set(Transfer, previousJournal)
                }
                if (globalsRestored) {
                    attempt("delete only fixture-created keystore identity after all TLS work terminated") {
                        if (keys.containsAlias(alias)) keys.deleteEntry(alias)
                    }
                    attempt("delete only owned scratch after all callbacks/workers retired") {
                        if (scratchOwned && !checkNotNull(scratch).deleteRecursively()) throw CleanupError("owned scratch deletion failed")
                    }
                }
            } else cleanup += CleanupError("globals/journal/alias/scratch intentionally retained because retirement is unproven")
            println("TRANSFER_REAL_FIXTURE_CLEANUP status=${if (cleanup.isEmpty()) "PASS" else "ERROR"} hostProcessRetirementRequired=true")
            if (cleanup.isNotEmpty()) {
                val failure = CleanupError("aggregate fixture cleanup failed")
                cleanup.forEach { if (it !== failure) failure.addSuppressed(it) }
                val first = primary
                if (first != null) { if (first !== failure) first.addSuppressed(failure) } else throw failure
            }
        }
    }

    /**
     * Operator discovery ONLY: sample one actual service's dump shape/fingerprint, not duplicate/Stop qualification.
     * No strict schema flag and no parseReceipt calls. Outer host retires the exact owned process AND packages.
     */
    @Test fun discoverOneActualServiceRecordAndStopReceiptsWithoutSchemaQualification() {
        assertEquals("Root-owned diagnostic opt-in", "discovery-v1",
            InstrumentationRegistry.getArguments().getString("transfer_real_fixture"))
        assertEquals("fresh API37 discovery only", 37, Build.VERSION.SDK_INT)
        assertTrue("disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("discovery targets only an isolated debug/proof copy",
            context.packageName in setOf("com.goldenageretro.launcher.debug", "com.goldenageretro.launcher.proof"))
        assertEquals("instrumentation runs in target app UID, not shell", context.applicationInfo.uid, android.os.Process.myUid())
        assertEquals("own package test resources", context.packageName + ".test", instrumentation.context.packageName)
        assertEquals("host-granted local-network permission", PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK"))
        assertTrue("fresh no existing server", Transfer.server == null)
        assertTrue("fresh Off state", Transfer.now.value === Receiving.Off)
        assertTrue("fresh no accept threads", acceptThreads().isEmpty())
        val address = checkNotNull(Transfer.localAddress(context)) { "fixture needs own private Wi-Fi/Ethernet IPv4" }
        assertTrue(address.isSiteLocalAddress && !address.isLoopbackAddress)
        val host = checkNotNull(address.hostAddress)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = TransferServer::class.java.getDeclaredField("ALIAS").apply { isAccessible = true }.get(null) as String
        assertFalse("fresh discovery must not reuse a transfer identity", keys.containsAlias(alias))
        assertFalse("fresh discovery must not reuse remembered trust", File(context.filesDir, "transfer-remembered.json").exists())
        println("TRANSFER_REAL_DISCOVERY fingerprint=${Build.FINGERPRINT} package=${context.packageName} uid=${android.os.Process.myUid()} schemaQualified=false duplicateProof=false")
        var scratch: File? = null
        var scratchOwned = false
        var journalInjected = false
        var serviceSubmissionAttempted = false
        var scenarioLaunchAttempted = false
        var scenario: ActivityScenario<MainActivity>? = null
        var retained: TransferServer? = null
        var retainedOpen: Receiving.Open? = null
        var primary: Throwable? = null
        try {
            println("TRANSFER_REAL_DISCOVERY_RECEIPT phase=BEFORE diagnosticOnly=true")
            receipt() // Raw only: unknown/empty/error shape cannot be accepted as proof of service absence.
            val owned = File(context.cacheDir, "transfer-discovery-${UUID.randomUUID()}")
            assertEquals(context.cacheDir.canonicalFile, owned.canonicalFile.parentFile)
            scratch = owned; scratchOwned = owned.mkdir(); assertTrue(scratchOwned)
            val journal = File(owned, "journal.jsonl").apply { writeBytes(byteArrayOf()) }
            val field = Transfer::class.java.getDeclaredField("journal").apply { isAccessible = true }
            assertTrue("fresh discovery process must have no prior journal reference", field.get(Transfer) == null)
            field.set(Transfer, TransferStore(context, journal)); journalInjected = true
            scenarioLaunchAttempted = true
            val launched = ActivityScenario.launch(MainActivity::class.java)
            scenario = launched
            val activity = AtomicReference<MainActivity>()
            launched.onActivity { activity.set(it) }
            FrontWindow.require(checkNotNull(activity.get()), "one-start service receipt discovery")
            serviceSubmissionAttempted = true
            instrumentation.runOnMainSync {
                assertTrue("fresh discovery has not started receiving", Transfer.now.value === Receiving.Off)
                Transfer.start(context) // Exactly ONE real in-UID start. No shell start, duplicate, client or upload.
            }
            waitFor("one actual Open/server must be visible for ACTIVE sample") {
                when (val state = Transfer.now.value) {
                    Receiving.Failed, Receiving.NoNetwork -> throw FixtureBlocked("one-start discovery unavailable: ${state.javaClass.simpleName}")
                    is Receiving.Open -> Transfer.server != null
                    else -> false
                }
            }
            val server = checkNotNull(Transfer.server)
            val opened = Transfer.now.value as? Receiving.Open ?: throw FixtureBlocked("Open disappeared before capture")
            retained = server; retainedOpen = opened
            assertEquals(host, socket(server).inetAddress.hostAddress)
            assertTrue("one discovery listener really bound", server.port > 0 && !socket(server).isClosed)
            assertTrue("retained Open belongs to retained server without printing credentials",
                opened.address == server.origin && opened.code == server.code && opened.fingerprint == server.fingerprint)
            instrumentation.waitForIdleSync()
            println("TRANSFER_REAL_DISCOVERY_RECEIPT phase=ACTIVE diagnosticOnly=true")
            receipt() // Preserve actual raw format; do not infer callback count/dispatch completion from it.
            assertTrue("discovery has not submitted a transfer request", journal.readBytes().isEmpty())
            assertTrue("no discovery client/probe exists", poolIdle(server))
            instrumentation.runOnMainSync { Transfer.stop(context) }
            waitFor("Stop callback must retire process-local pointer/state before STOP sample") {
                Transfer.server == null && Transfer.now.value === Receiving.Off
            }
            instrumentation.waitForIdleSync()
            println("TRANSFER_REAL_DISCOVERY_RECEIPT phase=STOP diagnosticOnly=true serviceTerminationQualified=false")
            receipt()
            // Capture one later bounded sample to expose asynchronous removal without treating it as a schema oracle.
            SystemClock.sleep(250)
            println("TRANSFER_REAL_DISCOVERY_RECEIPT phase=STOP_LATER diagnosticOnly=true serviceTerminationQualified=false")
            receipt()
            assertTrue("discovery journal remains empty", journal.readBytes().isEmpty())
            println("TRANSFER_REAL_DISCOVERY captured=true startsSubmitted=1 retainedServer=true retainedOpen=true schemaQualified=false duplicateProof=false stopQualification=false")
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            val errors = mutableListOf<Throwable>()
            fun attempt(label: String, block: () -> Unit): Boolean = try { block(); true }
                catch (failure: Throwable) { errors += CleanupError("discovery $label").also { if (it !== failure) it.addSuppressed(failure) }; false }
            if (serviceSubmissionAttempted) attempt("request own component emergency termination") {
                context.stopService(Intent(context, TransferService::class.java))
            }
            // No unqualified dump parser is used to claim Android destruction completed.
            attempt("retain raw cleanup Stop evidence") {
                println("TRANSFER_REAL_DISCOVERY_RECEIPT phase=CLEANUP diagnosticOnly=true serviceTerminationQualified=false")
                receipt()
            }
            var servers = emptyList<TransferServer>()
            attempt("snapshot only known own server references") {
                servers = listOfNotNull(retained, Transfer.server).distinct()
            }
            servers.forEach { server -> attempt("emergency close known listener/pool") { server.stop() } }
            attempt("known listener accept threads retire") {
                val deadline = SystemClock.elapsedRealtime() + 5_000
                for (thread in acceptThreads()) {
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left > 0) thread.join(left)
                    if (thread.isAlive) throw CleanupError("discovery accept thread remains")
                }
                if (acceptThreads().isNotEmpty()) throw CleanupError("discovery listener census remains live")
            }
            attempt("known worker pools retire without deleting identity") {
                val deadline = SystemClock.elapsedRealtime() + 5_000
                for (server in servers) {
                    val executor = pool(server)
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left <= 0 || !executor.awaitTermination(left, TimeUnit.MILLISECONDS) ||
                        !executor.isTerminated || !poolIdle(server) || !socket(server).isClosed)
                        throw CleanupError("discovery worker/listener retirement unproven")
                }
            }
            attempt("receipt readers retire") {
                if (receiptReaders.any { !it.isTerminated }) throw CleanupError("discovery receipt reader remains")
            }
            attempt("close only own activity") {
                if (scenarioLaunchAttempted && scenario == null) throw CleanupError("discovery activity ownership uncertain")
                scenario?.close()
            }
            // Intentionally NEVER restore globals/journal, delete alias or delete scratch: real-service termination
            // has not been schema-qualified. Root force-stops then removes only these fresh owned packages.
            println("TRANSFER_REAL_DISCOVERY_CLEANUP localResources=${if (errors.isEmpty()) "RETIRED_OR_NOT_STARTED" else "ERROR"} serviceTermination=NOT_QUALIFIED retainedServer=${retained != null} retainedOpen=${retainedOpen != null} journalInjected=$journalInjected scratchOwned=$scratchOwned aliasRetained=true globalsRetained=true journalRetained=true scratchRetained=${scratch != null} hostProcessAndPackageRetirementRequired=true")
            if (errors.isNotEmpty()) {
                val failure = CleanupError("aggregate discovery cleanup failed; exact owned process/packages must be retired")
                errors.forEach { if (it !== failure) failure.addSuppressed(it) }
                val first = primary
                if (first != null) { if (first !== failure) first.addSuppressed(failure) } else throw failure
            }
        }
    }

    /** Pure actual-Kotlin-parser controls with SYNTHETIC dumps; no service, socket, schema/image qualification. */
    @Test fun syntheticServiceReceiptControlsRejectUnknownAndAmbiguousEvidence() {
        assertEquals("Root-selected synthetic parser controls", "parser-controls-v1",
            InstrumentationRegistry.getArguments().getString("transfer_real_fixture"))
        assertEquals("bounded candidate API", 37, Build.VERSION.SDK_INT)
        assertTrue("owned disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val header = "ACTIVITY MANAGER SERVICES (dumpsys activity services)"
        val active = """
            $header
              * ServiceRecord{synthetic u0 $component}
                packageName=${context.packageName} processName=${context.packageName}
                createTime=-1s startingBgTimeout=--
                lastActivity=-1s restartTime=-- createdFromFg=true
                startRequested=true delayedStop=false stopIfKilled=true callStart=false lastStartId=2
                startCommandResult=2
        """.trimIndent()
        val errors = mutableListOf<Throwable>()
        var attempted = 0
        var passed = 0
        fun checkCase(name: String, body: () -> Unit) {
            attempted++
            try { body(); passed++ }
            catch (failure: Throwable) { errors += AssertionError("SYNTHETIC parser control $name", failure) }
        }
        fun expect(name: String, sample: String, absent: Boolean, finished: Boolean, dispatch: Boolean = true) {
            checkCase(name) {
                val result = parseReceipt(sample, dispatch)
                assertEquals("synthetic absence predicate", absent, result.absent)
                assertEquals("synthetic dispatch predicate", finished, result.startsFinished)
            }
        }
        fun blocked(name: String, sample: String, dispatch: Boolean = true) {
            checkCase(name) {
                var refused = false
                try { parseReceipt(sample, dispatch) } catch (_: FixtureBlocked) { refused = true }
                assertTrue("unknown/ambiguous synthetic receipt must throw FixtureBlocked", refused)
            }
        }
        expect("explicit_empty_only", "$header\n  (nothing)\n", absent = true, finished = false)
        expect("active_two_finished_conditional_omissions", active, absent = false, finished = true)
        expect("explicit_zero_nesting", active + "\n executeNesting=0", absent = false, finished = true)
        expect("first_start_only_waits", active.replace("lastStartId=2", "lastStartId=1"), absent = false, finished = false)
        expect("unfinished_result_waits", active.replace("startCommandResult=2", "startCommandResult=0"), absent = false, finished = false)
        expect("nonzero_nesting_waits", active + "\n executeNesting=1", absent = false, finished = false)
        expect("pending_starts_wait", active + "\n Pending Starts:\n  #0 synthetic", absent = false, finished = false)
        expect("delivered_starts_wait", active + "\n Delivered Starts:\n  #0 synthetic", absent = false, finished = false)
        expect("not_requested_waits", active.replace("startRequested=true", "startRequested=false"), absent = false, finished = false)
        expect("delayed_stop_waits", active.replace("delayedStop=false", "delayedStop=true"), absent = false, finished = false)
        expect("actual_stop_identity_is_still_present", active.replace("lastStartId=2", "lastStartId=3"), absent = false, finished = false, dispatch = false)
        expect("known_destroy_record_is_present", active.replace("* ServiceRecord{", "* Destroy ServiceRecord{"), absent = false, finished = false)
        expect("known_pending_record_is_present", active.replace("* ServiceRecord{", "* Pending ServiceRecord{"), absent = false, finished = false)
        expect("known_restarting_record_is_present", active.replace("* ServiceRecord{", "* Restarting ServiceRecord{"), absent = false, finished = false)
        blocked("empty_output", "")
        blocked("unknown_header", active.replace(header, "UNKNOWN SERVICES"))
        blocked("truncated_header_only", header)
        blocked("trailing_data_after_empty", "$header\n(nothing)\nunknown")
        blocked("record_missing", active.replace("* ServiceRecord{", "* UnknownRecord{"))
        blocked("duplicate_service_records", active + "\n * ServiceRecord{other u0 $component}")
        blocked("wrong_component", active.replace(component, "${context.packageName}/example.WrongService"))
        blocked("wrong_user", active.replace(" u0 ", " u10 "))
        blocked("wrong_package_identity", active.replace("packageName=${context.packageName}", "packageName=example.foreign"))
        // Independent strict-identity oracle: a prefix match or duplicate package field is not exact identity evidence.
        blocked("package_prefix_collision", active.replace("packageName=${context.packageName}", "packageName=${context.packageName}.foreign"))
        blocked("duplicate_package_identity", active + "\n packageName=${context.packageName}")
        blocked("missing_structure", active.replace("lastActivity=", "unknownActivity="))
        blocked("missing_start_id", active.replace("lastStartId=2", ""))
        blocked("duplicate_start_id", active + "\n lastStartId=2")
        blocked("malformed_start_id", active.replace("lastStartId=2", "lastStartId=two"))
        blocked("overflow_start_id", active.replace("lastStartId=2", "lastStartId=999999999999999999999"))
        blocked("unexpected_dispatch_start_id", active.replace("lastStartId=2", "lastStartId=3"))
        blocked("missing_start_result", active.replace("startCommandResult=2", ""))
        blocked("duplicate_start_result", active + "\n startCommandResult=2")
        blocked("unknown_start_result", active.replace("startCommandResult=2", "startCommandResult=9"))
        blocked("missing_start_flag", active.replace("callStart=false", ""))
        blocked("duplicate_start_flag", active + "\n callStart=false")
        blocked("unknown_start_flag", active.replace("callStart=false", "callStart=unknown"))
        blocked("duplicate_execution_field", active + "\n executeNesting=1\n executeNesting=0")
        blocked("malformed_execution_field", active + "\n executeNesting=unknown")
        blocked("negative_execution_field", active + "\n executeNesting=-1")
        blocked("malformed_pending_section", active + "\n Pending Starts =")
        blocked("dump_permission_error", active + "\n Permission Denial")
        blocked("dump_last_anr_context", active + "\n Last ANR service:")
        // Additional whole-token numeric controls; synthetic samples do not admit an actual image.
        blocked("decimal_start_id", active.replace("lastStartId=2", "lastStartId=2.0"))
        blocked("mixed_duplicate_start_id", active + "\n lastStartId=unknown")
        blocked("decimal_start_result", active.replace("startCommandResult=2", "startCommandResult=2.0"))
        blocked("mixed_duplicate_start_result", active + "\n startCommandResult=unknown")
        blocked("decimal_execution_field", active + "\n executeNesting=0.0")
        blocked("mixed_duplicate_execution_field", active + "\n executeNesting=0\n executeNesting=unknown")
        assertEquals("independently planned synthetic control count", 49, attempted)
        println("TRANSFER_SYNTHETIC_PARSER_CONTROLS attempted=$attempted passed=$passed failed=${errors.size} actualImageAdmission=false schemaQualified=false")
        if (errors.isNotEmpty()) {
            val failure = AssertionError("Synthetic actual-Kotlin parser controls failed; no real schema qualified")
            errors.forEach(failure::addSuppressed)
            throw failure
        }
    }
}
