/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.persistence.providers.AndroidGameCandidate
import com.goldenageretro.persistence.providers.AndroidGameInventory
import com.goldenageretro.persistence.providers.AndroidGameLocator
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.AbstractList

class NativeAndroidGamesTest {

    private class FakePort : NativeAndroidGamePort {
        var throwOnProfiles: Exception? = null
        var returnProfiles: List<Long> = emptyList()
        var readableProfiles = mutableSetOf<Long>()
        var profileClosures = mutableMapOf<Long, List<() -> AndroidGameCandidate?>>()
        var availableLocators = mutableSetOf<AndroidGameLocator>()

        override fun profiles(): List<Long> {
            throwOnProfiles?.let { throw it }
            return returnProfiles
        }

        override fun readable(userSerial: Long): Boolean {
            return readableProfiles.contains(userSerial)
        }

        override fun candidates(userSerial: Long): List<() -> AndroidGameCandidate?> {
            return profileClosures[userSerial] ?: emptyList()
        }

        override fun available(locator: AndroidGameLocator): Boolean {
            return availableLocators.contains(locator)
        }
    }

    @Test
    fun testCompleteEmptyVsWholeUnavailable() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        // Zero profiles read when nonempty supplied = Unavailable
        port.returnProfiles = listOf(1L, 2L)
        port.readableProfiles = mutableSetOf()
        var inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Unavailable)

        // Read zero profiles, zero games = Complete(empty)
        port.returnProfiles = emptyList()
        inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Complete)
        assertEquals(0, (inventory as AndroidGameInventory.Complete).catalog.groups.size)

        // Unavailable on bounds exceeding
        val lotsOfProfiles = (1L..33L).toList()
        port.returnProfiles = lotsOfProfiles
        inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Unavailable)

        // Unavailable on exception
        port.throwOnProfiles = RuntimeException("Crash")
        inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Unavailable)
    }

    @Test
    fun testMixedFailuresAndOmissions() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L, 2L, 3L)
        port.readableProfiles = mutableSetOf(1L, 3L)

        port.profileClosures[1L] = listOf(
            { AndroidGameCandidate(AndroidGameLocator("com.pkg1", "Act1", 1L), "Game 1") },
            { null }, // non-game/null omission doesn't increment unread
            { throw RuntimeException("Activity read failed") } // activity failure increments unread
        )
        port.profileClosures[3L] = listOf(
            { AndroidGameCandidate(AndroidGameLocator("com.own.package", "Act", 3L), "Self") }, // own package omission
            { AndroidGameCandidate(AndroidGameLocator("com.pkg2", "Act2", 3L), "Game 2") }
        )

        val inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Partial)
        val partial = inventory as AndroidGameInventory.Partial
        assertEquals(1, partial.unreadProfiles)
        assertEquals(1, partial.unreadActivities)
        assertEquals(2, partial.catalog.groups.size)
    }

    @Test
    fun testSamePackageMultiTargetGrouping() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L)
        port.readableProfiles = mutableSetOf(1L)

        port.profileClosures[1L] = listOf(
            { AndroidGameCandidate(AndroidGameLocator("com.pkg1", "Act1", 1L), "Game A") },
            { AndroidGameCandidate(AndroidGameLocator("com.pkg1", "Act2", 1L), "Game A") }
        )

        val inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Complete)
        val complete = inventory as AndroidGameInventory.Complete
        assertEquals(1, complete.catalog.groups.size)
        assertEquals(2, complete.catalog.groups[0].targets.size)
    }

    @Test
    fun testFrozenSnapshotsAndCapacity() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L, 2L)
        port.readableProfiles = mutableSetOf(1L, 2L)

        val massiveClosures = List(8190) {
            { AndroidGameCandidate(AndroidGameLocator("com.p$it", "Act", 1L), "Game") }
        }
        port.profileClosures[1L] = massiveClosures

        // Profile 2 will push over the 8192 capacity limit
        port.profileClosures[2L] = List(5) {
            { AndroidGameCandidate(AndroidGameLocator("com.p", "Act", 2L), "Game") }
        }

        val inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Partial)
        val partial = inventory as AndroidGameInventory.Partial
        assertEquals(1, partial.unreadProfiles) // Profile 2 refused
        assertEquals(8190, partial.catalog.groups.size)

        // Change read state - shouldn't affect returned snapshot
        port.profileClosures[1L] = emptyList()
        assertEquals(8190, partial.catalog.groups.size)
    }

    @Test
    fun testAvailabilityAndCancellation() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        val loc1 = AndroidGameLocator("com.pkg1", "Act1", 1L)
        port.availableLocators.add(loc1)

        assertTrue(games.available(loc1))

        // Withdrawn target
        port.availableLocators.remove(loc1)
        assertFalse(games.available(loc1))

        // Own package availability blocked
        val locSelf = AndroidGameLocator("com.own.package", "Act", 1L)
        port.availableLocators.add(locSelf)
        assertFalse(games.available(locSelf))

        // Cancellation exception propagation
        port.throwOnProfiles = CancellationException("Canceled")
        var caught = false
        try {
            games.read()
        } catch (e: CancellationException) {
            caught = true
        }
        assertTrue(caught)
    }

    @Test
    fun testMalformedProfileNegative() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L, -1L)
        port.readableProfiles = mutableSetOf(1L)
        assertTrue(games.read() is AndroidGameInventory.Unavailable)
    }

    @Test
    fun testMalformedProfileDuplicate() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L, 1L)
        port.readableProfiles = mutableSetOf(1L)
        assertTrue(games.read() is AndroidGameInventory.Unavailable)
    }

    @Test
    fun testForeignProfileCandidate() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L)
        port.readableProfiles = mutableSetOf(1L)
        port.profileClosures[1L] = listOf(
            { AndroidGameCandidate(AndroidGameLocator("com.pkg1", "Act1", 2L), "Game 1") } // userSerial 2 != 1
        )
        val inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Partial)
        assertEquals(1, (inventory as AndroidGameInventory.Partial).unreadActivities)
    }

    @Test
    fun testRejectedBlankTitle() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L)
        port.readableProfiles = mutableSetOf(1L)
        port.profileClosures[1L] = listOf(
            { AndroidGameCandidate(AndroidGameLocator("com.blank", "Act", 1L), "   ") } // blank title -> rejected in collect
        )

        val inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Partial)
        assertEquals(1, (inventory as AndroidGameInventory.Partial).unreadActivities)
    }

    @Test
    fun testCapacityIntegerOverflow() {
        val port = FakePort()
        val games = NativeAndroidGames(port, "com.own.package")

        port.returnProfiles = listOf(1L, 2L)
        port.readableProfiles = mutableSetOf(1L, 2L)

        // Profile 1 succeeds to prove retained candidate
        port.profileClosures[1L] = listOf(
            { AndroidGameCandidate(AndroidGameLocator("com.ok", "Act", 1L), "Game 1") }
        )

        // Capacity integer-overflow without allocating huge list
        val overflowList = object : AbstractList<() -> AndroidGameCandidate?>() {
            override val size: Int get() = Int.MAX_VALUE
            override fun get(index: Int): () -> AndroidGameCandidate? = throw AssertionError("must not iterate")
        }
        port.profileClosures[2L] = overflowList

        val inventory = games.read()
        assertTrue(inventory is AndroidGameInventory.Partial)
        val partial = inventory as AndroidGameInventory.Partial
        assertEquals(1, partial.unreadProfiles)
        assertEquals(1, partial.catalog.groups.size)
    }


    @Test
    fun testOrdinaryAvailableFailureAndErrorPropagation() {
        val port = FakePort()
        val loc = AndroidGameLocator("com.pkg", "Act", 1L)

        // Ordinary available failure (throws Exception)
        val exceptionPort = object : NativeAndroidGamePort by port {
            override fun available(locator: AndroidGameLocator): Boolean {
                throw RuntimeException("Ordinary exception")
            }
        }
        val exceptionGames = NativeAndroidGames(exceptionPort, "com.own.package")
        assertFalse(exceptionGames.available(loc))

        // Canceled available
        val cancelPort = object : NativeAndroidGamePort by port {
            override fun available(locator: AndroidGameLocator): Boolean {
                throw CancellationException("Canceled")
            }
        }
        val cancelGames = NativeAndroidGames(cancelPort, "com.own.package")
        var caughtCancel = false
        try {
            cancelGames.available(loc)
        } catch (e: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)

        // Fatal Error propagation
        val errorPort = object : NativeAndroidGamePort by port {
            override fun available(locator: AndroidGameLocator): Boolean {
                throw OutOfMemoryError("Fatal")
            }
        }
        val errorGames = NativeAndroidGames(errorPort, "com.own.package")
        var caughtError = false
        try {
            errorGames.available(loc)
        } catch (e: OutOfMemoryError) {
            caughtError = true
        }
        assertTrue(caughtError)

        // Error propagation in read()
        val readErrorPort = object : NativeAndroidGamePort by port {
            override fun profiles(): List<Long> {
                throw OutOfMemoryError("Fatal read")
            }
        }
        val readErrorGames = NativeAndroidGames(readErrorPort, "com.own.package")
        caughtError = false
        try {
            readErrorGames.read()
        } catch (e: OutOfMemoryError) {
            caughtError = true
        }
        assertTrue(caughtError)

        // The same cancellation/error contract applies inside a candidate read.
        port.returnProfiles = listOf(1L)
        port.readableProfiles = mutableSetOf(1L)
        for (failure in listOf(CancellationException("candidate canceled"), AssertionError("candidate fatal"))) {
            port.profileClosures[1L] = listOf({ throw failure })
            var actual: Throwable? = null
            try { NativeAndroidGames(port, "com.own.package").read() }
            catch (caught: Throwable) { actual = caught }
            assertTrue(actual === failure)
        }
        // Bounds are checked before touching an arbitrarily large profile list.
        port.returnProfiles = object : AbstractList<Long>() {
            override val size: Int get() = Int.MAX_VALUE
            override fun get(index: Int): Long = throw AssertionError("must not enumerate")
        }
        assertTrue(NativeAndroidGames(port, "com.own.package").read() is AndroidGameInventory.Unavailable)
    }
}
