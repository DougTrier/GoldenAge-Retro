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
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** One real unknown-length stream boundary; pipe observations are not proxy onRead or remote-close counters. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BbsPickedUploadUnknownSizeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var storage: AndroidBbsTestStorage.Lease? = null
    private var fixture: PickedUpload707Fixture? = null
    private var launcher: ActivityResultLauncher<Array<String>>? = null
    private var uri: Uri? = null
    private var failure: Throwable? = null
    private var cleanupEstablished = false
    private var observation = 0

    @get:Rule(order = 0) val isolation = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "com.goldenageretro.launcher.proof") { "707 unknown requires fresh proof pair" }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "707 unknown requires disposable AVD" }
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                check(cleanupEstablished) { "707 unknown cleanup not established; host full pair retirement required" }
                PickedUpload707Fixture.await(10_000, "707 unknown activity disposal before storage restoration") {
                    !AndroidBbs.inFront && AndroidBbs.call == null && !BbsCallService.running && BbsService.current == null
                }
                storage?.close()
            } catch (problem: Throwable) {
                val original = failure
                if (original == null) throw problem
                if (original !== problem) original.addSuppressed(problem)
                Log.e(TAG, "707 unknown outer cleanup ERROR", problem)
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test(timeout = 180_000)
    fun selectedUnknownLengthPipeIsRefusedWithoutBodyOrDispatch() = ownedCase {
        awaitInitialShell()
        if (Build.VERSION.SDK_INT >= 33) check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        check(LocalNetworkAccess.allowed(context)) { "707 own API37 local permission prerequisite; none on API30" }
        check(AndroidBbs.call == null && !BbsCallService.running && BbsService.current == null)
        val owner = PickedUpload707Fixture(context, checkNotNull(storage).directory).also { fixture = it }
        owner.start()
        owner.connect(instrumentation)
        val selected = pickUnknown().also { uri = it }
        val initial = snapshot(selected, "fresh")
        assertEquals("707 fresh target has not opened the unknown document", 0, initial.pipes.size)
        context.contentResolver.openAssetFileDescriptor(selected, "r").use { asset ->
            val actual = checkNotNull(asset)
            assertEquals("707 actual AFD unknown length", -1L, actual.length)
            assertEquals("707 actual non-file stat size", -1L, actual.parcelFileDescriptor.statSize)
            val prefetched = snapshot(selected, "control-unread")
            continuity(initial, prefetched)
            assertEquals(1, prefetched.pipes.size)
            assertEquals(1, prefetched.pipes.single().unread)
            actual.createInputStream().use { input ->
                assertEquals(PickedUpload707Provider.UNKNOWN_BYTE, input.read())
                assertEquals("707 writer closed; bounded control reaches EOF", -1, input.read())
                val consumed = snapshot(selected, "control-consumed")
                continuity(prefetched, consumed)
                assertEquals(1, consumed.pipes.size)
                assertEquals("707 independent actual target read changes kernel observation", 0, consumed.pipes.single().unread)
            }
        }
        val baseline = snapshot(selected, "baseline")
        assertEquals(1, baseline.pipes.size)
        assertEquals(0, baseline.pipes.single().unread)
        owner.assertReady()
        assertTrue(owner.call.view.relayFileDispositions.isEmpty())
        val result = AndroidBbs.uploadPicked(context, owner.call, owner.area.id, selected)
        val refused = result as? AndroidBbs.PickedUploadResult.Refused ?: throw AssertionError("707 expected unknown-size, got $result")
        assertEquals("707 exact public typed unknown-size refusal", "unknown-size", refused.reason)
        val after = snapshot(selected, "refused", typedRefusal = refused.reason)
        continuity(baseline, after)
        assertTrue("707 filename metadata actually queried", after.names > baseline.names)
        assertEquals("707 exactly one metadata descriptor; no separate body descriptor", baseline.pipes.size + 1, after.pipes.size)
        assertEquals(0, after.pipes[0].unread)
        assertEquals("707 metadata pipe remains unconsumed", 1, after.pipes[1].unread)
        assertSame(owner.call, AndroidBbs.call)
        owner.assertReady()
        val barrier = owner.call.checkPickedUpload(owner.area.id, "unknown-barrier.bin", 0L)
        assertTrue("707 actual FIFO actor barrier", barrier is BbsDialer.PickedUploadCheck.Selected)
        assertTrue(owner.call.view.relayFileDispositions.isEmpty())
        assertNull(owner.call.view.sending)
        assertTrue(owner.call.view.sent.isEmpty())
        assertNull(owner.call.view.pickedUploadRefusal)
        assertTrue(owner.observedAuthorizationAreas().isEmpty())
        owner.assertInboxUntouched()
        val settled = snapshot(selected, "post-barrier", typedRefusal = refused.reason, barrierSelected = barrier is BbsDialer.PickedUploadCheck.Selected)
        continuity(after, settled)
        assertEquals("707 no late source descriptor or consumption after actor fence", after.pipes, settled.pipes)
        assertEquals(after.names, settled.names)
    }

    private data class Pipe(val ordinal: Int, val stat: Long, val initial: Int, val unread: Int)
    private data class Snapshot(val epoch: String, val uid: Int, val names: Long, val retained: Int, val pipes: List<Pipe>)
    private fun snapshot(selected: Uri, stage: String, typedRefusal: String? = null, barrierSelected: Boolean? = null): Snapshot {
        check(stage in setOf("fresh", "control-unread", "control-consumed", "baseline", "refused", "post-barrier", "cleanup"))
        val value = context.contentResolver.query(selected,
            arrayOf("epoch", "querying_uid", DocumentsContract.Document.COLUMN_SIZE, "pipe_name_queries", "pipe_open_count", "pipe_retained_count", "pipe_receipts"),
            null, null, null).use { cursor ->
            val row = checkNotNull(cursor)
            check(row.moveToFirst() && row.count == 1 && row.isNull(2)) { "707 actual unknown metadata row required" }
            val encoded = JSONArray(row.getString(6))
            check(encoded.length() in 0..16 && row.getInt(4) == encoded.length())
            val pipes = (0 until encoded.length()).map { index ->
                val pipe = encoded.getJSONArray(index)
                check(pipe.length() == 4)
                Pipe(pipe.getInt(0), pipe.getLong(1), pipe.getInt(2), pipe.getInt(3)).also {
                    check(it.ordinal == index + 1 && it.stat == -1L && it.initial == 1 && it.unread in 0..1)
                }
            }
            Snapshot(row.getString(0), row.getInt(1), row.getLong(3), row.getInt(5), pipes)
        }
        check(UUID.fromString(value.epoch).toString() == value.epoch && value.uid == context.applicationInfo.uid)
        check(value.retained in value.pipes.size..16)
        check(observation < 16) { "707 unknown observation bound exceeded" }
        observation++
        val view = fixture?.call?.view
        Log.i(TAG, JSONObject().put("epoch", value.epoch).put("uid", value.uid).put("names", value.names)
            .put("retained", value.retained).put("pipes", JSONArray(value.pipes.map { listOf(it.ordinal, it.stat, it.initial, it.unread) }))
            .put("observation", observation).put("stage", stage).put("typedRefusal", typedRefusal ?: JSONObject.NULL)
            .put("barrierSelected", barrierSelected ?: JSONObject.NULL)
            .put("dispositionCount", view?.relayFileDispositions?.size ?: JSONObject.NULL)
            .put("sending", view?.let { it.sending != null } ?: JSONObject.NULL).put("sentCount", view?.sent?.size ?: JSONObject.NULL).toString())
        return value
    }
    private fun continuity(before: Snapshot, after: Snapshot) {
        assertEquals(before.epoch, after.epoch)
        assertEquals(before.uid, after.uid)
        assertTrue(after.names >= before.names && after.pipes.size >= before.pipes.size && after.retained >= before.retained)
    }
    private fun awaitInitialShell() {
        val activity = ui.activity
        try {
            ui.waitUntil(15_000) {
                ui.activity === activity && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && activity.hasWindowFocus() &&
                    ui.onAllNodesWithText(context.getString(R.string.bbs_tab)).filter(hasClickAction()).onFirst().isDisplayed() &&
                    listOf(R.string.recovery_starting_title, R.string.recovery_title, R.string.restoring_title)
                        .none { ui.onAllNodesWithText(context.getString(it)).fetchSemanticsNodes().isNotEmpty() }
            }
        } catch (problem: ComposeTimeoutException) {
            throw IllegalStateException("707 unknown startup prerequisite: normal launcher not displayed", problem)
        }
    }
    private fun pickUnknown(): Uri {
        val delivered = AtomicBoolean()
        val selected = AtomicReference<Uri?>()
        instrumentation.runOnMainSync {
            val opened = ui.activity.activityResultRegistry.register("picked-unknown707-${UUID.randomUUID()}", ActivityResultContracts.OpenDocument()) {
                selected.set(it); delivered.set(true)
            }
            launcher = opened
            opened.launch(arrayOf("application/octet-stream"))
        }
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        PickedUpload707Fixture.await(15_000, "707 unknown real DocumentsUI") {
            automation.rootInActiveWindow?.packageName?.toString()?.contains("documentsui", true) == true
        }
        if (find(automation.rootInActiveWindow, PickedUpload707Provider.UNKNOWN_NAME) == null) {
            if (findRoot(automation.rootInActiveWindow, PickedUpload707Provider.TITLE) == null) click("Show roots")
            click(PickedUpload707Provider.TITLE)
        }
        click(PickedUpload707Provider.UNKNOWN_NAME)
        PickedUpload707Fixture.await(15_000, "707 unknown actual Activity result") { delivered.get() }
        val actual = checkNotNull(selected.get()) { "707 actual unknown selection canceled" }
        assertEquals(PickedUpload707Provider.authority(), actual.authority)
        check(context.checkUriPermission(actual, android.os.Process.myPid(), context.applicationInfo.uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED)
        val id = DocumentsContract.getDocumentId(actual)
        check(id.endsWith("/unknown.bin") && UUID.fromString(id.removeSuffix("/unknown.bin")).toString() == id.removeSuffix("/unknown.bin"))
        PickedUpload707Fixture.await(15_000, "707 unknown target foreground restored") {
            ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && ui.activity.hasWindowFocus()
        }
        return actual
    }
    private fun click(label: String) {
        val automation = instrumentation.uiAutomation
        PickedUpload707Fixture.await(15_000, "707 visible DocumentsUI control: $label") {
            automation.waitForIdle(100, 1000)
            val found = find(automation.rootInActiveWindow, label)
            var target = found
            while (target != null && !target.isClickable) target = target.parent
            if (target == null) {
                target = found
                while (target != null && target.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK }) target = target.parent
            }
            target != null && target.isVisibleToUser && target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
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
    private fun ownedCase(body: () -> Unit) {
        var primary: Throwable? = null
        try { body() } catch (problem: Throwable) { primary = problem; failure = problem }
        finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val before = cleanupFailure
                    if (before == null) cleanupFailure = problem else if (before !== problem) before.addSuppressed(problem)
                }
            }
            uri?.let { actual -> cleanup { snapshot(actual, "cleanup") } } // Retained observer pipes intentionally stay alive until host provider retirement.
            cleanup { fixture?.close() }
            cleanup { instrumentation.runOnMainSync { launcher?.unregister() } }
            cleanupEstablished = cleanupFailure == null
            cleanupFailure?.let { problem ->
                val original = primary
                if (original == null) { primary = problem; failure = problem }
                else if (original !== problem) original.addSuppressed(problem)
                Log.e(TAG, "707 unknown cleanup ERROR; host full pair retirement required", problem)
            }
        }
        primary?.let { throw it }
    }
    companion object { private const val TAG = "PickedUnknown707" }
}
