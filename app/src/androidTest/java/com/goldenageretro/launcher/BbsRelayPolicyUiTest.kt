/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import android.util.Log
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.R as BbsR
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Ordinary Manage/storage only. No actor, relay, grant, provider, permission or production setting hook. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BbsRelayPolicyUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var storage: AndroidBbsTestStorage.Lease? = null
    private var primary: Throwable? = null
    private var cachedPolicyState: BbsState? = null
    private var originalData: Map<String, String> = emptyMap()
    private var imeGeometryBefore: FieldGeometry? = null
    private var imeGeometryAfter: FieldGeometry? = null

    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "com.goldenageretro.launcher.proof") { "710 disposable proof pair required" }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "710 disposable AVD required" }
            assertOff()
            originalData = personalData()
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            var cleanup: Throwable? = null
            fun checkOwned(action: () -> Unit) {
                try { action() } catch (problem: Throwable) {
                    val before = cleanup
                    if (before == null) cleanup = problem else if (before !== problem) before.addSuppressed(problem)
                }
            }
            checkOwned {
                val snapshot = AndroidBbs.relayPolicyForUi()
                check(snapshot == null || snapshot.write == BbsState.RelayWrite.DURABLE) {
                    "710 pending cleanup unknown; host package/process retirement required"
                }
                val end = System.nanoTime() + 10_000_000_000L
                while (AndroidBbs.inFront) {
                    check(System.nanoTime() < end) { "710 activity disposal did not withdraw foreground" }
                    Thread.sleep(25)
                }
                assertOff()
                storage?.close()
            }
            checkOwned { assertTrue("710 original BBS/call data unchanged", originalData == personalData()) }
            cleanup?.let { problem ->
                val before = primary
                if (before == null) throw problem
                if (before !== problem) before.addSuppressed(problem)
                Log.e(TAG, "710 outer fixture cleanup ERROR")
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test(timeout = 180_000)
    fun manageRelayPolicyPersistsWithoutSaveAcrossActivityRecreationAndLeavingManage() = ownedCase {
        openManage()
        val initial = policy()
        assertTrue("710 fresh policy disabled and durable", initial.draft.isEmpty() && !initial.permitted &&
            initial.write == BbsState.RelayWrite.DURABLE)
        controllerAndIme()
        replace(ENDPOINT_A, permitted = false)
        saved(ENDPOINT_A, permitted = false, valid = true)
        clickEdit(BbsR.string.bbs_relay_permit, ENDPOINT_A, permitted = true)
        // Leave the editor normally; persistence is owned by the foreground application, never this screen.
        press(text(BbsR.string.bbs_back))
        press(context.getString(R.string.library))
        val old = ui.activity
        assertTrue("710 recreate begins in own resumed activity", old.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && old.hasWindowFocus())
        ui.activityRule.scenario.recreate()
        assertNotSame("710 real activity instance recreated", old, ui.activity)
        awaitInitialShell()
        openManage()
        saved(ENDPOINT_A, permitted = true, valid = true)
        disk(ENDPOINT_A, permitted = true, valid = true)
        capture("saved-recreated")
    }

    @Test(timeout = 180_000)
    fun manageRelayPolicyRefusesWholeOversizedEditAndShowsPermissionChanges() = ownedCase {
        openManage()
        replace("http://example.invalid/files", permitted = false)
        saved("http://example.invalid/files", permitted = false, valid = false)
        visible(text(BbsR.string.bbs_relay_invalid)).assertIsDisplayed()
        replace(ENDPOINT_A, permitted = false)
        saved(ENDPOINT_A, permitted = false, valid = true)
        clickEdit(BbsR.string.bbs_relay_permit, ENDPOINT_A, permitted = true)
        saved(ENDPOINT_A, permitted = true, valid = true)
        val before = policy()
        val oversized = "wss://example.invalid/" + "é".repeat(1_025)
        assertTrue("710 genuine well-formed UTF8 fixture exceeds whole cap", oversized.toByteArray(Charsets.UTF_8).size > 2_048)
        editField().performSemanticsAction(SemanticsActions.SetText) { action ->
            check(action(AnnotatedString(oversized))) { "710 actual SetText action was refused by semantics" }
            val after = policy()
            assertTrue("710 oversized edit retained exact acknowledged predecessor", after.draft == before.draft &&
                after.permitted == before.permitted && after.write == BbsState.RelayWrite.DURABLE)
        }
        assertDraft(before.draft)
        visible(text(BbsR.string.bbs_relay_too_long)).assertIsDisplayed()
        assertOff()
        capture("oversized-refused")
        replace(ENDPOINT_B, permitted = false)
        saved(ENDPOINT_B, permitted = false, valid = true)
        visible(text(BbsR.string.bbs_relay_permission_needed)).assertIsDisplayed()
        clickEdit(BbsR.string.bbs_relay_permit, ENDPOINT_B, permitted = true)
        saved(ENDPOINT_B, permitted = true, valid = true)
        clickEdit(BbsR.string.bbs_relay_disable, ENDPOINT_B, permitted = false)
        saved(ENDPOINT_B, permitted = false, valid = true)
        disk(ENDPOINT_B, permitted = false, valid = true)
        capture("disabled-saved")
    }

    @Test(timeout = 180_000)
    fun internalReceivingFolderIsReachableWithSystemPickerAndPersists() = ownedCase {
        openManage()
        val request = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE)
        assertTrue("719 real system picker is installed", context.packageManager.resolveActivity(request,
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY) != null)
        fun policyValues() = policy().let { listOf(it.draft, it.valid, it.permitted, it.write, it.problem) }
        val before = policyValues()
        val label = "Use internal BBS folder"
        assertTrue("719 explicit internal folder action must exist with a system picker", present(label))
        press(label)
        val expected = com.goldenageretro.bbs.android.OwnedBbsStorage.uri(context, "internal", "")
        ui.waitUntil(10_000) { AndroidBbs.state(context).let { it.folder == expected.toString() && it.writeProblem == null } }
        assertTrue("719 app-owned location exists", com.goldenageretro.bbs.android.OwnedBbsStorage.directory(context, expected)?.isDirectory == true)
        val reopened = BbsState.open(BbsStateStore(File(checkNotNull(storage).directory, "bbs"),
            syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
        assertTrue("719 exact internal choice is on disk", reopened.folder == expected.toString())
        assertTrue("719 choice preserved relay settings", policyValues() == before)
        assertOff()
        ui.activityRule.scenario.recreate()
        awaitInitialShell()
        // Manage is intentionally rememberSaveable; recreation restores it instead of the BBS home.
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_relay_settings)) }
        cachedPolicyState = AndroidBbs.state(context)
        assertTrue("719 internal folder persisted across recreation", AndroidBbs.state(context).folder == expected.toString())
        visible(context.getString(BbsR.string.bbs_folder_is, "bbs-files")).assertIsDisplayed()
        assertTrue("719 recreated choice preserves relay settings", policyValues() == before)
        assertOff()
    }

    private fun assertOff() {
        assertNull("710 BBS stayed off", BbsService.current)
        assertNull("710 no outgoing caller", AndroidBbs.call)
        assertFalse("710 no outgoing call service", BbsCallService.running)
    }
    private fun text(id: Int) = context.getString(id)
    private fun policy() = checkNotNull(AndroidBbs.relayPolicyForUi()) { "710 cached policy unavailable" }
    private fun present(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    private fun visible(label: String) = ui.onAllNodesWithText(label).onFirst().apply { performScrollTo() }
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        // The tab strip is not a scroll child; only scroll controls with a real containing viewport.
        if (hasVerticalParent(node.fetchSemanticsNode())) node.performScrollTo()
        node.assertIsDisplayed(); node.assertIsEnabled()
        node.performClick()
    }
    private fun hasVerticalParent(node: androidx.compose.ui.semantics.SemanticsNode): Boolean {
        var parent = node.parent
        while (parent != null) {
            if (parent.config.contains(SemanticsProperties.VerticalScrollAxisRange)) return true
            parent = parent.parent
        }
        return false
    }
    private fun editField() = ui.onNode(hasSetTextAction() and
        hasAnyAncestor(hasContentDescription(text(BbsR.string.bbs_relay_address))), useUnmergedTree = true)
        .apply { performScrollTo(); assertIsDisplayed(); assertIsEnabled() }

    private fun assertDraft(expected: String) {
        val actual = editField().fetchSemanticsNode().config.getOrElse(SemanticsProperties.EditableText) { AnnotatedString("") }.text
        assertTrue("710 displayed field retains exact whole draft", actual == expected)
    }
    private fun replace(draft: String, permitted: Boolean) {
        editField().performSemanticsAction(SemanticsActions.SetText) { action ->
            check(action(AnnotatedString(draft))) { "710 actual SetText action unavailable" }
            pending(draft, permitted)
        }
    }
    private fun clickEdit(id: Int, draft: String, permitted: Boolean) {
        val button = ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst()
        button.performScrollTo(); button.assertIsDisplayed(); button.assertIsEnabled()
        button.performSemanticsAction(SemanticsActions.OnClick) { action ->
            check(action()) { "710 actual editor button action unavailable" }
            pending(draft, permitted)
        }
    }
    private fun pending(draft: String, permitted: Boolean) {
        val snapshot = policy()
        assertTrue("710 real UI event reserved exact pending draft/consent", snapshot.draft == draft &&
            snapshot.permitted == permitted && snapshot.write == BbsState.RelayWrite.PENDING)
        // Captured on the test thread: no facade lock/I/O is acquired by this genuine UI-event observation.
        assertNull("710 pending revision cannot enable a new actor", checkNotNull(cachedPolicyState).relayEndpointForNewActor())
    }
    private fun saved(draft: String, permitted: Boolean, valid: Boolean) {
        ui.waitUntil(15_000) {
            val snapshot = policy()
            snapshot.draft == draft && snapshot.permitted == permitted && snapshot.valid == valid &&
                snapshot.write == BbsState.RelayWrite.DURABLE
        }
        assertDraft(draft)
        ui.waitUntil(5_000) { present(text(BbsR.string.bbs_relay_saved)) }
        visible(text(BbsR.string.bbs_relay_saved)).assertIsDisplayed()
        assertOff()
    }
    private fun disk(draft: String, permitted: Boolean, valid: Boolean) {
        // Test thread, after actual DURABLE. Valid-copy reopen is read-only; no cache replacement/restore trick.
        val directory = File(checkNotNull(storage).directory, "bbs")
        check(directory.isDirectory) { "710 actual state directory missing" }
        val restored = BbsState.open(BbsStateStore(directory, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
        val snapshot = restored.relayPolicy()
        assertTrue("710 actual disk reopen preserves draft, permission and acknowledgment", snapshot.draft == draft &&
            snapshot.permitted == permitted && snapshot.valid == valid && snapshot.write == BbsState.RelayWrite.DURABLE)
        assertTrue("710 restored endpoint follows exact permission", (restored.relayEndpointForNewActor() != null) == permitted)
    }
    private fun openManage() {
        press(context.getString(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_state_off)) }
        assertOff()
        press(text(BbsR.string.bbs_manage))
        press(text(BbsR.string.bbs_settings_connection))
        ui.waitUntil(10_000) { present(text(BbsR.string.bbs_relay_settings)) }
        cachedPolicyState = AndroidBbs.state(context) // Public offline authority, on the test thread only.
        editField()
    }
    private fun awaitInitialShell() {
        val activity = ui.activity
        ui.waitUntil(15_000) {
            ui.activity === activity && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                activity.hasWindowFocus() && ui.onAllNodesWithText(context.getString(R.string.bbs_tab))
                    .filter(hasClickAction()).onFirst().isDisplayed() &&
                listOf(R.string.recovery_starting_title, R.string.recovery_title, R.string.restoring_title)
                    .none { present(context.getString(it)) }
        }
        ui.onAllNodesWithText(context.getString(R.string.bbs_tab)).filter(hasClickAction()).onFirst().assertIsDisplayed()
    }
    private fun keyboardUp(): Boolean {
        var up = false
        ui.activityRule.scenario.onActivity { activity ->
            up = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return up
    }
    private fun controllerAndIme() {
        assertFalse("710 initial keyboard is down", keyboardUp())
        fun fieldFocused(): Boolean {
            val node = editField().fetchSemanticsNode()
            return node.config.getOrElse(SemanticsProperties.Focused) { false } ||
                node.parent?.config?.getOrElse(SemanticsProperties.Focused) { false } == true
        }
        for (step in 0 until 40) {
            if (fieldFocused()) break
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
            ui.waitForIdle()
            assertFalse("710 D-pad focus alone never opens IME", keyboardUp())
        }
        assertTrue("710 real D-pad reached endpoint field", fieldFocused())
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BUTTON_A)
        ui.waitUntil(5_000) { keyboardUp() }
        ui.waitForIdle()
        imeGeometryBefore = observeFieldGeometry()
        val node = editField().fetchSemanticsNode()
        var parent = node.parent
        while (parent != null && !parent.config.contains(SemanticsProperties.VerticalScrollAxisRange)) parent = parent.parent
        val viewport = checkNotNull(parent) { "710 endpoint has no actual scroll viewport" }
        val x = node.positionInRoot.x; val y = node.positionInRoot.y
        val vx = viewport.positionInRoot.x; val vy = viewport.positionInRoot.y
        assertTrue("710 field and viewport positive sizes", node.size.width > 0 && node.size.height > 0 &&
            viewport.size.width > 0 && viewport.size.height > 0)
        assertTrue("710 whole unclipped field width inside actual viewport", x >= vx - 1f && x + node.size.width <= vx + viewport.size.width + 1f)
        assertTrue("710 whole unclipped field height inside actual IME viewport", y >= vy - 1f && y + node.size.height <= vy + viewport.size.height + 1f)
        val after = observeFieldGeometry().also { imeGeometryAfter = it }
        val box = after.outer; val actualViewport = after.viewport
        assertTrue("710 decorated field and viewport positive sizes", box.width > 0 && box.height > 0 &&
            actualViewport.width > 0 && actualViewport.height > 0)
        assertTrue("710 whole unclipped decorated field width inside actual viewport", box.x >= actualViewport.x - 1f &&
            box.x + box.width <= actualViewport.x + actualViewport.width + 1f)
        assertTrue("710 whole unclipped decorated field height inside actual IME viewport", box.y >= actualViewport.y - 1f &&
            box.y + box.height <= actualViewport.y + actualViewport.height + 1f)
        capture("ime-visible")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(5_000) { !keyboardUp() }
    }
    private data class FieldExtent(val id: Int, val x: Float, val y: Float, val width: Int, val height: Int)
    private data class FieldGeometry(val inner: FieldExtent, val outer: FieldExtent, val viewport: FieldExtent)

    /** Raw semantics only: observing either stage must not scroll, focus or click the field. */
    private fun observeFieldGeometry(): FieldGeometry {
        val label = text(BbsR.string.bbs_relay_address)
        val inner = ui.onNode(hasSetTextAction() and hasAnyAncestor(hasContentDescription(label)),
            useUnmergedTree = true).fetchSemanticsNode()
        // onNode/fetchSemanticsNode requires exactly one match; this labelled node owns Field's border/padding.
        val outer = ui.onNode(hasContentDescription(label), useUnmergedTree = true).fetchSemanticsNode()
        var ancestor = inner.parent
        while (ancestor != null && ancestor.id != outer.id) ancestor = ancestor.parent
        check(ancestor != null) { "710 labelled decorated field is not the actual editable node ancestor" }
        var parent = outer.parent
        while (parent != null && !parent.config.contains(SemanticsProperties.VerticalScrollAxisRange)) parent = parent.parent
        val viewport = checkNotNull(parent) { "710 decorated endpoint has no actual scroll viewport" }
        fun extent(node: androidx.compose.ui.semantics.SemanticsNode) = FieldExtent(node.id,
            node.positionInRoot.x, node.positionInRoot.y, node.size.width, node.size.height)
        return FieldGeometry(extent(inner), extent(outer), extent(viewport))
    }

    private fun personalData(): Map<String, String> = listOf("bbs", "bbs-calls").flatMap { name ->
        val directory = File(context.noBackupFilesDir, name)
        if (directory.exists()) directory.walkTopDown().filter { it.isFile }.toList() else emptyList()
    }.associate { file -> file.relativeTo(context.noBackupFilesDir).path to MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) } }

    private fun ownedCase(body: () -> Unit) {
        try {
            awaitInitialShell()
            assertOff()
            body()
            assertTrue("710 no pending policy remains before normal disposal", policy().write == BbsState.RelayWrite.DURABLE)
        } catch (problem: Throwable) {
            primary = problem
            try { capture("failure") } catch (capture: Throwable) { if (capture !== problem) problem.addSuppressed(capture) }
            // Do not clear, retry or restore pending state over a failed assertion. Outer lease guard stays strict.
            throw problem
        }
    }
    private fun capture(stage: String) {
        check(stage in setOf("ime-visible", "saved-recreated", "oversized-refused", "disabled-saved", "failure"))
        val parent = context.cacheDir.canonicalFile
        val directory = File(parent, "relay-ui710-evidence-${UUID.randomUUID()}")
        check(directory.mkdir() && directory.canonicalFile == directory.absoluteFile && directory.canonicalFile.parentFile == parent)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "710 screenshot unavailable" }
        try {
            File(directory, "screen.png").outputStream().use { stream ->
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)) { "710 screenshot compression failed" }
            }
        } finally { bitmap.recycle() }
        File(directory, "state.txt").writeText(buildString {
            appendLine("stage=$stage")
            appendLine("activity=${ui.activity.lifecycle.currentState} focus=${ui.activity.hasWindowFocus()}")
            appendLine("ime=${keyboardUp()} host=${BbsService.current != null} caller=${AndroidBbs.call != null}")
            appendLine("imeGeometryBefore=$imeGeometryBefore")
            appendLine("imeGeometryAfter=$imeGeometryAfter")
            AndroidBbs.relayPolicyForUi()?.let { appendLine("valid=${it.valid} permitted=${it.permitted} write=${it.write} draftBytes=${it.draft.toByteArray(Charsets.UTF_8).size}") }
        })
        Log.i(TAG, JSONObject().put("evidence", directory.name).put("stage", stage).toString())
    }
    companion object {
        private const val TAG = "RelayUi710"
        private const val ENDPOINT_A = "wss://example.invalid/files?r=1"
        private const val ENDPOINT_B = "wss://example.invalid/other?r=2"
    }
}
