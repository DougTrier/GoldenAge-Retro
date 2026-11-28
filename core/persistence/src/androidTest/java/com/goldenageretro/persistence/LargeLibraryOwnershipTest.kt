/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real large-library owner lifecycle (baseline 206, D202-reopened-owner): real DurableStore owners of one real
 * large-library namespace at the smallest qualified scale, through the exact [withLargeLibraryOwners] and
 * [reopenOwner] the i07/i08 routes use. Success routes only; failure paths are helper evidence in BurstOwnershipTest.
 */
@RunWith(AndroidJUnit4::class)
class LargeLibraryOwnershipTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** L01: two real reopens; each owner read once; every close confirmed before the namespace is deleted. */
    @Test fun l01RepeatedRealReopensCloseEveryOwnerBeforeTheNamespaceIsDeleted() = runBlocking {
        var name = ""
        var closed = emptyList<Boolean>()
        var set: OwnerSet<DurableStore>? = null
        withLargeLibraryOwners(SCALE) { library, owners ->
            withTimeout(DEADLINE_MILLIS) {
                name = library.f.name
                set = owners
                val original = library.store
                repeat(2) { owners.reopenOwner(owners.current) { DurableStore.open(context, name) }.navigationStatus() }
                assertTrue("the real namespace exists while owned",
                    DatabaseGenerations.directory(context, name).exists())
                assertSame("the fixture keeps its original owner", original, library.store)
                assertEquals("three distinct real owners were acquired", 3, owners.size)
                closed = owners.closed()
            }
        }
        assertEquals("only the current owner was open before cleanup", listOf(true, true, false), closed)
        assertEquals("every real owner's close is confirmed", listOf(true, true, true), requireNotNull(set).closed())
        assertFalse("the namespace is deleted after every confirmed close",
            DatabaseGenerations.directory(context, name).exists())
    }

    /** L02: a real second open of the unclosed namespace returns the same owner; its adoption is refused by name. */
    @Test fun l02ARealDuplicateOpenIsRefusedAndClosedOnce() = runBlocking {
        var name = ""
        var refused: Throwable? = null
        var set: OwnerSet<DurableStore>? = null
        withLargeLibraryOwners(SCALE) { library, owners ->
            withTimeout(DEADLINE_MILLIS) {
                name = library.f.name
                set = owners
                val again = DurableStore.open(context, name)
                assertSame("the real open returns the same unclosed owner", library.store, again)
                refused = runCatching { owners.adopt(again) }.exceptionOrNull()
            }
        }
        assertEquals("a real duplicate open owner is refused naming OPEN", "OPEN", (refused as? DuplicateOwner)?.state)
        assertEquals("the one real owner is closed once", listOf(true), requireNotNull(set).closed())
        assertFalse("the namespace is deleted after its confirmed close",
            DatabaseGenerations.directory(context, name).exists())
    }

    private companion object {
        /** The reviewed large-library fixture at its smallest qualified shape. */
        const val SCALE = 1_000
        /** A finite bound so a mutated deadlock ends; it is never credited as a pass. */
        const val DEADLINE_MILLIS = 120_000L
    }
}
