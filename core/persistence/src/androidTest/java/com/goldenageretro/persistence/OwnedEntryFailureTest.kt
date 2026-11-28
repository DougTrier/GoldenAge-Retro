/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.database.MatrixCursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Parcel
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-432: real owned-provider refusal names its blocked leaf without changing source or retained library. */
class OwnedEntryFailureTest {
    @Test fun blockedEntriesReachTheScanResultAndExplicitRepairClearsTheLabel() = runBlocking {
        withOwnedFolderScanFixture { f ->
            repeat(3) { f.cartridge("Games/Game $it.gbc", "GAME$it") }
            f.register()
            assertTrue(OwnedFolderScanFixture.claimsComplete(f.scan()))
            val ids = f.projectedGameIds()
            val outside = File(f.context.filesDir, "entry844-${UUID.randomUUID()}")
            assertTrue(outside.mkdir())
            val target = File(outside, "kept.gbc").apply { writeBytes(byteArrayOf(4, 8, 4, 4)) }
            try {
                for (name in listOf("back\\slash.gbc", "escape-file.gbc", "escape-folder")) {
                    if (name.startsWith("back")) f.cartridge("Games/$name", "BLOCKED")
                    else Os.symlink(
                        (if (name.endsWith(".gbc")) target else outside).path, f.file("Games/$name").path)
                    val before = f.snapshot()
                    val neighbor = OwnedFolderScanFixture.treeSnapshot(outside.toPath())
                    val status = f.scan()
                    assertFalse("refusal is never complete: $status", OwnedFolderScanFixture.claimsComplete(status))
                    assertEquals(ids, f.projectedGameIds())
                    assertTrue(f.countsAgree())
                    assertEquals(before, f.snapshot())
                    assertEquals(neighbor, OwnedFolderScanFixture.treeSnapshot(outside.toPath()))
                    assertTrue("no escaping entry opened", f.opened.keys.none { "escape" in it || "kept.gbc" in it })
                    // Observation only: the old production status has no getter and must fail this assertion.
                    val label = status.javaClass.methods.firstOrNull { it.name == "getEntryLabel" }?.invoke(status)
                    assertEquals("blocked entry must reach the user-facing status", name.replace("\\", "\\\\"), label)
                    assertEquals("status traces never include the entry label", "EntryUnavailable", status.toString())
                    assertTrue("only owned obstruction removed", f.file("Games/$name").delete())
                    Thread.sleep(2_500)
                    val recovered = f.scan()
                    assertTrue("explicit retry completes: $recovered", OwnedFolderScanFixture.claimsComplete(recovered))
                    assertEquals(ids, f.projectedGameIds())
                    assertFalse("no stale failure label",
                        recovered.javaClass.methods.any { it.name == "getEntryLabel" })
                }
            } finally { OwnedFolderScanFixture.deleteTree(outside.toPath()) }
        }
    }
    @Test fun ownedErrorMetadataSurvivesParcelAndKeepsNamesOutOfExceptionText() = runBlocking {
        val parcel = Parcel.obtain()
        val bundle = try {
            parcel.writeBundle(errorBundle("danger\u202E\n\\leaf.gbc"))
            parcel.setDataPosition(0)
            parcel.readBundle(javaClass.classLoader)!!
        } finally { parcel.recycle() }
        val failure = readFailure(bundle, "owned.fixture")
        assertTrue(failure is OwnedEntryFailure)
        assertEquals("danger\\u202E\\u000A\\\\leaf.gbc", (failure as OwnedEntryFailure).entryLabel)
        assertEquals("Owned folder entry unavailable", failure.message)
    }

    @Test fun foreignOrMalformedNoticesNeverInventOwnedEntryDetails() = runBlocking {
        assertFalse(readFailure(errorBundle("blocked.gbc"), "foreign.fixture") is OwnedEntryFailure)
        val malformed = listOf(
            errorBundle(""), errorBundle("x".repeat(256)), errorBundle("folder/leaf"), errorBundle("bad\u0000name"),
            errorBundle("valid").apply { putInt(OwnedEntryFailure.LABEL, 7) },
            errorBundle("valid").apply { remove(OwnedEntryFailure.LABEL) },
            errorBundle("valid").apply { putString(DocumentsContract.EXTRA_ERROR, "unknown-version") },
        )
        for (bundle in malformed) {
            val failure = readFailure(bundle, "owned.fixture")
            assertTrue("malformed error stays a failure", failure is IllegalStateException)
        }
    }

    @Test fun maximumLeafLabelIsCompleteAndBoundedWithoutInvisibleControls() {
        val failure = OwnedEntryFailure.read(errorBundle("\u202E".repeat(255)))!!
        assertEquals(1530, failure.entryLabel.length)
        assertEquals("\\u202E".repeat(255), failure.entryLabel)
        assertFalse(failure.entryLabel.contains('\u202E'))
    }

    @Test fun initialOwnedErrorCannotDisappearBetweenMetadataReads() = runBlocking {
        var reads = 0
        val first = errorBundle("blocked.gbc").apply {
            putString(DocumentsContract.EXTRA_ERROR, "unknown-version")
        }
        val cursor = object : MatrixCursor(SafChildReader.projection()) {
            override fun getExtras(): Bundle = if (++reads == 1) first else Bundle.EMPTY
        }
        val reader = SafChildReader(ownedAuthority = "owned.fixture", query = { _, _, _ -> cursor })
        val uri = DocumentsContract.buildTreeDocumentUri("owned.fixture", "root")
        val failure = runCatching {
            reader.read(uri, "root", CancellationSignal()) { error("errored rows must never stage") }
        }.exceptionOrNull()
        assertTrue("the initial error stays a failure", failure is IllegalStateException)
        assertEquals("one initial metadata snapshot", 1, reads)
        assertTrue(cursor.isClosed)
    }

    private fun errorBundle(name: String) = Bundle().apply {
        putString(DocumentsContract.EXTRA_ERROR, OwnedEntryFailure.ERROR)
        putString(OwnedEntryFailure.LABEL, name)
    }

    /** Only metadata is controlled here; the reader's own refusal/close path runs unchanged. */
    private suspend fun readFailure(bundle: Bundle, authority: String): Throwable {
        val cursor = MatrixCursor(SafChildReader.projection()).apply { extras = bundle }
        val reader = SafChildReader(ownedAuthority = "owned.fixture", query = { _, _, _ -> cursor })
        val uri = DocumentsContract.buildTreeDocumentUri(authority, "root")
        val failure = runCatching {
            reader.read(uri, "root", CancellationSignal()) { error("errored rows must never stage") }
        }.exceptionOrNull()
        assertTrue("errored cursor closed", cursor.isClosed)
        return requireNotNull(failure)
    }

}
