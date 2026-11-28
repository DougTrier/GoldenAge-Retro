/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageNestedOwner1027Test {
    private lateinit var fixture: ImageNestedScene1027
    private val lifecycleOwner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
    @Before fun ownOwner1027() { fixture = ImageNestedScene1027(); repeat(17) { fixture.group1027(it + 1) } }
    @After fun releaseOwner1027() { if (::fixture.isInitialized) fixture.close() }

    @Test fun frozenPagesUseExactSelectionAndOldSlotsCannotRestoreAfterNavigation1027() {
        val first = fixture.browse1027()
        val parent = checkNotNull(first.archiveDetails).entries.single()
        val slot = fixture.history1027(first).entries.first().slots.first()
        val work = fixture.work1027(first, ImageOperation1013.LaterNestedPage)
        assertEquals(ImageFailed1008, fixture.service.run(work.copy(archive = parent.copy())))
        val second = fixture.service.inspectWork1022(work)
        assertEquals(1, fixture.history1027(second).page)
        assertEquals(8, fixture.history1027(second).entries.size)
        val current = checkNotNull(second.archiveDetails).entries.single()
        assertFalse(ImageNamespaceRestoreChecks1026.admits(second, current, slot))
        val third = fixture.service.inspectWork1022(fixture.work1027(second, ImageOperation1013.LaterNestedPage))
        assertEquals(1, fixture.history1027(third).entries.size)
        assertFalse(ImageNestedOps1027.permits(third, ImageOperation1013.LaterNestedPage))
        val previous = fixture.service.inspectWork1022(fixture.work1027(third, ImageOperation1013.EarlierNestedPage))
        assertEquals(fixture.history1027(second).entries, fixture.history1027(previous).entries)
    }

    @Test fun failedReadKeepsPriorEntriesAndRefreshIsAnExplicitRetry1027() {
        val first = fixture.browse1027()
        val before = fixture.base.files1026()
        val failed = fixture.service.inspectWork1022(fixture.work1027(first, ImageOperation1013.RefreshNestedHistory)) {
            if (fixture.leases1027() > 0) throw IOException("CUT1027")
        }
        val retained = fixture.history1027(failed)
        assertTrue(retained.failed)
        assertEquals(fixture.history1027(first).entries, retained.entries)
        assertFalse(ImageNestedOps1027.permits(failed, ImageOperation1013.LaterNestedPage))
        val entry = checkNotNull(failed.archiveDetails).entries.single()
        assertFalse(ImageNamespaceRestoreChecks1026.admits(failed, entry, retained.entries.first().slots.first()))
        val retry = fixture.service.inspectWork1022(fixture.work1027(failed, ImageOperation1013.RefreshNestedHistory))
        assertFalse(fixture.history1027(retry).failed)
        assertEquals(fixture.history1027(first).entries, fixture.history1027(retry).entries)
        assertEquals(0, fixture.leases1027())
        assertEquals(before, fixture.base.files1026())
    }

    @Test fun stopWhileHoldingNamespaceRetiresReadAndRejectsLateCallback1027() {
        val snapshot = fixture.service.inspect()
        val owner = ImageOwner1013()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var work: ImageWork1013
        instrumentation.runOnMainSync {
            val ticket = checkNotNull(owner.open(fixture.input, true))
            assertFalse(owner.inspected(ticket, snapshot))
            work = checkNotNull(owner.operate(owner.view as ImageStatus1013, ImageOperation1013.BrowseNestedHistory,
                checkNotNull(snapshot.archiveDetails).entries.single()))
        }
        var stopped = false
        try {
            fixture.service.inspectWork1022(work) {
                if (fixture.leases1027() > 0 && !stopped) {
                    stopped = true
                    instrumentation.runOnMainSync {
                        imageHistoryObserver1022(owner).onStateChanged(lifecycleOwner, Lifecycle.Event.ON_STOP)
                    }
                }
            }
            error("1027 stopped browse returned")
        } catch (_: CancellationException) { assertTrue(stopped) }
        assertEquals(0, fixture.leases1027())
        instrumentation.runOnMainSync {
            assertEquals(ImageClosed1013, owner.view)
            assertFalse(owner.finished(work, ImageInspected1015, snapshot))
            owner.close()
        }
    }

    @Test fun staleStatusAndMalformedNamespaceCannotStartAnotherRead1027() {
        val snapshot = fixture.service.inspect()
        val entry = checkNotNull(snapshot.archiveDetails).entries.single()
        val owner = ImageOwner1013()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val ticket = checkNotNull(owner.open(fixture.input, true))
            assertFalse(owner.inspected(ticket, snapshot))
            val stale = owner.view as ImageStatus1013
            assertNull(owner.operate(stale, ImageOperation1013.BrowseNestedHistory, entry.copy()))
            owner.dismiss()
            val next = checkNotNull(owner.open(fixture.input, true))
            assertFalse(owner.inspected(next, snapshot))
            assertNull(owner.operate(stale, ImageOperation1013.BrowseNestedHistory, entry))
            owner.close()
        }
        val invalid = entry.copy(name = "../escape1027")
        val bad = snapshot.copy(archiveDetails = checkNotNull(snapshot.archiveDetails).copy(entries = listOf(invalid)))
        assertFalse(ImageNestedOps1027.admits(bad, invalid, ImageOperation1013.BrowseNestedHistory))
    }
}
