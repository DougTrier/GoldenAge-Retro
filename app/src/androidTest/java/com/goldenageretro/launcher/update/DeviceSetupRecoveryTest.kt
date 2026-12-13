/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.saveUpdatePreference
import com.goldenageretro.launcher.setup.SetupProfileTarget
import com.goldenageretro.launcher.setup.nextSetupProfile
import com.goldenageretro.launcher.setup.restoredSetupProfiles
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Each case reopens the real store over a unique private preference file. Tree URIs are identifiers only. */
@RunWith(AndroidJUnit4::class)
class DeviceSetupRecoveryTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val privateName = "setup-recovery-" + UUID.randomUUID()
    private val file = real.getSharedPreferences(privateName, Context.MODE_PRIVATE)
    private val pkg = real.packageName
    private val first = DocumentsContract.buildTreeDocumentUri("test.provider", "first")
    private val second = DocumentsContract.buildTreeDocumentUri("test.provider", "second")
    private val primary = "a".repeat(64)
    private val secondary = "b".repeat(64)
    private val restored = "c".repeat(64)

    private enum class Fault { NONE, REJECT_COMMIT, LOSE_REPLY }
    private var next = Fault.NONE
    private val context = object : ContextWrapper(real) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = object : SharedPreferences by file {
            override fun edit(): SharedPreferences.Editor {
                val delegate = file.edit()
                return object : SharedPreferences.Editor by delegate {
                    override fun commit(): Boolean {
                        val fault = next
                        next = Fault.NONE
                        if (fault == Fault.REJECT_COMMIT) return false
                        return delegate.commit() && fault != Fault.LOSE_REPLY
                    }
                }
            }
        }
    }

    @After fun dispose() { real.deleteSharedPreferences(privateName) }
    private fun store() = DeviceSetupStore(context) { target ->
        if (target == pkg) real.packageManager.getPackageInfo(pkg, 0).firstInstallTime else 1234L
    }
    private fun read() = store().recordFor(pkg)
    private fun save(tree: Uri, path: String?, edited: Boolean = false, pending: Boolean = false) =
        store().saveMapping(pkg, tree, "Pad", ControllerFaceLayout.XBOX, false, path,
            primarySha256 = primary, secondarySha256 = secondary, edited = edited, pending = pending)

    @Test fun checkpointRetainsInstallationsAcrossStepsAndReorderedDiscoveryWithoutStoringNames() {
        val psp = SetupProfileTarget(EmulatorMappingProfiles.ALL_SPECS.single { it.id == "ppsspp" }, 12345678910L)
        val flycast = SetupProfileTarget(EmulatorMappingProfiles.ALL_SPECS.single { it.id == "flycast" }, 12345678910L)
        val prior = SetupResumeCheckpoint("CONTROLS", false, 1, listOf(psp.identity))
        store().saveResumeCheckpoint(prior)
        assertEquals(prior, store().pendingResumeCheckpoint())
        val raw = checkNotNull(file.getString("setup_resume_checkpoint", null))
        assertFalse(raw.contains(psp.spec.packageName))
        assertFalse(raw.contains(psp.installedAt.toString()))
        assertTrue(raw.contains(psp.identity))

        // Opening the installer before discovery completes must not clear or advance the pending target.
        store().saveResumeCheckpoint(SetupResumeCheckpoint("EMULATORS", true, 1))
        val restored = checkNotNull(store().pendingResumeCheckpoint())
        assertEquals(prior.copy(stepName = "EMULATORS", getMoreOpen = true), restored)
        val handled = checkNotNull(restoredSetupProfiles(restored, null))
        assertEquals(1, nextSetupProfile(listOf(psp, flycast), handled))
        assertEquals(0, nextSetupProfile(listOf(flycast), handled))
        assertEquals(0, nextSetupProfile(listOf(flycast, psp), handled))
        assertEquals(0, nextSetupProfile(listOf(psp.copy(installedAt = psp.installedAt + 1)), handled))
        store().clearResumeCheckpoint()
        assertNull(store().pendingResumeCheckpoint())
    }

    @Test fun legacyCheckpointMigratesOnlyAfterDiscoveryAndNeverReusesTheIndexForNewTargets() {
        val legacy = """{"stepName":"CONTROLS","getMoreOpen":false,"controlTargetIndex":1}"""
        assertTrue(file.edit().putString("setup_resume_checkpoint", legacy).commit())
        val checkpoint = checkNotNull(store().pendingResumeCheckpoint())
        assertEquals(SetupResumeCheckpoint("CONTROLS", false, 1), checkpoint)
        assertNull(restoredSetupProfiles(checkpoint, null))
        val profiles = EmulatorMappingProfiles.ALL_SPECS.take(2).map { SetupProfileTarget(it, 1234L) }
        val completed = checkNotNull(restoredSetupProfiles(checkpoint, profiles))
        assertEquals(listOf(profiles.first().identity), completed)
        store().saveResumeCheckpoint(checkpoint.copy(handledProfiles = completed))
        val fresh = restoredSetupProfiles(store().pendingResumeCheckpoint(), profiles.reversed())
        assertEquals(completed, fresh)
        assertEquals(0, nextSetupProfile(profiles.reversed(), checkNotNull(fresh)))

        // Explicitly empty and damaged identity lists both offer the first profile, despite an older index.
        val oversized = JSONArray(List(MAX_HANDLED_PROFILES + 1) { profiles.first().identity })
        for (input in listOf(JSONArray(), JSONArray().put("bogus"), oversized, false)) {
            val damaged = JSONObject(legacy).put("handledProfiles", input)
            assertTrue(file.edit().putString("setup_resume_checkpoint", damaged.toString()).commit())
            val retry = restoredSetupProfiles(store().pendingResumeCheckpoint(), profiles)
            assertEquals(emptyList<String>(), retry)
        }
    }

    @Test fun missingOrReinstalledTargetCannotInheritAStagedPlan() {
        var installation = 1234L
        val guarded = DeviceSetupStore(context) { installation }
        val plan = guarded.saveMapping(pkg, first, null, ControllerFaceLayout.XBOX, false, "original",
            primarySha256 = primary, secondarySha256 = secondary, pending = true, expectedInstalledAt = installation)
        for (changed in listOf(0L, 5678L)) {
            installation = changed
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                guarded.stageRestore(pkg, first, null, restored, expectedInstalledAt = plan.mappedFirstInstallTime)
            }
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
                guarded.saveMapping(pkg, first, null, ControllerFaceLayout.XBOX, false, null,
                    expectedInstalledAt = plan.mappedFirstInstallTime)
            }
            assertThrows(DeviceSetupStore.InstallationChanged::class.java) { guarded.finishControls(plan, first) }
            assertEquals(plan, read())
        }
    }

    @Test fun pendingSecondaryMappingKeepsAbsentPrimaryAndMergesLaterPolicyChanges() {
        val dialog = store()
        val plan = store().saveMapping(pkg, first, null, ControllerFaceLayout.XBOX, true, null,
            primarySha256 = "", secondarySha256 = secondary, pending = true)
        assertTrue(plan.controlsPending && plan.mappedSecondaryOnly)
        assertEquals(plan, read())
        assertEquals("", read().primarySha256)
        assertEquals(secondary, read().secondarySha256)
        assertTrue(plan.mappedFirstInstallTime > 0L)
        assertEquals(EmulatorMappingStatus.DONT_ASK_AGAIN,
            DeviceSetupDecisions.effectiveMappingStatus(read(), plan.mappedFirstInstallTime, true))
        assertFalse(DeviceSetupDecisions.needsLayoutUpdate(read(), ControllerFaceLayout.NINTENDO, true))
        assertEquals(ControlsOperation.WRONG_FOLDER, DeviceSetupDecisions.controlsOperation(
            read(), false, store().savedSafTreeUri(pkg), second.toString(), false))
        val latest = dialog.updateRecord(pkg) {
            assertEquals(plan, it)
            it.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN, dismissedUpdateVersion = "3.1")
        }
        val done = store().finishControls(plan, first)
        assertEquals(latest.copy(controlsPending = false), done)
        assertEquals(done, read())
        assertTrue(DeviceSetupDecisions.needsLayoutUpdate(read(), ControllerFaceLayout.NINTENDO, true))
    }

    @Test fun restoreKeepsItsSourceUntilCompletionThenRotatesDisplacedEdits() {
        save(first, "A")
        save(first, "B", edited = true)
        val plan = store().stageRestore(pkg, first, "C", restored)
        assertEquals(plan, read())
        assertTrue(plan.controlsPending)
        assertEquals(EmulatorMappingStatus.DONT_ASK_AGAIN, plan.mappingStatus)
        assertEquals("A", read().lastBackupRelPath)
        assertEquals("B", read().lastEditedBackupRelPath)
        assertEquals("C", read().pendingDisplacedBackupRelPath)
        assertEquals(restored, plan.primarySha256)
        assertNull(plan.secondarySha256)
        val retry = store().stageRestore(pkg, first, null, restored)
        assertEquals(plan, retry)
        store().finishControls(retry, first)
        val rotated = plan.copy(controlsPending = false, lastEditedBackupRelPath = "C",
            pendingDisplacedBackupRelPath = null)
        assertEquals(rotated, read())
        val again = store().stageRestore(pkg, first, null, primary)
        store().finishControls(again, first)
        assertEquals(rotated.copy(primarySha256 = primary), read())
    }

    @Test fun firstRestoreRetryKeepsTheDisplacedEditOverAPartialWrite() {
        save(first, "original")
        val interrupted = store().stageRestore(pkg, first, "user edit", restored)
        assertNull(interrupted.lastEditedBackupRelPath)
        assertEquals("user edit", read().pendingDisplacedBackupRelPath)

        // The provider truncated the active file. A retry has independently archived the remaining bytes.
        val retry = store().stageRestore(pkg, first, "partial write", restored)
        assertEquals(interrupted, retry)
        assertEquals(retry, read())
        store().finishControls(retry, first)
        assertEquals("original", read().lastBackupRelPath)
        assertEquals("user edit", read().lastEditedBackupRelPath)
        assertNull(read().pendingDisplacedBackupRelPath)

        // Once complete, a later reviewed change can rotate the saved edits again.
        val later = store().stageRestore(pkg, first, "later edit", primary)
        store().finishControls(later, first)
        assertEquals("later edit", read().lastEditedBackupRelPath)
    }

    @Test fun reapplyingAfterInterruptedRestoreKeepsTheFirstDisplacedEdit() {
        save(first, "original")
        val interrupted = store().stageRestore(pkg, first, "user edit", restored)
        assertNull(interrupted.lastEditedBackupRelPath)
        next = Fault.REJECT_COMMIT
        assertThrows(IOException::class.java) { save(first, "partial write", edited = true, pending = true) }
        assertEquals(interrupted, read())

        val retry = save(first, "reviewed intervening file", edited = true, pending = true)
        assertEquals("user edit", read().lastEditedBackupRelPath)
        assertNull(read().pendingDisplacedBackupRelPath)
        store().finishControls(retry, first)
        assertEquals("original", read().lastBackupRelPath)
        assertEquals("user edit", read().lastEditedBackupRelPath)
        assertEquals("later edit", save(first, "later edit", edited = true).lastEditedBackupRelPath)
    }

    @Test fun legacyRestoreClearsOnlyMappingWhenNoEditsWereDisplaced() {
        val legacy = """{"mappingStatus":"MAPPED","mappedLayout":"XBOX","mappedSecondaryOnly":true,
            "lastBackupRelPath":"original","updatePolicy":"DONT_ASK_AGAIN","dismissedUpdateVersion":"2.1"}"""
        assertTrue(file.edit().putString("emu_rec_$pkg", legacy).putString("saf_tree_$pkg", first.toString()).commit())
        val before = read()
        assertTrue(before.mappedSecondaryOnly)
        assertFalse(before.controlsPending)
        assertNull(before.primarySha256)
        assertNull(before.secondarySha256)
        assertNull(before.lastEditedBackupRelPath)
        assertNull(before.pendingDisplacedBackupRelPath)
        val plan = store().stageRestore(pkg, first, null, restored)
        assertEquals("original", read().lastBackupRelPath)
        store().finishControls(plan, first)
        assertEquals(EmulatorAutomationRecord(pkg, mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN,
            mappedFirstInstallTime = plan.mappedFirstInstallTime, controlsNeedFolderChoice = true,
            updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN, dismissedUpdateVersion = "2.1"), read())
        assertEquals(first.toString(), store().savedSafTreeUri(pkg))
        assertRestoreOnly(read(), plan.mappedFirstInstallTime)
    }

    private fun assertRestoreOnly(record: EmulatorAutomationRecord, install: Long) {
        assertEquals(install, record.mappedFirstInstallTime)
        assertTrue(record.controlsNeedFolderChoice)
        assertFalse(DeviceSetupDecisions.controlsBelongTo(record, install))
        assertTrue(DeviceSetupDecisions.controlsBelongTo(record, install, restore = true))
        assertFalse(DeviceSetupDecisions.controlsBelongTo(record, install + 1, restore = true))
    }

    @Test fun restoringWithoutEditsKeepsOnlyTheAlreadyConfirmedInstallationFolder() {
        val mapped = save(first, "original")
        val confirmed = store().stageRestore(pkg, first, null, restored)
        store().finishControls(confirmed, first)
        assertTrue(DeviceSetupDecisions.controlsBelongTo(read(), mapped.mappedFirstInstallTime))
        assertNull(read().lastBackupRelPath)

        save(first, "original")
        val replacement = mapped.mappedFirstInstallTime + 1
        val reinstalled = DeviceSetupStore(context) { replacement }
        val oldFolder = reinstalled.stageRestore(pkg, first, null, restored)
        assertRestoreOnly(read(), replacement)
        reinstalled.finishControls(oldFolder, first)
        assertNull(read().lastBackupRelPath)
        assertRestoreOnly(read(), replacement)
        reinstalled.saveMapping(pkg, second, "Pad", ControllerFaceLayout.XBOX, false, null)
        assertEquals(second.toString(), store().savedSafTreeUri(pkg))
        assertTrue(DeviceSetupDecisions.controlsBelongTo(read(), replacement))
        assertFalse(read().controlsNeedFolderChoice)
    }

    @Test fun interruptedRestoreAfterReinstallRetainsTheEditWithoutApprovingItsFolderForNewProfiles() {
        val mapped = save(first, "original")
        save(first, "previous edit", edited = true)
        val replacement = mapped.mappedFirstInstallTime + 1
        fun reopen() = DeviceSetupStore(context) { replacement }
        next = Fault.LOSE_REPLY
        assertThrows(IOException::class.java) { reopen().stageRestore(pkg, first, "displaced", restored) }
        val staged = read()
        assertTrue(staged.controlsPending)
        assertEquals("previous edit", staged.lastEditedBackupRelPath)
        assertEquals("displaced", staged.pendingDisplacedBackupRelPath)
        assertRestoreOnly(staged, replacement)
        val retry = reopen().stageRestore(pkg, first, "partial", restored)
        assertEquals(staged, retry)
        next = Fault.LOSE_REPLY
        assertThrows(IOException::class.java) { reopen().finishControls(retry, first) }
        val completed = read()
        assertFalse(completed.controlsPending)
        assertEquals("original", completed.lastBackupRelPath)
        assertEquals("displaced", completed.lastEditedBackupRelPath)
        assertNull(completed.pendingDisplacedBackupRelPath)
        assertRestoreOnly(completed, replacement)
        val backToEdits = reopen().stageRestore(pkg, first, null, primary)
        reopen().finishControls(backToEdits, first)
        assertRestoreOnly(read(), replacement)
        assertEquals("displaced", read().lastEditedBackupRelPath)
    }

    @Test fun legacyRestoreJournalWithoutAnApprovalBitCannotAuthorizeANewMapping() {
        val legacy = """{"mappingStatus":"DONT_ASK_AGAIN","mappedFirstInstallTime":1234,
            "mappedLayout":"","lastEditedBackupRelPath":"edit","lastBackupRelPath":"original"}"""
        assertTrue(file.edit().putString("emu_rec_$pkg", legacy).putString("saf_tree_$pkg", first.toString()).commit())
        assertRestoreOnly(read(), 1234L)
        val plan = DeviceSetupStore(context) { 1234L }.stageRestore(pkg, first, null, restored)
        DeviceSetupStore(context) { 1234L }.finishControls(plan, first)
        assertRestoreOnly(read(), 1234L)
        assertEquals("edit", read().lastEditedBackupRelPath)
    }

    @Test fun switchingTreesRecoversEachOriginalAndLatestEditIndependently() {
        save(first, "one")
        save(first, "one-edited", edited = true)
        save(second, "two")
        assertNull(read().lastEditedBackupRelPath)
        save(second, "two-edited", edited = true)
        for ((tree, path) in listOf(first to "one", second to "two", first to "one")) {
            save(tree, "intermediate")
            assertEquals(tree.toString(), store().savedSafTreeUri(pkg))
            assertEquals(path, read().lastBackupRelPath)
            assertEquals("$path-edited", read().lastEditedBackupRelPath)
        }
    }

    @Test fun flycastControllersInOneTreeKeepSeparateOriginalsEditsDigestsAndCurrentPolicy() {
        val emulator = "com.flycast.emulator"
        val a = "mappings/Android_A.cfg"
        val b = "mappings/Android_B.cfg"
        fun map(path: String, backup: String, edited: Boolean = false) = store().saveMapping(
            emulator, first, "Pad", ControllerFaceLayout.XBOX, false, backup,
            primarySha256 = if (path == a) primary else restored, secondarySha256 = secondary, edited = edited,
            controlsPrimaryPath = path,
        )
        map(a, "original A")
        val recordedA = map(a, "latest A", edited = true)
        val firstB = map(b, "original B")
        assertEquals("original B", firstB.lastBackupRelPath)
        assertNull(firstB.lastEditedBackupRelPath)
        map(b, "latest B", edited = true)
        val current = store().updateRecord(emulator) { it.copy(dismissedUpdateVersion = "42") }
        val prior = store().recordForDestination(emulator, first, a)
        assertEquals(recordedA.copy(dismissedUpdateVersion = "42"), prior)
        assertEquals(current, store().recordFor(emulator))
        assertNull(store().recordForDestination(emulator, second, a).lastBackupRelPath)
        assertNull(store().recordForDestination(emulator, first, a.replace("A.cfg", "a.cfg")).lastBackupRelPath)
        assertEquals(prior, map(a, "intermediate A"))
        assertEquals(current, map(b, "intermediate B"))
        val restore = store().stageRestore(emulator, first, "new B edit", primary)
        assertEquals(b, restore.controlsPrimaryPath)
        assertThrows(IllegalStateException::class.java) { map(a, "wrong path") }
        assertEquals(restore, store().recordFor(emulator))
        store().finishControls(restore, first)
        assertEquals(prior, map(a, "ignored"))
        assertEquals("new B edit", store().recordForDestination(emulator, first, b).lastEditedBackupRelPath)
    }

    @Test fun canonicalPspReceiptIsNeverUsedForTheOtherControlsIniInTheSameTree() {
        val emulator = "org.ppsspp.ppsspp"
        val parent = "PSP/SYSTEM/controls.ini"
        val rooted = "SYSTEM/controls.ini"
        fun map(path: String?, backup: String, edited: Boolean = false) = store().saveMapping(
            emulator, first, "Pad", ControllerFaceLayout.XBOX, false, backup, edited = edited,
            controlsPrimaryPath = path,
        )
        map(null, "legacy original")
        val legacy = map(null, "legacy edit", edited = true)
        assertEquals(legacy, store().recordForDestination(emulator, first, parent))
        assertNull(store().recordForDestination(emulator, first, rooted).lastBackupRelPath)
        val atRoot = map(rooted, "rooted original")
        assertEquals("rooted original", atRoot.lastBackupRelPath)
        assertNull(atRoot.lastEditedBackupRelPath)
        val restoring = store().stageRestore(emulator, first, null, primary)
        assertEquals(rooted, store().finishControls(restoring, first).controlsPrimaryPath)
        assertNull(store().recordFor(emulator).lastBackupRelPath)
        assertEquals(legacy, store().recordForDestination(emulator, first, parent))
        assertEquals(legacy.copy(controlsPrimaryPath = parent), map(parent, "intermediate"))
    }

    @Test fun legacyInactiveBackupKeysStayCanonicalAcrossFailedAndRetriedSwitches() {
        val emulator = "org.ppsspp.ppssppgold"
        val parent = "PSP/SYSTEM/controls.ini"
        val rooted = "SYSTEM/controls.ini"
        val originalKey = "inactive_backup:$emulator:$first"
        val editedKey = "edited_backup:$emulator:$first"
        assertTrue(file.edit().putString(originalKey, "legacy").putString(editedKey, "edit").commit())
        fun map(path: String) = store().saveMapping(
            emulator, first, null, ControllerFaceLayout.XBOX, false, "new", controlsPrimaryPath = path,
        )
        val active = map(rooted)
        assertEquals("new", active.lastBackupRelPath)
        assertNull(active.lastEditedBackupRelPath)
        next = Fault.REJECT_COMMIT
        assertThrows(IOException::class.java) { map(parent) }
        assertEquals(active, store().recordFor(emulator))
        assertTrue(file.contains(originalKey) && file.contains(editedKey))
        val legacy = map(parent)
        assertEquals("legacy", legacy.lastBackupRelPath)
        assertEquals("edit", legacy.lastEditedBackupRelPath)
        assertFalse(file.contains(originalKey) || file.contains(editedKey))
        assertEquals(active, map(rooted))
        assertEquals(legacy, map(parent))
    }

    @Test fun unrelatedSupersededAndRepeatedCompletionsCannotClearPendingWork() {
        val original = save(first, "original", pending = true)
        assertThrows(IllegalStateException::class.java) { store().stageRestore(pkg, second, null, restored) }
        assertThrows(IllegalStateException::class.java) { store().finishControls(original, second) }
        assertThrows(IllegalArgumentException::class.java) {
            store().updateRecord(pkg) { it.copy(packageName = "other") }
        }
        assertEquals(original, read())
        val current = save(first, "later", edited = true, pending = true)
        assertThrows(IllegalStateException::class.java) { store().finishControls(original, first) }
        assertEquals(current, read())
        val done = store().finishControls(current, first)
        assertThrows(IllegalStateException::class.java) { store().finishControls(current, first) }
        assertEquals(done, read())
    }

    @Test fun rejectedPrewriteStopsMappingOrRestoreAndFailedCompletionRemainsRecoverable() {
        next = Fault.REJECT_COMMIT
        assertThrows(IOException::class.java) { save(first, "original", pending = true) }
        assertNull(store().savedSafTreeUri(pkg))
        assertEquals(EmulatorAutomationRecord(pkg), read())
        val active = save(first, "original")
        next = Fault.REJECT_COMMIT
        assertThrows(IOException::class.java) { store().stageRestore(pkg, first, null, restored) }
        assertEquals(active, read())
        val plan = store().stageRestore(pkg, first, null, restored)
        next = Fault.REJECT_COMMIT
        assertThrows(IOException::class.java) { store().finishControls(plan, first) }
        assertEquals(plan, read())
        store().finishControls(read(), first)
        assertFalse(read().controlsPending)
    }

    @Test fun manageReportsFailureAndCanRetryTheSamePreference() = runBlocking {
        val before = save(first, "active")
        next = Fault.REJECT_COMMIT
        assertNull(saveUpdatePreference(store(), pkg, before.updatePolicy))
        assertEquals(before, read())
        val after = saveUpdatePreference(store(), pkg, before.updatePolicy)
        assertEquals(before.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN), after)
        assertEquals(after, read())
    }

    @Test fun policyCommitMustBeAcknowledgedAndAnIdenticalRetryReachesDisk() {
        val plan = save(first, "original", pending = true)
        fun setPolicy() = store().updateRecord(pkg) { it.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN) }
        fun id() = JSONObject(requireNotNull(file.getString("emu_rec_$pkg", null))).getString("controlsWriteId")
        next = Fault.REJECT_COMMIT
        assertThrows(IOException::class.java) { setPolicy() }
        assertEquals(plan, read())
        next = Fault.LOSE_REPLY
        assertThrows(IOException::class.java) { setPolicy() }
        val lost = id()
        val changed = setPolicy()
        assertNotEquals(lost, id())
        assertEquals(plan.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN), changed)
        assertEquals(first.toString(), store().savedSafTreeUri(pkg))
        assertEquals(changed.copy(controlsPending = false), store().finishControls(plan, first))
    }

    @Test fun identicalRetryAfterLostCommitReplyForcesAnotherWrite() {
        fun writeId() = JSONObject(requireNotNull(file.getString("emu_rec_$pkg", null))).getString("controlsWriteId")
        next = Fault.LOSE_REPLY
        assertThrows(IOException::class.java) { save(first, "original", pending = true) }
        val cached = read()
        assertTrue(cached.controlsPending)
        val id = writeId()
        assertEquals(cached, save(first, "original", pending = true))
        assertNotEquals(id, writeId())
    }
}
