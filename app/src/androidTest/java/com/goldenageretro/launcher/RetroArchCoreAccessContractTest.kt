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
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract.Admission
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract.Directory
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RetroArchCoreAccessResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The decisions behind an explicit RetroArch cores-directory grant (baseline 281, INV-01/14/48/118/375/377). Every input
 * here is a constructed observation; none is presented as a real grant, installation or core.
 */
@RunWith(AndroidJUnit4::class)
class RetroArchCoreAccessContractTest {
    private val pkg = "com.retroarch.aarch64"
    private val home = "/data/user/10/$pkg"
    private val cores = "$home/cores"
    private val authority = "$pkg.contract-test"
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val persistable = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    private val returned = read or persistable

    private fun treeOf(documentId: String, on: String = authority) = DocumentsContract.buildTreeDocumentUri(on, documentId)

    @Test fun theUserOfAUidIsItsPerUserRange() {
        assertEquals(0, RetroArchCoreAccessContract.userOf(10_123))
        assertEquals(10, RetroArchCoreAccessContract.userOf(1_010_123))
        assertEquals(150, RetroArchCoreAccessContract.userOf(15_000_000))
    }

    @Test fun theCoresDirectoryIsOnlyTheCurrentUsersOwnPackageHome() {
        assertEquals(cores, RetroArchCoreAccessContract.coresDirectory(home, pkg, 10))
        assertEquals("/data/data/$pkg/cores", RetroArchCoreAccessContract.coresDirectory("/data/data/$pkg", pkg, 0))
        assertEquals("/data/user/0/$pkg/cores", RetroArchCoreAccessContract.coresDirectory("/data/user/0/$pkg", pkg, 0))
        assertEquals("/mnt/expand/abc-1/user/10/$pkg/cores",
            RetroArchCoreAccessContract.coresDirectory("/mnt/expand/abc-1/user/10/$pkg", pkg, 10))
        listOf(
            Triple(home, pkg, 0) to "another user's home",
            Triple("/data/data/$pkg", pkg, 10) to "the user-0 legacy home for another user",
            Triple("/data/user/10/com.retroarch.ra32", pkg, 10) to "another package's home",
            Triple("$home/", pkg, 10) to "a trailing slash",
            Triple("data/user/10/$pkg", pkg, 10) to "a relative path",
            Triple("/data/user/10/../0/$pkg", pkg, 10) to "a climbing path",
            Triple("/storage/emulated/10/$pkg", pkg, 10) to "shared storage",
            Triple("/mnt/expand/abc-1/user/0/$pkg", pkg, 10) to "another user's adopted home",
            Triple(home, pkg, -1) to "no user",
        ).forEach { (input, why) ->
            assertNull(why, RetroArchCoreAccessContract.coresDirectory(input.first, input.second, input.third))
        }
    }

    @Test fun theInitialUriIsTheCoresDocumentAndNotATree() {
        val initial = RetroArchCoreAccessContract.initialUri(authority, cores)
        assertEquals(DocumentsContract.buildDocumentUri(authority, cores), initial)
        assertFalse("a location hint is never an accepted selection",
            RetroArchCoreAccessContract.isSelectedCoresTree(initial, authority, cores))
    }

    /** Only the canonical tree of exactly the cores directory on the prepared authority is a selection. */
    @Test fun onlyTheExactCoresTreeIsASelection() {
        assertTrue(RetroArchCoreAccessContract.isSelectedCoresTree(treeOf(cores), authority, cores))
        val lowerEncoded = "content://$authority/tree/${cores.replace("/", "%2f")}".toUri()
        listOf(
            null to "no result",
            treeOf(home) to "the parent package home",
            treeOf("/data/user/10") to "above the package home",
            treeOf("${cores}2") to "a prefix-alike sibling",
            treeOf("$home/files") to "a sibling tree",
            treeOf("$cores/sub") to "a child tree",
            treeOf("/data/user/10/com.retroarch.ra32/cores") to "another package",
            treeOf("/data/user/0/$pkg/cores") to "another user's cores",
            treeOf(cores, on = "com.example.provider") to "another provider",
            "content://10@$authority/tree/${Uri.encode(cores)}".toUri() to "a cross-user authority form",
            DocumentsContract.buildDocumentUri(authority, cores) to "a single document, not a tree",
            DocumentsContract.buildDocumentUriUsingTree(treeOf(cores), "$cores/x_libretro_android.so") to "a document in a tree",
            "${treeOf(cores)}?x=1".toUri() to "a query",
            "${treeOf(cores)}#x".toUri() to "a fragment",
            lowerEncoded to "a non-canonical encoding",
            "file://$cores".toUri() to "a direct file path",
            cores.toUri() to "a bare path",
        ).forEach { (uri, why) -> assertFalse(why, RetroArchCoreAccessContract.isSelectedCoresTree(uri, authority, cores)) }
    }

    /** Write is never required; read without persistability, or persistability without read, is not a persistable grant. */
    @Test fun onlyAReturnedPersistableReadQualifies() {
        assertTrue(RetroArchCoreAccessContract.persistableRead(returned))
        assertTrue(RetroArchCoreAccessContract.persistableRead(returned or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION))
        listOf(0 to "no flags", read to "read only", persistable to "persistable only",
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or persistable to "write without read").forEach { (flags, why) ->
            assertFalse(why, RetroArchCoreAccessContract.persistableRead(flags))
        }
    }

    @Test fun theLabelIsBoundedAndNeverBlank() {
        assertEquals("RetroArch", RetroArchCoreAccessContract.label("  RetroArch\n", pkg))
        assertEquals(pkg, RetroArchCoreAccessContract.label(null, pkg))
        assertEquals(pkg, RetroArchCoreAccessContract.label(" \t ", pkg))
        assertEquals(64, RetroArchCoreAccessContract.label("x".repeat(500), pkg).length)
    }

    private fun fingerprint(packageName: String = pkg, uid: Int = 1_010_123, versionName: String? = "1.22.2",
        versionCode: Long = 1, firstInstall: Long = 100, lastUpdate: Long = 200, dataDir: String = home,
        on: String = authority, signers: List<String> = listOf("aa", "bb")) =
        RetroArchCoreAccessContract.installationFingerprint(packageName, uid, versionName, versionCode, firstInstall,
            lastUpdate, dataDir, on, signers)

    /** Any identity change between preparation and retention changes the fingerprint; no signer means no identity. */
    @Test fun everyIdentityFactChangesTheFingerprint() {
        val base = fingerprint()!!
        assertTrue(Regex("[0-9a-f]{64}").matches(base))
        assertEquals("deterministic", base, fingerprint())
        listOf(
            fingerprint(packageName = "com.retroarch.ra32") to "package",
            fingerprint(uid = 10_123) to "uid and user",
            fingerprint(versionName = "1.22.2_GIT") to "version name",
            fingerprint(versionName = null) to "missing version name",
            fingerprint(versionCode = 2) to "version code",
            fingerprint(firstInstall = 101) to "reinstall",
            fingerprint(lastUpdate = 201) to "update",
            fingerprint(dataDir = "/data/user/11/$pkg") to "data directory",
            fingerprint(on = "$pkg.other") to "provider authority",
            fingerprint(signers = listOf("aa", "cc")) to "signing certificate",
            fingerprint(signers = listOf("aa")) to "signer count",
            fingerprint(signers = listOf("a", "abb")) to "field boundaries",
        ).forEach { (other, why) -> assertNotEquals(why, base, other) }
        assertNull("unsigned", fingerprint(signers = emptyList()))
        assertNull("an unreadable signer", fingerprint(signers = listOf("aa", "")))
    }

    @Test fun theSameInstallationIgnoresOnlyThePresentationLabel() {
        val prepared = RetroArchCoreAccessRequest(pkg, "RetroArch", authority, home, "f".repeat(64),
            RetroArchCoreAccessContract.initialUri(authority, cores))
        assertTrue(RetroArchCoreAccessContract.sameInstallation(prepared, prepared.copy(label = "RetroArch (64)")))
        listOf(
            prepared.copy(packageName = "com.retroarch.ra32") to "package",
            prepared.copy(authority = "$pkg.other") to "authority",
            prepared.copy(dataDir = "/data/user/11/$pkg") to "data directory",
            prepared.copy(installationFingerprint = "e".repeat(64)) to "installation",
            prepared.copy(initialUri = treeOf(cores)) to "location",
        ).forEach { (current, why) -> assertFalse(why, RetroArchCoreAccessContract.sameInstallation(prepared, current)) }
    }

    private fun admission(selected: Boolean = true, unchanged: Boolean? = true, persisted: Boolean = false,
        access: Boolean = true, flags: Int = returned, directory: Directory? = Directory.Directory) =
        RetroArchCoreAccessContract.admission(selected, unchanged, persisted, access, flags, directory)

    private fun done(result: RetroArchCoreAccessResult) = Admission.Done(result)

    @Test fun aGenuineNewReadGrantIsTakenAndAGenuineExistingOneIsKept() {
        assertEquals(Admission.Take, admission())
        assertEquals("an existing persisted grant needs no returned flags", Admission.Keep,
            admission(persisted = true, flags = 0))
        assertEquals(Admission.Keep, admission(persisted = true))
        assertNull(RetroArchCoreAccessContract.beforeQuery(true, true, false, true, returned))
    }

    /** Forced red: synthetic flags, missing flags, wrong trees and changed installations never reach a grant. */
    @Test fun noObservationShortOfAGenuineGrantIsAccepted() {
        assertEquals("flags without actual access", done(RetroArchCoreAccessResult.Rejected), admission(access = false))
        assertEquals("access without returned flags", done(RetroArchCoreAccessResult.Rejected), admission(flags = read))
        assertEquals("no flags and no grant", done(RetroArchCoreAccessResult.Rejected), admission(flags = 0))
        assertEquals("a listed grant that no longer reads", done(RetroArchCoreAccessResult.Unknown),
            admission(persisted = true, access = false))
        assertEquals("not the cores tree, even with everything else", done(RetroArchCoreAccessResult.Rejected),
            admission(selected = false, persisted = true))
        assertEquals("changed installation", done(RetroArchCoreAccessResult.Changed), admission(unchanged = false))
        assertEquals("changed installation with a kept grant", done(RetroArchCoreAccessResult.Changed),
            admission(unchanged = false, persisted = true))
        assertEquals("unreadable installation", done(RetroArchCoreAccessResult.Unknown), admission(unchanged = null))
        assertEquals("not a directory", done(RetroArchCoreAccessResult.Rejected), admission(directory = Directory.NotDirectory))
        assertEquals("query denied", done(RetroArchCoreAccessResult.Rejected), admission(directory = Directory.Denied))
        assertEquals("query failed", done(RetroArchCoreAccessResult.Unknown), admission(directory = Directory.Failed))
        assertEquals("no query result", done(RetroArchCoreAccessResult.Unknown), admission(directory = null))
        assertEquals("a refused selection is refused before any query", RetroArchCoreAccessResult.Rejected,
            RetroArchCoreAccessContract.beforeQuery(false, true, true, true, returned))
    }

    /**
     * Forced red: observations that admitted the query cannot authorize the write. When the fresh post-query facts show
     * a changed, unreadable or revoked installation/grant, nothing is taken even though the pre-query facts passed.
     */
    @Test fun onlyFreshPostQueryObservationsAuthorizeTheWrite() {
        assertNull("the pre-query facts admit the query", RetroArchCoreAccessContract.beforeQuery(true, true, false, true, returned))
        assertEquals("updated while the query ran", done(RetroArchCoreAccessResult.Changed), admission(unchanged = false))
        assertEquals("unreadable after the query", done(RetroArchCoreAccessResult.Unknown), admission(unchanged = null))
        assertEquals("access revoked while the query ran", done(RetroArchCoreAccessResult.Rejected), admission(access = false))
        assertNull("an existing grant admits the query", RetroArchCoreAccessContract.beforeQuery(true, true, true, true, 0))
        assertEquals("an existing grant released while the query ran is not kept or taken without returned flags",
            done(RetroArchCoreAccessResult.Rejected), admission(persisted = false, flags = 0))
        assertEquals("an existing grant that stopped reading while the query ran", done(RetroArchCoreAccessResult.Unknown),
            admission(persisted = true, access = false, flags = 0))
    }

    /**
     * Granted only on an exact persisted READ readback that Android's permission check also currently allows, for an
     * unchanged installation; uncertainty is never success.
     */
    @Test fun onlyAnExactReadbackOfTheUnchangedInstallationIsGranted() {
        assertEquals(RetroArchCoreAccessResult.Granted, RetroArchCoreAccessContract.readback(true, true, true))
        assertEquals("not persisted", RetroArchCoreAccessResult.Unknown, RetroArchCoreAccessContract.readback(false, true, true))
        assertEquals("persisted but not currently readable", RetroArchCoreAccessResult.Unknown,
            RetroArchCoreAccessContract.readback(true, false, true))
        assertEquals("neither persisted nor readable", RetroArchCoreAccessResult.Unknown,
            RetroArchCoreAccessContract.readback(false, false, true))
        assertEquals("changed while retained", RetroArchCoreAccessResult.Changed,
            RetroArchCoreAccessContract.readback(true, true, false))
        assertEquals("unreadable while retained", RetroArchCoreAccessResult.Unknown,
            RetroArchCoreAccessContract.readback(true, true, null))
        assertEquals(RetroArchCoreAccessResult.Unknown, RetroArchCoreAccessContract.readback(false, true, false))
        assertEquals(RetroArchCoreAccessResult.Unknown, RetroArchCoreAccessContract.readback(true, false, false))
    }
}
