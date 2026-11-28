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
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Six actual Android wrapper/provider boundaries. No endpoint defaults, forged grants or production state writes. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BbsPickedUploadWrapperTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var storage: AndroidBbsTestStorage.Lease? = null
    private val fixtures = mutableListOf<PickedUpload707Fixture>()
    private val launchers = mutableListOf<ActivityResultLauncher<Array<String>>>()
    private val granted = linkedSetOf<Uri>()
    private var cleanupEstablished = false
    private var methodFailure: Throwable? = null
    private var observationSequence = 0
    private var explicitRetirementFailure: Throwable? = null
    private var providerEpoch: String? = null

    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "com.goldenageretro.launcher.proof") { "707 fresh proof pair required" }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "707 disposable AVD only" }
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                check(cleanupEstablished) { "707 cleanup unknown; mandatory host own process/package retirement" }
                PickedUpload707Fixture.await(10_000, "707 activity disposed before storage restoration") {
                    !AndroidBbs.inFront && AndroidBbs.call == null && !BbsCallService.running && BbsService.current == null
                }
                storage?.close()
            } catch (cleanup: Throwable) {
                val primary = methodFailure
                if (primary == null) throw cleanup
                if (primary !== cleanup) primary.addSuppressed(cleanup)
                Log.e(TAG, "707 outer storage cleanup ERROR", cleanup)
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test(timeout = 180_000)
    fun selectedZeroPublishesEmptyFileOnlyAfterSaved() = ownedCase {
        val fixture = newFixture()
        positiveOriginalProbe()
        val uri = pick(PickedUpload707Provider.ZERO_NAME)
        val before = drained(uri)
        assertEquals(0L, before.length)
        fixture.assertReady()
        assertTrue("707 fresh caller has no prior file disposition", fixture.call.view.relayFileDispositions.isEmpty())
        val result = AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri)
        assertTrue("707 zero result is dispatch only", result is AndroidBbs.PickedUploadResult.Submitted)
        val afterPreparation = drained(uri)
        continuity(before, afterPreparation)
        assertEquals("707 zero has no body callbacks", 0L, afterPreparation.reads-before.reads)
        assertEquals("707 zero has no returned body bytes", 0L, afterPreparation.bytes-before.bytes)
        assertTrue("707 zero metadata measured", afterPreparation.sizes > before.sizes)
        selectedSaved(fixture, PickedUpload707Provider.ZERO_NAME, 0)
        val afterSaved = drained(uri)
        continuity(before, afterSaved)
        assertEquals("707 zero transfer still has no body reads", before.reads, afterSaved.reads)
    }

    @Test(timeout = 240_000)
    fun selectedExactLimitStreamsProviderBytesAndConfirmsSaved() = ownedCase {
        val fixture = newFixture()
        positiveOriginalProbe()
        val uri = pick(PickedUpload707Provider.EXACT_NAME)
        val before = drained(uri)
        assertEquals(65_536L, before.length)
        fixture.assertReady()
        assertTrue("707 fresh caller has no prior file disposition", fixture.call.view.relayFileDispositions.isEmpty())
        val result = AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri)
        assertTrue("707 exact-limit result only admits dispatch", result is AndroidBbs.PickedUploadResult.Submitted)
        selectedSaved(fixture, PickedUpload707Provider.EXACT_NAME, 65_536)
        val after = drained(uri)
        continuity(before, after)
        assertTrue("707 real target provider streaming callbacks", after.reads > before.reads && after.bytes > before.bytes)
        // Proxy/kernel read-ahead is not the helper's application8KiB request boundary.
    }

    @Test(timeout = 180_000)
    fun selectedSizeDriftAfterReturnedReadRefusesBeforeDispatch() = ownedCase {
        val fixture = newFixture()
        positiveOriginalProbe() // Never consume the drift document's scripted first read as setup.
        val uri = pick(PickedUpload707Provider.DRIFT_NAME)
        val before = drained(uri)
        assertEquals(65_536L, before.length)
        check(before.completedReads == 0L) { "707 drift first product-read precondition already consumed" }
        fixture.assertReady()
        val result = AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri)
        val after = drained(uri)
        continuity(before, after)
        check(after.completedReads > 0 && after.lastSize == 65_535L) {
            "707 prerequisite: actual completed body read and fresh changed-size metadata callback not established"
        }
        assertTrue("707 actual first body returned", after.reads > before.reads && after.bytes > before.bytes)
        refused(result, "source-changed")
        val barrier = fixture.call.checkPickedUpload(fixture.area.id, "drift-barrier.bin", 0L)
        assertTrue("707 source-free actor fence completed with no busy/timeout fallback",
            barrier is com.goldenageretro.bbs.BbsDialer.PickedUploadCheck.Selected)
        assertNull("707 no request dispatched", fixture.call.view.relayFileDispositions[UPLOAD])
        assertNull("707 no upload in progress after actor fence", fixture.call.view.sending)
        assertTrue("707 no sent receipt", fixture.call.view.sent.isEmpty())
        fixture.assertInboxUntouched()
    }

    @Test(timeout = 240_000)
    fun directOversizedPickedUriPreservesLegacyStreaming() = ownedCase {
        val fixture = newFixture(direct = true)
        positiveOriginalProbe()
        val uri = pick(PickedUpload707Provider.NAME)
        val before = drained(uri)
        fixture.assertReady() // Asserts actual DIRECT/LEGACY for this explicit fixture mode.
        val result = AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri)
        assertTrue("707 direct65537 dispatch retained", result is AndroidBbs.PickedUploadResult.Submitted)
        PickedUpload707Fixture.await(150_000, "707 actual direct legacy completion") {
            fixture.call.view.sent.contains(PickedUpload707Provider.NAME)
        }
        assertEquals("707 no legacy upload failure", 0, fixture.call.view.notSent)
        assertTrue("707 direct does not manufacture a selected receipt", fixture.call.view.relayFileDispositions.isEmpty())
        verifyPublished(fixture, PickedUpload707Provider.NAME, 65_537)
        val after = drained(uri)
        continuity(before, after)
        assertTrue("707 real direct provider reads", after.reads > before.reads && after.bytes > before.bytes)
    }

    @Test(timeout = 180_000)
    fun staleExpectedCallRefusesBeforeProviderMetadataOrReads() = ownedCase {
        val oldFixture = newFixture()
        positiveOriginalProbe()
        val uri = pick(PickedUpload707Provider.NAME)
        val old = oldFixture.call
        retire(oldFixture) // Actual old owners retire before a fresh real replacement call is constructed.
        val replacement = newFixture()
        replacement.assertReady()
        val before = drained(uri)
        refused(AndroidBbs.uploadPicked(context, old, replacement.area.id, uri), "call-changed")
        val after = drained(uri)
        noSourceAccess(before, after)
        assertNull("707 replacement acquired no upload", replacement.call.view.relayFileDispositions[UPLOAD])
        oldFixture.assertInboxUntouched()
        replacement.assertInboxUntouched()
    }

    @Test(timeout = 180_000)
    fun currentCallRejectsMainThreadAndHeldAndroidLockBeforeMetadata() = ownedCase {
        val fixture = newFixture()
        positiveOriginalProbe()
        val uri = pick(PickedUpload707Provider.NAME)
        val before = drained(uri)
        val mainFailure = AtomicReference<Throwable?>()
        instrumentation.runOnMainSync {
            try { AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri) }
            catch (problem: Throwable) { mainFailure.set(problem) }
        }
        programmerFailure(mainFailure.get(), "off the main thread")
        noSourceAccess(before, drained(uri))
        val monitor = AndroidBbs::class.java.getDeclaredField("lock").let {
            it.isAccessible = true
            checkNotNull(it.get(AndroidBbs))
        }
        var lockedFailure: Throwable? = null
        synchronized(monitor) {
            try { AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri) }
            catch (problem: Throwable) { lockedFailure = problem }
        }
        programmerFailure(lockedFailure, "must not hold AndroidBbs.lock")
        noSourceAccess(before, drained(uri))
        val missingResult = AtomicReference<AndroidBbs.PickedUploadResult?>()
        val missingFailure = AtomicReference<Throwable?>()
        instrumentation.runOnMainSync {
            try { missingResult.set(AndroidBbs.uploadPicked(context, null, fixture.area.id, uri)) }
            catch (problem: Throwable) { missingFailure.set(problem) }
        }
        missingFailure.get()?.let { throw it }
        refused(checkNotNull(missingResult.get()), "call-changed")
        noSourceAccess(before, drained(uri))
        // A legal invocation must reach real preflight; neither programmer guard acquired/leaked the process lease.
        refused(AndroidBbs.uploadPicked(context, fixture.call, fixture.area.id, uri), "relay-too-large")
        val after = drained(uri)
        continuity(before, after)
        assertTrue("707 lawful metadata measured", after.sizes > before.sizes)
        assertEquals("707 no oversized body read", before.reads, after.reads)
        fixture.assertInboxUntouched()
    }

    private fun selectedSaved(fixture: PickedUpload707Fixture, name: String, length: Int) {
        var request: String? = null
        var transfer: String? = null
        PickedUpload707Fixture.await(150_000, "707 exact request/transfer receiver-SAVED") {
            val disposition = fixture.call.view.relayFileDispositions[UPLOAD]
            if (disposition == null) false else {
                assertEquals(UPLOAD, disposition.direction)
                check(disposition.request.matches(Regex("[0-9a-f]{16}"))) { "707 invalid public request identity" }
                val firstRequest = request
                if (firstRequest == null) request = disposition.request
                else assertEquals("707 request stable", firstRequest, disposition.request)
                disposition.transfer?.let { current ->
                    check(current.matches(Regex("[0-9a-f]{16}"))) { "707 invalid public transfer identity" }
                    val firstTransfer = transfer
                    if (firstTransfer == null) transfer = current
                    else assertEquals("707 transfer stable", firstTransfer, current)
                }
                assertFalse("707 exact request has no cleanup error", disposition.cleanupError)
                if (disposition.result == RelayFileDisposition.Result.FAILED || disposition.result == RelayFileDisposition.Result.UNCONFIRMED)
                    throw AssertionError("707 exact upload $request/$transfer ${disposition.result}: ${disposition.reason}")
                disposition.result == RelayFileDisposition.Result.SAVED_REMOTE && transfer != null
            }
        }
        val saved = checkNotNull(fixture.call.view.relayFileDispositions[UPLOAD])
        assertEquals("707 only one new upload disposition", setOf(UPLOAD), fixture.call.view.relayFileDispositions.keys)
        assertEquals(request, saved.request)
        assertEquals(transfer, saved.transfer)
        assertEquals(UPLOAD, saved.direction)
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, saved.result)
        assertFalse(saved.cleanupError)
        assertNull(saved.reason)
        PickedUpload707Fixture.await(5000, "707 saved-name and logical ACK enqueue settle") {
            fixture.call.view.sent.contains(name) && !fixture.call.view.relayFileWorkPending
        }
        assertEquals(0, fixture.call.view.notSent)
        verifyPublished(fixture, name, length)
        // Final identities survive the independent whole-file verification; no transient PENDING sampling obligation.
        val repeated = checkNotNull(fixture.call.view.relayFileDispositions[UPLOAD])
        assertEquals("707 final request stable", saved.request, repeated.request)
        assertEquals("707 final transfer stable", saved.transfer, repeated.transfer)
        assertEquals(UPLOAD, repeated.direction)
        assertEquals(RelayFileDisposition.Result.SAVED_REMOTE, repeated.result)
        assertFalse(repeated.cleanupError)
        Log.i(TAG, JSONObject().put("request", request).put("transfer", transfer).put("direction", UPLOAD)
            .put("result", saved.result.name).put("name", name).put("length", length).toString())
    }

    private fun verifyPublished(fixture: PickedUpload707Fixture, name: String, length: Int) {
        val expected = ByteArray(length) { PickedUpload707Provider.valueAt(it.toLong()) }
        val destination = File(fixture.inbox, name)
        assertTrue("707 exact destination bytes", destination.readBytes().contentEquals(expected))
        val sha = MessageDigest.getInstance("SHA-256").digest(expected)
        // This validates current SHA, containment, sentinel and exact only-introduced filename before allowing cleanup.
        fixture.acceptPublication(name, length.toLong(), sha)
    }

    private fun programmerFailure(problem: Throwable?, message: String) {
        if (problem != null && problem !is IllegalStateException) throw problem
        assertTrue("707 actual programmer guard: $message", problem is IllegalStateException && problem.message?.contains(message) == true)
    }

    private fun refused(result: AndroidBbs.PickedUploadResult, reason: String) {
        val local = result as? AndroidBbs.PickedUploadResult.Refused ?: throw AssertionError("707 expected $reason, got $result")
        assertEquals(reason, local.reason)
    }

    private fun newFixture(direct: Boolean = false): PickedUpload707Fixture {
        val fixture = PickedUpload707Fixture(context, checkNotNull(storage).directory, direct)
        fixtures += fixture // Retain ownership before actual source may start anything.
        fixture.start()
        fixture.connect(instrumentation)
        return fixture
    }

    private fun retire(fixture: PickedUpload707Fixture) {
        try { fixture.close() } catch (problem: Throwable) { explicitRetirementFailure = problem; throw problem }
    }

    private fun ownedCase(body: () -> Unit) {
        var primary: Throwable? = null
        try {
            check(ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { "707 own activity must be RESUMED" }
            PickedUpload707Fixture.await(5000, "707 own foreground window") { ui.activity.hasWindowFocus() }
            if (Build.VERSION.SDK_INT >= 33) check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                "707 prerequisite: root own fresh proof notification grant"
            }
            check(LocalNetworkAccess.allowed(context)) { "707 prerequisite: own API37 local-network grant; none on API30" }
            check(AndroidBbs.call == null && BbsService.current == null && !BbsCallService.running)
            body()
        } catch (problem: Throwable) { primary = problem; methodFailure = problem }
        finally {
            var cleanupFailure: Throwable? = explicitRetirementFailure
            fun cleanup(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val before = cleanupFailure
                    if (before == null) cleanupFailure = problem else if (before !== problem) before.addSuppressed(problem)
                }
            }
            granted.forEach { uri -> cleanup { drained(uri) } }
            fixtures.asReversed().forEach { fixture -> cleanup { fixture.close() } }
            cleanup { instrumentation.runOnMainSync { launchers.forEach { it.unregister() } } }
            cleanupEstablished = cleanupFailure == null
            cleanupFailure?.let { problem ->
                val original = primary
                if (original == null) { primary = problem; methodFailure = problem }
                else if (original !== problem) original.addSuppressed(problem)
                Log.e(TAG, "707 cleanup ERROR; mandatory host process/package retirement", problem)
            }
        }
        primary?.let { throw it }
    }

    private data class Counts(val epoch: String, val uid: Int, val length: Long, val names: Long, val opens: Long,
        val sizes: Long, val reads: Long, val bytes: Long, val completedReads: Long, val lastSize: Long, val totalActive: Long)

    private fun counts(uri: Uri): Counts = context.contentResolver.query(uri,
        arrayOf("epoch", "querying_uid", DocumentsContract.Document.COLUMN_SIZE, "display_name_query_count",
            "descriptor_open_count", "get_size_count", "read_count", "read_bytes", "completed_read_count",
            "last_reported_size", "total_active_descriptor_count"), null, null, null).use { cursor ->
        val row = checkNotNull(cursor)
        check(row.moveToFirst() && row.count == 1)
        Counts(row.getString(0), row.getInt(1), row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5),
            row.getLong(6), row.getLong(7), row.getLong(8), row.getLong(9), row.getLong(10))
    }

    private fun drained(uri: Uri): Counts {
        val first = counts(uri)
        var last = first
        PickedUpload707Fixture.await(2000, "707 all provider descriptors released") { last = counts(uri); last.totalActive == 0L }
        continuity(first, last)
        check(observationSequence < 16) { "707 provider observation bound exceeded" }
        observationSequence++
        Log.i(TAG, JSONObject().put("epoch", last.epoch).put("uid", last.uid).put("length", last.length)
            .put("nameQueries", last.names).put("opens", last.opens).put("sizeCallbacks", last.sizes)
            .put("reads", last.reads).put("bytes", last.bytes).put("completedReads", last.completedReads)
            .put("lastSize", last.lastSize).put("totalActive", last.totalActive).put("observation", observationSequence).toString())
        return last
    }

    private fun continuity(before: Counts, after: Counts) {
        assertEquals("707 immutable provider epoch", before.epoch, after.epoch)
        assertEquals(context.applicationInfo.uid, after.uid)
        assertEquals(before.length, after.length)
        assertTrue("707 no counter reset", after.names >= before.names && after.opens >= before.opens &&
            after.sizes >= before.sizes && after.reads >= before.reads && after.bytes >= before.bytes && after.completedReads >= before.completedReads)
    }

    private fun noSourceAccess(before: Counts, after: Counts) {
        continuity(before, after)
        assertEquals("707 no display-name metadata query", before.names, after.names)
        assertEquals("707 no provider descriptor open", before.opens, after.opens)
        assertEquals("707 no size callback", before.sizes, after.sizes)
        assertEquals("707 no body callback", before.reads, after.reads)
        assertEquals("707 no body bytes", before.bytes, after.bytes)
    }

    private fun positiveOriginalProbe() {
        val uri = pick(PickedUpload707Provider.NAME)
        val before = drained(uri)
        context.contentResolver.openAssetFileDescriptor(uri, "r").use { descriptor ->
            assertEquals(65_537L, checkNotNull(descriptor).length)
        }
        context.contentResolver.openFileDescriptor(uri, "r").use { descriptor ->
            FileInputStream(checkNotNull(descriptor).fileDescriptor).use { stream ->
                assertEquals(PickedUpload707Provider.valueAt(0).toInt() and 255, stream.read())
            }
        }
        val after = drained(uri)
        continuity(before, after)
        check(after.sizes > before.sizes && after.reads > before.reads && after.bytes > before.bytes) {
            "707 positive actual provider/counter precondition not established"
        }
    }

    private fun pick(name: String): Uri {
        val selected = AtomicReference<Uri?>()
        val delivered = AtomicBoolean()
        instrumentation.runOnMainSync {
            val launcher = ui.activity.activityResultRegistry.register("picked-wrapper707-${UUID.randomUUID()}",
                ActivityResultContracts.OpenDocument()) { uri -> selected.set(uri); delivered.set(true) }
            launchers += launcher
            launcher.launch(arrayOf("application/octet-stream"))
        }
        val automation = instrumentation.uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        PickedUpload707Fixture.await(15_000, "707 actual DocumentsUI") {
            automation.rootInActiveWindow?.packageName?.toString()?.contains("documentsui", true) == true
        }
        automation.waitForIdle(100, 1000)
        if (find(automation.rootInActiveWindow, name) == null) {
            if (findRoot(automation.rootInActiveWindow, PickedUpload707Provider.TITLE) == null) click("Show roots")
            click(PickedUpload707Provider.TITLE)
        }
        click(name)
        PickedUpload707Fixture.await(15_000, "707 real Activity URI result") { delivered.get() }
        val uri = checkNotNull(selected.get()) { "707 actual picker canceled" }
        granted += uri
        assertEquals(PickedUpload707Provider.authority(), uri.authority)
        check(context.checkUriPermission(uri, android.os.Process.myPid(), context.applicationInfo.uid,
            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED) { "707 actual target READ grant missing" }
        val snapshot = counts(uri)
        check(UUID.fromString(snapshot.epoch).toString() == snapshot.epoch)
        val firstEpoch = providerEpoch
        if (firstEpoch == null) providerEpoch = snapshot.epoch else assertEquals("707 same provider instance across grants", firstEpoch, snapshot.epoch)
        val document = DocumentsContract.getDocumentId(uri)
        val leaf = when (name) {
            PickedUpload707Provider.NAME -> "oversized.bin"
            PickedUpload707Provider.ZERO_NAME -> "zero.bin"
            PickedUpload707Provider.EXACT_NAME -> "exact.bin"
            PickedUpload707Provider.DRIFT_NAME -> "drift.bin"
            else -> error("707 unreviewed document name")
        }
        check(document == snapshot.epoch + "/" + leaf) { "707 exact current epoch document required" }
        PickedUpload707Fixture.await(5000, "707 focus returned from picker") { ui.activity.hasWindowFocus() }
        return uri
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
        error("707 DocumentsUI prerequisite missing: $label")
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString()?.equals(label, true) == true || node.contentDescription?.toString()?.equals(label, true) == true) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }
    private fun findRoot(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.viewIdResourceName?.endsWith("/roots_list") == true) return find(node, label)
        for (index in 0 until node.childCount) findRoot(node.getChild(index), label)?.let { return it }
        return null
    }

    companion object { private const val TAG = "PickedWrapper707"; private const val UPLOAD = "upload" }
}
