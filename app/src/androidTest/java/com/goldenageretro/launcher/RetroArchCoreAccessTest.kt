/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.Handoff
import com.goldenageretro.launcher.launch.RetroArchCoreAccess
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RetroArchCoreAccessResult
import com.goldenageretro.launcher.launch.RetroArchCoreInventory
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.coroutines.cancellation.CancellationException

/**
 * Preparing and retaining a RetroArch cores-directory grant on this device (baseline 281, INV-01/14/48/118/375/377).
 * Requests built here are constructed inputs that must be refused; none is presented as a real installation, and no
 * test asks the system for a grant. Every case checks that Android's persisted grants are left exactly as found.
 */
@RunWith(AndroidJUnit4::class)
class RetroArchCoreAccessTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val access = RetroArchCoreAccess(context)
    private val pkg = "com.retroarch.aarch64"
    private val me = RetroArchCoreAccessContract.userOf(Process.myUid())
    private val home = "/data/user/$me/$pkg"
    private val cores = "$home/cores"
    private val authority = "$pkg.access-test"
    private val returned = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

    /** A constructed request for the current user's RetroArch home whose installation fingerprint matches nothing. */
    private val constructed = RetroArchCoreAccessRequest(pkg, "RetroArch", authority, home, "0".repeat(64),
        RetroArchCoreAccessContract.initialUri(authority, cores))

    private fun grants() = context.contentResolver.persistedUriPermissions
        .map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet()

    private fun selection(uri: android.net.Uri?, flags: Int = returned) = Intent().apply {
        data = uri
        addFlags(flags)
    }

    private fun treeOf(documentId: String, on: String = authority) = DocumentsContract.buildTreeDocumentUri(on, documentId)

    @Test fun onlyASupportedRetroArchPackageCanBePrepared() = runBlocking {
        val before = grants()
        listOf(context.packageName, "com.retroarch", "com.example.absent", "", "com.retroarch.aarch64.extra").forEach {
            assertNull(it, access.prepare(it))
        }
        assertEquals("preparing persists nothing", before, grants())
    }

    @Test fun aCancelledPreparationGetsNoRequest() {
        val thrown = runCatching {
            runBlocking {
                coroutineContext.job.cancel()
                access.prepare(pkg)
            }
        }.exceptionOrNull()
        assertTrue("got $thrown", thrown is CancellationException)
    }

    /** Forced red: a cancelled retention must persist nothing and report no result, even for a well-formed selection. */
    @Test fun aRetentionCancelledBeforeItRunsPersistsNothing() {
        val before = grants()
        val thrown = runCatching {
            runBlocking {
                coroutineContext.job.cancel()
                access.retain(constructed, selection(treeOf(cores)))
            }
        }.exceptionOrNull()
        assertTrue("got $thrown", thrown is CancellationException)
        assertEquals(before, grants())
    }

    /** Anything other than the exact cores tree is refused before the installation, permissions or provider are read. */
    @Test fun aSelectionOtherThanTheExactCoresTreeIsRejected() = runBlocking {
        val before = grants()
        listOf(
            null to "no selection",
            treeOf(home) to "the parent package home",
            treeOf("${cores}2") to "a prefix-alike sibling",
            treeOf("$home/files") to "a sibling tree",
            treeOf("$cores/sub") to "a child tree",
            treeOf("/data/user/$me/com.retroarch.ra32/cores") to "another package",
            treeOf(cores, on = "com.example.provider") to "another provider",
            constructed.initialUri to "the location hint, a single document",
            DocumentsContract.buildDocumentUriUsingTree(treeOf(cores), "$cores/x_libretro_android.so") to "a document",
            android.net.Uri.parse("file://$cores") to "a direct file path",
        ).forEach { (uri, why) ->
            assertEquals(why, RetroArchCoreAccessResult.Rejected, access.retain(constructed, selection(uri)))
        }
        assertEquals(before, grants())
    }

    /**
     * Forced red: synthetic returned flags on the exact tree of a request whose installation is not the current one never
     * become a grant, whether or not RetroArch is installed here.
     */
    @Test fun syntheticFlagsForAStaleInstallationAreNeverAGrant() = runBlocking {
        val before = grants()
        assertEquals(RetroArchCoreAccessResult.Changed, access.retain(constructed, selection(treeOf(cores))))
        assertEquals(RetroArchCoreAccessResult.Changed, access.retain(constructed, selection(treeOf(cores), flags = 0)))
        assertEquals(before, grants())
    }

    @Test fun aRequestForAnotherUsersHomeIsStale() = runBlocking {
        val before = grants()
        val other = "/data/user/${me + 1}/$pkg"
        val request = constructed.copy(dataDir = other, initialUri = RetroArchCoreAccessContract.initialUri(authority, "$other/cores"))
        assertEquals(RetroArchCoreAccessResult.Changed, access.retain(request, selection(treeOf("$other/cores"))))
        assertEquals(before, grants())
    }

    /**
     * On this device: a prepared request names exactly the current user's cores document and changes no grant; refused
     * selections leave every core's presence exactly as the inventory found it; an existing genuine grant on exactly the
     * cores directory is retained without being taken again, and Granted is reported only while Android's permission
     * check currently allows reading it. Nothing is asserted for a package that is not installed.
     */
    @Test fun thisDevicePreparesOnlyItsActualInstallations() = runBlocking {
        val inventory = RetroArchCoreInventory(context)
        listOf("com.retroarch.aarch64", "com.retroarch.ra32").forEach { name ->
            val before = grants()
            val request = access.prepare(name) ?: return@forEach
            assertEquals(before, grants())
            val coresDir = RetroArchCoreAccessContract.coresDirectory(request.dataDir, name, me)
                ?: throw AssertionError("not the current user's home: ${request.dataDir}")
            assertEquals(DocumentsContract.buildDocumentUri(request.authority, coresDir), request.initialUri)
            assertTrue(Regex("[0-9a-f]{64}").matches(request.installationFingerprint))
            assertTrue(request.label.isNotBlank())
            assertEquals("the same installation prepares the same request", request.copy(label = ""),
                access.prepare(name)?.copy(label = ""))

            val routes = EmulatorRoutes.ALL.filter { it.packageName == name && it.handoff is Handoff.RetroArchCore }
            val presence = routes.associate { it.id to inventory.inspect(it) }
            assertEquals(RetroArchCoreAccessResult.Rejected, access.retain(request, selection(null)))
            assertEquals(RetroArchCoreAccessResult.Rejected, access.retain(request, selection(request.initialUri)))
            assertEquals(RetroArchCoreAccessResult.Rejected,
                access.retain(request, selection(treeOf(request.dataDir, on = request.authority))))
            assertEquals(RetroArchCoreAccessResult.Changed,
                access.retain(request.copy(installationFingerprint = "0".repeat(64)),
                    selection(treeOf(coresDir, on = request.authority))))
            assertEquals(before, grants())
            assertEquals("Unknown/Missing/Verified presence is unchanged", presence,
                routes.associate { it.id to inventory.inspect(it) })

            val tree = treeOf(coresDir, on = request.authority)
            if (before.any { it.first == tree && it.second }) {
                val kept = access.retain(request, selection(tree, flags = 0))
                assertTrue("got $kept", kept == RetroArchCoreAccessResult.Granted || kept == RetroArchCoreAccessResult.Unknown)
                if (kept == RetroArchCoreAccessResult.Granted) {
                    assertEquals("Granted only while Android currently allows reading", PackageManager.PERMISSION_GRANTED,
                        context.checkUriPermission(tree, Process.myPid(), Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
                assertEquals("a kept grant is not taken again or widened", before, grants())
            } else if (before.none { it.first.authority == request.authority }) {
                // Only with no grant at all on this provider, so the case can never persist a real one.
                assertEquals("no genuine grant, synthetic flags", RetroArchCoreAccessResult.Rejected,
                    access.retain(request, selection(tree)))
                assertEquals(before, grants())
            }
        }
    }
}
