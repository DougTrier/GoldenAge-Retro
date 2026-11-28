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
import android.os.Process
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** New draft boundary only; no UI owner, saved exception or ordinary app data writes. */
@RunWith(AndroidJUnit4::class)
class IconIntentStorage1001Test {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private val component = "com.goldenage.fixture1001/Fixture1001"
    private val other = "com.goldenage.fixture1001/Other1001"
    private val canary = byteArrayOf(1, 0, 0, 1)
    private val operation = UUID.fromString("10010000-0000-4000-8000-000000000001")
    private val draft get() = IconIntent1001(component, operation, IconIntentCodec1001.basis(emptySet()), true)
    private val files get() = IconIntentFiles1001(root, component)

    @Before fun ownFiles1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        root = File(context.cacheDir, "icon-storage1001-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwnedFiles1001()
        File(root, "canary").writeBytes(canary)
        File(root, "icon-pack-own").writeText(other)
    }

    @After fun retireFiles1001() {
        if (::root.isInitialized) {
            assertOwnedFiles1001()
            assertArrayEquals(canary, File(root, "canary").readBytes())
            assertEquals(other, File(root, "icon-pack-own").readText())
            check(root.deleteRecursively())
        }
    }

    @Test fun canonicalCodecRejectsWrongIdentityAndNoncanonicalRecords1001() {
        val bytes = IconIntentCodec1001.encode(component, draft)
        assertEquals(draft, IconIntentCodec1001.decode(component, bytes))
        assertNull(IconIntentCodec1001.decode(component, IconIntentCodec1001.encode(component, null)))
        assertThrows(IOException::class.java) { IconIntentCodec1001.decode(other, bytes) }
        val text = String(bytes, Charsets.UTF_8)
        for (bad in listOf(text.replaceFirst("1\n", "2\n"), "$text\n", text.replace("\n1", "\n2"),
                text.replace(operation.toString(), "1-1-1-1-1"), "1\n$component\n-\n-\n1")) {
            assertThrows(IOException::class.java) { IconIntentCodec1001.decode(component, bad.toByteArray()) }
        }
        assertThrows(IOException::class.java) { IconIntentCodec1001.decode(component, byteArrayOf(-61, 40)) }
        assertThrows(IOException::class.java) { IconIntentCodec1001.decode(component, ByteArray(1025)) }
        assertThrows(IOException::class.java) { IconIntentCodec1001.name("../../foreign") }
        for (invalid1001 in listOf("pkg/.Relative", "pkg/Bad\u0000Name", "pkg/Bad\nName", "pkg/\uD800")) {
            assertThrows(IOException::class.java) { IconIntentCodec1001.name(invalid1001) }
        }
        assertTrue(files.name.matches(Regex("icon-choice-[0-9a-f]{64}\\.pending")))
        platformIdentity1001()
    }

    private fun platformIdentity1001() {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val target1001 = ComponentName(testContext.packageName, "com.goldenageretro.launcher.appearance.Émulator1001")
        val installed1001 = context.packageManager.getActivityInfo(target1001, 0)
        assertEquals(target1001.className, installed1001.name)
        assertEquals("android.app.Activity", installed1001.targetActivity)
        val key1001 = target1001.flattenToString()
        val record1001 = draft.copy(component = key1001)
        val encoded1001 = IconIntentCodec1001.encode(key1001, record1001)
        assertEquals(record1001, IconIntentCodec1001.decode(key1001, encoded1001))
        val large1001 = ComponentName(testContext.packageName, "A".repeat(IconIntentCodec1001.MAX_BYTES))
            .flattenToString()
        assertThrows(IOException::class.java) {
            IconIntentCodec1001.encode(large1001, draft.copy(component = large1001))
        }
    }

    @Test fun freshFileOwnerRecoversDraftWithoutApplyingAndRetiresByTombstone1001() {
        assertNull(files.read())
        assertTrue(files.write(draft))
        val saved = File(root, "icon-pack-own").readBytes()
        val record = File(root, files.name).readBytes()
        assertEquals(draft, IconIntentFiles1001(root, component).read())
        assertArrayEquals(record, File(root, files.name).readBytes())
        assertArrayEquals(saved, File(root, "icon-pack-own").readBytes())
        assertTrue(files.write(null))
        assertNull(IconIntentFiles1001(root, component).read())
        assertArrayEquals(IconIntentCodec1001.encode(component, null), File(root, files.name).readBytes())
    }

    @Test fun pendingNewOnlyCannotAcknowledgePublishedDraft1001() {
        val name1001 = files.name
        val base1001 = File(root, name1001)
        val pending1001 = File(root, name1001 + ".new")
        val moved1001 = AtomicBoolean(false)
        // The root path is requested for directory sync after AtomicFile finishes.
        // Move only this new draft entry before acknowledgment; all preserved data stays in the owned root.
        val interrupted1001 = object : File(root.path) {
            override fun getPath(): String {
                if (base1001.isFile && moved1001.compareAndSet(false, true)) {
                    Files.move(base1001.toPath(), pending1001.toPath())
                }
                return super.getPath()
            }
        }
        val accepted1001 = IconIntentFiles1001(interrupted1001, component).write(draft)
        assertTrue("Canonical publication interruption must actually occur", moved1001.get())
        assertFalse("An inspection-only pending file cannot acknowledge publication", accepted1001)
        assertFalse(base1001.exists())
        assertArrayEquals(IconIntentCodec1001.encode(component, draft), pending1001.readBytes())
        assertEquals(draft, files.read())
    }

    @Test fun backupAndPendingNewInspectionPreservesEveryOriginalByte1001() {
        val previous = draft.copy(own = false)
        val originals = mapOf("" to IconIntentCodec1001.encode(component, draft),
            ".bak" to IconIntentCodec1001.encode(component, previous), ".new" to byteArrayOf(3, 2, 1))
        for ((suffix, bytes) in originals) File(root, files.name + suffix).writeBytes(bytes)
        assertEquals(previous, files.read())
        for ((suffix, bytes) in originals) assertArrayEquals(bytes, File(root, files.name + suffix).readBytes())
        check(File(root, files.name).delete()); check(File(root, files.name + ".bak").delete())
        File(root, files.name + ".new").writeBytes(originals.getValue(""))
        assertEquals(draft, files.read())
        assertFalse(File(root, files.name).exists())
    }

    @Test fun corruptOversizeAndLinkedEntriesRefuseWritesAndPreserveTheirTargets1001() {
        val entry = File(root, files.name)
        for (bytes in listOf(byteArrayOf(-61, 40), ByteArray(1025) { 65 })) {
            entry.writeBytes(bytes)
            assertThrows(IOException::class.java) { files.read() }
            assertFalse(files.write(draft))
            assertArrayEquals(bytes, entry.readBytes())
        }
        check(entry.delete())
        val target = File(root, "target1001").apply { writeBytes(canary) }
        Os.symlink(target.path, entry.path)
        assertThrows(IOException::class.java) { files.read() }
        assertFalse(files.write(draft))
        assertArrayEquals(canary, target.readBytes())
        check(entry.delete())
        check(entry.mkdir())
        File(entry, "retained1001").writeBytes(canary)
        assertFalse(files.write(draft))
        assertArrayEquals(canary, File(entry, "retained1001").readBytes())
    }

    @Test fun interruptedPreservationResumesWithoutReplacingAnyOriginal1001() {
        val originals = mapOf("" to byteArrayOf(4, 1), ".bak" to byteArrayOf(4, 2), ".new" to byteArrayOf(4, 3))
        for ((suffix, bytes) in originals) File(root, files.name + suffix).writeBytes(bytes)
        val marker = File(root, files.name + ".recovery").apply { check(mkdir()) }
        Files.move(File(root, files.name).toPath(), File(marker, files.name).toPath())
        assertThrows(IOException::class.java) { files.read() }
        assertTrue(files.preserve())
        val archived = checkNotNull(root.listFiles()).single { it.name.startsWith(files.name + ".preserved-") }
        for ((suffix, bytes) in originals) assertArrayEquals(bytes, File(archived, files.name + suffix).readBytes())
        assertFalse(marker.exists())
        assertNull(files.read())
        assertTrue(files.write(draft))
    }

    @Test fun conflictingPreservationKeepsBothEntriesAndBlocksReads1001() {
        val source = File(root, files.name).apply { writeBytes(byteArrayOf(1, 2)) }
        val marker = File(root, files.name + ".recovery").apply { check(mkdir()) }
        val retained = File(marker, files.name).apply { writeBytes(byteArrayOf(3, 4)) }
        assertFalse(files.preserve())
        assertArrayEquals(byteArrayOf(1, 2), source.readBytes())
        assertArrayEquals(byteArrayOf(3, 4), retained.readBytes())
        assertThrows(IOException::class.java) { files.read() }
        assertFalse(files.write(draft))
    }

    private fun assertOwnedFiles1001() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }
}
