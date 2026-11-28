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
import com.goldenageretro.persistence.providers.AndroidGameCatalog
import com.goldenageretro.persistence.providers.AndroidGameLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class NativeAndroidImportRequestsTest {
    private fun groupFrom(title: String, locators: List<AndroidGameLocator>) =
        AndroidGameCatalog.collect(locators.map { AndroidGameCandidate(it, title) }).groups.single()

    @Test
    fun validPreservationAndImmutableCopy() {
        val locator = AndroidGameLocator("com.test", "com.test.Activity", 0L)
        val group = groupFrom("Test Title", listOf(locator))
        val instanceId = UUID.randomUUID()
        val opId = UUID.randomUUID()
        val gameId = UUID.randomUUID()
        val targetId = UUID.randomUUID()

        val mutableMap = mutableMapOf(locator to targetId)
        val req = NativeAndroidImportRequests.fromGroup(instanceId, group, opId, 100L, gameId, mutableMap)
        assertNotNull(req)
        assertEquals("Test Title", req!!.observedTitle)
        assertEquals(100L, req.committedAtMillis)
        assertEquals(1, req.targets.size)
        assertEquals(targetId, req.proposedTargetIds[locator])

        mutableMap.clear()
        assertEquals(1, req.proposedTargetIds.size) // Immutable copy unaffected
    }

    @Test
    fun rejectsMalformedAndOutOfBounds() {
        val locator = AndroidGameLocator("com.test", "com.test.Activity", 0L)
        val group = groupFrom("Test Title", listOf(locator))
        val instanceId = UUID.randomUUID()
        val opId = UUID.randomUUID()
        val gameId = UUID.randomUUID()
        val targetId = UUID.randomUUID()

        // Negative time
        assertNull(NativeAndroidImportRequests.fromGroup(instanceId, group, opId, -1L, gameId, mapOf(locator to targetId)))

        // Missing proposal
        assertNull(NativeAndroidImportRequests.fromGroup(instanceId, group, opId, 100L, gameId, emptyMap()))

        // Extra proposal
        val extraLocator = AndroidGameLocator("com.test", "com.test.Other", 0L)
        val extraMap = mapOf(locator to targetId, extraLocator to UUID.randomUUID())
        assertNull(NativeAndroidImportRequests.fromGroup(instanceId, group, opId, 100L, gameId, extraMap))

        // Duplicate ID proposals
        val group2 = groupFrom("Test 2", listOf(locator, extraLocator))
        assertNull(NativeAndroidImportRequests.fromGroup(instanceId, group2, opId, 100L, gameId, mapOf(locator to targetId, extraLocator to targetId)))
    }

    @Test
    fun rejectsOver64Activities() {
        val locators = (1..65).map { AndroidGameLocator("com.test", "com.test.Activity$it", 0L) }
        val group = groupFrom("Huge", locators)
        val proposals = locators.associateWith { UUID.randomUUID() }
        assertNull(NativeAndroidImportRequests.fromGroup(UUID.randomUUID(), group, UUID.randomUUID(), 100L, UUID.randomUUID(), proposals))
    }

    @Test
    fun rejectsMalformedSurrogateTitle() {
        val locator = AndroidGameLocator("com.test", "com.test.Activity", 0L)
        val loneSurrogate = "Test \uD83D"
        // Valid group with lone surrogate, which AndroidGameCatalog allows
        val group = groupFrom(loneSurrogate, listOf(locator))
        assertNull(NativeAndroidImportRequests.fromGroup(UUID.randomUUID(), group, UUID.randomUUID(), 100L, UUID.randomUUID(), mapOf(locator to UUID.randomUUID())))
    }
}
