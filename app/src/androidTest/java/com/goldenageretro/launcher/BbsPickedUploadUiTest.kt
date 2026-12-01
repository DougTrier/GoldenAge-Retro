/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.bbs.android.R as BbsR
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.RelayFileDisposition
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Real CallerFiles controls, actual system results and live public actor ownership; disposable proof pair only. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BbsPickedUploadUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var storage: AndroidBbsTestStorage.Lease? = null
    private val owners = mutableListOf<PickedUpload707Fixture>()
    private val controlLaunchers = mutableListOf<ActivityResultLauncher<Array<String>>>()
    private val granted = linkedSetOf<Uri>()
    private var epoch: String? = null
    private var cleanupEstablished = false
    private var methodFailure: Throwable? = null
    private var observationSequence = 0

    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "com.goldenageretro.launcher.proof") { "707 fresh proof pair required" }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "707 disposable AVD only" }
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                check(cleanupEstablished) { "707 UI cleanup unknown; host package/process retirement required" }
                PickedUpload707Fixture.await(10_000, "707 UI activity disposal before storage restoration") {
                    !AndroidBbs.inFront && AndroidBbs.call == null && !BbsCallService.running && BbsService.current == null
                }
                storage?.close()
            } catch (problem: Throwable) {
                val original = methodFailure
                if (original == null) throw problem
                if (original !== problem) original.addSuppressed(problem)
                Log.e(TAG, "707 UI outer cleanup ERROR", problem)
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test(timeout = 180_000)
    fun openingFilesRequestsRelayDirectoryWithoutFixturePrefetch() = ownedCase {
        val fixture = newOwner(requestAreas = false)
        assertTrue("721 no directory request at capability READY", fixture.call.view.areas.isEmpty())
        press(context.getString(R.string.bbs_tab))
        PickedUpload707Fixture.await(10_000, "721 real BBS home") { shown(text(BbsR.string.bbs_connect)) }
        press(text(BbsR.string.bbs_connect))
        PickedUpload707Fixture.await(10_000, "721 ordinary connected presentation") {
            shown(text(BbsR.string.bbs_call_connected), true)
        }
        assertTrue("721 chat presentation did not fetch directory", fixture.call.view.areas.isEmpty())
        press(text(BbsR.string.bbs_files_caller))
        ui.waitUntil(10_000) { shown(fixture.area.name) }
        assertTrue("725 real actor supplied upload-enabled area", fixture.call.view.areas.any { it.id == fixture.area.id && it.uploads })
        displayed(fixture.area.name)
        assertFalse("transfer help belongs in the manual", shown(text(BbsR.string.bbs_file_resume_unavailable)))
        assertFalse("resume policy is not a transfer control", shown(text(BbsR.string.bbs_file_resume_available)))
        fixture.assertReady()
        fixture.assertInboxUntouched()
        assertTrue("721 metadata alone creates no transfer", fixture.call.view.relayFileDispositions.isEmpty())
        captureEvidence("directory-from-ui")
    }

    @Test(timeout = 180_000)
    fun pickedFileIsSentOnlyToLaunchedCallAndArea() = ownedCase {
        val fixture = newOwner()
        val control = positiveControlGrant()
        val expectedDocument = expectedZeroDocument(control)
        check(!hasReadGrant(expectedDocument)) { "707 zero document already granted before actual UI selection" }
        filesArea(fixture)
        val launchedOwner = fixture.call
        val launchedArea = fixture.area.id
        assertTrue(fixture.call.view.relayFileDispositions.isEmpty())
        launchFromCallerFiles(fixture)
        chooseSystemDocument(PickedUpload707Provider.ZERO_NAME)
        awaitOwnForeground()
        requireSelectedGrant(expectedDocument)
        var request: String? = null
        var transfer: String? = null
        PickedUpload707Fixture.await(100_000, "707 real UI zero request/SAVED and truthful label") {
            val current = launchedOwner.view.relayFileDispositions[UPLOAD]
            if (shown(text(BbsR.string.bbs_sent_file, PickedUpload707Provider.ZERO_NAME))) {
                assertEquals("707 UI may claim upload only after actual receiver receipt", RelayFileDisposition.Result.SAVED_REMOTE,
                    launchedOwner.view.relayFileDispositions[UPLOAD]?.result)
            }
            if (current == null) false else {
                assertEquals(UPLOAD, current.direction)
                check(current.request.matches(Regex("[0-9a-f]{16}"))) { "707 actual UI request identity invalid" }
                request?.let { assertEquals("707 UI request stable", it, current.request) } ?: run { request = current.request }
                current.transfer?.let { value ->
                    check(value.matches(Regex("[0-9a-f]{16}"))) { "707 actual UI transfer identity invalid" }
                    transfer?.let { assertEquals("707 UI transfer stable", it, value) } ?: run { transfer = value }
                }
                assertFalse(current.cleanupError)
                if (current.result == RelayFileDisposition.Result.FAILED || current.result == RelayFileDisposition.Result.UNCONFIRMED)
                    throw AssertionError("707 UI upload ${current.result}: ${current.reason}")
                current.result == RelayFileDisposition.Result.SAVED_REMOTE && transfer != null
            }
        }
        assertSame(launchedOwner, AndroidBbs.call)
        assertEquals(setOf(UPLOAD), launchedOwner.view.relayFileDispositions.keys)
        val saved = checkNotNull(launchedOwner.view.relayFileDispositions[UPLOAD])
        assertEquals(request, saved.request)
        assertEquals(transfer, saved.transfer)
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, saved.result)
        assertNull(saved.reason)
        assertEquals("707 actual authorization used the launched area only", setOf(launchedArea), fixture.observedAuthorizationAreas())
        val emptySha = MessageDigest.getInstance("SHA-256").digest(byteArrayOf())
        val destination = File(fixture.inbox, PickedUpload707Provider.ZERO_NAME)
        assertTrue(destination.isFile)
        assertEquals(0L, destination.length())
        assertTrue(destination.readBytes().isEmpty())
        fixture.acceptPublication(PickedUpload707Provider.ZERO_NAME, 0L, emptySha)
        ui.waitUntil(timeoutMillis = 5000) {
            launchedOwner.view.sent.contains(PickedUpload707Provider.ZERO_NAME) && shown(text(BbsR.string.bbs_sent_file, PickedUpload707Provider.ZERO_NAME))
        }
        displayed(text(BbsR.string.bbs_sent_file, PickedUpload707Provider.ZERO_NAME))
        val repeated = checkNotNull(launchedOwner.view.relayFileDispositions[UPLOAD])
        assertEquals(saved.request, repeated.request)
        assertEquals(saved.transfer, repeated.transfer)
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, repeated.result)
        val observed = drained(expectedDocument)
        assertTrue("707 actual UI preparation queried filename", observed.names > 0)
        assertTrue("707 actual UI preparation measured metadata", observed.sizes > 0)
        assertEquals("707 zero UI hash/transfer never read body", 0L, observed.reads)
        assertEquals(0L, observed.bytes)
        captureEvidence("saved")
    }

    @Test(timeout = 180_000)
    fun cancelingPickerLeavesNoUploadAndSendUsable() = ownedCase {
        val fixture = newOwner()
        val control = positiveControlGrant()
        val expectedDocument = expectedZeroDocument(control)
        check(!hasReadGrant(expectedDocument))
        filesArea(fixture)
        val activity = ui.activity
        val before = drained(control)
        launchFromCallerFiles(fixture)
        cancelSystemPicker()
        assertSame("707 cancel did not recreate the activity", activity, ui.activity)
        awaitSendEnabled()
        assertSame(fixture.call, AndroidBbs.call)
        noUploadAfterActorFence(fixture)
        assertFalse(hasReadGrant(expectedDocument))
        assertFalse(shown(text(BbsR.string.bbs_send_unreadable)))
        assertFalse(shown(text(BbsR.string.bbs_picked_upload_call_changed)))
        assertFalse(shown(text(BbsR.string.bbs_picked_upload_preparation_busy)))
        assertFalse(shown(text(BbsR.string.bbs_picked_upload_preparing)))
        assertNull(fixture.call.view.pickedUploadRefusal)
        launchFromCallerFiles(fixture) // Actual reopen, not merely a semantic enabled flag.
        cancelSystemPicker()
        awaitSendEnabled()
        noUploadAfterActorFence(fixture)
        assertFalse(hasReadGrant(expectedDocument))
        noSourceAccess(before, drained(control))
        assertTrue(fixture.observedAuthorizationAreas().isEmpty())
        assertNoZeroSavedClaim()
        captureEvidence("canceled")
    }

    @Test(timeout = 240_000)
    fun stalePickerResultCannotUploadToReplacementCall() = ownedCase {
        val oldFixture = newOwner()
        val control = positiveControlGrant()
        val expectedDocument = expectedZeroDocument(control)
        check(!hasReadGrant(expectedDocument))
        filesArea(oldFixture)
        val oldCall = oldFixture.call
        launchFromCallerFiles(oldFixture)
        // Retain BOTH fixture owners; public dial replaces the old caller while the real service remains available.
        val replacement = newOwner(replacing = oldCall)
        assertTrue("707 distinct actual replacement caller", replacement.call !== oldCall)
        assertEquals(BbsDialer.Status.ENDED, oldCall.view.status)
        assertSame(replacement.call, AndroidBbs.call)
        assertNull(replacement.call.view.pickedUploadRefusal)
        chooseSystemDocument(PickedUpload707Provider.ZERO_NAME)
        awaitOwnForeground()
        requireSelectedGrant(expectedDocument)
        awaitCallbackRefusal() // Must actually render local callback refusal; picker dismissal alone is insufficient.
        assertNull("707 refusal did not come from a forged/late actor value", replacement.call.view.pickedUploadRefusal)
        assertSame(replacement.call, AndroidBbs.call)
        noUploadAfterActorFence(replacement)
        val observed = drained(expectedDocument)
        assertNoTargetPreparation(observed)
        assertTrue(oldFixture.observedAuthorizationAreas().isEmpty())
        assertTrue(replacement.observedAuthorizationAreas().isEmpty())
        oldFixture.assertInboxUntouched()
        assertNoZeroSavedClaim()
        captureEvidence("stale-refused")
    }

    @Test(timeout = 180_000)
    fun recreatedPickerResultIsRefusedWithoutRetargeting() = ownedCase {
        val fixture = newOwner()
        val control = positiveControlGrant()
        val expectedDocument = expectedZeroDocument(control)
        check(!hasReadGrant(expectedDocument))
        filesArea(fixture)
        val previousActivity = ui.activity
        val sameCall = fixture.call
        launchFromCallerFiles(fixture)
        val observedActivity = recreateBehindPicker(previousActivity)
        assertSame("707 scenario tracks the actually recreated owner", observedActivity, ui.activity)
        assertTrue("707 real activity object recreated", ui.activity !== previousActivity)
        assertSame("707 actual service keeps exact original caller", sameCall, AndroidBbs.call)
        assertTrue(BbsCallService.running)
        assertNull(sameCall.view.pickedUploadRefusal)
        chooseSystemDocument(PickedUpload707Provider.ZERO_NAME)
        awaitOwnForeground()
        requireSelectedGrant(expectedDocument)
        awaitCallbackRefusal()
        assertNull("707 recreated refusal is local callback result", sameCall.view.pickedUploadRefusal)
        assertSame(sameCall, AndroidBbs.call)
        noUploadAfterActorFence(fixture)
        assertNoTargetPreparation(drained(expectedDocument))
        assertTrue(fixture.observedAuthorizationAreas().isEmpty())
        assertNoZeroSavedClaim()
        captureEvidence("recreated-refused")
    }

    private fun recreateBehindPicker(previousActivity: MainActivity): MainActivity {
        val picker = checkNotNull(instrumentation.uiAutomation.rootInActiveWindow) { "707 recreation needs actual picker" }
        val pickerPackage = checkNotNull(picker.packageName).toString()
        val pickerWindow = picker.windowId
        check(pickerPackage.contains("documentsui", true)) { "707 recreation needs actual DocumentsUI foreground" }
        fun samePicker(): Boolean = instrumentation.uiAutomation.rootInActiveWindow?.let {
            it.packageName?.toString() == pickerPackage && it.windowId == pickerWindow
        } == true
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val oldDestroyed = AtomicBoolean()
        val replacement = AtomicReference<MainActivity?>()
        val replacementCreated = AtomicBoolean()
        val replacementStage = AtomicReference<Stage?>()
        val ambiguous = AtomicBoolean()
        val observer = ActivityLifecycleCallback { activity, stage ->
            if (activity === previousActivity) {
                if (stage == Stage.DESTROYED) oldDestroyed.set(true)
            } else if (activity is MainActivity) {
                val before = replacement.get()
                if (before == null) replacement.compareAndSet(null, activity)
                if (replacement.get() !== activity) ambiguous.set(true)
                else {
                    if (stage == Stage.CREATED) replacementCreated.set(true)
                    replacementStage.set(stage)
                }
            }
        }
        var registered = false
        var primary: Throwable? = null
        try {
            instrumentation.runOnMainSync {
                monitor.addLifecycleCallback(observer)
                registered = true
                val live = Stage.values().filter { it != Stage.DESTROYED }
                    .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct()
                check(live == listOf(previousActivity) && !previousActivity.isFinishing && !previousActivity.isDestroyed) {
                    "707 recreation needs exact unique original live MainActivity"
                }
                check(monitor.getLifecycleStageOf(previousActivity) in setOf(Stage.PAUSED, Stage.STOPPED) && samePicker()) {
                    "707 recreation needs original covered by unchanged real picker"
                }
                previousActivity.recreate() // One real platform request; never asks the covered owner to resume.
            }
            var observed: MainActivity? = null
            PickedUpload707Fixture.await(10_000, "707 actual recreation behind unchanged picker") {
                check(!ambiguous.get()) { "707 ambiguous recreated MainActivity prerequisite" }
                check(samePicker()) { "707 picker changed during actual background recreation" }
                instrumentation.runOnMainSync {
                    val actual = replacement.get()
                    if (oldDestroyed.get() && previousActivity.isDestroyed && replacementCreated.get() && actual != null &&
                        replacementStage.get() in setOf(Stage.PAUSED, Stage.STOPPED)) {
                        val live = Stage.values().filter { it != Stage.DESTROYED }
                            .flatMap { monitor.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct()
                        check(live == listOf(actual) && actual !== previousActivity && !actual.isFinishing && !actual.isDestroyed) {
                            "707 recreation needs exactly one distinct surviving new MainActivity"
                        }
                        if (monitor.getLifecycleStageOf(actual) in setOf(Stage.PAUSED, Stage.STOPPED)) observed = actual
                    }
                }
                observed != null
            }
            check(!ambiguous.get() && samePicker()) { "707 final recreation/picker authority changed" }
            return checkNotNull(observed)
        } catch (problem: Throwable) {
            primary = problem
            throw problem
        } finally {
            if (registered) {
                try {
                    instrumentation.runOnMainSync { monitor.removeLifecycleCallback(observer) }
                } catch (cleanup: Throwable) {
                    val original = primary
                    if (original == null) throw cleanup
                    if (original !== cleanup) original.addSuppressed(cleanup)
                }
            }
        }
    }

    private fun newOwner(replacing: BbsDialer? = null, requestAreas: Boolean = true): PickedUpload707Fixture {
        check(owners.size < 2) { "707 at most two retained real fixture owners" }
        val owner = PickedUpload707Fixture(context, checkNotNull(storage).directory)
        owners += owner // Own before any source may create/start actual work.
        if (replacing == null) owner.start() else owner.startReplacing(replacing)
        owner.connect(instrumentation, requestAreas)
        return owner
    }

    private fun filesArea(fixture: PickedUpload707Fixture) {
        press(context.getString(R.string.bbs_tab))
        PickedUpload707Fixture.await(10_000, "707 real BBS home") { shown(text(BbsR.string.bbs_connect)) }
        press(text(BbsR.string.bbs_connect))
        PickedUpload707Fixture.await(10_000, "707 real connected caller presentation") { shown(text(BbsR.string.bbs_call_connected), true) }
        press(text(BbsR.string.bbs_files_caller))
        PickedUpload707Fixture.await(10_000, "707 real caller areas") { shown(fixture.area.name) }
        press(fixture.area.name)
        awaitSendEnabled()
        fixture.assertReady()
        assertNoZeroSavedClaim()
        assertFalse(shown(text(BbsR.string.bbs_picked_upload_call_changed)))
        assertNull(fixture.call.view.pickedUploadRefusal)
    }

    private fun launchFromCallerFiles(fixture: PickedUpload707Fixture) {
        fixture.assertReady()
        displayed(fixture.area.name)
        val send = ui.onAllNodesWithText(text(BbsR.string.bbs_send_file)).filter(hasClickAction()).onFirst()
        send.assertIsDisplayed().assertIsEnabled()
        send.performClick() // The PRODUCTION launcher captures its owner and area here.
        awaitSystemPicker()
    }

    private fun awaitSendEnabled() {
        PickedUpload707Fixture.await(10_000, "707 real Send control recovered from callback") {
            ui.onAllNodesWithText(text(BbsR.string.bbs_send_file)).filter(hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodesWithText(text(BbsR.string.bbs_send_file)).filter(hasClickAction()).onFirst().assertIsDisplayed().assertIsEnabled()
    }

    private fun awaitCallbackRefusal() {
        PickedUpload707Fixture.await(10_000, "707 actual UI result callback refusal received") { shown(text(BbsR.string.bbs_picked_upload_call_changed)) }
        displayed(text(BbsR.string.bbs_picked_upload_call_changed))
        assertFalse(shown(text(BbsR.string.bbs_send_unreadable)))
        assertFalse(shown(text(BbsR.string.bbs_picked_upload_preparation_busy)))
    }

    private fun noUploadAfterActorFence(fixture: PickedUpload707Fixture) {
        fixture.assertReady()
        val fence = fixture.call.checkPickedUpload(fixture.area.id, "ui-barrier.bin", 0L)
        assertTrue("707 actual no-upload actor fence", fence is BbsDialer.PickedUploadCheck.Selected)
        assertTrue(fixture.call.view.relayFileDispositions.isEmpty())
        assertNull(fixture.call.view.sending)
        assertTrue(fixture.call.view.sent.isEmpty())
        fixture.assertInboxUntouched()
    }

    private fun assertNoZeroSavedClaim() {
        assertFalse(shown(text(BbsR.string.bbs_sent_file, PickedUpload707Provider.ZERO_NAME)))
        assertFalse(shown(text(BbsR.string.bbs_saved_file, PickedUpload707Provider.ZERO_NAME)))
    }

    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private fun shown(label: String, substring: Boolean = false): Boolean =
        ui.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
    private fun displayed(label: String) { ui.onAllNodesWithText(label).onFirst().assertIsDisplayed() }
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() } // No scrollable ancestor is fine only when the actual control is displayed.
        node.assertIsDisplayed().performClick()
    }

    /** Registry control grant/probe only; tested file URI is delivered through the real CallerFiles launcher. */
    private fun positiveControlGrant(): Uri {
        val selected = AtomicReference<Uri?>()
        val delivered = AtomicBoolean()
        instrumentation.runOnMainSync {
            val launcher = ui.activity.activityResultRegistry.register("ui-control707-${UUID.randomUUID()}",
                ActivityResultContracts.OpenDocument()) { uri -> selected.set(uri); delivered.set(true) }
            controlLaunchers += launcher
            launcher.launch(arrayOf("application/octet-stream"))
        }
        awaitSystemPicker()
        chooseSystemDocument(PickedUpload707Provider.NAME)
        PickedUpload707Fixture.await(15_000, "707 genuine control grant result") { delivered.get() }
        val uri = checkNotNull(selected.get())
        awaitOwnForeground()
        requireSelectedGrant(uri)
        val before = drained(uri)
        context.contentResolver.openAssetFileDescriptor(uri, "r").use { descriptor -> assertEquals(65_537L, checkNotNull(descriptor).length) }
        context.contentResolver.openFileDescriptor(uri, "r").use { descriptor ->
            FileInputStream(checkNotNull(descriptor).fileDescriptor).use { input ->
                assertEquals(PickedUpload707Provider.valueAt(0).toInt() and 255, input.read())
            }
        }
        val after = drained(uri)
        continuity(before, after)
        check(after.sizes > before.sizes && after.reads > before.reads && after.bytes > before.bytes) { "707 actual counter positive precondition absent" }
        return uri
    }

    /** Expected ID is a read-permission assertion only, never a fabricated grant or callback argument. */
    private fun expectedZeroDocument(control: Uri): Uri {
        val observed = drained(control)
        return DocumentsContract.buildDocumentUri(PickedUpload707Provider.authority(), observed.epoch + "/zero.bin")
    }
    private fun hasReadGrant(uri: Uri) = context.checkUriPermission(uri, android.os.Process.myPid(), context.applicationInfo.uid,
        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
    private fun requireSelectedGrant(uri: Uri) {
        assertEquals(PickedUpload707Provider.authority(), uri.authority)
        check(hasReadGrant(uri)) { "707 actual system selection READ grant missing" }
        granted += uri
        val observed = counts(uri)
        val first = epoch
        if (first == null) { check(UUID.fromString(observed.epoch).toString() == observed.epoch); epoch = observed.epoch }
        else assertEquals("707 provider epoch across actual grants", first, observed.epoch)
        assertEquals(context.applicationInfo.uid, observed.uid)
    }

    private data class Counts(val epoch: String, val uid: Int, val names: Long, val opens: Long, val sizes: Long,
        val reads: Long, val bytes: Long, val totalActive: Long)
    private fun counts(uri: Uri): Counts = context.contentResolver.query(uri,
        arrayOf("epoch", "querying_uid", "display_name_query_count", "descriptor_open_count", "get_size_count",
            "read_count", "read_bytes", "total_active_descriptor_count"), null, null, null).use { cursor ->
        val row = checkNotNull(cursor)
        check(row.moveToFirst() && row.count == 1)
        Counts(row.getString(0), row.getInt(1), row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5), row.getLong(6), row.getLong(7))
    }
    private fun drained(uri: Uri): Counts {
        val first = counts(uri)
        var last = first
        PickedUpload707Fixture.await(2000, "707 UI all provider descriptors released") { last = counts(uri); last.totalActive == 0L }
        continuity(first, last)
        check(observationSequence < 16) { "707 provider observation bound exceeded" }
        observationSequence++
        Log.i(TAG, JSONObject().put("epoch", last.epoch).put("uid", last.uid).put("names", last.names).put("opens", last.opens)
            .put("sizes", last.sizes).put("reads", last.reads).put("bytes", last.bytes).put("active", last.totalActive).put("observation", observationSequence).toString())
        return last
    }
    private fun continuity(before: Counts, after: Counts) {
        assertEquals(before.epoch, after.epoch)
        assertEquals(context.applicationInfo.uid, after.uid)
        assertTrue(after.names >= before.names && after.opens >= before.opens && after.sizes >= before.sizes && after.reads >= before.reads && after.bytes >= before.bytes)
    }
    private fun noSourceAccess(before: Counts, after: Counts) {
        continuity(before, after)
        assertEquals(before.names, after.names); assertEquals(before.opens, after.opens); assertEquals(before.sizes, after.sizes)
        assertEquals(before.reads, after.reads); assertEquals(before.bytes, after.bytes)
    }
    private fun assertNoTargetPreparation(observed: Counts) {
        // No earlier target-process grant/access to this fixed zero doc in this fresh method; picker UID is separate.
        assertEquals(0L, observed.names); assertEquals(0L, observed.opens); assertEquals(0L, observed.sizes)
        assertEquals(0L, observed.reads); assertEquals(0L, observed.bytes)
    }

    private fun awaitInitialShell() {
        val activity = ui.activity
        try {
            ui.waitUntil(15_000) {
                ui.activity === activity && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    activity.hasWindowFocus() &&
                    ui.onAllNodesWithText(context.getString(R.string.bbs_tab)).filter(hasClickAction()).onFirst().isDisplayed() &&
                    listOf(R.string.recovery_starting_title, R.string.recovery_title, R.string.restoring_title)
                        .none { shown(context.getString(it)) }
            }
        } catch (problem: ComposeTimeoutException) {
            throw IllegalStateException("707 startup prerequisite: actual normal launcher did not become displayed", problem)
        }
        ui.onAllNodesWithText(context.getString(R.string.bbs_tab)).filter(hasClickAction()).onFirst().assertIsDisplayed()
    }

    private fun awaitOwnForeground() {
        PickedUpload707Fixture.await(15_000, "707 actual target activity returned") {
            ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && ui.activity.hasWindowFocus()
        }
    }
    private fun awaitSystemPicker() {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        PickedUpload707Fixture.await(15_000, "707 real DocumentsUI foreground") {
            automation.rootInActiveWindow?.packageName?.toString()?.contains("documentsui", true) == true
        }
    }
    private fun chooseSystemDocument(name: String) {
        awaitSystemPicker()
        val automation = instrumentation.uiAutomation
        automation.waitForIdle(100, 1000)
        if (find(automation.rootInActiveWindow, name) == null) {
            if (findRoot(automation.rootInActiveWindow, PickedUpload707Provider.TITLE) == null) systemClick("Show roots")
            systemClick(PickedUpload707Provider.TITLE)
        }
        systemClick(name)
    }
    private fun cancelSystemPicker() {
        awaitSystemPicker()
        check(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) { "707 real picker Back not accepted" }
        awaitOwnForeground()
    }
    private fun systemClick(label: String) {
        val automation = instrumentation.uiAutomation
        val start = SystemClock.elapsedRealtime()
        var scrolls = 0
        var nextScroll = start + 300
        while (SystemClock.elapsedRealtime()-start < 15_000) {
            automation.waitForIdle(100, 1000)
            val node = find(automation.rootInActiveWindow, label)
            if (node != null && node.isEnabled) {
                var target: AccessibilityNodeInfo? = node
                while (target != null && !target.isClickable) target = target.parent
                if (target == null) {
                    target = node
                    while (target != null && target.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK }) target = target.parent
                }
                if (target != null && target.isVisibleToUser && target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            }
            if (label.startsWith("picked-upload707-") && scrolls < 8 && SystemClock.elapsedRealtime() >= nextScroll) {
                val root = automation.rootInActiveWindow
                check(root?.packageName?.toString()?.contains("documentsui", true) == true)
                scrolls++
                findScroller(root)?.let { scroller ->
                    scroller.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
                nextScroll = SystemClock.elapsedRealtime() + 300
            }
            Thread.sleep(20)
        }
        error("707 system picker prerequisite missing: $label")
    }
    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && (node.text?.toString()?.equals(label, true) == true || node.contentDescription?.toString()?.equals(label, true) == true)) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }
    private fun findRoot(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.viewIdResourceName?.endsWith("/roots_list") == true) return find(node, label)
        for (index in 0 until node.childCount) findRoot(node.getChild(index), label)?.let { return it }
        return null
    }

    private fun findScroller(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isVisibleToUser && node.isScrollable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }) return node
        for (index in 0 until node.childCount) findScroller(node.getChild(index))?.let { return it }
        return null
    }

    private fun ownedCase(body: () -> Unit) {
        var primary: Throwable? = null
        try {
            awaitInitialShell()
            if (Build.VERSION.SDK_INT >= 33) check(context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                "707 UI own fresh proof notification grant prerequisite"
            }
            check(LocalNetworkAccess.allowed(context)) { "707 UI own API37 network grant prerequisite; none on API30" }
            check(AndroidBbs.call == null && BbsService.current == null && !BbsCallService.running)
            body()
        } catch (problem: Throwable) {
            primary = problem; methodFailure = problem
            try { captureFailure(problem) } catch (capture: Throwable) { if (capture !== problem) problem.addSuppressed(capture) }
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val before = cleanupFailure
                    if (before == null) cleanupFailure = problem else if (before !== problem) before.addSuppressed(problem)
                }
            }
            granted.forEach { uri -> cleanup { drained(uri) } }
            // NEW restores the old factory only after the new global call/service retires; OLD closes last.
            owners.asReversed().forEach { owner ->
                cleanup { owner.observedAuthorizationAreas() }
                cleanup { owner.close() }
            }
            cleanup { instrumentation.runOnMainSync { controlLaunchers.forEach { it.unregister() } } }
            cleanupEstablished = cleanupFailure == null
            cleanupFailure?.let { problem ->
                val original = primary
                if (original == null) { primary = problem; methodFailure = problem }
                else if (original !== problem) original.addSuppressed(problem)
                Log.e(TAG, "707 UI cleanup ERROR; host full-pair/provider retirement required", problem)
            }
        }
        primary?.let { throw it }
    }

    private fun captureFailure(problem: Throwable) = captureEvidence("failure", problem)

    private fun captureEvidence(stage: String, problem: Throwable? = null) {
        check(stage in setOf("saved", "canceled", "stale-refused", "recreated-refused", "directory-from-ui", "failure"))
        val parent = context.cacheDir.canonicalFile
        val directory = File(parent, "picked-ui707-evidence-${UUID.randomUUID()}")
        check(directory.mkdir() && directory.canonicalFile == directory.absoluteFile && directory.canonicalFile.parentFile == parent)
        val automation = instrumentation.uiAutomation
        val bitmap = checkNotNull(automation.takeScreenshot()) { "707 actual UI evidence screenshot unavailable" }
        try {
            File(directory, "screen.png").outputStream().use { output ->
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) { "707 UI evidence PNG compression failed" }
            }
        } finally {
            bitmap.recycle()
        }
        File(directory, "state.txt").writeText(buildString {
            appendLine("stage=$stage")
            problem?.let { appendLine(it.stackTraceToString()) }
            appendLine("activity=${ui.activity.lifecycle.currentState} focus=${ui.activity.hasWindowFocus()} service=${BbsCallService.running}")
            appendLine("currentCall=${AndroidBbs.call?.view?.status} owners=${owners.size}")
            owners.forEachIndexed { index, owner -> appendLine("owner$index current=${AndroidBbs.call === owner.call} view=${owner.call.view}") }
            appendLine(runCatching { ui.onRoot(useUnmergedTree = true).printToString().take(32768) }.getOrElse { "semantics unavailable: ${it.javaClass.simpleName}" })
            appendLine("activePackage=${automation.rootInActiveWindow?.packageName}")
            appendAccessibility(automation.rootInActiveWindow)
            automation.windows.forEach { window -> appendLine("window=${window.id} type=${window.type} active=${window.isActive} focused=${window.isFocused}") }
        })
        Log.i(TAG, JSONObject().put("evidence", directory.name).put("stage", stage).toString())
    }

    private fun StringBuilder.appendAccessibility(root: AccessibilityNodeInfo?) {
        var count = 0
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16 || count >= 128) return
            count++
            appendLine("node depth=$depth text=${node.text?.toString()?.take(256)} desc=${node.contentDescription?.toString()?.take(256)} id=${node.viewIdResourceName?.take(160)} visible=${node.isVisibleToUser} scroll=${node.isScrollable}")
            for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
        }
        visit(root, 0)
    }

    companion object { private const val TAG = "PickedUi707"; private const val UPLOAD = "upload" }
}
