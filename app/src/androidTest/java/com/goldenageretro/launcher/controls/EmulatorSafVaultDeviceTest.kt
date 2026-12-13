/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.core.os.BundleCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.launch.manageControls
import com.goldenageretro.launcher.launch.requestedControlsOperation
import com.goldenageretro.launcher.update.ControlsOperation
import com.goldenageretro.launcher.update.DeviceSetupStore
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The wrapped resolver serves only test-owned files. No external provider is registered or contacted. */
@RunWith(AndroidJUnit4::class)
class EmulatorSafVaultDeviceTest {
    private val installedAt = 1_700_000_000_000L
    private fun testStore(context: Context) = DeviceSetupStore(context, readInstallTime = { installedAt })

    private val spec = EmulatorMappingProfiles.TIER_1_SPECS.single { it.id == "dolphin" }
    private val authority = requireNotNull(spec.providerAuthority)
    private val tree = DocumentsContract.buildTreeDocumentUri(authority, "root")
    private val psp = requireNotNull(EmulatorMappingProfiles.specForPackage("org.ppsspp.ppsspp"))
    private val stick = DocumentsContract.buildTreeDocumentUri(
        "com.android.externalstorage.documents", "primary:temporary-stick",
    )
    private val flycast = requireNotNull(EmulatorMappingProfiles.specForPackage("com.flycast.emulator"))
    private val flycastA = DocumentsContract.buildTreeDocumentUri(requireNotNull(stick.authority), "primary:flycast-a")
    private val flycastB = DocumentsContract.buildTreeDocumentUri(requireNotNull(stick.authority), "primary:flycast-b")
    private val retro = requireNotNull(EmulatorMappingProfiles.specForPackage("com.retroarch.aarch64"))
    private val coreTree = DocumentsContract.buildTreeDocumentUri(
        requireNotNull(retro.providerAuthority), "/data/user/11/${retro.packageName}",
    )
    private val backupBytes = byteArrayOf(0, 1, -1, 13, 10, 32)
    private val backupName = "dolphin-123-${EmulatorSafVault.sha256Hex(backupBytes)}-${spec.primaryRelPath.last()}.bak"
    private val backupPath = "GoldenAge_Backups/$backupName"
    private val reviewedPad = DetectedController(
        7, "Gamepad", 123, 456, "first", true, true, false, true, true,
        controllerNumber = 1, supportedKeys = setOf(96, 97, 99, 100),
    )

    private data class Created(val parent: String, val display: String, val id: String)

    private inner class FilesProvider(private val root: File, val tree: Uri) : ContentProvider() {
        private val authority = requireNotNull(tree.authority)
        val active = File(root, "primary").apply { writeText("existing primary controls") }
        val secondary = File(root, "secondary").apply { writeText("previous secondary profile") }
        val legacy = File(root, "legacy").apply { writeText("player's old RetroArch profile") }
        val backup = File(root, "backup").apply { writeBytes(backupBytes) }
        var aliasSecondary = false
        var backupAlias: String? = null
        var displayedBackupName = backupName
        var duplicateName: String? = null
        var nullPrimaryId = false
        var hideProfiles = false
        var hideSecondary = false
        var hidePrimary = false
        var createdAlias: String? = null
        var foreignAuthority = false
        var wrongId = false
        var changedCase = false
        val created = mutableListOf<Created>()
        val newFiles = mutableMapOf<String, File>()
        var writes = 0
        var failReadAfterWrite = false
        var onRead: ((File) -> Unit)? = null

        override fun onCreate() = true
        override fun getType(uri: Uri) = "text/plain"
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("No creation expected")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            error("No deletion expected")
        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
        ): Int = error("No database update expected")

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor {
            check(uri.authority == authority)
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            )
            return MatrixCursor(columns).apply {
                fun row(id: String?, name: String) = addRow(arrayOf<Any?>(id, name))
                val parent = DocumentsContract.getDocumentId(uri)
                when (parent) {
                    DocumentsContract.getTreeDocumentId(stick) -> row("psp", "PSP")
                    DocumentsContract.getTreeDocumentId(flycastA), DocumentsContract.getTreeDocumentId(flycastB) -> {
                        row("$parent/mappings", "mappings")
                        row("$parent/emu.cfg", "emu.cfg")
                    }
                    "primary:flycast-a/mappings", "primary:flycast-b/mappings" -> Unit
                    "psp" -> row("system", "SYSTEM")
                    "system" -> row("primary", psp.primaryRelPath.last())
                    DocumentsContract.getTreeDocumentId(coreTree) -> {
                        row("auto", "autoconfig")
                        row("backups", "GoldenAge_Backups")
                    }
                    "auto" -> row("android", "android")
                    "android" -> {
                        row("primary", retro.primaryRelPath.last())
                        row("legacy", retro.secondaryRelPath.last())
                    }
                    "root" -> {
                        row("config", "Config")
                        row("backups", "GoldenAge_Backups")
                    }
                    "config" -> {
                        if (!hidePrimary) row(if (nullPrimaryId) null else "primary", spec.primaryRelPath.last())
                        duplicateName?.let { row("duplicate", it) }
                        if (!hideProfiles) row("profiles", "Profiles")
                    }
                    "profiles" -> row("pad", "GCPad")
                    "pad" -> if (!hideSecondary) {
                        row(if (aliasSecondary) "primary" else "secondary", spec.secondaryRelPath.last())
                    }
                    "backups" -> row(backupAlias ?: "backup", displayedBackupName)
                    else -> error("Unexpected folder")
                }
                created.filter { it.parent == parent }.forEach { row(it.id, it.display) }
            }
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            check(method == "android:createDocument")
            val request = checkNotNull(extras)
            val uri = checkNotNull(BundleCompat.getParcelable(request, "uri", Uri::class.java))
            val parent = DocumentsContract.getDocumentId(uri)
            val display = checkNotNull(request.getString(DocumentsContract.Document.COLUMN_DISPLAY_NAME))
            val id = createdAlias ?: "new-${created.size}"
            created += Created(parent, if (changedCase) display.lowercase() else display, id)
            if (createdAlias == null) newFiles[id] = File(root, id).apply { check(createNewFile()) }
            val result = if (foreignAuthority) {
                DocumentsContract.buildDocumentUri("test.unrelated", id)
            } else {
                DocumentsContract.buildDocumentUriUsingTree(tree, if (wrongId) "wrong" else id)
            }
            return Bundle().apply { putParcelable("uri", result) }
        }

        fun archived(relativePath: String): ByteArray {
            val item = created.single { it.parent == "backups" && it.display == relativePath.substringAfter('/') }
            return newFiles.getValue(item.id).readBytes()
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = when (DocumentsContract.getDocumentId(uri)) {
                "primary" -> active
                "legacy" -> legacy
                "secondary" -> secondary
                "backup" -> backup
                else -> newFiles.getValue(DocumentsContract.getDocumentId(uri))
            }
            check(uri.authority == authority && (mode == "r" || mode == "wt"))
            if (mode == "wt") {
                check(file != backup)
                writes++
            } else if (failReadAfterWrite && writes == 1 && file == active) {
                failReadAfterWrite = false
                throw FileNotFoundException("Injected readback failure")
            }
            if (mode == "r") onRead?.invoke(file)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }
    }

    private fun withFiles(folder: Uri = tree, test: (Context, FilesProvider) -> Unit) {
        val real = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(real.cacheDir.toPath(), "controls-test-").toFile()
        try {
            val provider = FilesProvider(root, folder)
            val info = ProviderInfo().also { it.authority = folder.authority }
            provider.attachInfo(real, info)
            val resolver = ContentResolver.wrap(provider)
            val context = object : ContextWrapper(real) {
                override fun getContentResolver(): ContentResolver = resolver
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String, mode: Int) =
                    real.getSharedPreferences(root.name, Context.MODE_PRIVATE)
            }
            test(context, provider)
        } finally {
            real.deleteSharedPreferences(root.name)
            check(root.deleteRecursively())
        }
    }

    private fun reviewPad(context: Context, store: DeviceSetupStore, secondaryOnly: Boolean = false) =
        assertThrows(ReviewControls::class.java) {
            ControllerDelivery.apply(
                context, store, spec, tree, reviewedPad, ControllerFaceLayout.XBOX, secondaryOnly,
                readPads = { listOf(reviewedPad) }, expectedInstalledAt = installedAt,
            )
        }.review

    private fun applyFlycast(
        context: Context, store: DeviceSetupStore, folder: Uri, install: Long, secondary: Boolean, flags: Int? = null,
    ) = ControllerDelivery.apply(
        context, store, flycast, folder, reviewedPad, ControllerFaceLayout.XBOX, secondary,
        pickedFlags = flags, readPads = { listOf(reviewedPad) }, expectedInstalledAt = install,
    )

    @Test fun reinstallBeforeManageCannotCreateAnAbsentFlycastPrimaryInThePreviousFolder() =
        withFiles(flycastA) { context, files ->
            val original = testStore(context)
            val destination = ControllerDelivery.destinationForWrite(flycast, flycastA, reviewedPad) {
                listOf(reviewedPad)
            }
            assertTrue(applyFlycast(context, original, flycastA, installedAt, true).readbackVerified)
            val saved = original.recordFor(flycast.packageName)
            assertTrue(saved.mappedSecondaryOnly)
            val preset = files.newFiles.values.single().readBytes()
            assertFalse(EmulatorSafVault.inspectReadOnly(context, flycastA, destination).primaryExists)
            val replacement = installedAt + 1
            val current = DeviceSetupStore(context, readInstallTime = { replacement })
            for (secondary in listOf(false, true)) {
                assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                    applyFlycast(context, current, flycastA, replacement, secondary)
                }
            }
            assertEquals(context.getString(R.string.controls_extra_changed),
                manageControls(context, current, flycast, ControllerAction.ACTIVATE, null, replacement))
            assertEquals(context.getString(R.string.emulators_hub_folder_cancelled),
                manageControls(context, current, flycast, ControllerAction.APPLY, Intent(), replacement))
            assertEquals(saved, current.recordFor(flycast.packageName))
            assertEquals(flycastA.toString(), current.savedSafTreeUri(flycast.packageName))
            assertEquals(1, files.writes)
            assertEquals(1, files.created.size)
            assertArrayEquals(preset, files.newFiles.values.single().readBytes())
            assertFalse(EmulatorSafVault.inspectReadOnly(context, flycastA, destination).primaryExists)
        }

    @Test fun savedFlycastFolderStillWorksForTheSameInstallation() = withFiles(flycastA) { context, files ->
        val store = testStore(context)
        store.saveMapping(flycast.packageName, flycastA, reviewedPad.name, ControllerFaceLayout.XBOX, false, null)
        val receipt = applyFlycast(context, store, flycastA, installedAt, false)
        assertTrue(receipt.readbackVerified)
        assertEquals("mappings/Android_Gamepad.cfg", receipt.writtenRelPath)
        assertEquals(2, files.writes)
        val saved = store.recordFor(flycast.packageName)
        assertFalse(saved.controlsPending)
        assertEquals(installedAt, saved.mappedFirstInstallTime)
        assertEquals(receipt.writtenSha256, saved.primarySha256)
    }

    @Test fun reselectedFlycastFolderMustPassAndroidGrantChecksBeforeReplacingTheReceipt() =
        withFiles(flycastB) { context, files ->
            val old = testStore(context).saveMapping(
                flycast.packageName, flycastA, reviewedPad.name, ControllerFaceLayout.XBOX, false, null,
            )
            val replacement = installedAt + 1
            val current = DeviceSetupStore(context, readInstallTime = { replacement })
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                applyFlycast(context, current, flycastB, replacement, false)
            }
            // A valid, initialized second folder can reach the permission check. Never take a real grant here.
            assertThrows(SecurityException::class.java) {
                applyFlycast(context, current, flycastB, replacement, false, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            assertEquals(old, current.recordFor(flycast.packageName))
            assertEquals(flycastA.toString(), current.savedSafTreeUri(flycast.packageName))
            assertEquals(0, files.writes)
            assertTrue(files.created.isEmpty())
        }

    @Test fun reinstallRequiresReselectingTheOriginalBackupFolderEvenDuringRecovery() =
        withFiles { context, files ->
            val old = testStore(context).saveMapping(
                spec.packageName, tree, null, ControllerFaceLayout.XBOX, false, backupPath, pending = true,
            )
            val replacement = installedAt + 1
            val current = DeviceSetupStore(context, readInstallTime = { replacement })
            val primary = files.active.readBytes()
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.restore(context, current, spec, tree, false, null, expectedInstalledAt = replacement)
            }
            val picked = Intent().setData(tree).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val review = assertThrows(ReviewControls::class.java) {
                manageControls(context, current, spec, ControllerAction.ORIGINAL, picked, replacement)
            }.review
            assertEquals(replacement, review.installedAt)
            assertEquals(old, review.record)
            val replay = manageControls(context, current, spec, ControllerAction.ORIGINAL, null, replacement, review)
            assertEquals(context.getString(R.string.launch264_installation_changed), replay)
            assertEquals(old, current.recordFor(spec.packageName))
            assertEquals(tree.toString(), current.savedSafTreeUri(spec.packageName))
            assertArrayEquals(primary, files.active.readBytes())
            assertArrayEquals(backupBytes, files.backup.readBytes())
            assertTrue(files.created.isEmpty())
            assertEquals(0, files.writes)
        }

    @Test fun restoringAnOldFlycastBackupDoesNotChooseTheNewInstallationsMappingFolder() =
        withFiles(flycastA) { context, files ->
            val pkg = flycast.packageName
            testStore(context).saveMapping(pkg, flycastA, "Pad", ControllerFaceLayout.XBOX, false, "old backup")
            val replacement = installedAt + 1
            fun reopen() = DeviceSetupStore(context, readInstallTime = { replacement })
            // Exercise both sides of a verified restore receipt without taking an Android grant.
            val plan = reopen().stageRestore(pkg, flycastA, "retained edit", "b".repeat(64))
            for (pending in listOf(true, false)) {
                if (!pending) reopen().finishControls(plan, flycastA)
                val current = reopen()
                val saved = current.recordFor(pkg)
                assertEquals(pending, saved.controlsPending)
                for (action in listOf(ControllerAction.APPLY, ControllerAction.SECONDARY)) {
                    assertEquals(ControlsOperation.PICK_FOLDER,
                        requestedControlsOperation(saved, action, flycastA.toString(), null, true, replacement))
                    assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                        applyFlycast(context, current, flycastA, replacement, action == ControllerAction.SECONDARY)
                    }
                }
                assertEquals(saved, reopen().recordFor(pkg))
                assertTrue(files.created.isEmpty())
                assertEquals(0, files.writes)
            }
            val completed = reopen().recordFor(pkg)
            assertEquals("old backup", completed.lastBackupRelPath)
            assertEquals("retained edit", completed.lastEditedBackupRelPath)
            assertEquals(ControlsOperation.RESTORE, requestedControlsOperation(
                completed, ControllerAction.LATEST, flycastA.toString(), null, true, replacement,
            ))
        }

    @Test fun pickerCannotReviewOrApplyForAMissingOrReplacedEmulator() = withFiles(stick) { context, files ->
        val layout = ControllerFaceLayout.XBOX
        val primary = files.active.readBytes()
        val hash = EmulatorSafVault.sha256Hex(primary)
        for ((expected, actual) in listOf(installedAt to 0L, installedAt to installedAt + 1, 0L to 0L)) {
            val store = DeviceSetupStore(context, readInstallTime = { actual })
            val before = store.recordFor(psp.packageName)
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.reviewPspWrite(context, store, psp, stick, null, layout, hash,
                    expectedInstalledAt = expected)
            }
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.apply(context, store, psp, stick, null, layout, false, hash,
                    pickedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION, expectedInstalledAt = expected)
            }
            assertEquals(before, store.recordFor(psp.packageName))
            assertNull(store.savedSafTreeUri(psp.packageName))
        }
        assertArrayEquals(primary, files.active.readBytes())
        assertEquals(0, files.writes)
        assertTrue(files.created.isEmpty())
    }

    @Test fun installChangeDuringApprovedInspectionPrecedesGrantAndProfileWrites() {
        for (replacement in listOf(0L, installedAt + 1)) withFiles { context, files ->
            var current = installedAt
            val store = DeviceSetupStore(context, readInstallTime = { current })
            val primary = files.active.readBytes()
            val secondary = files.secondary.readBytes()
            val before = store.recordFor(spec.packageName)
            val approval = reviewPad(context, store)
            assertEquals(installedAt, approval.installedAt)
            files.onRead = { if (it == files.secondary) current = replacement }
            // A premature persistAccess would reject the missing write flag with SecurityException.
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.apply(
                    context, store, spec, tree, reviewedPad, approval.layout, false, approval = approval,
                    pickedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION, readPads = { listOf(reviewedPad) },
                    expectedInstalledAt = installedAt,
                )
            }
            assertEquals(replacement, current)
            assertEquals(before, store.recordFor(spec.packageName))
            assertNull(store.savedSafTreeUri(spec.packageName))
            assertArrayEquals(primary, files.active.readBytes())
            assertArrayEquals(secondary, files.secondary.readBytes())
            assertTrue(files.created.isEmpty())
            assertEquals(0, files.writes)
        }
    }

    @Test fun replacementDuringReviewCannotPersistAccessOrStageAWrite() = withFiles { context, files ->
        val store = testStore(context)
        val old = store.recordFor(spec.packageName)
        val approval = reviewPad(context, store)
        var pad = reviewedPad
        files.onRead = { if (it == files.secondary) pad = reviewedPad.copy(descriptor = "replacement") }
        // A read-only flag would throw SecurityException if persistence ran before the second check.
        assertThrows(ControllerPad.Unavailable::class.java) {
            ControllerDelivery.apply(
                context, store, spec, tree, reviewedPad, approval.layout, false, approval = approval,
                pickedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION, readPads = { listOf(pad) },
                expectedInstalledAt = installedAt,
            )
        }
        assertEquals("replacement", pad.descriptor)
        assertEquals(old, store.recordFor(spec.packageName))
        assertNull(store.savedSafTreeUri(spec.packageName))
        assertEquals(0, files.writes)
        assertTrue(files.created.isEmpty())
    }

    @Test fun twinDuringOriginalBackupReadKeepsTheOldReceiptAndProfiles() = withFiles { context, files ->
        val store = testStore(context)
        val saved = store.saveMapping(spec.packageName, tree, "previous", ControllerFaceLayout.XBOX, false, backupPath)
        val primary = files.active.readBytes()
        val secondary = files.secondary.readBytes()
        val approval = reviewPad(context, store)
        var pads = listOf(reviewedPad)
        files.onRead = {
            if (it == files.backup) pads = listOf(reviewedPad, reviewedPad.copy(id = 8, descriptor = "other"))
        }
        assertThrows(ControllerPad.Unavailable::class.java) {
            ControllerDelivery.apply(
                context, store, spec, tree, reviewedPad, approval.layout, false,
                approval = approval, readPads = { pads }, expectedInstalledAt = installedAt,
            )
        }
        assertEquals(2, pads.size)
        assertEquals(saved, store.recordFor(spec.packageName))
        assertEquals(tree.toString(), store.savedSafTreeUri(spec.packageName))
        assertArrayEquals(primary, files.active.readBytes())
        assertArrayEquals(secondary, files.secondary.readBytes())
        assertArrayEquals(backupBytes, files.backup.readBytes())
        assertEquals(2, files.writes) // Only the two new archives.
    }

    @Test fun disconnectAfterJournalBlocksBothSecondaryWritePaths() {
        for (secondaryOnly in listOf(true, false)) withFiles { context, files ->
            val store = testStore(context)
            val primary = files.active.readBytes()
            val secondary = files.secondary.readBytes()
            val approval = reviewPad(context, store, secondaryOnly)
            assertThrows(ControllerPad.Unavailable::class.java) {
                ControllerDelivery.apply(
                    context, store, spec, tree, reviewedPad, approval.layout, secondaryOnly, approval = approval,
                    readPads = {
                        if (store.recordFor(spec.packageName).controlsPending) emptyList() else listOf(reviewedPad)
                    },
                    expectedInstalledAt = installedAt,
                )
            }
            assertArrayEquals(primary, files.active.readBytes())
            assertArrayEquals(secondary, files.secondary.readBytes())
            assertEquals(if (secondaryOnly) 1 else 2, files.writes)
            assertTrue(ControllerDelivery.recover(context, store, spec).controlsPending)
        }
    }

    @Test fun disconnectedAfterPresetLeavesPrimaryUntouchedAndRestorable() = withFiles { context, files ->
        val store = testStore(context)
        val primary = files.active.readBytes()
        val secondary = files.secondary.readBytes()
        val approval = reviewPad(context, store)
        assertThrows(ControllerPad.Unavailable::class.java) {
            ControllerDelivery.apply(
                context, store, spec, tree, reviewedPad, approval.layout, false, approval = approval,
                readPads = {
                    if (files.secondary.readBytes().contentEquals(secondary)) listOf(reviewedPad) else emptyList()
                },
                expectedInstalledAt = installedAt,
            )
        }
        val pending = ControllerDelivery.recover(context, store, spec)
        assertTrue(pending.controlsPending)
        assertEquals(EmulatorSafVault.sha256Hex(files.secondary.readBytes()), pending.secondarySha256)
        assertFalse(files.secondary.readBytes().contentEquals(secondary))
        assertEquals(3, files.writes) // Both archives and the new preset, never the active file.
        assertArrayEquals(primary, files.active.readBytes())
        assertArrayEquals(primary, files.archived(checkNotNull(pending.lastBackupRelPath)))
        files.active.writeText("an intervening edit")
        val restore = assertThrows(ReviewControls::class.java) {
            ControllerDelivery.restore(context, store, spec, tree, false, null, expectedInstalledAt = installedAt)
        }.review
        assertTrue(ControllerDelivery.restore(context, store, spec, tree, false, restore,
            expectedInstalledAt = installedAt))
        val done = store.recordFor(spec.packageName)
        assertFalse(done.controlsPending)
        assertArrayEquals(primary, files.active.readBytes())
        val edit = files.archived(checkNotNull(done.lastEditedBackupRelPath))
        assertArrayEquals("an intervening edit".toByteArray(), edit)
    }

    @Test fun changedOrUnapprovedApplicationCannotRetainAccessBeforeReview() = withFiles(stick) { context, files ->
        val store = testStore(context)
        val layout = ControllerFaceLayout.XBOX
        // Missing write permission is a sentinel. Reaching persistence too early throws SecurityException.
        fun apply(approval: ControllerReview? = null) =
            ControllerDelivery.apply(context, store, psp, stick, null, layout, false, approval = approval,
                pickedFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION, expectedInstalledAt = installedAt)
        val review = assertThrows(ReviewControls::class.java) { apply() }.review
        assertThrows(SecurityException::class.java) { apply(review) }
        files.active.writeText("changed after review")
        assertThrows(IOException::class.java) { apply(review) }
        assertNull(store.savedSafTreeUri(psp.packageName))

        val previous = DocumentsContract.buildTreeDocumentUri(requireNotNull(stick.authority), "primary:old-stick")
        val old = store.saveMapping(psp.packageName, previous, null, layout, false, "saved-backup")
        val conflict = assertThrows(IOException::class.java) { apply() }
        assertFalse(conflict is ReviewControls)
        assertEquals(previous.toString(), store.savedSafTreeUri(psp.packageName))
        assertEquals(old, store.recordFor(psp.packageName))
        assertEquals("changed after review", files.active.readText())
        assertTrue(files.created.isEmpty())
        assertEquals(0, files.writes)
    }

    @Test fun reconnectingForRestoreReviewsBeforePersistenceAndRequiresBothGrants() = withFiles { context, files ->
        val store = testStore(context)
        val primary = files.active.readBytes()
        val saved = store.saveMapping(spec.packageName, tree, null, ControllerFaceLayout.XBOX, false, backupPath)
        val picked = Intent().setData(tree).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val approval = assertThrows(ReviewControls::class.java) {
            manageControls(context, store, spec, ControllerAction.ORIGINAL, picked, installedAt)
        }.review
        assertEquals(ControllerAction.ORIGINAL, approval.action)
        for (replacement in listOf(0L, installedAt + 1)) {
            val changed = DeviceSetupStore(context, readInstallTime = { replacement })
            val rejected = manageControls(
                context, changed, spec, ControllerAction.ORIGINAL, picked, installedAt, approval,
            )
            assertEquals(context.getString(R.string.launch264_installation_changed), rejected)
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.restore(context, changed, spec, tree, false, approval,
                    pickedFlags = picked.flags, expectedInstalledAt = installedAt)
            }
            assertEquals(saved, changed.recordFor(spec.packageName))
            assertEquals(tree.toString(), changed.savedSafTreeUri(spec.packageName))
        }
        val response = manageControls(context, store, spec, ControllerAction.ORIGINAL, picked, installedAt, approval)
        assertEquals(context.getString(R.string.controls_check_again), response)
        assertEquals(saved, store.recordFor(spec.packageName))
        assertArrayEquals(primary, files.active.readBytes())
        assertArrayEquals(backupBytes, files.backup.readBytes())
        assertTrue(files.created.isEmpty())
        assertEquals(0, files.writes)
    }

    @Test fun installChangeAfterRestoreJournalNeverOpensPrimaryForWriting() {
        for (replacement in listOf(0L, installedAt + 1)) withFiles { context, files ->
            val receipts = testStore(context)
            val primary = files.active.readBytes()
            receipts.saveMapping(spec.packageName, tree, null, ControllerFaceLayout.XBOX, false, backupPath)
            val store = DeviceSetupStore(context, readInstallTime = {
                if (receipts.recordFor(spec.packageName).controlsPending) replacement else installedAt
            })
            val review = assertThrows(ReviewControls::class.java) {
                ControllerDelivery.restore(context, store, spec, tree, false, null, expectedInstalledAt = installedAt)
            }.review
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.restore(context, store, spec, tree, false, review, expectedInstalledAt = installedAt)
            }
            val staged = receipts.recordFor(spec.packageName)
            assertTrue(staged.controlsPending)
            assertEquals(installedAt, staged.mappedFirstInstallTime)
            assertEquals(backupPath, staged.lastBackupRelPath)
            assertArrayEquals(primary, files.archived(checkNotNull(staged.pendingDisplacedBackupRelPath)))
            assertArrayEquals(primary, files.active.readBytes())
            assertArrayEquals(backupBytes, files.backup.readBytes())
            assertEquals(1, files.writes) // Only the displaced primary's archive.
        }
    }

    @Test fun retroArchPresetNeverCompetesOrOverwritesExistingLiveProfiles() = withFiles(coreTree) { context, files ->
        val store = testStore(context)
        val pad = DetectedController(7, "Pad", 123, 456, "desc", true, true, false, true, true)
        val layout = ControllerFaceLayout.XBOX
        val original = files.active.readBytes()
        val previous = files.legacy.readBytes()
        val spec = ControllerDestinations.forWrite(retro, DocumentsContract.getTreeDocumentId(coreTree),
            pad, listOf(pad))
        val match = RetroArchControllerProfile.generate(pad, layout)
        val digest = EmulatorSafVault.sha256Hex(match.toByteArray())
        fun checkLegacy() = ControllerDelivery.checkLegacyProfile(context, coreTree, spec, digest)
        val conflict = assertThrows(ControllerDelivery.LegacyProfileConflict::class.java) { checkLegacy() }
        assertEquals("autoconfig/android/GoldenAge_Pad_Secondary.cfg", conflict.relativePath)
        assertTrue(files.created.isEmpty())
        assertEquals(0, files.writes)
        val receipt = EmulatorSafVault.applySecondaryProfile(context, coreTree, spec, match)
        assertEquals("autoconfig/android/GoldenAge_Pad_Secondary.preset", receipt.writtenRelPath)
        assertEquals("GoldenAge_Pad_Secondary.preset", files.created.single().display)
        val path = spec.primaryRelPath.joinToString("/")
        store.saveMapping(retro.packageName, coreTree, pad.name, layout, true, null,
            EmulatorSafVault.sha256Hex(original), receipt.writtenSha256, controlsPrimaryPath = path,
            controlsSecondaryPath = receipt.writtenRelPath)
        val saved = testStore(context).recordFor(retro.packageName)
        assertEquals(receipt.writtenRelPath, saved.controlsSecondaryPath)
        assertEquals(receipt.writtenSha256, saved.secondarySha256)
        assertTrue(saved.mappedSecondaryOnly && !saved.controlsPending)
        assertArrayEquals(original, files.active.readBytes())
        assertArrayEquals(previous, files.legacy.readBytes())

        files.legacy.writeText(match)
        checkLegacy()
        files.legacy.writeBytes(previous)
        assertThrows(ControllerDelivery.LegacyProfileConflict::class.java) { checkLegacy() }
        assertArrayEquals(original, files.active.readBytes())
        assertArrayEquals(previous, files.legacy.readBytes())
        files.legacy.writeText(match)
        checkLegacy()
        val applied = EmulatorSafVault.applyAndMakeDefaultWithBackup(context, coreTree, spec, match, match)
        val backup = requireNotNull(applied.backupRelPath)
        store.saveMapping(retro.packageName, coreTree, pad.name, layout, false, backup,
            applied.writtenSha256, receipt.writtenSha256, controlsPrimaryPath = path,
            controlsSecondaryPath = receipt.writtenRelPath)
        assertArrayEquals(original, files.archived(backup))
        assertEquals(match, files.active.readText())
        assertEquals(match, files.legacy.readText())
        val restore = assertThrows(ReviewControls::class.java) {
            ControllerDelivery.restore(context, store, retro, coreTree, false, null, expectedInstalledAt = installedAt)
        }.review
        assertTrue(ControllerDelivery.restore(context, store, retro, coreTree, false, restore,
            expectedInstalledAt = installedAt))
        assertArrayEquals(original, files.active.readBytes())
        assertEquals(match, files.legacy.readText())
    }

    @Test fun oldRetroArchCfgIsReadOnlyEvenWhenCreationAliasesIt() = withFiles(coreTree) { context, files ->
        val preset = ControllerDestinations.forWrite(retro, DocumentsContract.getTreeDocumentId(coreTree),
            null, emptyList())
        val original = files.legacy.readBytes()
        assertThrows(SecurityException::class.java) {
            EmulatorSafVault.applySecondaryProfile(context, coreTree, retro, "new")
        }
        files.createdAlias = "legacy"
        assertThrows(IOException::class.java) {
            EmulatorSafVault.applySecondaryProfile(context, coreTree, preset, "new")
        }
        assertEquals(0, files.writes)
        assertArrayEquals(original, files.legacy.readBytes())
    }

    @Test fun restoredBytesAreExactAndAChangedBackupIsRefusedBeforeWriting() = withFiles { context, files ->
        assertTrue(EmulatorSafVault.rollbackFromBackup(context, tree, spec, backupPath))
        assertArrayEquals(backupBytes, files.active.readBytes())
        files.backup.writeText("changed")
        assertThrows(IOException::class.java) {
            EmulatorSafVault.rollbackFromBackup(context, tree, spec, backupPath)
        }
        assertEquals(1, files.writes)
        assertArrayEquals(backupBytes, files.active.readBytes())
    }

    @Test fun backupReviewDetectsChangedLegacyBytesAndRejectsCorruptHashedBackups() = withFiles { context, files ->
        files.displayedBackupName = "dolphin-123-${spec.primaryRelPath.last()}.bak"
        val legacy = "GoldenAge_Backups/${files.displayedBackupName}"
        assertNull(EmulatorSafVault.backupDigest(context, tree, spec, backupPath))
        val reviewed = EmulatorSafVault.backupDigest(context, tree, spec, legacy)
        assertEquals(EmulatorSafVault.sha256Hex(backupBytes), reviewed)
        files.backup.writeText("changed after review")
        val changed = EmulatorSafVault.backupDigest(context, tree, spec, legacy)
        assertEquals(EmulatorSafVault.sha256Hex(files.backup.readBytes()), changed)
        assertFalse(reviewed == changed)
        files.displayedBackupName = backupName
        assertThrows(IOException::class.java) { EmulatorSafVault.backupDigest(context, tree, spec, backupPath) }
        assertEquals(0, files.writes)
    }

    @Test fun failedRestoreReadbackRecoversThePriorFileAndRetainsTheBackup() = withFiles { context, files ->
        val original = files.active.readBytes()
        files.failReadAfterWrite = true
        assertThrows(IOException::class.java) {
            EmulatorSafVault.rollbackFromBackup(context, tree, spec, backupPath)
        }
        assertEquals(2, files.writes)
        assertArrayEquals(original, files.active.readBytes())
        assertArrayEquals(backupBytes, files.backup.readBytes())
    }

    @Test fun secondaryCannotAliasThePrimaryEvenUnderADifferentDisplayName() = withFiles { context, files ->
        val original = files.active.readBytes()
        files.aliasSecondary = true
        assertThrows(IOException::class.java) {
            EmulatorSafVault.applySecondaryProfile(context, tree, spec, "alternate")
        }
        assertEquals(0, files.writes)
        assertArrayEquals(original, files.active.readBytes())
        files.aliasSecondary = false
        val receipt = EmulatorSafVault.applySecondaryProfile(context, tree, spec, "alternate")
        assertTrue(receipt.originalUntouched && receipt.readbackVerified)
        assertEquals("alternate", files.secondary.readText())
        assertArrayEquals(original, files.active.readBytes())
    }

    @Test fun duplicateFoldedOrMissingIdsAreNeverTreatedAsAnAbsentControlFile() = withFiles { context, files ->
        val name = spec.primaryRelPath.last()
        for (duplicate in listOf(name, name.uppercase(), name.lowercase())) {
            files.duplicateName = duplicate
            assertThrows(IOException::class.java) { EmulatorSafVault.inspectReadOnly(context, tree, spec) }
        }
        files.duplicateName = null
        files.nullPrimaryId = true
        assertThrows(IOException::class.java) { EmulatorSafVault.inspectReadOnly(context, tree, spec) }
        assertEquals(0, files.writes)
    }

    @Test fun creatingDirectoriesRequiresTheExactChildNameIdAndAuthority() {
        for (error in listOf("authority", "id", "name")) {
            withFiles { context, files ->
                files.hideProfiles = true
                files.foreignAuthority = error == "authority"
                files.wrongId = error == "id"
                files.changedCase = error == "name"
                assertThrows(IOException::class.java) {
                    EmulatorSafVault.applySecondaryProfile(context, tree, spec, "new")
                }
                assertEquals(1, files.created.size)
                assertEquals(0, files.writes)
            }
        }
    }

    @Test fun existingArchivesAndNewFilesCannotAliasEitherControlDocument() {
        for (alias in listOf("primary", "secondary")) {
            withFiles { context, files ->
                files.backupAlias = alias
                assertThrows(IOException::class.java) {
                    EmulatorSafVault.applySecondaryProfile(context, tree, spec, "new")
                }
                assertEquals(0, files.writes)
                files.backupAlias = null
                files.createdAlias = alias
                assertThrows(IOException::class.java) {
                    EmulatorSafVault.applyAndMakeDefaultWithBackup(context, tree, spec, "new", "primary")
                }
                assertEquals(1, files.created.size)
                assertEquals(0, files.writes)
            }
        }
        withFiles { context, files ->
            files.hideSecondary = true
            files.createdAlias = "backup"
            assertThrows(IOException::class.java) {
                EmulatorSafVault.applySecondaryProfile(context, tree, spec, "new")
            }
            assertEquals(0, files.writes)
            assertArrayEquals(backupBytes, files.backup.readBytes())
        }
        withFiles { context, files ->
            files.hidePrimary = true
            files.createdAlias = "secondary"
            assertThrows(IOException::class.java) {
                EmulatorSafVault.rollbackFromBackup(context, tree, spec, backupPath)
            }
            assertEquals(0, files.writes)
        }
    }

    @Test fun inspectedSecondaryBackupPreservesRawBytesAndRejectsStaleTargets() = withFiles { context, files ->
        val raw = byteArrayOf(0, -1, 0, 13, 10)
        files.secondary.writeBytes(raw)
        val inspected = EmulatorSafVault.inspectSecondary(context, tree, spec)
        assertTrue(inspected.primaryExists)
        assertArrayEquals(raw, inspected.existingBytes)
        assertEquals(raw.toString(Charsets.UTF_8), inspected.existingText)
        val hash = inspected.existingSha256
        val path = EmulatorSafVault.backupSecondary(context, tree, spec, hash)
        assertTrue(path.endsWith("-$hash-${spec.secondaryRelPath.last()}.bak"))
        assertArrayEquals(raw, files.archived(path))
        files.secondary.writeText("later user edit")
        assertThrows(IOException::class.java) { EmulatorSafVault.backupSecondary(context, tree, spec, hash) }
        assertThrows(IOException::class.java) {
            EmulatorSafVault.applySecondaryProfile(context, tree, spec, "new", inspectedSecondarySha256 = hash)
        }
        assertThrows(IOException::class.java) {
            EmulatorSafVault.applyAndMakeDefaultWithBackup(
                context, tree, spec, "new", "default", inspectedSecondarySha256 = hash,
            )
        }
        assertEquals("later user edit", files.secondary.readText())
        files.hideSecondary = true
        assertFalse(EmulatorSafVault.inspectSecondary(context, tree, spec).primaryExists)
        assertThrows(IOException::class.java) { EmulatorSafVault.backupSecondary(context, tree, spec, "") }
        assertEquals(1, files.writes)
    }

    @Test fun unsafeIniEncodingBlocksMergeButAllowsSecondaryAndRawRestore() = withFiles { context, files ->
        val malformed = "[GCPad2]\nName = ".toByteArray() + byteArrayOf(-61, 40)
        val nulPadded = "[GCPad2]\nName = user".toByteArray(Charsets.UTF_16LE)
        for (original in listOf(malformed, nulPadded)) {
            files.active.writeBytes(original)
            val snapshot = EmulatorSafVault.inspectReadOnly(context, tree, spec)
            assertEquals(MappingOrigin.USER_CUSTOMIZED, snapshot.origin)
            assertFalse(snapshot.canMergeText)
            assertThrows(IOException::class.java) {
                EmulatorSafVault.applyAndMakeDefaultWithBackup(
                    context, tree, spec, "alternate", "[GCPad1]\n", inspectedSha256 = snapshot.existingSha256,
                ) { _, _ -> error("Unsafe merge reached the checkpoint") }
            }
            assertArrayEquals(original, files.active.readBytes())
            assertEquals(0, files.writes)
            assertTrue(files.created.isEmpty())
        }
        EmulatorSafVault.applySecondaryProfile(context, tree, spec, "alternate")
        assertArrayEquals(nulPadded, files.active.readBytes())
        assertEquals("alternate", files.secondary.readText())
        assertTrue(EmulatorSafVault.rollbackFromBackup(context, tree, spec, backupPath))
        assertArrayEquals(backupBytes, files.active.readBytes())
        files.active.writeText("[GCPad2]\nName = \uFFFD\n")
        assertTrue(EmulatorSafVault.inspectReadOnly(context, tree, spec).canMergeText)
    }

    @Test fun primaryCheckpointCanStopBothChangesAfterTheOriginalIsVerified() = withFiles { context, files ->
        val original = files.active.readBytes()
        val secondary = files.secondary.readBytes()
        val active = "[GCPad1]\nButtons/A = new\n"
        val intended = EmulatorMappingProfiles.mergeIntoExistingConfig(spec.id, files.active.readText(), active)
        val interrupted = IOException("Synthetic checkpoint failure")
        val thrown = assertThrows(IOException::class.java) {
            EmulatorSafVault.applyAndMakeDefaultWithBackup(context, tree, spec, "new", active) { path, digest ->
                assertArrayEquals(original, files.archived(requireNotNull(path)))
                assertEquals(EmulatorSafVault.sha256Hex(intended.toByteArray()), digest)
                throw interrupted
            }
        }
        assertSame(interrupted, thrown)
        assertEquals(1, files.writes)
        assertArrayEquals(original, files.active.readBytes())
        assertArrayEquals(secondary, files.secondary.readBytes())
    }

    @Test fun absentPrimaryStillCheckpointsAndRechecksSecondaryBeforeWriting() = withFiles { context, files ->
        files.hidePrimary = true
        val old = EmulatorSafVault.inspectSecondary(context, tree, spec)
        assertThrows(IOException::class.java) {
            EmulatorSafVault.applyAndMakeDefaultWithBackup(
                context, tree, spec, "new", "active", inspectedSha256 = "",
                inspectedSecondarySha256 = old.existingSha256,
            ) { path, digest ->
                assertNull(path)
                assertEquals(EmulatorSafVault.sha256Hex("active".toByteArray()), digest)
                files.secondary.writeText("new external edit")
            }
        }
        assertEquals("new external edit", files.secondary.readText())
        assertEquals(0, files.writes)
        assertTrue(files.created.isEmpty())
    }

    @Test fun inspectedRestoreCheckpointsTheDisplacedPrimaryAndProtectsTheSource() = withFiles { context, files ->
        val displaced = files.active.readBytes()
        val inspected = EmulatorSafVault.inspectReadOnly(context, tree, spec)
        val restored = EmulatorSafVault.rollbackFromBackup(
            context, tree, spec, backupPath, inspectedSha256 = inspected.existingSha256,
        ) { path, digest ->
            val saved = requireNotNull(path)
            assertTrue(EmulatorSafVault.matchesBackup(spec, saved, displaced))
            assertArrayEquals(displaced, files.archived(saved))
            assertArrayEquals(displaced, files.active.readBytes())
            assertEquals(EmulatorSafVault.sha256Hex(backupBytes), digest)
        }
        assertTrue(restored)
        assertEquals(2, files.writes)
        assertArrayEquals(backupBytes, files.active.readBytes())
        assertArrayEquals(backupBytes, files.backup.readBytes())
        assertThrows(IOException::class.java) {
            EmulatorSafVault.rollbackFromBackup(context, tree, spec, backupPath, inspected.existingSha256) { _, _ ->
                error("A stale primary must be rejected before the checkpoint")
            }
        }
        assertEquals(2, files.writes)
    }

    @Test fun cancellationAfterTruncationRestoresTheOriginalAndPropagates() = withFiles { _, files ->
        val original = files.active.readBytes()
        val cancelled = CancellationException("cancel after truncating")
        val thrown = assertThrows(CancellationException::class.java) {
            EmulatorSafVault.replaceVerified(original, byteArrayOf(1, 2, 3)) { bytes ->
                files.active.outputStream().use {
                    if (!bytes.contentEquals(original)) {
                        it.write(bytes, 0, 1)
                        throw cancelled
                    }
                    it.write(bytes)
                }
                files.active.readBytes()
            }
        }
        assertSame(cancelled, thrown)
        assertArrayEquals(original, files.active.readBytes())
    }
}
