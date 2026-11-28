/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.os.SystemClock
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Direct production admission, independent of detached semantics nodes. Only private UID-owned files. */
@RunWith(AndroidJUnit4::class)
class IconOwnHolder1001Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var wrapped: Context
    private val reads = AtomicInteger()
    private val canary = byteArrayOf(1, 0, 0, 1)
    private val releases = mutableListOf<CompletableDeferred<Unit>>()
    private val holders = mutableListOf<IconOwnHolder1001>()
    private val component get() = ComponentName(context.packageName, "Holder1001")

    @Before fun ownHolder1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        root = File(context.cacheDir, "icon-holder1001-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned1001()
        File(root, "canary").writeBytes(canary)
        wrapped = context1001()
    }

    @After fun retireHolder1001() {
        main1001 { releases.forEach { it.complete(Unit) } }
        holders.forEach { holder -> wait1001 { !holder.state.value.pending } }
        val drained = AtomicInteger()
        wait1001 {
            main1001 { IconOwnWork1001.admit1001 { drained.incrementAndGet() } }
        }
        wait1001 { drained.get() > 0 }
        if (::root.isInitialized) {
            IconPacks.ownIcons(wrapped)
            assertOwned1001()
            assertArrayEquals(canary, File(root, "canary").readBytes())
            check(root.deleteRecursively())
        }
    }

    @Test fun closedLeaseAndObsoleteTokenRefuseBeforeStorage1001() {
        val holder = new1001()
        val obsolete = holder.state.value.id
        load1001(holder)
        val current = holder.state.value.id
        assertNotSame(obsolete, current)
        val closed = IconOwnLease1001().apply { close1001() }
        val count = reads.get()
        main1001 {
            assertFalse(holder.choose1001(wrapped, closed, current))
            assertFalse(holder.discard1001(wrapped, closed, current))
            assertFalse(holder.choose1001(wrapped, IconOwnLease1001(), obsolete))
            assertFalse(holder.discard1001(wrapped, IconOwnLease1001(), obsolete))
        }
        assertEquals(count, reads.get())
        assertFalse(File(root, "icon-pack-own").exists())
        assertFalse(File(root, IconIntentCodec1001.name(component.flattenToString())).exists())
    }

    @Test fun acceptedEditCompletesAfterItsViewLeaseCloses1001() {
        val holder = new1001()
        load1001(holder)
        val gate = gate1001()
        val lease = IconOwnLease1001()
        main1001 {
            assertTrue(IconOwnWork1001.admit1001 { gate.await() })
            assertTrue(holder.choose1001(wrapped, lease, holder.state.value.id))
            lease.close1001()
        }
        assertTrue(holder.state.value.pending)
        assertFalse(File(root, "icon-pack-own").exists())
        main1001 { gate.complete(Unit) }
        wait1001 { !holder.state.value.pending }
        assertTrue(holder.state.value.saved == true)
        assertFalse(holder.state.value.hasIntent || holder.state.value.failed)
        assertEquals(setOf(component.flattenToString()), IconPacks.ownIcons(wrapped))
        assertEquals(null, IconIntentFiles1001(root, component.flattenToString()).read())
    }

    @Test fun eighthJobBoundsAdmissionAndExplicitRetryKeepsDesired1001() {
        val holder = new1001()
        load1001(holder)
        val gate = gate1001()
        val finished = AtomicInteger()
        val lease = IconOwnLease1001()
        val count = reads.get()
        main1001 {
            repeat(8) {
                assertTrue(IconOwnWork1001.admit1001 { gate.await(); finished.incrementAndGet() })
            }
            assertFalse(IconOwnWork1001.admit1001 { error("Ninth job must never execute") })
            assertFalse(holder.choose1001(wrapped, lease, holder.state.value.id))
        }
        val refused = holder.state.value
        assertTrue(refused.failed && refused.busy && refused.hasIntent && refused.desired)
        assertFalse(refused.pending || refused.retained)
        assertEquals(count, reads.get())
        main1001 { gate.complete(Unit) }
        wait1001 { finished.get() == 8 }
        main1001 { assertTrue(holder.choose1001(wrapped, lease, holder.state.value.id)) }
        wait1001 { !holder.state.value.pending }
        assertTrue(holder.state.value.saved == true)
        assertFalse(holder.state.value.failed || holder.state.value.hasIntent)
        assertEquals(setOf(component.flattenToString()), IconPacks.ownIcons(wrapped))
    }

    @Test fun holderRegistrySeparatesComponentAndContextWithoutStorage1001() {
        val first = IconOwnHolders1001.holder1001(wrapped, component)
        val equal = ComponentName.unflattenFromString(component.flattenToString())!!
        assertSame(first, IconOwnHolders1001.holder1001(wrapped, equal))
        val other = ComponentName(context.packageName, "OtherHolder1001")
        assertNotSame(first, IconOwnHolders1001.holder1001(wrapped, other))
        assertNotSame(first, IconOwnHolders1001.holder1001(context1001(), component))
        assertEquals(0, reads.get())
    }

    private fun new1001(): IconOwnHolder1001 =
        IconOwnHolders1001.holder1001(wrapped, component).also { holders.add(it) }

    private fun load1001(holder: IconOwnHolder1001) {
        main1001 { holder.load1001(wrapped) }
        wait1001 { holder.state.value.loaded }
    }

    private fun gate1001() = CompletableDeferred<Unit>().also { releases.add(it) }

    private fun context1001(): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File { reads.incrementAndGet(); return root }
    }

    private fun <T> main1001(block: () -> T): T {
        val value = AtomicReference<T>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value.set(block()) }
        return value.get()
    }

    private fun wait1001(ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            SystemClock.sleep(20)
        }
        assertTrue("Bounded holder operation did not settle", ready())
    }

    private fun assertOwned1001() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }
}
