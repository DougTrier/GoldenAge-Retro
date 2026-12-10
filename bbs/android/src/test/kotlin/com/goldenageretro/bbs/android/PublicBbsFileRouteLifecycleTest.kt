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

import java.net.URI
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and adversarial negative regression tests for GA-IND-007:
 * - RouteCleanupLease guarantees Keystore alias deletion and Semaphore(4) permit release even when
 *   writer/controlWorker outlives worker teardown or Keystore deletion throws.
 * - Orphan alias selection cleans up stale ephemeral route aliases without touching live or unrelated aliases.
 * - PublicCatalogPolicy refuses non-HTTPS, non-allowlisted host, or malformed catalog URIs.
 */
class PublicBbsFileRouteLifecycleTest {

    @Test fun slowSecondaryThreadStillReleasesPermitAndDeletesKeyWhenItExitsLast() {
        val sem = Semaphore(1)
        assertTrue(sem.tryAcquire())
        val deletes = AtomicInteger(0)
        val retired = AtomicBoolean(false)
        val lease = RouteCleanupLease(
            deleteAlias = { deletes.incrementAndGet(); true },
            releasePermit = { sem.release() },
            onRetired = { retired.set(true) },
        )
        lease.markPermitAcquired()
        lease.registerThread() // writer
        lease.registerThread() // controlWorker

        // Primary worker exits first (simulating join(2000) timeout while writer/control are still alive).
        lease.exitThread()
        assertEquals("key must not be deleted while secondary threads still run", 0, deletes.get())
        assertEquals("permit held until threads exit", 0, sem.availablePermits())
        assertFalse(retired.get())

        lease.exitThread() // controlWorker exits
        assertEquals(0, deletes.get())
        assertEquals(0, sem.availablePermits())

        lease.exitThread() // slow writer finally exits -> cleanup executes exactly once
        assertEquals(1, deletes.get())
        assertEquals(1, sem.availablePermits())
        assertTrue(retired.get())
    }

    @Test fun rolledBackThreadStartFailureStillReleasesPermitAndDeletesAlias() {
        val sem = Semaphore(1)
        assertTrue(sem.tryAcquire())
        val deletes = AtomicInteger(0)
        val retired = AtomicBoolean(false)
        val lease = RouteCleanupLease(
            deleteAlias = { deletes.incrementAndGet(); true },
            releasePermit = { sem.release() },
            onRetired = { retired.set(true) },
        )
        lease.markPermitAcquired()
        lease.registerThread() // writer about to start
        lease.exitThread() // rollback when Thread.start() throws
        lease.exitThread() // primary worker exits
        assertEquals(1, deletes.get())
        assertEquals(1, sem.availablePermits())
        assertTrue(retired.get())
    }

    @Test fun keystoreDeleteFailureStillReleasesSemaphorePermitWithoutPermanentSlotLeak() {
        val sem = Semaphore(1)
        assertTrue(sem.tryAcquire())
        val retired = AtomicBoolean(false)
        val lease = RouteCleanupLease(
            deleteAlias = { throw RuntimeException("transient AndroidKeyStore error") },
            releasePermit = { sem.release() },
            onRetired = { retired.set(true) },
        )
        lease.markPermitAcquired()
        lease.exitThread()
        assertEquals("Semaphore permit must never leak on Keystore failure", 1, sem.availablePermits())
        assertTrue(retired.get())
    }

    @Test fun orphanAliasSweepSelectsOnlyStalePublicFileAliases() {
        val live = setOf("${PublicBbsFileRoute.ALIAS_PREFIX}active-1")
        val all = listOf(
            "${PublicBbsFileRoute.ALIAS_PREFIX}active-1",
            "${PublicBbsFileRoute.ALIAS_PREFIX}stale-2",
            "goldenage.unrelated.vault.key",
        )
        assertEquals(listOf("${PublicBbsFileRoute.ALIAS_PREFIX}stale-2"), PublicBbsFileRoute.selectOrphanAliases(all, live))
    }

    @Test fun catalogPolicyAdmitsAllowlistedHttpsAndRefusesHostileUris() {
        assertEquals("https://relays.syncthing.net/endpoint", PublicCatalogPolicy.validatedUri(false).toString())
        assertEquals("https://relays.syncthing.net/endpoint/full", PublicCatalogPolicy.validatedUri(true).toString())

        for (bad in listOf(
            URI("http://relays.syncthing.net/endpoint"),
            URI("https://evil.example.com/endpoint"),
            URI("https://127.0.0.1/endpoint"),
            URI("https://relays.syncthing.net:8443/endpoint"),
            URI("https", "acct", "relays.syncthing.net", -1, "/endpoint", null, null),
        )) {
            assertThrows(IllegalArgumentException::class.java) { PublicCatalogPolicy.validate(bad) }
        }
    }
}
