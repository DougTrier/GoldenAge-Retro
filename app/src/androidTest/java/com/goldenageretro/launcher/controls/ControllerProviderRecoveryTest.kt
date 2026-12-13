/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.launch.manageControls
import com.goldenageretro.launcher.setup.hasPersistedControlsAccess
import com.goldenageretro.launcher.setup.reapplySavedEmulatorsToLayout
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Operator only. The picker must grant the exact new, empty Documents subfolder whose random
 * suffix was passed to the test. Never select an emulator folder. No ROMs or installed emulators
 * are needed. Each stop phase waits for the operator to stop the isolated app at a commit boundary.
 */
@RunWith(AndroidJUnit4::class)
class ControllerProviderRecoveryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val args = InstrumentationRegistry.getArguments()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val spec = EmulatorMappingProfiles.TIER_2_SPECS.single { it.id == "ppsspp" }
    private val layout = ControllerFaceLayout.XBOX
    // The same synthetic install survives each operator-requested stop, including the wrapped receipt writer.
    private val installedAt = 1_700_000_000_000L
    private fun testStore(owner: Context = context, reported: Long = installedAt) =
        DeviceSetupStore(owner, readInstallTime = { if (it == spec.packageName) reported else 0L })
    private val authority = "com.android.externalstorage.documents"
    private val slug = args.getString("recoveryId").orEmpty()
    private val id = "primary:Documents/GAR-Audit-$slug"
    private val tree = DocumentsContract.buildTreeDocumentUri(authority, id)
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    private val active = DocumentsContract.buildDocumentUriUsingTree(tree, "$id/PSP/SYSTEM/controls.ini")
    private val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val original = "[ControlMapping]\r\nCross = 10-96\r\n[Other]\r\nValue = 7\r\n"
    private val earlier = original.replace("10-96", "10-98")
    private val later = original.replace("10-96", "10-99")
    private fun read() =
        checkNotNull(context.contentResolver.openInputStream(active)).bufferedReader().use { it.readText() }
    private fun edit(text: String) {
        checkNotNull(context.contentResolver.openOutputStream(active, "wt")).use { it.write(text.toByteArray()) }
        assertEquals(text, read())
    }

    @Test fun selectedTreeAndProcessRecovery() {
        assumeTrue(args.containsKey("recoveryId"))
        check(context.packageName == "com.goldenageretro.launcher.proof")
        check(slug.matches(Regex("[a-f0-9]{32}")))
        val phase = args.getString("recoveryPhase")
        if (phase == "grant") return chooseAndPrepare()
        check(context.hasPersistedControlsAccess(tree))
        val store = testStore()
        check(store.savedSafTreeUri(spec.packageName) == tree.toString())
        when (phase) {
            "stopPartial" -> stopPartial(store)
            "finishPartial" -> finishPartial(store)
            "stopApply" -> stopApply()
            "stopRestore" -> stopRestore(store)
            "finish" -> finish(store)
            else -> error("Unsupported recovery phase")
        }
    }

    private fun chooseAndPrepare() {
        val latch = CountDownLatch(1)
        var result: Intent? = null
        ui.activityRule.scenario.onActivity { activity ->
            activity.activityResultRegistry.register(
                "test-controls", ActivityResultContracts.StartActivityForResult(),
            ) {
                if (it.resultCode == Activity.RESULT_OK) result = it.data
                latch.countDown()
            }.launch(EmulatorMappingProfiles.buildDirectJumpSafIntent(spec).apply {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(authority, id))
            })
        }
        check(latch.await(180, TimeUnit.SECONDS))
        val picked = checkNotNull(result)
        check(picked.data == tree) { "Select only the new audit subfolder" }
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        checkNotNull(resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null))
            .use { check(it.count == 0 && !it.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) }
        check(!context.hasPersistedControlsAccess(tree))
        fun create(parent: Uri, type: String, name: String) =
            checkNotNull(DocumentsContract.createDocument(resolver, parent, type, name))
        val psp = create(root, DocumentsContract.Document.MIME_TYPE_DIR, "PSP")
        val system = create(psp, DocumentsContract.Document.MIME_TYPE_DIR, "SYSTEM")
        assertThrows(EmulatorSafVault.MissingProfileFolder::class.java) {
            EmulatorSafVault.requireProfileFolder(context, tree, spec)
        }
        check(create(system, "application/octet-stream", "controls.ini") == active)
        EmulatorSafVault.requireProfileFolder(context, tree, spec)
        edit(original)
        val store = testStore()
        check(store.savedSafTreeUri(spec.packageName) == null)
        val hash = EmulatorSafVault.inspectReadOnly(context, tree, spec).existingSha256
        val initial = ControllerDelivery.reviewPspWrite(context, store, spec, tree, null, layout, hash,
            expectedInstalledAt = installedAt)
        checkStalePicker(picked, hash, initial)
        assertEquals(initial, assertThrows(ReviewControls::class.java) {
            ControllerDelivery.apply(context, store, spec, tree, null, layout, false, hash,
                pickedFlags = picked.flags, expectedInstalledAt = installedAt)
        }.review)
        assertFalse(context.hasPersistedControlsAccess(tree))
        edit(earlier)
        assertThrows(IOException::class.java) {
            ControllerDelivery.apply(context, store, spec, tree, null, layout, false, hash, initial,
                pickedFlags = picked.flags, expectedInstalledAt = installedAt)
        }
        assertFalse(context.hasPersistedControlsAccess(tree))
        assertEquals(earlier, read())
        edit(original)
        assertEquals(original, read())
        assertNull(store.savedSafTreeUri(spec.packageName))
        val current = ControllerDelivery.reviewPspWrite(context, store, spec, tree, null, layout, hash,
            expectedInstalledAt = installedAt)
        ControllerDelivery.apply(context, store, spec, tree, null, layout, false, hash, current,
            pickedFlags = picked.flags, expectedInstalledAt = installedAt)
        assertTrue(context.hasPersistedControlsAccess(tree))
        check(read() != original && read().contains("Value = 7"))
        assertEquals(ControllerAction.APPLY, review(store).action)
        edit(earlier)
        reapplySavedEmulatorsToLayout(context, store, listOf(spec), null, ControllerFaceLayout.NINTENDO)
        assertEquals(earlier, read())
        val stale = review(store)
        edit(later)
        assertThrows(IOException::class.java) {
            ControllerDelivery.apply(context, store, spec, tree, null, layout, false, approval = stale,
                expectedInstalledAt = installedAt)
        }
        assertEquals(later, read())
        edit(earlier)
    }

    private fun checkStalePicker(picked: Intent, hash: String, approval: ControllerReview) {
        val resolver = context.contentResolver
        check(resolver.persistedUriPermissions.none { it.uri == tree })
        for (replacement in listOf(0L, installedAt + 1)) {
            val changed = testStore(reported = replacement)
            val before = changed.recordFor(spec.packageName)
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                ControllerDelivery.apply(context, changed, spec, tree, null, layout, false, hash, approval,
                    pickedFlags = picked.flags, expectedInstalledAt = installedAt)
            }
            assertTrue(resolver.persistedUriPermissions.none { it.uri == tree })
            assertEquals(original, read())
            assertNull(changed.savedSafTreeUri(spec.packageName))
            assertEquals(before, changed.recordFor(spec.packageName))
        }
    }

    private fun review(store: DeviceSetupStore): ControllerReview = assertThrows(ReviewControls::class.java) {
        ControllerDelivery.apply(context, store, spec, tree, null, layout, false, expectedInstalledAt = installedAt)
    }.review

    private fun restoreChoice(store: DeviceSetupStore, latest: Boolean): ControllerReview =
        assertThrows(ReviewControls::class.java) {
            ControllerDelivery.restore(context, store, spec, tree, latest, null, expectedInstalledAt = installedAt)
        }.review

    private fun stopApply() {
        assertEquals(earlier, read())
        val gate = stopAtReceipt(afterFileWrite = true)
        ControllerDelivery.apply(context, gate, spec, tree, null, layout, false, approval = review(gate),
            expectedInstalledAt = installedAt)
        error("Expected an external process stop")
    }

    /** First restore of an external edit. Stop with a prefix of the original on the real SAF provider. */
    private fun stopPartial(store: DeviceSetupStore) {
        assertEquals(earlier, read())
        assertNull(store.recordFor(spec.packageName).lastEditedBackupRelPath)
        val gate = stopAtReceipt(afterFileWrite = false, partial = true)
        ControllerDelivery.restore(context, gate, spec, tree, false, restoreChoice(gate, false),
            expectedInstalledAt = installedAt)
        error("Expected an external process stop")
    }

    private fun finishPartial(store: DeviceSetupStore) {
        val interrupted = ControllerDelivery.recover(context, store, spec)
        check(interrupted.controlsPending)
        val saved = checkNotNull(interrupted.pendingDisplacedBackupRelPath)
        assertEquals(original.take(8), read())
        val originalReview = restoreChoice(store, false)
        assertTrue(ControllerDelivery.restore(context, store, spec, tree, false, originalReview,
            expectedInstalledAt = installedAt))
        assertEquals(original, read())
        assertEquals(saved, store.recordFor(spec.packageName).lastEditedBackupRelPath)
        val editsReview = restoreChoice(store, true)
        assertTrue(ControllerDelivery.restore(context, store, spec, tree, true, editsReview,
            expectedInstalledAt = installedAt))
        assertEquals(earlier, read())
        assertFalse(store.recordFor(spec.packageName).controlsPending)
        context.contentResolver.releasePersistableUriPermission(tree, flags)
        assertFalse(context.hasPersistedControlsAccess(tree))
    }

    private fun stopRestore(store: DeviceSetupStore) {
        check(store.recordFor(spec.packageName).controlsPending)
        val applied = ControllerDelivery.recover(context, store, spec)
        check(!applied.controlsPending && applied.mappingStatus == EmulatorMappingStatus.MAPPED)
        checkNotNull(applied.lastEditedBackupRelPath)
        check(read() != earlier && read().contains("Value = 7"))
        edit(later)
        val gate = stopAtReceipt(afterFileWrite = false)
        ControllerDelivery.restore(context, gate, spec, tree, true, restoreChoice(gate, true),
            expectedInstalledAt = installedAt)
        error("Expected an external process stop")
    }

    private fun finish(store: DeviceSetupStore) {
        val staged = ControllerDelivery.recover(context, store, spec)
        check(staged.controlsPending && staged.pendingDisplacedBackupRelPath != null)
        assertEquals(later, read())
        val choices = listOf(
            true to earlier, true to later, true to earlier, false to original, false to original,
            true to earlier, false to original,
        )
        for ((latest, expected) in choices) {
            val request = restoreChoice(store, latest)
            assertTrue(ControllerDelivery.restore(context, store, spec, tree, latest, request,
                expectedInstalledAt = installedAt))
            assertEquals(expected, read())
            assertFalse(store.recordFor(spec.packageName).controlsPending)
        }
        try {
            recoverAfterReinstall()
        } finally {
            context.contentResolver.releasePersistableUriPermission(tree, flags)
        }
        assertFalse(context.hasPersistedControlsAccess(tree))
        assertNull(manageControls(context, store, spec, ControllerAction.ORIGINAL, null, installedAt))
    }

    /** Recreate a lost restore receipt over the already verified original. No new provider write or grant. */
    private fun recoverAfterReinstall() {
        val replacement = installedAt + 1
        val store = testStore(reported = replacement)
        val prior = store.recordFor(spec.packageName)
        val edit = checkNotNull(prior.lastEditedBackupRelPath)
        val digest = EmulatorSafVault.sha256Hex(original.toByteArray())
        assertEquals(digest, prior.primarySha256)
        store.stageRestore(spec.packageName, tree, null, digest, replacement)
        val reopened = testStore(reported = replacement)
        val recovered = ControllerDelivery.recover(context, reopened, spec)
        assertFalse(recovered.controlsPending)
        assertTrue(recovered.controlsNeedFolderChoice)
        assertEquals(edit, recovered.lastEditedBackupRelPath)
        assertEquals(prior.lastBackupRelPath, recovered.lastBackupRelPath)
        val review = assertThrows(ReviewControls::class.java) {
            manageControls(context, reopened, spec, ControllerAction.LATEST, null, replacement)
        }.review
        assertEquals(ControllerAction.LATEST, review.action)
        assertEquals(replacement, review.installedAt)
        for (action in listOf(ControllerAction.APPLY, ControllerAction.SECONDARY)) {
            assertNull(manageControls(context, reopened, spec, action, null, replacement))
        }
        assertEquals(recovered, reopened.recordFor(spec.packageName))
        assertEquals(original, read())
    }

    /** The first commit stages both backup references. The second follows the verified output. */
    private fun stopAtReceipt(afterFileWrite: Boolean, partial: Boolean = false): DeviceSetupStore {
        var ordinal = 0
        return testStore(object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                val prefs = context.getSharedPreferences(name, mode)
                return object : SharedPreferences by prefs {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = prefs.edit()
                        return object : SharedPreferences.Editor by editor {
                            override fun commit(): Boolean {
                                ordinal++
                                if (afterFileWrite && ordinal == 2) awaitStop("after-file")
                                val saved = editor.commit()
                                if (!afterFileWrite && ordinal == 1 && saved) {
                                    if (partial) {
                                        // Use the disposable tree only. It belongs to this test's random slug.
                                        this@ControllerProviderRecoveryTest.edit(original.take(8))
                                        awaitStop("partial-file")
                                    }
                                    awaitStop("before-file")
                                }
                                return saved
                            }
                        }
                    }
                }
            }
        })
    }

    private fun awaitStop(stage: String): Nothing {
        Log.i("ControllerRecovery", "Ready $stage")
        CountDownLatch(1).await(90, TimeUnit.SECONDS)
        error("Timed out waiting for external stop")
    }
}
