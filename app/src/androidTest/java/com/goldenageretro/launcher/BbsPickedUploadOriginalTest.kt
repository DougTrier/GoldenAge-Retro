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
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** One original-Android-compatible source/body-read boundary; disposable fresh proof packages only. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BbsPickedUploadOriginalTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var storage: AndroidBbsTestStorage.Lease? = null
    private var cleanupEstablished = false
    private var methodFailure: Throwable? = null

    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "com.goldenageretro.launcher.proof") { "707 fresh proof package required" }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "707 disposable AVD only" }
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                check(cleanupEstablished) { "707 owned fixture cleanup not established; host full-pair retirement required" }
                PickedUpload707Fixture.await(10_000, "707 activity disposed before storage restoration") {
                    !AndroidBbs.inFront && AndroidBbs.call == null && !BbsCallService.running && BbsService.current == null
                }
                storage?.close()
            } catch (cleanup: Throwable) {
                val primary = methodFailure
                if (primary == null) throw cleanup
                if (primary !== cleanup) primary.addSuppressed(cleanup)
                Log.e(TAG, "707 outer storage cleanup failed; host retirement required", cleanup)
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test(timeout = 180_000)
    fun selectedOversizedPickedUriDoesNotReadBodyBeforeRefusal() {
        var fixture: PickedUpload707Fixture? = null
        var launcher: ActivityResultLauncher<Array<String>>? = null
        var picked: Uri? = null
        var primary: Throwable? = null
        try {
            assertTrue("707 API30+ fixture", Build.VERSION.SDK_INT >= 30)
            assertTrue("707 foreground activity RESUMED", ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            PickedUpload707Fixture.await(5000, "707 own window focus") { ui.activity.hasWindowFocus() }
            if (Build.VERSION.SDK_INT >= 33) {
                check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                    "707 prerequisite: root must explicitly grant notifications to this fresh proof package"
                }
            }
            check(LocalNetworkAccess.allowed(context)) {
                "707 prerequisite: own fresh API37 proof local-network permission not granted; no grant on API30"
            }
            check(BbsService.current == null && AndroidBbs.call == null && !BbsCallService.running) {
                "707 prerequisite: no preexisting own host/caller/service"
            }
            fixture = PickedUpload707Fixture(context, checkNotNull(storage).directory)
            fixture.start()
            fixture.connect(instrumentation)
            val result = AtomicReference<Uri?>()
            val resultDelivered = java.util.concurrent.atomic.AtomicBoolean()
            instrumentation.runOnMainSync {
                launcher = ui.activity.activityResultRegistry.register("picked-upload707-${UUID.randomUUID()}",
                    ActivityResultContracts.OpenDocument()) { uri -> result.set(uri); resultDelivered.set(true) }
                checkNotNull(launcher).launch(arrayOf("application/octet-stream"))
            }
            chooseOwnDocument()
            PickedUpload707Fixture.await(15_000, "707 actual system OpenDocument result") { resultDelivered.get() }
            val uri = checkNotNull(result.get()) { "707 picker canceled; prerequisite not established" }
            picked = uri
            assertEquals("707 actual packaged test authority", PickedUpload707Provider.authority(), uri.authority)
            check(context.checkUriPermission(uri, android.os.Process.myPid(), context.applicationInfo.uid,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) {
                "707 actual target activity READ grant missing"
            }
            val first = snapshot(uri)
            assertEquals(context.applicationInfo.uid, first.uid)
            assertTrue("707 current epoch UUID", runCatching { UUID.fromString(first.epoch) }.isSuccess)
            assertTrue("707 granted owned document", android.provider.DocumentsContract.getDocumentId(uri) == first.epoch + "/oversized.bin")
            assertEquals(65_537L, first.size)
            assertTrue("707 provider callback handler alive", first.handlerAlive)
            // Positive actual provider/counter precondition, excluded by the subsequent fresh baseline.
            context.contentResolver.openAssetFileDescriptor(uri, "r").use { descriptor ->
                assertEquals("707 proxy metadata size", 65_537L, checkNotNull(descriptor).length)
            }
            context.contentResolver.openFileDescriptor(uri, "r").use { descriptor ->
                FileInputStream(checkNotNull(descriptor).fileDescriptor).use { stream ->
                    assertEquals("707 actual proxy byte", PickedUpload707Provider.valueAt(0).toInt() and 255, stream.read())
                }
            }
            var before = snapshot(uri)
            PickedUpload707Fixture.await(2000, "707 positive callback and descriptor release") {
                before = snapshot(uri)
                before.reads > first.reads && before.bytes > first.bytes && before.sizes > first.sizes && before.totalActive == 0L
            }
            assertContinuity(first, before)
            fixture.assertReady()
            PickedUpload707Fixture.await(5000, "707 returned foreground activity") { ui.activity.hasWindowFocus() }
            log("before-product", before)
            // Existing Boolean API only. Original Android must produce a behavioral read-count red here.
            val submitted = AndroidBbs.upload(context, fixture.area.id, uri)
            var after = snapshot(uri)
            PickedUpload707Fixture.await(2000, "707 product descriptor release") {
                after = snapshot(uri)
                after.totalActive == 0L
            }
            log("after-product", after)
            assertContinuity(before, after)
            assertEquals("707 selected oversized picked URI must not read body before refusal", 0L, after.reads-before.reads)
            assertEquals("707 selected oversized picked URI must not return body bytes", 0L, after.bytes-before.bytes)
            assertTrue("707 metadata measured, not zero provider invocation", after.sizes > before.sizes)
            fixture.assertInboxUntouched()
            assertFalse("707 oversized selected request refused before async dispatch", submitted)
        } catch (failure: Throwable) {
            primary = failure
            methodFailure = failure
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val previous = cleanupFailure
                    if (previous == null) cleanupFailure = problem else if (previous !== problem) previous.addSuppressed(problem)
                }
            }
            picked?.let { uri -> cleanup {
                var last = snapshot(uri)
                PickedUpload707Fixture.await(2000, "707 all provider descriptors released before normal teardown") {
                    last = snapshot(uri)
                    last.totalActive == 0L
                }
                log("cleanup-before-retirement", last)
            } }
            cleanup { fixture?.close() }
            cleanup { instrumentation.runOnMainSync { launcher?.unregister() } }
            cleanupEstablished = cleanupFailure == null
            val problem = cleanupFailure
            if (problem != null) {
                val original = primary
                if (original == null) { primary = problem; methodFailure = problem }
                else if (original !== problem) original.addSuppressed(problem)
                Log.e(TAG, "707 cleanup ERROR; host full-pair/provider retirement mandatory", problem)
            }
        }
        primary?.let { throw it }
    }

    private data class Counts(val epoch: String, val uid: Int, val size: Long, val queries: Long, val opens: Long,
        val sizes: Long, val reads: Long, val bytes: Long, val active: Long, val totalActive: Long, val handlerAlive: Boolean)

    private fun snapshot(uri: Uri): Counts {
        val columns = arrayOf("epoch", "querying_uid", android.provider.DocumentsContract.Document.COLUMN_SIZE,
            "query_count", "descriptor_open_count", "get_size_count", "read_count", "read_bytes",
            "active_descriptor_count", "total_active_descriptor_count", "handler_alive")
        return context.contentResolver.query(uri, columns, null, null, null).use { cursor ->
            val row = checkNotNull(cursor) { "707 observation cursor missing" }
            check(row.moveToFirst() && row.count == 1) { "707 exactly one owned document observation required" }
            Counts(row.getString(0), row.getInt(1), row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5),
                row.getLong(6), row.getLong(7), row.getLong(8), row.getLong(9), row.getInt(10) == 1)
        }
    }

    private fun assertContinuity(before: Counts, after: Counts) {
        assertEquals("707 provider epoch unchanged", before.epoch, after.epoch)
        assertEquals("707 target observation UID unchanged", context.applicationInfo.uid, after.uid)
        assertEquals("707 immutable fixture size", 65_537L, after.size)
        assertTrue("707 counters never reset", after.queries >= before.queries && after.opens >= before.opens &&
            after.sizes >= before.sizes && after.reads >= before.reads && after.bytes >= before.bytes)
        assertTrue("707 callback handler remains owned until host retirement", after.handlerAlive)
    }

    private fun log(stage: String, counts: Counts) {
        Log.i(TAG, JSONObject().put("stage", stage).put("epoch", counts.epoch).put("uid", counts.uid)
            .put("size", counts.size).put("queries", counts.queries).put("opens", counts.opens)
            .put("metadataSizeCallbacks", counts.sizes).put("readCallbacks", counts.reads).put("readBytes", counts.bytes)
            .put("activeForUid", counts.active).put("totalActive", counts.totalActive)
            .put("handlerAliveUntilHostRetirement", counts.handlerAlive).toString())
    }

    /** Bounded actual DocumentsUI input; no shell package clearing, fabricated grants or repeated successful click. */
    private fun chooseOwnDocument() {
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        // A fresh package's picker may start with roots already visible; do not toggle an already open drawer.
        PickedUpload707Fixture.await(15_000, "707 DocumentsUI foreground") {
            automation.rootInActiveWindow?.packageName?.toString()?.contains("documentsui", ignoreCase = true) == true
        }
        if (find(automation.rootInActiveWindow, PickedUpload707Provider.TITLE) == null) click("Show roots")
        click(PickedUpload707Provider.TITLE)
        click(PickedUpload707Provider.NAME)
    }

    private fun click(label: String) {
        val automation = instrumentation.uiAutomation
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime()-start < 15_000) {
            automation.waitForIdle(100, 1000)
            val found = find(automation.rootInActiveWindow, label)
            if (found != null && found.isEnabled) {
                var at: AccessibilityNodeInfo? = found
                while (at != null && !at.isClickable) at = at.parent
                if (at == null) {
                    at = found
                    while (at != null && at.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK }) at = at.parent
                }
                if (at?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            }
            Thread.sleep(20)
        }
        error("707 DocumentsUI control unavailable: $label (prerequisite not established)")
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString()?.equals(label, ignoreCase = true) == true ||
            node.contentDescription?.toString()?.equals(label, ignoreCase = true) == true) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }

    companion object { private const val TAG = "PickedUpload707" }
}
