/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.meet.RelayFileCapability
import com.goldenageretro.peer.relay.Bip340
import com.goldenageretro.peer.relay.Json
import com.goldenageretro.peer.relay.NostrEvent
import com.goldenageretro.peer.relay.RelayPool
import com.goldenageretro.peer.relay.RelayWriter
import com.goldenageretro.peer.relay.WebSocket
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.PKIXReason
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Default JSSE provider only. Root's assumption-aware listener is mandatory; JUnitCore OK is insufficient. */
class SelectedWssProviderTest {
    private val settings = RelayPool.Settings(baseBackoffMs = 60_000, maxBackoffMs = 60_000,
        stableMs = 30_000, connectTimeoutMs = 1_500, idleTimeoutMs = 15_000, pingEveryMs = 30_000)

    private fun waitFor(label: String, millis: Long = 4_000, condition: () -> Boolean) {
        val start = System.nanoTime()
        while (!condition()) {
            assertTrue(label, System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(millis))
            Thread.sleep(5)
        }
    }

    private fun causes(problem: Throwable): List<Throwable> {
        val result = ArrayList<Throwable>()
        var next: Throwable? = problem
        while (result.size < 16) {
            val current = next ?: break
            if (result.any { it === current }) break
            result += current
            next = current.cause
        }
        return result
    }

    private fun event(text: String) = NostrEvent.signed(Bip340.newSecretKey(), 1_800_000_000, 20001, emptyList(), text)
    private fun isClientRole(thread: Thread) = thread.name.startsWith("goldenage-relay-writer-") ||
        thread.name.startsWith("goldenage-relay-watchdog-") || thread.name == "relay localhost" ||
        thread.name == "selected relay ping localhost"

    private inner class Case(val name: String, leaf: String, mode: SelectedTlsFixture.Mode) {
        private val before = Thread.getAllStackTraces().keys.toSet()
        val fixture = SelectedTlsFixture(SelectedTlsFixture.Material.required(), leaf, mode)
        val cleanupActions = ArrayList<() -> Unit>()
        private var ownedPool: RelayPool? = null
        private val observed = LinkedHashSet<Thread>()

        fun clientRoles(): Set<Thread> {
            observed += Thread.getAllStackTraces().keys.filter { it !in before && isClientRole(it) }
            return observed.toSet()
        }

        fun pool(config: RelayPool.Settings = settings): RelayPool {
            check(ownedPool == null)
            val endpoint = checkNotNull(RelayFileCapability.Endpoint.fromLocalPolicy(fixture.uri, false))
            return RelayPool(
                listOf(fixture.uri),
                { _, _ -> },
                config,
                selectedEndpoint = endpoint,
                selectedConnector = {
                    WebSocket.connectSelected(
                        it, config.connectTimeoutMs, config.idleTimeoutMs, allowLocalLoopbackTls = true,
                    )
                },
            ).also { ownedPool = it }
        }

        fun live(pool: RelayPool) {
            waitFor("actual default selected TLS/WS ready") { pool.selectedHandle() != null }
            assertTrue(fixture.upgraded.await(1, TimeUnit.SECONDS))
            assertEquals(1, fixture.accepted.get())
            assertTrue(fixture.protocol == "TLSv1.2" || fixture.protocol == "TLSv1.3")
            assertFalse(checkNotNull(fixture.cipher).contains("NULL"))
            waitFor("actual selected role startup") { clientRoles().size == 4 }
            val roles = clientRoles()
            assertEquals("one actual selected writer", 1, roles.count { it.name.startsWith("goldenage-relay-writer-") })
            assertEquals("one actual selected watchdog", 1, roles.count { it.name.startsWith("goldenage-relay-watchdog-") })
            assertEquals("one actual selected reader owner", 1, roles.count { it.name == "relay localhost" })
            assertEquals("one actual selected pinger", 1, roles.count { it.name == "selected relay ping localhost" })
        }

        fun record(stage: String, extra: Map<String, Any?> = emptyMap()) {
            val status = ownedPool?.selectedStatus()
            val data = linkedMapOf<String, Any?>(
                "test" to name, "stage" to stage, "java" to System.getProperty("java.version"),
                "vm" to System.getProperty("java.vm.name"), "vendor" to System.getProperty("java.vendor"),
                "clientProvider" to SSLContext.getDefault().provider.name,
                "factory" to SSLSocketFactory.getDefault().javaClass.name,
                "fixture" to fixture.observation(), "lifetime" to status?.lifetime?.name,
                "selectedStage" to status?.stage?.name, "quarantined" to status?.quarantined,
                "originalCauses" to status?.originalFailure?.let { causes(it).map { cause -> cause.javaClass.name } },
                "cleanupCauses" to status?.cleanupFailure?.let { causes(it).map { cause -> cause.javaClass.name } },
                "rawAbort" to status?.output?.rawAbortSucceeded, "disposal" to status?.output?.disposal?.name,
                "clientRoles" to clientRoles().map { mapOf("name" to it.name, "alive" to it.isAlive, "state" to it.state.name) },
            )
            data.putAll(extra)
            println("SELECTED_TLS706 " + Json.write(data)) // No URI paths, key/password/store contents or JVM args.
        }

        fun close() {
            val failures = ArrayList<Throwable>()
            fun attempt(action: () -> Unit) { try { action() } catch (problem: Throwable) { failures += problem } }
            clientRoles()
            cleanupActions.asReversed().forEach { attempt(it) }
            ownedPool?.let { pool ->
                attempt {
                    pool.close()
                    val stopped = checkNotNull(pool.awaitSelectedRetirement(2_000))
                    check(stopped.lifetime == RelayPool.SelectedLifetime.RETIRED) { "client retirement unconfirmed: $stopped" }
                }
            }
            // Always emergency-release owned server IO even if client retirement was unknown. Do not erase that failure.
            attempt { fixture.close() }
            attempt { check(clientRoles().none { it.isAlive }) { "owned client threads still alive" } }
            record("cleanup-terminal", mapOf("cleanupErrorCount" to failures.size))
            if (failures.isNotEmpty()) throw AssertionError("selected TLS cleanup failed", failures.first()).apply {
                failures.drop(1).forEach(::addSuppressed)
            }
        }
    }

    private fun exercise(name: String, leaf: String = "valid", mode: SelectedTlsFixture.Mode = SelectedTlsFixture.Mode.NORMAL,
        body: (Case) -> Unit) {
        val case = Case(name, leaf, mode)
        var original: Throwable? = null
        try { body(case) } catch (problem: Throwable) { original = problem; throw problem }
        finally {
            try { case.close() } catch (cleanup: Throwable) {
                val failure = original
                // An assumption with failed cleanup is ERROR/FAIL, never a hidden skipped cleanup defect.
                if (failure == null || failure is org.junit.AssumptionViolatedException) {
                    if (failure != null) cleanup.addSuppressed(failure)
                    throw cleanup
                }
                failure.addSuppressed(cleanup)
            }
        }
    }

    private fun retired(status: RelayPool.SelectedStatus) {
        assertEquals(RelayPool.SelectedLifetime.RETIRED, status.lifetime)
        assertTrue(checkNotNull(status.output).rawAbortSucceeded)
        assertEquals(RelayWriter.Disposal.COMPLETE, checkNotNull(status.output).disposal)
        assertNull(status.cleanupFailure)
    }

    private fun failureOnly(case: Case, result: WebSocket.SelectedConnectResult): WebSocket.SelectedConnectResult.Failure {
        if (result is WebSocket.SelectedConnectResult.Ready) {
            // A negative control that unexpectedly connects still owns and retires that real transport.
            val writer = RelayWriter(result.socket)
            case.cleanupActions += {
                writer.close()
                check(writer.awaitTermination(2_000))
                check(writer.disposeTransport() == RelayWriter.Disposal.COMPLETE)
            }
            fail("actual default TLS refusal required; successful WebSocket is a failure")
        }
        return result as WebSocket.SelectedConnectResult.Failure
    }

    @Test fun selectedWssDefaultPoolValidHostnameWritesAndStopsAllOwners() = exercise(
        "selectedWssDefaultPoolValidHostnameWritesAndStopsAllOwners") { case ->
        val pool = case.pool(settings.copy(pingEveryMs = 100))
        case.live(pool)
        pool.subscribe("owned706", emptyMap())
        waitFor("actual selected TLS REQ") { "owned706" in case.fixture.requests }
        val child = event("owned default-provider WSS")
        assertEquals(1, pool.publish(child))
        waitFor("actual selected TLS EVENT") { child.id in case.fixture.eventIds }
        waitFor("actual selected pinger") { case.fixture.clientPings.get() > 0 }
        case.fixture.sendPing()
        waitFor("actual selected reader autoPONG") { case.fixture.clientPongs.get() == 1 }
        val start = System.nanoTime()
        pool.close()
        retired(checkNotNull(pool.awaitSelectedRetirement(2_000)))
        assertTrue("single immediate owner budget", System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(2_250))
        assertNull(pool.selectedHandle())
        assertTrue(case.clientRoles().none { it.isAlive })
        case.record("known-immediate-retirement")
    }

    private fun certificateRefusal(name: String, leaf: String, expected: (List<Throwable>) -> Boolean) = exercise(name, leaf) { case ->
        val result = WebSocket.connectSelected(case.fixture.uri, 1_500, 15_000, allowLocalLoopbackTls = true)
        val failure = failureOnly(case, result)
        val chain = causes(failure.original)
        assertTrue("TLS handshake stage", chain.any { it is SSLHandshakeException })
        assertTrue("specific certificate rejection, never arbitrary SSL/timeout", expected(chain))
        assertFalse(chain.any { it is SocketTimeoutException })
        assertEquals(0L, case.fixture.tlsStarted.count)
        assertEquals(1L, case.fixture.upgraded.count)
        assertTrue("raw and wrapper actual cleanup known", failure.cleanupKnown)
        assertEquals(0, failure.retainedResourceCount)
        case.record("certificate-refused", mapOf("causes" to chain.map { it.javaClass.name }))
    }

    @Test fun selectedWssWrongHostnameIsRefusedBeforeUpgrade() = certificateRefusal(
        "selectedWssWrongHostnameIsRefusedBeforeUpgrade", "wrong-host") { chain ->
        chain.any { it is CertificateException &&
            (it.message.orEmpty().contains("subject alternative", true) || it.message.orEmpty().contains("No name matching", true)) }
    }

    @Test fun selectedWssUntrustedChainIsRefusedBeforeUpgrade() = certificateRefusal(
        "selectedWssUntrustedChainIsRefusedBeforeUpgrade", "untrusted") { chain ->
        chain.none { it is CertificateExpiredException } && chain.any {
            (it is CertPathValidatorException && it.reason == PKIXReason.NO_TRUST_ANCHOR) ||
                it.javaClass.name == "sun.security.provider.certpath.SunCertPathBuilderException"
        }
    }

    @Test fun selectedWssExpiredLeafIsRefusedBeforeUpgrade() = certificateRefusal(
        "selectedWssExpiredLeafIsRefusedBeforeUpgrade", "expired") { chain -> chain.any { it is CertificateExpiredException } }

    @Test fun selectedWssSilentHandshakeTimeoutIsNotCertificateRejection() = exercise(
        "selectedWssSilentHandshakeTimeoutIsNotCertificateRejection", mode = SelectedTlsFixture.Mode.SILENT_HANDSHAKE) { case ->
        val result = WebSocket.connectSelected(case.fixture.uri, 400, 15_000, allowLocalLoopbackTls = true)
        val failure = failureOnly(case, result)
        assertEquals("actual ClientHello observed", 0L, case.fixture.clientHello.count)
        val chain = causes(failure.original)
        assertTrue(chain.any { it is SocketTimeoutException })
        assertFalse("timeout is not certificate qualification", chain.any { it is CertificateException })
        assertTrue(failure.cleanupKnown)
        assertEquals(1L, case.fixture.upgraded.count)
        case.record("silent-handshake-timeout", mapOf("causes" to chain.map { it.javaClass.name }))
    }

    @Test fun selectedWssRawAbortDoesNotPretendWrapperDisposed() = exercise(
        "selectedWssRawAbortDoesNotPretendWrapperDisposed") { case ->
        val writerRef = AtomicReference<RelayWriter?>()
        val readerExited = CountDownLatch(1)
        val dispose = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val readerCause = AtomicReference<Throwable?>()
        case.cleanupActions += { writerRef.get()?.close(); dispose.countDown() }
        val owner = case.fixture.startRole("client-owner") {
            try {
                val result = WebSocket.connectSelected(case.fixture.uri, 1_500, 15_000, allowLocalLoopbackTls = true)
                check(result is WebSocket.SelectedConnectResult.Ready) { "actual selected connect failed" }
                val writer = RelayWriter(result.socket)
                writerRef.set(writer)
                try {
                    while (result.socket.receive() !is WebSocket.Message.Closed) { }
                } catch (problem: IOException) { readerCause.set(problem) }
                finally {
                    readerExited.countDown()
                    check(dispose.await(4, TimeUnit.SECONDS)) { "observer disposal release deadline" }
                    writer.close()
                    check(writer.awaitTermination(2_000)) { "writer/watchdog not retired" }
                    check(writer.disposeTransport() == RelayWriter.Disposal.COMPLETE) { "actual wrapper disposal incomplete" }
                }
            } finally { finished.countDown() }
        }
        waitFor("actual claimed writer") { writerRef.get() != null }
        val writer = checkNotNull(writerRef.get())
        case.clientRoles()
        waitFor("actual TLS reader entered before raw abort") {
            val stack = owner.stackTrace
            stack.any { it.className == WebSocket::class.java.name && it.methodName == "receive" } &&
                stack.any { (it.className.startsWith("java.net.") || it.className.startsWith("sun.nio.ch.")) &&
                    it.methodName.contains("read", true) }
        }
        writer.close()
        assertTrue(writer.awaitTermination(2_000))
        assertTrue(readerExited.await(1, TimeUnit.SECONDS))
        assertTrue(writer.state().rawAbortSucceeded)
        assertEquals("raw abort is distinct from wrapper close", RelayWriter.Disposal.NOT_REQUESTED, writer.state().disposal)
        assertTrue("same actual connection owner retained until disposal", owner.isAlive)
        case.record("raw-only-observed", mapOf("disposal" to writer.state().disposal.name,
            "readerCause" to readerCause.get()?.javaClass?.name))
        dispose.countDown()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        waitFor("actual connection owner thread terminal") { !owner.isAlive }
        assertEquals(RelayWriter.Disposal.COMPLETE, writer.state().disposal)
    }

    @Test fun selectedWssPeerCloseCompletesWithinNormalOwnerBudget() = exercise(
        "selectedWssPeerCloseCompletesWithinNormalOwnerBudget") { case ->
        val pool = case.pool()
        case.live(pool)
        pool.subscribe("close706", emptyMap())
        waitFor("server read loop ready") { "close706" in case.fixture.requests }
        val start = System.nanoTime()
        case.fixture.sendClose()
        waitFor("normal selected owner retired", 4_000) { pool.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.RETIRED }
        retired(checkNotNull(pool.selectedStatus()))
        assertTrue("single normal owner budget", System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(4_250))
        assertFalse(checkNotNull(pool.selectedStatus()).quarantined)
        assertNull(pool.selectedHandle())
        waitFor("actual owned peer Close response") { case.fixture.clientCloses.get() == 1 }
        // Long-lived retry thread is still legitimately waiting until pool.close; no connection role may remain.
        assertTrue(case.clientRoles().filter { it.name != "relay localhost" }.none { it.isAlive })
        case.record("known-normal-retirement")
    }

    @Test fun selectedWssNonReadingPeerWriteTimeoutRetiresPoolOwner() = exercise(
        "selectedWssNonReadingPeerWriteTimeoutRetiresPoolOwner", mode = SelectedTlsFixture.Mode.NON_READING) { case ->
        val pool = case.pool()
        case.live(pool)
        assertTrue(case.fixture.readsPaused.await(1, TimeUnit.SECONDS))
        val child = event("x".repeat(12_000))
        val frameBytes = Json.write(listOf("EVENT", child.toMap())).toByteArray(Charsets.UTF_8).size
        assertTrue(frameBytes <= RelayWriter.MAX_FRAME_BYTES)
        val attempted = AtomicInteger()
        val completed = AtomicInteger()
        val issuing = AtomicBoolean(false)
        val pendingSince = AtomicReference<Long?>()
        val issuerDone = CountDownLatch(1)
        val stopIssuer = AtomicBoolean(false)
        val started = System.nanoTime()
        case.cleanupActions += { stopIssuer.set(true); pool.close() }
        val issuer = case.fixture.startRole("issuer") {
            try {
                while (!stopIssuer.get() && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5) &&
                    attempted.get().toLong() + frameBytes <= 8L * 1_024 * 1_024) {
                    attempted.addAndGet(frameBytes)
                    pendingSince.set(System.nanoTime()); issuing.set(true)
                    val wrote = try { pool.publish(child) } finally { issuing.set(false); pendingSince.set(null) }
                    if (wrote != 1) break
                    completed.incrementAndGet()
                }
            } finally { issuerDone.countDown() }
        }
        var nativeStack: List<String>? = null
        val observationStart = System.nanoTime()
        while (issuerDone.count != 0L && System.nanoTime() - observationStart < TimeUnit.SECONDS.toNanos(7)) {
            val pending = pendingSince.get()
            if (issuing.get() && pending != null && System.nanoTime() - pending >= TimeUnit.MILLISECONDS.toNanos(100)) {
                for (thread in case.clientRoles().filter { it.name.startsWith("goldenage-relay-writer-") }) {
                    val stack = thread.stackTrace
                    val tls = stack.any { it.className.startsWith("sun.security.ssl.") &&
                        (it.methodName.contains("write", true) || it.methodName.contains("encode", true)) }
                    val write = stack.any { (it.className.startsWith("java.net.") || it.className.startsWith("sun.nio.ch.")) &&
                        (it.methodName.contains("write", true) || it.methodName.contains("send", true)) }
                    if (tls && write) nativeStack = stack.map { "${it.className}.${it.methodName}:${it.lineNumber}" }
                }
            }
            Thread.sleep(5)
        }
        assertTrue("bounded real issuer completed", issuerDone.await(1, TimeUnit.SECONDS))
        waitFor("owned issuer terminal", 1_000) { !issuer.isAlive }
        assertTrue(attempted.get().toLong() <= 8L * 1_024 * 1_024)
        // selectedStatus carries snapshots. Wait for the actual retirement snapshot after the issuer woke.
        val snapshotStart = System.nanoTime()
        while (nativeStack != null && pool.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.LIVE &&
            System.nanoTime() - snapshotStart < TimeUnit.SECONDS.toNanos(4)) {
            Thread.sleep(5)
        }
        val output = pool.selectedStatus()?.output
        val timeout = output?.failure?.kind == RelayWriter.FailureKind.WRITE_TIMEOUT ||
            output?.failure?.kind == RelayWriter.FailureKind.COMPLETION_TIMEOUT
        case.record("nonreading-prefill", mapOf("attemptedFrameBytes" to attempted.get(), "completedFrames" to completed.get(),
            "nativeWriteStack" to nativeStack, "failureKind" to output?.failure?.kind?.name))
        // No live prefill beyond 5s/8MiB. An admitted in-flight write may consume its original 2s deadline.
        if (output?.failure != null) assertTrue("unexpected failure does not become an assumption", timeout)
        assumeTrue("NOT_ESTABLISHED: native TLS write did not reach timeout within 8MiB/5s bound", nativeStack != null && timeout)
        assertTrue("actual write/completion timeout, not read idle/peer close/backpressure", timeout)
        waitFor("actual timeout retired selected owner", 4_000) { pool.selectedStatus()?.lifetime == RelayPool.SelectedLifetime.RETIRED }
        retired(checkNotNull(pool.selectedStatus()))
        assertNull(pool.selectedHandle())
        assertTrue(case.clientRoles().filter { it.name != "relay localhost" }.none { it.isAlive })
    }

    @Test fun selectedWssStopDuringHandshakeReportsActualUnknownAndQuarantine() = exercise(
        "selectedWssStopDuringHandshakeReportsActualUnknownAndQuarantine", mode = SelectedTlsFixture.Mode.SILENT_HANDSHAKE) { case ->
        val pool = case.pool(settings.copy(connectTimeoutMs = 10_000))
        assertTrue("actual ClientHello before Stop", case.fixture.clientHello.await(2, TimeUnit.SECONDS))
        case.clientRoles()
        val start = System.nanoTime()
        pool.close()
        val first = checkNotNull(pool.awaitSelectedRetirement(2_000))
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("unchanged immediate owner budget", elapsed <= 2_250)
        assertNull(pool.selectedHandle())
        case.record("first-stop-observation", mapOf("elapsedMillis" to elapsed, "originalLifetime" to first.lifetime.name))
        if (first.lifetime != RelayPool.SelectedLifetime.UNKNOWN) {
            assertEquals(RelayPool.SelectedLifetime.RETIRED, first.lifetime)
            assertFalse(first.quarantined)
            assumeTrue("NOT_ESTABLISHED: actual provider retired before UNKNOWN/late branch", false)
        }
        assertTrue(first.quarantined)
        assertEquals(RelayPool.SelectedStage.CONNECTOR, first.stage)
        assertEquals(1L, pool.status().single().attempts)
        assertNull(pool.selectedHandle())
        case.fixture.releaseServer.countDown() // Controlled peer EOF lets the actual late connector return.
        waitFor("actual late connector retirement", 4_000) {
            pool.awaitSelectedRetirement(0)?.lifetime == RelayPool.SelectedLifetime.RETIRED
        }
        val late = checkNotNull(pool.selectedStatus())
        assertEquals(RelayPool.SelectedLifetime.UNKNOWN, first.lifetime) // Immutable original receipt unchanged.
        assertTrue(late.quarantined)
        assertNull(pool.selectedHandle())
        assertEquals(1L, pool.status().single().attempts)
        assertTrue(case.clientRoles().none { it.isAlive })
        case.record("late-known-quarantine-sticky", mapOf("originalLifetime" to first.lifetime.name))
    }
}
