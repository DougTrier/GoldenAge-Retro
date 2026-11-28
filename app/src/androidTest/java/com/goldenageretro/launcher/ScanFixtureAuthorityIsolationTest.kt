/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** INV-569; both suffix pairs on an owned disposable AVD only. No picker, personal tree or grant persistence. */
@RunWith(AndroidJUnit4::class)
class ScanFixtureAuthorityIsolationTest {
    @Test fun bothInstalledFixtureProvidersResolveAndServeTheirOwnGeneratedCartridge() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertTrue("owned disposable AVD only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals("true", InstrumentationRegistry.getArguments().getString("goldenageProviderIsolation690"))
        val ownTestPackage = instrumentation.context.packageName
        assertTrue(ownTestPackage in setOf("com.goldenageretro.launcher.debug.test", "com.goldenageretro.launcher.proof.test"))
        assertEquals(ownTestPackage + ".scan-fixture", ScanFixtureProvider.AUTHORITY)
        val packages = listOf("com.goldenageretro.launcher.debug.test", "com.goldenageretro.launcher.proof.test")
        val pm = instrumentation.targetContext.packageManager
        val resolver = instrumentation.targetContext.contentResolver
        val uids = mutableSetOf<Int>()
        val hashes = mutableSetOf<String>()
        // Temporary caller identity on this owned AVD, not a permission grant or persisted SAF grant.
        instrumentation.uiAutomation.adoptShellPermissionIdentity(
            "android.permission.MANAGE_DOCUMENTS", "android.permission.QUERY_ALL_PACKAGES")
        try {
            for (testPackage in packages) {
                val authority = "$testPackage.scan-fixture"
                // The int-flags form still works on every version the app supports, and a test needs no version branch.
                @Suppress("DEPRECATION")
                val provider = pm.resolveContentProvider(authority, 0)
                assertNotNull("actual installed provider $authority", provider)
                val found = checkNotNull(provider)
                assertEquals(testPackage, found.packageName)
                assertEquals(ScanFixtureProvider::class.java.name, found.name)
                assertEquals(authority, found.authority)
                // The int-flags form still works on every version the app supports, and a test needs no version branch.
                @Suppress("DEPRECATION")
                val owner = pm.getApplicationInfo(testPackage, 0)
                assertEquals(owner.uid, found.applicationInfo.uid)
                assertTrue("different fixture APKs have distinct owners", uids.add(owner.uid))
                resolver.query(DocumentsContract.buildRootsUri(authority),
                    arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID), null, null, null).use { roots ->
                    assertNotNull(roots)
                    val rows = checkNotNull(roots)
                    assertTrue("provider process actually answered", rows.moveToFirst())
                    assertEquals(ScanFixtureProvider.ROOT, rows.getString(0))
                    assertFalse("one generated root", rows.moveToNext())
                }
                resolver.query(DocumentsContract.buildChildDocumentsUri(authority, ScanFixtureProvider.ROOT),
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null).use { children ->
                    assertEquals(ScanFixtureProvider.FOLDERS, checkNotNull(children).count)
                }
                val game = DocumentsContract.buildDocumentUri(authority, ScanFixtureProvider.ROOT + "/System 1/Game 0.gbc")
                val bytes = checkNotNull(resolver.openInputStream(game)).use { stream ->
                    // Bound the read even if a broken provider serves an endless stream.
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (output.size() <= 32 * 1024) {
                        val got = stream.read(buffer, 0, minOf(buffer.size, 32 * 1024 + 1 - output.size()))
                        if (got < 0) break
                        check(got > 0) { "generated fixture read made no progress" }
                        output.write(buffer, 0, got)
                    }
                    output.toByteArray()
                }
                assertEquals("actual generated cartridge size", 32 * 1024, bytes.size)
                assertEquals("TEST", bytes.copyOfRange(0x134, 0x138).toString(Charsets.US_ASCII))
                assertEquals(0xC0, bytes[0x143].toInt() and 0xFF)
                var checksum = 0
                for (index in 0x134..0x14C) checksum = checksum - (bytes[index].toInt() and 0xFF) - 1
                assertEquals(checksum and 0xFF, bytes[0x14D].toInt() and 0xFF)
                hashes += MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            }
            assertEquals(2, uids.size)
            assertEquals("same generated fixture content served by each distinct owner", 1, hashes.size)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    /** Cross-API coexistence identity only; actual content access is a separate proof. */
    @Test fun bothInstalledProvidersHaveTheirOwnPackageAndDistinctUid() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        requirePortableInvocation()
        val own = instrumentation.context.packageName
        assertTrue(own in setOf("com.goldenageretro.launcher.debug.test", "com.goldenageretro.launcher.proof.test"))
        assertEquals(own + ".scan-fixture", ScanFixtureProvider.AUTHORITY)
        val pm = instrumentation.targetContext.packageManager
        val uids = mutableSetOf<Int>()
        instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.QUERY_ALL_PACKAGES")
        try {
            for (testPackage in listOf("com.goldenageretro.launcher.debug.test", "com.goldenageretro.launcher.proof.test")) {
                val authority = "$testPackage.scan-fixture"
                // The int-flags form still works on every version the app supports, and a test needs no version branch.
                @Suppress("DEPRECATION")
                val provider = checkNotNull(pm.resolveContentProvider(authority, 0))
                // The int-flags form still works on every version the app supports, and a test needs no version branch.
                @Suppress("DEPRECATION")
                val owner = pm.getApplicationInfo(testPackage, 0)
                assertEquals(testPackage, provider.packageName)
                assertEquals(ScanFixtureProvider::class.java.name, provider.name)
                assertEquals(authority, provider.authority)
                assertEquals(owner.uid, provider.applicationInfo.uid)
                assertTrue("separate installed provider owners", uids.add(owner.uid))
            }
            assertEquals(2, uids.size)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    /** API30's unprivileged caller must not enumerate either protected root without consent. */
    @Test fun api30RejectsUnconsentedRootEnumeration() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        requirePortableInvocation()
        assertEquals("select this explicit security case only on API30", 30, Build.VERSION.SDK_INT)
        val resolver = instrumentation.targetContext.contentResolver
        // Make both installed providers visible without adopting any content-access permission.
        instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.QUERY_ALL_PACKAGES")
        try {
            for (testPackage in listOf("com.goldenageretro.launcher.debug.test", "com.goldenageretro.launcher.proof.test")) {
                val authority = "$testPackage.scan-fixture"
                assertTrue("fresh coexistence phase has no fixture consent", resolver.persistedUriPermissions.none {
                    it.uri.authority == authority
                })
                org.junit.Assert.assertThrows(SecurityException::class.java) {
                    resolver.query(DocumentsContract.buildRootsUri(authority),
                        arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID), null, null, null).use {
                        throw AssertionError("protected roots enumeration unexpectedly returned")
                    }
                }
            }
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }

    /** After the unchanged seed100 method: actual app access uses its persisted SAF grant, without shell identity. */
    @Test fun aRealPersistedFixtureGrantServesTheExpectedGeneratedCartridge() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        requirePortableInvocation()
        val context = instrumentation.targetContext
        val own = instrumentation.context.packageName
        assertEquals(context.packageName + ".test", own)
        assertEquals(own + ".scan-fixture", ScanFixtureProvider.AUTHORITY)
        val population = OwnedPopulation(context, InstrumentationRegistry.getArguments())
        population.requireOwnedClone()
        assertTrue("existing seed100 owns the standard journal", population.journal.exists())
        val plan = population.journal.read()
        val rootsBefore = StoreRootIdentity.roots(context)
        val root = checkNotNull(rootsBefore[checkNotNull(plan.folderId)])
        assertEquals(ScanFixtureProvider.AUTHORITY, root.providerAuthority)
        assertEquals(ScanFixtureProvider.ROOT + "/" + OwnedPopulation.CHILD, root.treeDocumentId)
        assertEquals(plan.grant, root.grantUri)
        val tree = android.net.Uri.parse(checkNotNull(root.grantUri))
        assertEquals(ScanFixtureProvider.AUTHORITY, tree.authority)
        assertEquals(root.treeDocumentId, DocumentsContract.getTreeDocumentId(tree))
        val grantsBefore = context.contentResolver.persistedUriPermissions.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet()
        assertTrue("app holds the actual user-selected read grant", grantsBefore.any { it.first == tree && it.second })
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, checkNotNull(root.treeDocumentId))
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null).use {
            assertEquals("the granted System0 child has exactly the generated games", ScanFixtureProvider.GAMES, checkNotNull(it).count)
        }
        val game = DocumentsContract.buildDocumentUriUsingTree(tree, root.treeDocumentId + "/Game 0.gbc")
        val bytes = checkNotNull(resolver.openInputStream(game)).use { stream ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (output.size() <= 32 * 1024) {
                val got = stream.read(buffer, 0, minOf(buffer.size, 32 * 1024 + 1 - output.size()))
                if (got < 0) break
                check(got > 0) { "generated fixture read made no progress" }
                output.write(buffer, 0, got)
            }
            output.toByteArray()
        }
        assertEquals(32 * 1024, bytes.size)
        assertEquals("TEST", bytes.copyOfRange(0x134, 0x138).toString(Charsets.US_ASCII))
        assertEquals(0xC0, bytes[0x143].toInt() and 0xFF)
        var checksum = 0
        for (index in 0x134..0x14C) checksum = checksum - (bytes[index].toInt() and 0xFF) - 1
        assertEquals(checksum and 0xFF, bytes[0x14D].toInt() and 0xFF)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        assertEquals("exact original generated fixture bytes", "05e8af9c4c17627707cf24cdfac5dff66420505831464cdf284ca574460ea9a1", hash)
        assertEquals("the content probe never changes stored roots", rootsBefore, StoreRootIdentity.roots(context))
        assertEquals("the content probe never adds/releases grants", grantsBefore,
            resolver.persistedUriPermissions.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }.toSet())
    }

    private fun requirePortableInvocation() {
        assertTrue("owned disposable AVD only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals("true", InstrumentationRegistry.getArguments().getString("goldenageProviderIsolation690"))
    }
}
