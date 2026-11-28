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
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real private native writer/journal admission; no UI, external component, or ordinary app files. */
@RunWith(AndroidJUnit4::class)
class IconOwnAdmission1001Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var wrapped: Context
    private val canary = byteArrayOf(1, 0, 0, 1)
    private val reads = AtomicInteger()
    private var onFiles1001: (() -> Unit)? = null
    private val first get() = ComponentName(context.packageName, "First1001")
    private val second get() = ComponentName(context.packageName, "Second1001")
    private val store get() = IconOwnStorage1001(root, first)
    private val journal get() = IconIntentFiles1001(root, first.flattenToString())

    @Before fun ownAdmission1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        root = File(context.cacheDir, "icon-admission1001-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwnedAdmission1001()
        File(root, "canary").writeBytes(canary)
        wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                reads.incrementAndGet()
                onFiles1001?.invoke()
                return root
            }
        }
    }

    @After fun retireAdmission1001() {
        onFiles1001 = null
        if (::root.isInitialized) {
            IconPacks.ownIcons(wrapped) // Join the shared native monitor before private cleanup.
            assertOwnedAdmission1001()
            assertArrayEquals(canary, File(root, "canary").readBytes())
            check(root.deleteRecursively())
        }
    }

    @Test fun failedNativeChoiceIsRecoveredWithoutReplayAndExplicitRetrySucceeds1001() {
        val before = store.snapshot1001(wrapped)
        val blocker = File(root, "icon-pack-own").apply { check(mkdir()) }
        val marker = File(blocker, "retained1001").apply { writeBytes(canary) }
        val refused = store.attempt1001(wrapped, true, before.stamp, { true })
        assertFalse(refused.kept)
        assertTrue(refused.retained)
        assertFalse(refused.retired)
        val recovered = IconOwnStorage1001(root, first).snapshot1001(wrapped)
        assertEquals(refused.operation, recovered.draft)
        assertNull(recovered.saved)
        assertArrayEquals(canary, marker.readBytes())
        check(marker.delete()); check(blocker.delete())
        val retried = store.attempt1001(wrapped, true, refused.stamp, { true }, refused.operation)
        assertTrue(retried.kept && retried.retired)
        assertEquals(setOf(first.flattenToString()), IconPacks.ownIcons(wrapped))
        assertNull(journal.read())
    }

    @Test fun newerMutationAndObsoleteIntentRefuseBeforeAnyStorageWrite1001() {
        val before = store.snapshot1001(wrapped)
        assertTrue(IconPacks.keepOwn(wrapped, first, false))
        val bytes = File(root, "icon-pack-own").readBytes()
        val stale = store.attempt1001(wrapped, true, before.stamp, { true })
        assertTrue(stale.conflict)
        assertFalse(stale.kept)
        assertArrayEquals(bytes, File(root, "icon-pack-own").readBytes())
        assertFalse(File(root, journal.name).exists())
        val fresh = store.snapshot1001(wrapped)
        val count = reads.get()
        assertTrue(store.attempt1001(wrapped, true, fresh.stamp, { false }).conflict)
        assertEquals("Obsolete admission never asks for a file owner", count, reads.get())
        assertArrayEquals(bytes, File(root, "icon-pack-own").readBytes())
    }

    @Test fun unreadableRequestIsPreservedUntilExplicitDiscardWithoutChangingSaved1001() {
        assertTrue(IconPacks.keepOwn(wrapped, second, true))
        val saved = File(root, "icon-pack-own").readBytes()
        val bad = ByteArray(1025) { 65 }
        File(root, journal.name).writeBytes(bad)
        val before = store.snapshot1001(wrapped)
        assertTrue(before.unreadable)
        assertTrue(store.attempt1001(wrapped, true, before.stamp, { true }).unreadable)
        assertArrayEquals(bad, File(root, journal.name).readBytes())
        val discarded = store.discard1001(wrapped, before.stamp, null, { true })
        assertTrue(discarded.retired)
        val preserved = checkNotNull(root.listFiles()).single { it.name.startsWith(journal.name + ".preserved-") }
        assertArrayEquals(bad, File(preserved, journal.name).readBytes())
        assertArrayEquals(saved, File(root, "icon-pack-own").readBytes())
        assertNull(journal.read())
    }

    @Test fun retirementFailureKeepsAcknowledgedChoiceAndRetryFinishes1001() {
        val before = store.snapshot1001(wrapped)
        val fired = AtomicBoolean(false)
        val blocker = File(root, journal.name + ".new")
        val marker = File(blocker, "retained1001")
        onFiles1001 = {
            if (File(root, journal.name).isFile && fired.compareAndSet(false, true)) {
                check(blocker.mkdir())
                marker.writeBytes(canary)
            }
        }
        val outcome = store.attempt1001(wrapped, true, before.stamp, { true })
        onFiles1001 = null
        assertTrue("Retirement refusal actually injected", fired.get())
        assertTrue(outcome.kept && outcome.retained)
        assertFalse(outcome.retired)
        assertEquals(setOf(first.flattenToString()), IconPacks.ownIcons(wrapped))
        assertArrayEquals(canary, marker.readBytes())
        check(marker.delete()); check(blocker.delete())
        val retried = store.attempt1001(wrapped, true, outcome.stamp, { true }, outcome.operation)
        assertTrue(retried.kept && retried.retired)
        assertNull(journal.read())
    }

    @Test fun independentComponentAdmissionsRetainBothAcknowledgedChoices1001() {
        val otherStore = IconOwnStorage1001(root, second)
        val a = store.snapshot1001(wrapped)
        val b = otherStore.snapshot1001(wrapped)
        val start1001 = CountDownLatch(1)
        val executor1001 = Executors.newFixedThreadPool(2)
        try {
            val left1001 = executor1001.submit<OwnIconAttempt1001> {
                check(start1001.await(5, TimeUnit.SECONDS))
                store.attempt1001(wrapped, true, a.stamp, { true })
            }
            val right1001 = executor1001.submit<OwnIconAttempt1001> {
                check(start1001.await(5, TimeUnit.SECONDS))
                otherStore.attempt1001(wrapped, true, b.stamp, { true })
            }
            start1001.countDown()
            val outcomes1001 = listOf(left1001.get(20, TimeUnit.SECONDS), right1001.get(20, TimeUnit.SECONDS))
            assertTrue(outcomes1001.all { it.kept && it.retired })
            assertEquals(setOf(first.flattenToString(), second.flattenToString()), IconPacks.ownIcons(wrapped))
        } finally {
            executor1001.shutdownNow()
            assertTrue(executor1001.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    private fun assertOwnedAdmission1001() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }
}
