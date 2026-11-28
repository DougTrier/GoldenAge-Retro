/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.hardware.GpuObservation
import com.goldenageretro.hardware.GpuView
import com.goldenageretro.hardware.Observed
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Native descriptor/provider evidence only; generated inert ELF headers are never loaded or installed. */
@RunWith(AndroidJUnit4::class)
class GraphicsReaders772Test {
    private val real772 = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun admit772BeforeFixture() {
        assertEquals("com.goldenageretro.launcher.proof", real772.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("graphics772-mode"))
    }

    private class Fixture772(real772: Context, bytes772: ByteArray, private val behavior772: String = "file") {
        val root772 = File(real772.filesDir, "graphics-readers-proof772-" + UUID.randomUUID()).apply { check(mkdir()) }
        val file772 = File(root772, "package.zip").apply { writeBytes(bytes772) }
        private val neighbor772 = File(root772, "neighbor.txt").apply { writeText("retained772") }
        val uri772 = Uri.parse("content://" + real772.packageName + ".graphics772/package")
        val modes772 = mutableListOf<String>()
        val descriptors772 = mutableListOf<ParcelFileDescriptor>()
        private val provider772 = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/zip"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                assertEquals(uri772, uri)
                return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("owned772.zip")) }
            }
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                assertEquals(uri772, uri); modes772.add(mode); assertEquals("r", mode)
                if (behavior772 == "absent") throw FileNotFoundException("owned absent772")
                if (behavior772 == "denied") throw SecurityException("owned denied772")
                val descriptor772 = if (behavior772 == "pipe") {
                    val pipe772 = ParcelFileDescriptor.createPipe(); pipe772[1].close(); pipe772[0]
                } else ParcelFileDescriptor.open(file772, ParcelFileDescriptor.MODE_READ_ONLY)
                descriptors772.add(descriptor772)
                return descriptor772
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri? = throw AssertionError("provider write772")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
                throw AssertionError("provider write772")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
                throw AssertionError("provider write772")
        }.apply { attachInfo(real772, ProviderInfo().apply { authority = real772.packageName + ".graphics772"; exported = false }) }
        val context772 = object : ContextWrapper(real772) {
            override fun getContentResolver(): ContentResolver = ContentResolver.wrap(provider772)
        }
        fun opened772(): PickedPackageBytes = checkNotNull(PickedPackageBytes.open(context772, uri772))
        fun inspect772(): DriverPackage = opened772().use { reader772 ->
            DriverPackages.inspect(reader772, PackageSource.PickedFile(PickedPackageBytes.displayName(context772, uri772)), 772L)
        }
        fun retained772(expected772: ByteArray) {
            assertArrayEquals(expected772, file772.readBytes())
            assertEquals("retained772", neighbor772.readText())
            assertEquals(setOf("package.zip", "neighbor.txt"), root772.list()!!.toSet())
            assertEquals(listOf("r"), modes772)
            assertTrue(descriptors772.all { !it.fileDescriptor.valid() })
        }
    }
    private fun metadata772(library772: String = "vulkan.synthetic772.so", schema772: Int = 1): ByteArray =
        JSONObject().put("schemaVersion", schema772).put("name", "Synthetic772").put("description", "Inert header772")
            .put("author", "Test772").put("packageVersion", "1").put("vendor", "Self stated772")
            .put("driverVersion", "Test772").put("minApi", 28).put("libraryName", library772).toString().toByteArray()
    private fun elf772(machine772: Int = 183): ByteArray {
        val bytes772 = ByteArray(4096)
        fun number772(at772: Int, value772: Long, width772: Int) {
            repeat(width772) { bytes772[at772 + it] = (value772 ushr (8 * it)).toByte() }
        }
        bytes772[0] = 0x7f; bytes772[1] = 69; bytes772[2] = 76; bytes772[3] = 70
        bytes772[4] = 2; bytes772[5] = 1; bytes772[6] = 1
        number772(16, 3, 2); number772(18, machine772.toLong(), 2); number772(20, 1, 4)
        number772(32, 64, 8); number772(40, 3904, 8); number772(52, 64, 2); number772(54, 56, 2)
        number772(56, 1, 2); number772(58, 64, 2); number772(60, 3, 2); number772(62, 2, 2)
        return bytes772
    }
    private fun zip772(vararg entries772: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { output772 ->
        ZipOutputStream(output772).use { zip772 -> entries772.forEach { (name772, bytes772) ->
            val entry772 = ZipEntry(name772).apply {
                method = ZipEntry.STORED; size = bytes772.size.toLong(); compressedSize = size
                crc = CRC32().apply { update(bytes772) }.value
            }
            zip772.putNextEntry(entry772); zip772.write(bytes772); zip772.closeEntry()
        } }
    }.toByteArray()
    private fun package772(meta772: ByteArray = metadata772(), lib772: ByteArray = elf772()) =
        zip772("meta.json" to meta772, "vulkan.synthetic772.so" to lib772)
    private fun refused772(bytes772: ByteArray, reason772: DriverPackageRefusal) {
        val fixture772 = Fixture772(real772, bytes772)
        val result772 = fixture772.inspect772().inspection
        check(result772 is PackageInspection.Refused)
        assertEquals("Android descriptor refuses exact native-code boundary772", reason772, result772.reason)
        fixture772.retained772(bytes772)
    }
    @Test fun validAndroidDescriptorKeepsSelfDeclaredIdentityWithoutExtracting() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772)
        val result772 = fixture772.inspect772(); val inspection772 = result772.inspection
        check(inspection772 is PackageInspection.Valid)
        assertEquals("Synthetic772", inspection772.declared.name)
        assertEquals(listOf("vulkan.synthetic772.so"), inspection772.libraries)
        assertEquals(MetadataTrust.SelfDeclared, result772.trust)
        assertEquals(PackageSource.PickedFile("owned772.zip"), result772.source)
        assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes772).joinToString("") { "%02x".format(it.toInt() and 255) }, result772.sha256)
        fixture772.retained772(bytes772)
    }
    @Test fun descriptorReadsAtPositionsWithoutMovingAnImplicitCursor() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772)
        fixture772.opened772().use { reader772 ->
            assertEquals(bytes772.size.toLong(), reader772.size)
            val into772 = ByteArray(15) { 91 }
            assertEquals(8, reader772.read(40, into772, 3, 8))
            assertArrayEquals(bytes772.copyOfRange(40, 48), into772.copyOfRange(3, 11))
            assertEquals(91.toByte(), into772[2]); assertEquals(91.toByte(), into772[11])
            assertEquals(4, reader772.read(0, into772, 0, 4))
            assertArrayEquals(bytes772.copyOfRange(0, 4), into772.copyOfRange(0, 4))
            assertEquals(-1, reader772.read(reader772.size, into772, 0, 1))
        }
        fixture772.retained772(bytes772)
    }
    @Test fun descriptorRejectsTraversalWithoutWritingOutsideItsRoot() = refused772(
        zip772("meta.json" to metadata772(), "vulkan.synthetic772.so" to elf772(), "../escape772.so" to byteArrayOf(1)), DriverPackageRefusal.UnsafeEntryName)
    @Test fun descriptorRejectsCaseCollidingNativeLibraries() = refused772(
        zip772("meta.json" to metadata772(), "vulkan.synthetic772.so" to elf772(), "VULKAN.synthetic772.SO" to elf772()), DriverPackageRefusal.DuplicateEntry)
    @Test fun descriptorRejectsWrongMachineEvenOnAnArmDevice() = refused772(package772(lib772 = elf772(40)), DriverPackageRefusal.NotArm64Elf)
    @Test fun descriptorRejectsTruncatedNativeHeaders() = refused772(package772(lib772 = elf772().copyOf(40)), DriverPackageRefusal.ElfTruncated)
    @Test fun descriptorRejectsMissingDeclaredLibrary() = refused772(package772(meta772 = metadata772("absent772.so")), DriverPackageRefusal.LibraryMissing)
    @Test fun descriptorRejectsUnsupportedMetadataSchema() = refused772(package772(meta772 = metadata772(schema772 = 2)), DriverPackageRefusal.UnsupportedSchema)
    @Test fun descriptorRejectsTrailingHiddenData() = refused772(package772() + byteArrayOf(7, 7, 2), DriverPackageRefusal.HiddenData)
    @Test fun descriptorVerifiesStoredContentCrc() {
        val bytes772 = package772()
        val prefix772 = 30 + "meta.json".toByteArray().size
        bytes772[prefix772 + 5] = (bytes772[prefix772 + 5].toInt() xor 1).toByte()
        refused772(bytes772, DriverPackageRefusal.CorruptEntry)
    }
    @Test fun unseekableProviderPipeIsRefusedAndClosed() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772, "pipe")
        assertNull(PickedPackageBytes.open(fixture772.context772, fixture772.uri772))
        assertEquals(1, fixture772.descriptors772.size); fixture772.retained772(bytes772)
    }
    @Test fun absentProviderDocumentDoesNotBecomeAnInventoryEntry() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772, "absent")
        assertNull(PickedPackageBytes.open(fixture772.context772, fixture772.uri772)); fixture772.retained772(bytes772)
    }
    @Test fun deniedProviderDocumentDoesNotBecomeAnInventoryEntry() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772, "denied")
        assertNull(PickedPackageBytes.open(fixture772.context772, fixture772.uri772)); fixture772.retained772(bytes772)
    }
    @Test fun cancellationPropagatesAndClosesTheRealDescriptor() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772)
        var caught772 = false
        try { fixture772.opened772().use { DriverPackages.inspect(it, PackageSource.PickedFile(null), 772L) {
            throw CancellationException("owned cancellation772")
        } } } catch (failure772: CancellationException) { assertEquals("owned cancellation772", failure772.message); caught772 = true }
        assertTrue(caught772); assertEquals(1, fixture772.descriptors772.size); fixture772.retained772(bytes772)
    }
    @Test fun changedSourceBytesLoseTheirHashIdentity() {
        val bytes772 = package772(); val fixture772 = Fixture772(real772, bytes772)
        val changed772 = bytes772.copyOf().also { it[it.lastIndex] = 1 }
        val result772 = fixture772.opened772().use { reader772 ->
            var reads772 = 0
            val changing772 = object : PackageBytes {
                override val size get() = reader772.size
                override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                    if (++reads772 == 3) RandomAccessFile(fixture772.file772, "rw").use { it.seek(changed772.lastIndex.toLong()); it.write(1) }
                    return reader772.read(position, into, offset, length)
                }
            }
            DriverPackages.inspect(changing772, PackageSource.PickedFile(null), 772L)
        }
        assertEquals(PackageInspection.Refused(DriverPackageRefusal.ChangedWhileRead), result772.inspection)
        assertNull(result772.sha256); fixture772.retained772(changed772)
    }
    @Test fun actualGpuReadingDescribesOnlyThisProcessAndLiveFeatureDeclarations() {
        val expected772 = InstrumentationRegistry.getArguments().getString("graphics772-family")
        require(expected772 in setOf("Mali", "Adreno", "Other"))
        val observed772 = AndroidGpuReader.read(real772)
        assertEquals(GpuView.LauncherProcess, observed772.view)
        val renderer772 = observed772.glRenderer; check(renderer772 is Observed.Known)
        val family772 = observed772.family; check(family772 is Observed.Known)
        assertEquals("independently planned physical GPU family772", expected772, family772.value.name)
        for (text772 in listOf(observed772.glVendor, observed772.glRenderer, observed772.glVersion, observed772.fingerprint)) {
            check(text772 is Observed.Known); assertTrue(text772.value.isNotBlank()); assertTrue(text772.value.length <= GpuObservation.MAX_TEXT)
        }
        val vulkan772 = observed772.vulkan; check(vulkan772 is Observed.Known)
        val declarations772 = real772.packageManager.systemAvailableFeatures.orEmpty().associate { it.name to it.version }
        assertEquals(declarations772[PackageManager.FEATURE_VULKAN_HARDWARE_VERSION], vulkan772.value.hardwareVersion)
        assertEquals(declarations772[PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL], vulkan772.value.hardwareLevel)
        assertEquals(declarations772[PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE], vulkan772.value.hardwareCompute)
        assertEquals(declarations772[PackageManager.FEATURE_VULKAN_DEQP_LEVEL], vulkan772.value.deqpLevel)
        File(real772.filesDir, "graphics772-observation.json").writeText(JSONObject().put("family", family772.value.name)
            .put("renderer", renderer772.value).put("view", observed772.view.name).put("vulkan", vulkan772.value.apiVersion).toString())
    }

    // 886: mutate owned JDK ZIP bytes only; no extraction, native loading or original fixture replay.
    private fun put886(bytes: ByteArray, at: Int, value: Long, width: Int = 4): ByteArray {
        repeat(width) { bytes[at + it] = (value ushr (8 * it)).toByte() }
        return bytes
    }

    private fun central886(bytes: ByteArray): List<Int> {
        var at = DriverPackageZip.u32(bytes, bytes.size - 6).toInt()
        return List(DriverPackageZip.u16(bytes, bytes.size - 12)) {
            val current = at
            assertEquals(0x02014b50L, DriverPackageZip.u32(bytes, at))
            at += 46 + DriverPackageZip.u16(bytes, at + 28) + DriverPackageZip.u16(bytes, at + 30) +
                DriverPackageZip.u16(bytes, at + 32)
            current
        }
    }

    /** Insert bytes in the local-data area and adjust only the resulting absolute offsets. */
    private fun insert886(bytes: ByteArray, at: Int, inserted: ByteArray): ByteArray {
        val directory = central886(bytes).first()
        check(at <= directory)
        val out = bytes.copyOfRange(0, at) + inserted + bytes.copyOfRange(at, bytes.size)
        put886(out, out.size - 6, (directory + inserted.size).toLong())
        for (old in central886(bytes)) {
            val offset = DriverPackageZip.u32(bytes, old + 42)
            put886(out, old + inserted.size + 42, offset + if (offset >= at) inserted.size else 0)
        }
        return out
    }

    private fun extra886(bytes: ByteArray, field: ByteArray, local: Boolean): ByteArray {
        val central = central886(bytes).first()
        if (local) {
            val at = 30 + DriverPackageZip.u16(bytes, 26)
            return put886(insert886(bytes, at, field), 28, field.size.toLong(), 2)
        }
        val at = central + 46 + DriverPackageZip.u16(bytes, central + 28)
        val out = bytes.copyOfRange(0, at) + field + bytes.copyOfRange(at, bytes.size)
        put886(out, central + 30, field.size.toLong(), 2)
        return put886(out, out.size - 10, DriverPackageZip.u32(bytes, bytes.size - 10) + field.size)
    }

    private fun descriptor886(signed: Boolean): ByteArray {
        val bytes = package772()
        val central = central886(bytes).first()
        val at = 30 + DriverPackageZip.u16(bytes, 26) + DriverPackageZip.u32(bytes, central + 20).toInt()
        val descriptor = ByteArray(if (signed) 16 else 12)
        if (signed) put886(descriptor, 0, 0x08074b50)
        bytes.copyInto(descriptor, if (signed) 4 else 0, central + 16, central + 28)
        val out = insert886(bytes, at, descriptor)
        put886(out, 6, (DriverPackageZip.u16(out, 6) or 8).toLong(), 2)
        val moved = central + descriptor.size
        put886(out, moved + 8, (DriverPackageZip.u16(out, moved + 8) or 8).toLong(), 2)
        repeat(3) { put886(out, 14 + 4 * it, 0) }
        return out
    }

    private fun valid886(bytes: ByteArray) {
        val fixture = Fixture772(real772, bytes)
        check(fixture.inspect772().inspection is PackageInspection.Valid)
        fixture.retained772(bytes)
    }

    private fun refused886(bytes: ByteArray, reason: DriverPackageRefusal) {
        val fixture = Fixture772(real772, bytes)
        val result = fixture.inspect772().inspection
        assertEquals("Exact archive boundary886", reason, (result as? PackageInspection.Refused)?.reason)
        fixture.retained772(bytes)
    }

    @Test fun localEncryptionFlagsMustAgreeWithDirectory886() {
        for (flag in listOf(0x40, 0x2000)) {
            val bytes = package772()
            put886(bytes, 6, (DriverPackageZip.u16(bytes, 6) or flag).toLong(), 2)
            refused886(bytes, DriverPackageRefusal.MalformedDirectory)
        }
    }

    @Test fun directoryEncryptionMethodsAndDiskVariantsAreRefused886() {
        for (flag in listOf(1, 0x40, 0x2000)) {
            val bytes = package772(); val at = central886(bytes).first()
            put886(bytes, at + 8, (DriverPackageZip.u16(bytes, at + 8) or flag).toLong(), 2)
            refused886(bytes, DriverPackageRefusal.UnsupportedZip)
        }
        val method = package772()
        put886(method, central886(method).first() + 10, 99, 2)
        refused886(method, DriverPackageRefusal.UnsupportedZip)
        val disk = package772()
        put886(disk, disk.size - 18, 1, 2)
        refused886(disk, DriverPackageRefusal.UnsupportedZip)
    }

    @Test fun zip64SentinelsAndAlternateSizeNameFieldsAreRefused886() {
        val count = package772()
        refused886(put886(count, count.size - 12, 0xffff, 2), DriverPackageRefusal.UnsupportedZip)
        val size = package772()
        refused886(put886(size, central886(size).first() + 20, 0xffffffffL), DriverPackageRefusal.UnsupportedZip)
        val locator = package772()
        val end = locator.size - 22
        val located = locator.copyOfRange(0, end) + put886(ByteArray(20), 0, 0x07064b50) +
            locator.copyOfRange(end, locator.size)
        refused886(located, DriverPackageRefusal.UnsupportedZip)
        for (local in listOf(false, true)) {
            for (id in listOf(1, 0x7075)) {
                val field = put886(ByteArray(4), 0, id.toLong(), 2)
                refused886(extra886(package772(), field, local), DriverPackageRefusal.UnsupportedZip)
            }
        }
    }

    @Test fun symbolicLinkAndDirectoryContentAreRefused886() {
        val link = package772(); val at = central886(link).first()
        put886(link, at + 4, (3L shl 8) or 20, 2)
        put886(link, at + 38, 0xa000L shl 16)
        refused886(link, DriverPackageRefusal.LinkEntry)
        refused886(zip772("meta.json" to metadata772(), "vulkan.synthetic772.so" to elf772(),
            "folder/" to byteArrayOf(1)), DriverPackageRefusal.MalformedDirectory)
    }

    @Test fun overlappingOrUnclaimedLocalRegionsAreRefused886() {
        val overlap = package772(); val second = central886(overlap)[1]
        put886(overlap, second + 42, DriverPackageZip.u32(overlap, second + 42) - 1)
        refused886(overlap, DriverPackageRefusal.HiddenData)
        val original = package772()
        val directory = central886(original).first()
        refused886(insert886(original, directory, byteArrayOf(0)), DriverPackageRefusal.HiddenData)
        refused886(insert886(original, directory, original.copyOfRange(0, 38)), DriverPackageRefusal.HiddenData)
    }

    @Test fun localNamesMethodsFlagsAndSizesMustMatchDirectory886() {
        for ((at, value, width) in listOf(Triple(30, 120L, 1), Triple(8, 8L, 2),
            Triple(6, 0L, 2), Triple(14, 1L, 4), Triple(18, 1L, 4), Triple(22, 1L, 4))) {
            refused886(put886(package772(), at, value, width), DriverPackageRefusal.MalformedDirectory)
        }
    }

    @Test fun archiveCommentsCannotContainHiddenZipRecords886() {
        for (signature in listOf(0x04034b50L, 0x02014b50L, 0x06054b50L, 0x08074b50L, 0x07064b50L, 0x06064b50L)) {
            val bytes = package772()
            put886(bytes, bytes.size - 2, 4, 2)
            refused886(bytes + put886(ByteArray(4), 0, signature), DriverPackageRefusal.MalformedDirectory)
        }
    }

    @Test fun signedUnsignedAndDeflatedDescriptorsStayUsableButCannotLie886() {
        valid886(descriptor886(true)); valid886(descriptor886(false))
        val deflated = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for ((name, data) in listOf("meta.json" to metadata772(), "vulkan.synthetic772.so" to elf772())) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
                }
            }
        }.toByteArray()
        valid886(deflated)
        for (signed in listOf(true, false)) {
            val bytes = descriptor886(signed); val at = central886(bytes).first()
            val descriptor = 30 + DriverPackageZip.u16(bytes, 26) + DriverPackageZip.u32(bytes, at + 20).toInt()
            put886(bytes, descriptor + if (signed) 4 else 0, 1)
            refused886(bytes, DriverPackageRefusal.MalformedDirectory)
        }
    }

    @Test fun malformedExtrasAndDirectoryRecordsAreRefused886() {
        for (local in listOf(true, false)) {
            refused886(extra886(package772(), byteArrayOf(2, 0, 9, 0), local), DriverPackageRefusal.MalformedDirectory)
        }
        val record = package772()
        refused886(put886(record, central886(record).first(), 0), DriverPackageRefusal.MalformedDirectory)
        val length = package772()
        refused886(put886(length, central886(length).first() + 28, 0xffff, 2), DriverPackageRefusal.MalformedDirectory)
    }

    @Test fun declaredEntryCountAndSizeBoundsRefuseBeforeLargeAllocation886() {
        val count = package772()
        refused886(put886(count, count.size - 12, 129, 2).also {
            put886(it, it.size - 14, 129, 2)
        }, DriverPackageRefusal.TooManyEntries)
        val entry = package772(); val at = central886(entry).first()
        put886(entry, at + 20, DriverPackageZip.MAX_ENTRY_BYTES + 1)
        put886(entry, at + 24, DriverPackageZip.MAX_ENTRY_BYTES + 1)
        refused886(entry, DriverPackageRefusal.EntryTooLarge)
        val directory = package772()
        refused886(put886(directory, directory.size - 10, 512L * 1024 + 1), DriverPackageRefusal.MalformedDirectory)
        val total = zip772("meta.json" to metadata772(), "vulkan.synthetic772.so" to elf772(),
            "third.bin" to byteArrayOf(0))
        for (central in central886(total)) {
            put886(total, central + 20, 190L * 1024 * 1024)
            put886(total, central + 24, 190L * 1024 * 1024)
        }
        refused886(total, DriverPackageRefusal.EntryTooLarge)
    }

    @Test fun fileUriCannotBypassPickedDocumentBoundary887() {
        val bytes = package772()
        val fixture = Fixture772(real772, bytes)
        val opened = PickedPackageBytes.open(real772, Uri.fromFile(fixture.file772))
        try {
            assertNull("Only picked content documents may open; private file URI is not one", opened)
        } finally { opened?.close() }
        assertArrayEquals(bytes, fixture.file772.readBytes())
        assertEquals("retained772", File(fixture.root772, "neighbor.txt").readText())
        assertEquals(emptyList<String>(), fixture.modes772)
    }

    @Test fun nonContentTypedRefusalPrecedesEveryResolverAccess887() {
        val forbidden = object : ContextWrapper(real772) {
            override fun getContentResolver(): ContentResolver = throw AssertionError("887 resolver must not run")
        }
        val uris = listOf(Uri.fromFile(File(real772.filesDir, "never-opened887")), Uri.parse("https://example.invalid"),
            Uri.parse("android.resource://owned887/raw/input"), Uri.parse("content:///missing-authority"))
        for (uri in uris) {
            assertEquals(PickedPackageBytes.Opening.Refused(DriverPackageRefusal.NotAPickedDocument),
                PickedPackageBytes.openChecked(forbidden, uri))
        }
    }

    @Test fun pipeKeepsTypedNonSeekableReasonAndActualPageMessage887() {
        val bytes = package772()
        val typed = Fixture772(real772, bytes, "pipe")
        assertEquals(PickedPackageBytes.Opening.Refused(DriverPackageRefusal.NotSeekable),
            PickedPackageBytes.openChecked(typed.context772, typed.uri772))
        typed.retained772(bytes)
        val page = Fixture772(real772, bytes, "pipe")
        assertEquals(listOf(real772.getString(R.string.graphics550_package_refused,
            real772.getString(R.string.graphics550_refused_zip))), inspectPicked(page.context772, page.uri772) {})
        page.retained772(bytes)
    }

    @Test fun missingDeniedKeepUnreadableReasonAndActualPageMessage887() {
        for (behavior in listOf("absent", "denied")) {
            val bytes = package772()
            val typed = Fixture772(real772, bytes, behavior)
            assertEquals(PickedPackageBytes.Opening.Refused(DriverPackageRefusal.Unreadable),
                PickedPackageBytes.openChecked(typed.context772, typed.uri772))
            typed.retained772(bytes)
            val page = Fixture772(real772, bytes, behavior)
            assertEquals(listOf(real772.getString(R.string.graphics550_package_refused,
                real772.getString(R.string.graphics550_refused_unreadable))),
                inspectPicked(page.context772, page.uri772) {})
            page.retained772(bytes)
        }
    }

    @Test fun publicReleaseIsReadOnlySelfDeclaredAndHasExactFingerprint887() {
        val source = File(real772.filesDir, "public-driver887.zip")
        assertEquals(1976403L, source.length())
        val bytes = source.readBytes()
        val expected = "e590986f2ee0a5c930d661d840462cd6d46320b4f46095b90c50e0ecbb6c2a10"
        fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals(expected, sha(bytes))
        val fixture = Fixture772(real772, bytes)
        val result = fixture.inspect772()
        val valid = result.inspection as PackageInspection.Valid
        assertEquals(expected, result.sha256)
        assertEquals(MetadataTrust.SelfDeclared, result.trust)
        assertEquals("Turnip driver v24.1.0 - test R18", valid.declared.name)
        assertEquals("KIMCHI", valid.declared.author)
        assertEquals("Mesa", valid.declared.vendor)
        assertEquals(27, valid.declared.minApi)
        assertEquals("vulkan.ad07XX.so", valid.declared.libraryName)
        assertEquals(listOf("vulkan.ad07XX.so"), valid.libraries)
        fixture.retained772(bytes)
        val page = Fixture772(real772, bytes)
        val lines = inspectPicked(page.context772, page.uri772) {}
        assertEquals(3, lines.size)
        assertTrue(lines.first().contains(valid.declared.name))
        assertTrue(lines.contains(real772.getString(R.string.graphics550_package_self_declared)))
        assertTrue(lines.contains(real772.getString(R.string.graphics550_package_hash, expected.take(16))))
        page.retained772(bytes)
        assertEquals(expected, sha(source.readBytes()))
    }

    @Test fun remainingMetadataAndNonZipReasonsReachRealDescriptor887() {
        refused886(ByteArray(100), DriverPackageRefusal.NotZip)
        refused886(zip772("vulkan.synthetic772.so" to elf772()), DriverPackageRefusal.NoMetadata)
        refused886(package772(meta772 = byteArrayOf(-1)), DriverPackageRefusal.MetadataUnreadable)
        val unknown = JSONObject(String(metadata772(), Charsets.UTF_8)).put("unknown887", true)
        refused886(package772(meta772 = unknown.toString().toByteArray()), DriverPackageRefusal.UnknownField)
        val unsafe = JSONObject(String(metadata772(), Charsets.UTF_8)).put("libraryName", "../outside887.so")
        refused886(package772(meta772 = unsafe.toString().toByteArray()), DriverPackageRefusal.BadField)
    }

    @Test fun actualOversizedSparseDescriptorRefusesWithoutContentRead887() {
        val bytes = package772()
        val fixture = Fixture772(real772, bytes)
        check(fixture.root772.usableSpace > 256L * 1024 * 1024)
        try {
            val length = DriverPackageInspector.MAX_ARCHIVE_BYTES + 1
            RandomAccessFile(fixture.file772, "rw").use { it.setLength(length) }
            val result = fixture.opened772().use { reader ->
                assertEquals(length, reader.size)
                val noRead = object : PackageBytes {
                    override val size = reader.size
                    override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int =
                        throw AssertionError("887 oversized input must refuse before any content read")
                }
                DriverPackages.inspect(noRead, PackageSource.PickedFile("oversized887.zip"), 887L)
            }
            assertEquals(PackageInspection.Refused(DriverPackageRefusal.TooLarge), result.inspection)
            assertNull(result.sha256)
        } finally { RandomAccessFile(fixture.file772, "rw").use { it.setLength(bytes.size.toLong()) } }
        fixture.retained772(bytes)
    }
}
