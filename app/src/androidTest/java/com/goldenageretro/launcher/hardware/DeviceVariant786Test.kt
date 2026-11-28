/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hardware

import android.os.Build
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ProfileConfidence
import com.goldenageretro.hardware.ProfileMatch
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Native AtomicFile and hardware observation; all writes belong to this proof-private UUID sandbox. */
@RunWith(AndroidJUnit4::class)
class DeviceVariant786Test {
    private lateinit var root786: File
    private val app786 get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun admitVariant786() {
        assumeTrue("explicit variant operator786",
            InstrumentationRegistry.getArguments().getString("variant786-mode") == "operator")
        assertEquals("com.goldenageretro.launcher.proof", app786.packageName)
        root786 = File(app786.noBackupFilesDir, "variant786-" + UUID.randomUUID())
        assertTrue(root786.mkdir())
    }

    @After fun removeVariant786() {
        if (!::root786.isInitialized) return
        assertEquals(app786.noBackupFilesDir.canonicalFile, root786.parentFile?.canonicalFile)
        for (entry786 in checkNotNull(root786.listFiles())) {
            assertEquals(root786.canonicalFile, entry786.parentFile?.canonicalFile)
            if (entry786.isDirectory) for (child786 in checkNotNull(entry786.listFiles())) {
                assertTrue(child786.isFile)
                assertTrue(child786.delete())
            }
            assertTrue(entry786.delete())
        }
        assertTrue(root786.delete())
    }

    @Test fun observedHardwareHasReportedMatchOrGenericFallback() {
        val expected786 = when (Build.MODEL) {
            "OdinLite_M2" -> "odin-lite-m2"
            "AYN Thor" -> "ayn-thor"
            else -> null
        }
        val actual786 = DeviceProfiles.match(app786)
        if (expected786 == null) {
            assertEquals(ProfileMatch.Generic, actual786)
        } else {
            assertTrue(actual786 is ProfileMatch.Matched)
            actual786 as ProfileMatch.Matched
            assertEquals(expected786, actual786.profile.id)
            assertEquals(ProfileConfidence.Reported, actual786.confidence)
            assertTrue(actual786.variantCandidates.isEmpty())
        }
    }

    @Test fun absentChoiceReadCreatesNothing() {
        assertNull(DeviceVariantChoice(File(root786, "absent.json")).read("alpha"))
        assertTrue(checkNotNull(root786.listFiles()).isEmpty())
    }

    @Test fun separateProfilesReopenAndMatchPreserveChoices() {
        val file786 = File(root786, "choices.json")
        assertTrue(DeviceVariantChoice(file786).write("alpha", "left"))
        assertTrue(DeviceVariantChoice(file786).write("beta", "right"))
        val bytes786 = file786.readBytes()
        DeviceProfiles.match(app786)
        assertEquals("left", DeviceVariantChoice(file786).read("alpha"))
        assertEquals("right", DeviceVariantChoice(file786).read("beta"))
        assertArrayEquals(bytes786, file786.readBytes())
    }

    @Test fun damagedChoiceRefusesDestructiveWrite() {
        val file786 = File(root786, "damaged.json")
        val bytes786 = "{damaged-variant786".toByteArray()
        file786.writeBytes(bytes786)
        assertNull(DeviceVariantChoice(file786).read("alpha"))
        assertArrayEquals(bytes786, file786.readBytes())
        assertFalse("variant786 damaged choices must survive", DeviceVariantChoice(file786).write("beta", "right"))
        assertArrayEquals(bytes786, file786.readBytes())
    }

    @Test fun unreadableChoiceRefusesDestructiveWrite() {
        val file786 = File(root786, "unreadable.json")
        assertTrue(DeviceVariantChoice(file786).write("alpha", "left"))
        val bytes786 = file786.readBytes()
        Os.chmod(file786.path, 0)
        try {
            assertNull(DeviceVariantChoice(file786).read("alpha"))
            assertFalse("variant786 unreadable choices must survive", DeviceVariantChoice(file786).write("beta", "right"))
        } finally { Os.chmod(file786.path, 384) }
        assertArrayEquals(bytes786, file786.readBytes())
    }

    @Test fun directoryFailureIsNotSavedAndExplicitRepairRetries() {
        val file786 = File(root786, "obstruction.json")
        assertTrue(file786.mkdir())
        val marker786 = File(file786, "keep786").also { it.writeText("keep786") }
        assertFalse("variant786 directory is not saved", DeviceVariantChoice(file786).write("alpha", "left"))
        assertEquals("keep786", marker786.readText())
        assertTrue(marker786.delete())
        assertTrue(file786.delete())
        assertTrue(DeviceVariantChoice(file786).write("alpha", "left"))
        assertEquals("left", DeviceVariantChoice(file786).read("alpha"))
    }

    @Test fun rejectedFinalReplacementIsNotAcknowledged() {
        val file786 = File(root786, "commit.json")
        assertTrue(DeviceVariantChoice(file786).write("alpha", "left"))
        val original786 = file786.readBytes()
        val retained786 = File(root786, "prior786.json")
        val armed786 = AtomicBoolean(true)
        val guarded786 = object : File(file786.path) {
            override fun isDirectory(): Boolean {
                val pending786 = File(path + ".new")
                if (pending786.isFile && armed786.compareAndSet(true, false)) {
                    val encoded786 = org.json.JSONObject(pending786.readText())
                    check(encoded786.getString("beta") == "right")
                    check(File(path).renameTo(retained786))
                    check(File(path).mkdir())
                    File(path, "keep786").writeText("keep786")
                }
                return super.isDirectory()
            }
        }
        val saved786 = DeviceVariantChoice(guarded786).write("beta", "right")
        assertFalse("fixture786 reached final replacement", armed786.get())
        assertArrayEquals(original786, retained786.readBytes())
        assertEquals("keep786", File(file786, "keep786").readText())
        assertFalse("variant786 uncommitted replacement is not saved", saved786)
    }

    private class ParentVisit786(path786: String, private val visit786: () -> Unit) : File(path786) {
        override fun getParentFile(): File? { visit786(); return super.getParentFile() }
    }

    @Test fun overlappingStoreInstancesPreserveBothProfiles() {
        val file786 = File(root786, "overlap.json")
        assertTrue(DeviceVariantChoice(file786).write("alpha", "old-alpha"))
        val paused786 = CountDownLatch(1)
        val release786 = CountDownLatch(1)
        val secondRead786 = CountDownLatch(1)
        val firstVisit786 = AtomicBoolean()
        val failure786 = AtomicReference<Throwable?>()
        val firstFile786 = ParentVisit786(file786.path) {
            if (firstVisit786.compareAndSet(false, true)) {
                paused786.countDown()
                check(release786.await(10, TimeUnit.SECONDS))
            }
        }
        val secondFile786 = ParentVisit786(file786.path) { secondRead786.countDown() }
        val first786 = Thread({
            try { check(DeviceVariantChoice(firstFile786).write("beta", "new-beta")) }
            catch (error786: Throwable) { failure786.compareAndSet(null, error786) }
        }, "variant786-first")
        val second786 = Thread({
            try { check(DeviceVariantChoice(secondFile786).write("alpha", "new-alpha")) }
            catch (error786: Throwable) { failure786.compareAndSet(null, error786) }
        }, "variant786-second")
        first786.start()
        try {
            assertTrue(paused786.await(5, TimeUnit.SECONDS))
            second786.start()
            val deadline786 = android.os.SystemClock.elapsedRealtime() + 5_000
            while (secondRead786.count != 0L && !(second786.state == Thread.State.BLOCKED &&
                    second786.stackTrace.firstOrNull()?.className == DeviceVariantChoice::class.java.name)) {
                check(android.os.SystemClock.elapsedRealtime() < deadline786) { "variant786 second writer not observed" }
                Thread.sleep(5)
            }
            if (secondRead786.count == 0L) {
                second786.join(5_000)
                assertFalse("second writer completed before releasing the stale read", second786.isAlive)
            }
        } finally {
            release786.countDown()
            first786.join(5_000)
            if (second786.state != Thread.State.NEW) second786.join(5_000)
        }
        assertFalse(first786.isAlive)
        assertFalse(second786.isAlive)
        failure786.get()?.let { throw it }
        assertEquals("variant786 concurrent unrelated choice must survive", "new-alpha", DeviceVariantChoice(file786).read("alpha"))
        assertEquals("new-beta", DeviceVariantChoice(file786).read("beta"))
    }
}
