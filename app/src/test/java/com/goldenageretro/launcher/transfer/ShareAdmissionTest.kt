/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import com.goldenageretro.launcher.SourceRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Audit A-01/A-02/A-03 (INV-589, INV-590, INV-591): what the share receiver copies and when it stops. */
class ShareAdmissionTest {
    private val own = setOf("com.goldenageretro.launcher.ownedfolders", "com.goldenageretro.launcher.debug.ownedfolders")
    private fun isOwn(authority: String) = authority in own

    @Test fun repeatedConfirmAdmitsOnlyOneCopyAndStopWaitsForCleanup() {
        val session = ShareReceiveSession()
        assertTrue(session.save(fromPicker = false))
        repeat(20) { assertFalse(session.save(fromPicker = false)) }
        assertFalse(session.pick())
        assertFalse(session.stopOrDismiss())
        assertEquals(ShareReceiveSession.Phase.STOPPING, session.state.value)
        assertFalse(session.stopOrDismiss())
        assertFalse(session.save(fromPicker = false))
    }

    @Test fun aPickerOnlyOpensOnceAndOnlyItsFirstResultCanStartSaving() {
        val session = ShareReceiveSession()
        assertFalse(session.save(fromPicker = true))
        assertTrue(session.pick())
        assertFalse(session.pick())
        assertFalse(session.save(fromPicker = false))
        assertTrue(session.save(fromPicker = true))
        assertFalse(session.save(fromPicker = true))
        assertEquals(ShareReceiveSession.Phase.SAVING, session.state.value)
    }

    @Test fun afterDismissalStaleClicksCannotStartARead() {
        val session = ShareReceiveSession()
        assertTrue(session.stopOrDismiss())
        assertFalse(session.save(fromPicker = false))
        assertFalse(session.pick())
    }

    @Test fun aStreamFromThisAppsOwnProviderIsRefusedBeforeItIsOpened() {
        own.forEach { assertFalse(it, ShareAdmission.admits("content", it, ::isOwn)) }
    }

    @Test fun anotherAppsStreamIsAdmittedAndNothingButContentIs() {
        assertTrue(ShareAdmission.admits("content", "com.example.gallery.files", ::isOwn))
        assertFalse(ShareAdmission.admits("file", "com.example.gallery.files", ::isOwn))
        assertFalse(ShareAdmission.admits("content", null, ::isOwn))
        assertFalse(ShareAdmission.admits("content", "", ::isOwn))
    }

    @Test fun anUndecidableOwnerIsRefused() {
        assertFalse(ShareAdmission.admits("content", "com.example.unknown", { true }))
    }

    @Test fun onlyAnAffirmativeLaunchTimeReadPermissionAdmitsTheSender() {
        assertTrue(ShareAdmission.senderCanRead { true })
        assertFalse(ShareAdmission.senderCanRead { false })
        assertFalse(ShareAdmission.senderCanRead { throw SecurityException("recipient has no read access") })
        assertFalse(ShareAdmission.senderCanRead { throw IllegalArgumentException("URI absent from the launch") })
    }

    @Test fun aStreamOfUnknownSizeStopsOnceFreeSpaceFallsBelowTheHeadroom() {
        var free = 2_000L
        val room = ShareRoom(headroom = 1_000, every = 100) { free }
        var written = 0
        while (true) {
            free -= 10
            if (!room.wrote(10)) break
            written += 10
            assertTrue("never copies far past the headroom", written < 2_000)
        }
        assertTrue("stopped within one check interval of the headroom", free in 900..1_000)
    }

    @Test fun ampleSpaceNeverStopsACopyAndChecksAreSpacedOut() {
        var checks = 0
        val room = ShareRoom(headroom = 1_000, every = 100) { checks++; 1_000_000 }
        repeat(1_000) { assertTrue(room.wrote(10)) }
        assertEquals(100, checks)
    }

    @Test fun theReceiverKeepsItsResultAcrossDisplayAndRotationChanges() {
        val manifest = SourceRule.structural("src/main/AndroidManifest.xml",
            rule = "the receiver keeps its result across display and rotation changes")
        val start = manifest.indexOf("android:name=\".transfer.ShareReceiveActivity\"")
        assertTrue("receiver declared", start >= 0)
        val element = manifest.substring(start, manifest.indexOf(">", start))
        val handled = Regex("android:configChanges=\"([^\"]+)\"").find(element)?.groupValues?.get(1)?.split('|').orEmpty()
        listOf("orientation", "screenSize", "smallestScreenSize", "screenLayout", "density", "keyboardHidden", "uiMode")
            .forEach { assertTrue("handles $it", it in handled) }
    }

    @Test fun beforeAndroid15TheSendersUrisAreNeverReadOnlyAFreshPickerSelectionIs() {
        // U-004: Android 11–14 cannot check the sender's access, and checkUriPermission(myPid, myUid) answers for
        // Goldenage itself, which can read its own providers, its persisted trees and (with all-files access) shared
        // storage. The pre-35 branch must open the picker without touching the share Intent's streams.
        val source = SourceRule.structural("src/main/java/com/goldenageretro/launcher/transfer/ShareReceive.kt",
            rule = "Android 11-14 share admission reads only a fresh picker selection")
        val create = source.indexOf("override fun onCreate(")
        val legacy = source.indexOf("} else {", source.indexOf("VANILLA_ICE_CREAM", create))
        val branchEnd = source.indexOf("override fun onSaveInstanceState", legacy)
        assertTrue("onCreate legacy branch found", create in 0 until legacy && legacy < branchEnd)
        val branch = source.substring(legacy, branchEnd)
        listOf("streams(intent", "stream(intent", "intent.clipData", "EXTRA_STREAM", "checkUriPermission", "save(")
            .forEach { assertFalse("the pre-35 branch must not use $it", branch.contains(it)) }
        assertTrue("the pre-35 branch offers the picker", branch.contains("openDocumentPicker()"))
        assertFalse("no direct legacy admission remains", source.contains("admitsLegacyDirect"))
    }

    @Test fun multiSystemDocumentPickersResolveDeterministicallyWhenResolverIsPreferred() {
        val aosp = "com.android.documentsui/com.android.documentsui.picker.PickActivity"
        val google = "com.google.android.documentsui/com.android.documentsui.picker.PickActivity"
        val oem = "com.vendor.files/com.vendor.files.Picker"
        val resolver = "android/com.android.internal.app.ResolverActivity"
        // Preferred resolver outside candidates still picks Google DocumentsUI over failing null.
        assertEquals(
            google,
            ShareAdmission.selectSystemDocumentPicker(resolver, listOf(oem, aosp, google), { it.substringBefore('/') }, { it }),
        )
        // Explicit default in candidates is respected.
        assertEquals(
            oem,
            ShareAdmission.selectSystemDocumentPicker(oem, listOf(oem, aosp), { it.substringBefore('/') }, { it }),
        )
        // Empty candidate list returns null safely.
        assertEquals(null, ShareAdmission.selectSystemDocumentPicker<String>(null, emptyList(), { it }, { it }))
    }

    @Test fun shareReceiveUsesThemedComposeInsteadOfRawPlatformAlertDialog() {
        val source = SourceRule.structural("src/main/java/com/goldenageretro/launcher/transfer/ShareReceive.kt",
            rule = "ShareReceive fallback dialog must use Goldenage theme renderer rather than raw AlertDialog (GA-FA-10)")
        assertFalse("must not use raw android.app.AlertDialog", source.contains("AlertDialog.Builder"))
    }

    @Test fun stalePendingLedgerSweepsOnlyAbandonedShareRowsAndPreservesRecentActiveAndFinalized() {
        val dir = java.nio.file.Files.createTempDirectory("share-pending-ledger-").toFile()
        try {
            val ledgerFile = File(dir, "share-receive-pending.tsv")
            var now = 1_000_000L
            // Simulate prior process that abandoned two rows before SIGKILL, one still IS_PENDING=1 and one already IS_PENDING=0.
            val priorProcess = SharePendingLedger(ledgerFile) { now }
            priorProcess.begin("content://media/external/downloads/101")
            priorProcess.begin("content://media/external/downloads/102")
            // A clean completion removes itself immediately.
            priorProcess.begin("content://media/external/downloads/103")
            priorProcess.finish("content://media/external/downloads/103")

            // New process starts 15 minutes later and begins one active copy plus one recent (<10m) copy.
            now += 15 * 60 * 1000L
            val nextProcess = SharePendingLedger(ledgerFile) { now }
            nextProcess.begin("content://media/external/downloads/201") // active in-flight
            val deleted = mutableListOf<String>()
            val states = mapOf(
                "content://media/external/downloads/101" to true,  // stale IS_PENDING=1 -> sweep
                "content://media/external/downloads/102" to false, // finalized IS_PENDING=0 -> NEVER delete
                "content://media/external/downloads/201" to true,  // active in-flight -> NEVER delete
            )
            val swept = nextProcess.sweepStale(
                staleAfterMs = SharePendingLedger.STALE_AFTER_MS,
                isPending = { states[it] },
                deletePending = { deleted += it; true },
            )
            assertEquals(1, swept)
            assertEquals(listOf("content://media/external/downloads/101"), deleted)
            // Recent (<threshold) abandoned row from another session is also preserved until threshold elapses.
            val recentProcess = SharePendingLedger(ledgerFile) { now + 2 * 60 * 1000L }
            val sweptRecent = recentProcess.sweepStale(
                staleAfterMs = SharePendingLedger.STALE_AFTER_MS,
                isPending = { true },
                deletePending = { deleted += it; true },
            )
            assertEquals("recent row under 10m threshold must not be swept", 0, sweptRecent)
            assertEquals(listOf("content://media/external/downloads/101"), deleted)
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test fun aRefusedReservationCannotAuthorizeAnInsertAndDoesNotDisplaceEarlierWork() {
        val dir = java.nio.file.Files.createTempDirectory("pending-reservation").toFile()
        try {
            val file = java.io.File(dir, "pending.tsv")
            val ledger = SharePendingLedger(file) { 1L }
            assertTrue(ledger.begin("first"))
            val before = file.readBytes()
            val temp = java.io.File(dir, "pending.tsv.tmp")
            check(temp.mkdir())
            java.io.File(temp, "held").writeText("busy")
            assertFalse(ledger.begin("second"))
            assertFalse(ledger.identify("first", "content://media/external/downloads/123"))
            assertTrue(before.contentEquals(file.readBytes()))
        } finally { dir.deleteRecursively() }
    }

}
