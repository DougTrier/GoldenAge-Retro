/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * IMPLEMENTATION-BASELINE-557, IMP-04.01: test-owned packages written by the JDK's own zip writer. T61 (INV-61): a
 * driver package is native code with provenance, so a wrong hash, a wrong ABI, a traversal or a bomb is refused.
 */
class DriverPackageInspectorTest {
    private class Bytes(var data: ByteArray) : PackageBytes {
        override val size: Long get() = data.size.toLong()
        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return -1
            val count = minOf(length.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), into, offset, count)
            return count
        }
    }

    private val meta = """{"schemaVersion":1,"name":"Fixture driver","description":"Test-owned.","author":"Fixture",""" +
        """"packageVersion":"1","vendor":"Mesa","driverVersion":"Vulkan 1.3","minApi":28,"libraryName":"vulkan.fixture.so"}"""

    /** A 4 KiB ELF64 little-endian shared object for [machine], with one program header and three section headers. */
    private fun elf(machine: Int = 183, elfClass: Int = 2, size: Int = 4096): ByteArray {
        val b = ByteArray(size) { (it * 31).toByte() }
        fun put(at: Int, value: Long, width: Int) { for (i in 0 until width) b[at + i] = (value ushr (8 * i)).toByte() }
        b[0] = 0x7f; b[1] = 'E'.code.toByte(); b[2] = 'L'.code.toByte(); b[3] = 'F'.code.toByte()
        b[4] = elfClass.toByte(); b[5] = 1; b[6] = 1
        put(16, 3, 2); put(18, machine.toLong(), 2); put(20, 1, 4); put(24, 0, 8); put(32, 64, 8)
        put(40, (size - 3 * 64).toLong(), 8); put(48, 0, 4); put(52, 64, 2); put(54, 56, 2); put(56, 1, 2)
        put(58, 64, 2); put(60, 3, 2); put(62, 2, 2)
        return b
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, data) -> zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry() } }
    }.toByteArray()

    private fun inspect(bytes: ByteArray) = DriverPackageInspector.inspect(Bytes(bytes))
    private fun refusal(bytes: ByteArray) = (inspect(bytes) as? PackageInspection.Refused)?.reason

    @Test fun aWellFormedPackageIsValidAndItsMetadataIsSelfDeclared() {
        val bytes = zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf())
        val valid = inspect(bytes) as PackageInspection.Valid
        assertEquals("Fixture driver", valid.declared.name)
        assertEquals("vulkan.fixture.so", valid.declared.libraryName)
        assertEquals(28, valid.declared.minApi)
        assertEquals(listOf("vulkan.fixture.so"), valid.libraries)
        val pkg = DriverPackages.inspect(Bytes(bytes), PackageSource.PickedFile("fixture.zip"), 1L)
        assertEquals(MetadataTrust.SelfDeclared, pkg.trust)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, pkg.sha256)
    }

    @Test fun zipSlipAndDeviceNamesAreRefused() {
        for (name in listOf("../evil.so", "/abs.so", "a/../../b.so", "a\\b.so", "C:/x.so", "NUL.txt", "com1", "a//b", "trail.")) {
            assertEquals(name, DriverPackageRefusal.UnsafeEntryName,
                refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf(), name to ByteArray(1))))
        }
    }

    @Test fun duplicatesByCaseAreRefused() {
        assertEquals(DriverPackageRefusal.DuplicateEntry,
            refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf(), "Vulkan.Fixture.so" to elf())))
    }

    @Test fun aZipBombByRatioIsRefusedBeforeInflating() {
        assertEquals(DriverPackageRefusal.EntryTooLarge,
            refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf(), "pad.bin" to ByteArray(4 * 1024 * 1024))))
    }

    @Test fun wrongArchitectureAndTruncatedLibrariesAreRefused() {
        assertEquals(DriverPackageRefusal.NotArm64Elf, refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf(machine = 40))))
        assertEquals(DriverPackageRefusal.NotArm64Elf, refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf(elfClass = 1))))
        assertEquals(DriverPackageRefusal.ElfTruncated, refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf().copyOf(40))))
        assertEquals(DriverPackageRefusal.ElfTruncated, refusal(zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf().copyOf(1024))))
    }

    @Test fun metadataIsReadStrictly() {
        val lib = "vulkan.fixture.so" to elf()
        assertEquals(DriverPackageRefusal.NoMetadata, refusal(zip(lib)))
        assertEquals(DriverPackageRefusal.MetadataUnreadable, refusal(zip("meta.json" to "{".toByteArray(), lib)))
        assertEquals(DriverPackageRefusal.UnsupportedSchema,
            refusal(zip("meta.json" to meta.replace("\"schemaVersion\":1", "\"schemaVersion\":2").toByteArray(), lib)))
        assertEquals(DriverPackageRefusal.UnknownField, refusal(zip("meta.json" to meta.replace("}", ",\"extra\":1}").toByteArray(), lib)))
        assertEquals(DriverPackageRefusal.BadField, refusal(zip("meta.json" to meta.replace("vulkan.fixture.so", "../x.so").toByteArray(), lib)))
        assertEquals(DriverPackageRefusal.LibraryMissing,
            refusal(zip("meta.json" to meta.replace("vulkan.fixture.so", "other.so").toByteArray(), lib)))
    }

    @Test fun corruptionHiddenDataAndNonZipAreRefused() {
        val good = zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf())
        assertEquals(DriverPackageRefusal.NotZip, refusal(ByteArray(100)))
        assertEquals(DriverPackageRefusal.HiddenData, refusal(good + ByteArray(10)))
        assertEquals(DriverPackageRefusal.HiddenData, refusal(ByteArray(10) + good))
        val flipped = good.copyOf().also { it[60] = (it[60] + 1).toByte() }
        assertTrue(refusal(flipped) in setOf(DriverPackageRefusal.CorruptEntry, DriverPackageRefusal.MalformedDirectory))
    }

    @Test fun aFileChangedBetweenReadsHasNoIdentity() {
        val good = zip("meta.json" to meta.toByteArray(), "vulkan.fixture.so" to elf())
        val bytes = Bytes(good)
        var reads = 0
        val changing = object : PackageBytes {
            override val size get() = bytes.size
            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                if (++reads == 3) bytes.data = good.copyOf().also { it[it.size - 1] = 1 }
                return bytes.read(position, into, offset, length)
            }
        }
        val pkg = DriverPackages.inspect(changing, PackageSource.PickedFile(null), 1L)
        assertNull(pkg.sha256)
        assertEquals(PackageInspection.Refused(DriverPackageRefusal.ChangedWhileRead), pkg.inspection)
    }
}
