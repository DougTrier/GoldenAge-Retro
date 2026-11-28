/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.pm.ProviderInfo
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.CorePresence
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.RetroArchCoreContract
import com.goldenageretro.launcher.launch.RetroArchCoreContract.Located
import com.goldenageretro.launcher.launch.RetroArchCoreContract.Row
import com.goldenageretro.launcher.launch.RetroArchCoreInventory
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException

/**
 * A RetroArch core counts as present only from a complete, granted, bounded read of its actual bytes (baseline 280,
 * INV-13/14/377). The contract decisions are tested directly; the device test checks what this device really shows.
 * Byte inputs below are constructed parser inputs; none is presented as an installed core.
 */
@RunWith(AndroidJUnit4::class)
class RetroArchCoreInventoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val pkg = "com.retroarch.aarch64"
    private val home = "/data/user/10/$pkg"
    private val cores = "$home/cores"
    private val coreId = "$cores/pcsx_rearmed_libretro_android.so"
    /** An authority value passed to the pure checks; the inventory itself uses the provider's registered authority. */
    private val authority = "$pkg.documents"
    private val arm64 = RetroArchCoreContract.elfTarget(pkg)!!
    private val noCancel: () -> Unit = {}

    private fun treeOf(documentId: String, on: String = authority) =
        DocumentsContract.buildTreeDocumentUri(on, documentId)

    /** An ELF header of the given class/machine/type, then [body] bytes. */
    private fun elf(elfClass: Int = 2, machine: Int = 183, type: Int = 3, body: Int = 4096): ByteArray {
        val bytes = ByteArray(64 + body) { (it * 31).toByte() }
        byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), elfClass.toByte(), 1, 1).copyInto(bytes)
        bytes[16] = type.toByte(); bytes[17] = 0
        bytes[18] = (machine and 0xff).toByte(); bytes[19] = (machine shr 8).toByte()
        return bytes
    }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    @Test fun anUnregisteredPackageCannotQualifyEvenWithTheExpectedProviderShape() {
        val unsupportedPackage = "com.retroarch"
        val provider = ProviderInfo().apply {
            packageName = unsupportedPackage; name = RetroArchCoreContract.PROVIDER_CLASS
            authority = "$unsupportedPackage.documents"
            enabled = true; exported = true; grantUriPermissions = true
            readPermission = Manifest.permission.MANAGE_DOCUMENTS
        }
        assertNull(RetroArchCoreContract.elfTarget(unsupportedPackage))
        assertNull(RetroArchCoreContract.providerAuthority(provider, unsupportedPackage))
    }

    @Test fun onlyThatPackagesPermissionControlledProviderIsAccepted() {
        fun provider() = ProviderInfo().apply {
            packageName = pkg; name = RetroArchCoreContract.PROVIDER_CLASS; authority = this@RetroArchCoreInventoryTest.authority
            enabled = true; exported = true; grantUriPermissions = true; readPermission = Manifest.permission.MANAGE_DOCUMENTS
        }
        assertEquals(authority, RetroArchCoreContract.providerAuthority(provider(), pkg))
        listOf(
            provider().apply { packageName = "com.example.lookalike" } to "another package",
            provider().apply { name = "com.example.OtherProvider" } to "another class",
            provider().apply { enabled = false } to "disabled",
            provider().apply { exported = false } to "not exported",
            provider().apply { grantUriPermissions = false } to "cannot grant",
            provider().apply { readPermission = null } to "not permission controlled",
            provider().apply { authority = "$pkg.other" } to "another authority",
            provider().apply { authority = "$authority;another" } to "several authorities",
            provider().apply { authority = null } to "no authority",
        ).forEach { (info, why) -> assertNull(why, RetroArchCoreContract.providerAuthority(info, pkg)) }
        assertNull("the ra32 package is not this provider", RetroArchCoreContract.providerAuthority(provider(), "com.retroarch.ra32"))
    }

    @Test fun theCoreDocumentIsTheCurrentUsersCoresDirectoryAndRegisteredName() {
        assertEquals(coreId, RetroArchCoreContract.coreDocumentId(home, pkg, "pcsx_rearmed"))
        assertEquals("/data/user/0/$pkg/cores/stella2014_libretro_android.so",
            RetroArchCoreContract.coreDocumentId("/data/user/0/$pkg", pkg, "stella2014"))
        listOf("/data/user/10/com.retroarch.ra32", "/data/user/10/$pkg/", "data/user/10/$pkg", "/data/user/10/../0/$pkg",
            "/storage/emulated/0/$pkg").forEach {
            assertNull(it, RetroArchCoreContract.coreDocumentId(it, pkg, "pcsx_rearmed"))
        }
    }

    /** A grant counts only when it is a tree rooted exactly at the package home or its cores directory. */
    @Test fun onlyAGrantContainingTheCoresDirectoryCounts() {
        assertTrue(RetroArchCoreContract.coversCores(treeOf(home), authority, home, cores))
        assertTrue(RetroArchCoreContract.coversCores(treeOf(cores), authority, home, cores))
        listOf(
            treeOf("$cores/sub") to "below the cores directory",
            treeOf("${cores}2") to "a prefix-alike sibling",
            treeOf("/data/user/10") to "above the package home",
            treeOf("/data/user/10/com.retroarch.ra32/cores") to "another package",
            treeOf("/data/user/0/$pkg/cores") to "another user's home",
            treeOf(cores, on = "com.example.provider") to "another provider",
            DocumentsContract.buildDocumentUri(authority, coreId) to "a single-document grant, not a tree",
            "${treeOf(cores)}?x=1".toUri() to "a query",
            DocumentsContract.buildDocumentUriUsingTree(treeOf(cores), coreId) to "a document within a tree",
        ).forEach { (uri, why) -> assertFalse(why, RetroArchCoreContract.coversCores(uri, authority, home, cores)) }
    }

    @Test fun aCompleteListingFindsOrMissesTheCore() {
        val others = listOf(Row("$cores/snes9x_libretro_android.so", "application/octet-stream", 10),
            Row("$cores/swanstation_libretro_android.so", "application/octet-stream", 20))
        assertEquals(Located.Found(4160), RetroArchCoreContract.locate(cores, coreId,
            others + Row(coreId, "application/octet-stream", 4160)))
        assertEquals(Located.Absent, RetroArchCoreContract.locate(cores, coreId, others))
        assertEquals(Located.Absent, RetroArchCoreContract.locate(cores, coreId, emptyList()))
    }

    /** Anything that is not a clean listing of the cores directory is neither presence nor absence. */
    @Test fun anInconsistentOrUnboundedListingIsNotEvidence() {
        val core = Row(coreId, "application/octet-stream", 1)
        listOf(
            listOf(Row("/data/user/10/$pkg/files/x.so", null, 1)) to "a row outside the directory",
            listOf(Row("$cores/sub/pcsx_rearmed_libretro_android.so", null, 1)) to "a nested row",
            listOf(Row("${cores}2/pcsx_rearmed_libretro_android.so", null, 1)) to "a prefix-alike directory",
            listOf(Row("$cores/..", null, 1)) to "a climbing row",
            listOf(core, core) to "a repeated row",
            listOf(core.copy(mimeType = DocumentsContract.Document.MIME_TYPE_DIR)) to "the core is a directory",
            List(RetroArchCoreContract.MAX_ROWS + 1) { Row("$cores/c$it.so", null, 1) } to "over the row bound",
        ).forEach { (rows, why) -> assertEquals(why, Located.Inconsistent, RetroArchCoreContract.locate(cores, coreId, rows)) }
    }

    @Test fun theDigestCoversEveryByteOfARealSharedElf() {
        val bytes = elf()
        assertEquals(sha(bytes), RetroArchCoreContract.digest(ByteArrayInputStream(bytes), bytes.size.toLong(), arm64,
            RetroArchCoreContract.MAX_CORE_BYTES, noCancel))
        assertEquals("no declared size is still a full read", sha(bytes), RetroArchCoreContract.digest(
            ByteArrayInputStream(bytes), null, arm64, RetroArchCoreContract.MAX_CORE_BYTES, noCancel))
        val trickle = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 3))
        }
        assertEquals("a header split across reads", sha(bytes), RetroArchCoreContract.digest(trickle, bytes.size.toLong(),
            arm64, RetroArchCoreContract.MAX_CORE_BYTES, noCancel))
        val changed = bytes.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertNotEquals("changed bytes are a different identity", sha(bytes), RetroArchCoreContract.digest(
            ByteArrayInputStream(changed), changed.size.toLong(), arm64, RetroArchCoreContract.MAX_CORE_BYTES, noCancel))
    }

    @Test fun bytesThatAreNotThisPackagesWholeCoreAreRefused() {
        fun digest(bytes: ByteArray, declared: Long? = bytes.size.toLong(), max: Long = RetroArchCoreContract.MAX_CORE_BYTES) =
            RetroArchCoreContract.digest(ByteArrayInputStream(bytes), declared, arm64, max, noCancel)
        assertNull("empty", digest(ByteArray(0)))
        assertNull("shorter than a header", digest(elf(body = 0).copyOf(12)))
        assertNull("not ELF", digest(elf().also { it[1] = 'X'.code.toByte() }))
        assertNull("32-bit ARM in the 64-bit package", digest(elf(elfClass = 1, machine = 40)))
        assertNull("another machine", digest(elf(machine = 62)))
        assertNull("an executable, not a shared object", digest(elf(type = 2)))
        assertNull("big-endian", digest(elf().also { it[5] = 2 }))
        assertNull("changed length while read", digest(elf(), declared = 10))
        val bytes = elf()
        assertNull("over the byte bound", digest(bytes, max = bytes.size - 1L))
        val ra32 = RetroArchCoreContract.elfTarget("com.retroarch.ra32")!!
        val arm32 = elf(elfClass = 1, machine = 40)
        assertEquals(sha(arm32), RetroArchCoreContract.digest(ByteArrayInputStream(arm32), arm32.size.toLong(), ra32,
            RetroArchCoreContract.MAX_CORE_BYTES, noCancel))
    }

    /** A cancelled read stops and propagates; it never becomes a result (verified, missing or unknown). */
    @Test fun cancellingTheReadPropagates() {
        var checks = 0
        val stopAfterFirst: () -> Unit = { if (++checks > 1) throw CancellationException("cancelled") }
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill(0, off, off + len); return len }
        }
        val thrown = runCatching {
            RetroArchCoreContract.digest(endless, null, arm64, RetroArchCoreContract.MAX_CORE_BYTES, stopAfterFirst)
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertEquals(2, checks)
    }

    @Test fun aCancelledCallerGetsNoPresenceResult() {
        val route = EmulatorRoutes.ALL.single { it.id == "retroarch.aarch64.playstation.pcsx_rearmed" }
        val thrown = runCatching {
            runBlocking {
                coroutineContext.job.cancel()
                RetroArchCoreInventory(context).inspect(route)
            }
        }.exceptionOrNull()
        assertTrue("got $thrown", thrown is CancellationException)
    }

    @Test fun aRouteWithoutACoreHasNoCorePresence() = runBlocking {
        assertEquals(CorePresence.Unknown,
            RetroArchCoreInventory(context).inspect(EmulatorRoutes.ALL.single { it.id == "duckstation.boot" }))
    }

    /**
     * On this device: without a persisted Goldenage read grant on a package's own provider, none of its cores is
     * verified or reported missing; a verified core always names its actual current-user path and a full SHA-256.
     */
    @Suppress("DEPRECATION")
    @Test fun thisDeviceReportsOnlyWhatItsGrantsProve() = runBlocking {
        val inventory = RetroArchCoreInventory(context)
        val grantedPackages = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }
            .mapNotNull { grant -> grant.uri.authority?.let { context.packageManager.resolveContentProvider(it, 0)?.packageName } }
            .toSet()
        EmulatorRoutes.ALL.filter { it.handoff is Handoff.RetroArchCore }.forEach { route ->
            when (val presence = inventory.inspect(route)) {
                is CorePresence.Verified -> {
                    assertTrue(route.id, route.packageName in grantedPackages)
                    assertTrue(presence.path, EmulatorRoutes.isRetroArchCorePath(presence.path, route.packageName,
                        (route.handoff as Handoff.RetroArchCore).core))
                    assertTrue(presence.sha256, Regex("[0-9a-f]{64}").matches(presence.sha256))
                }
                CorePresence.Missing -> assertTrue(route.id, route.packageName in grantedPackages)
                CorePresence.Unknown -> Unit
            }
        }
    }
}
