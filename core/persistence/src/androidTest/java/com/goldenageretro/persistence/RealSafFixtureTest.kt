/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.Build
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.execSQL
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.supervisorScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import org.junit.Before
import org.junit.After
import org.junit.runner.RunWith

/** Real DocumentsUI grant and resolver-query boundary; no coordinates or fabricated activity result. */
@RunWith(AndroidJUnit4::class)
class RealSafFixtureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val grants = AndroidPersistedSafGrants(resolver)
    private val tree: Uri = DocumentsContract.buildTreeDocumentUri(FIXTURE_AUTHORITY, ROOT_DOCUMENT_ID)
    private var host: Activity? = null
    private var ownsFixture = false

    @Before fun acquireFreshSystemGrant() {
        assertTrue("Only disposable Android Emulators may run this fixture", Build.HARDWARE in setOf("ranchu", "goldfish"))
        ownsFixture = true
        RealSafFixtureProvider.Events.reset()
        // Every invocation must exercise fresh DocumentsUI approval, never a retained-grant shortcut.
        if (grants.hasPersistedRead(tree)) {
            resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        assertFalse(grants.hasPersistedRead(tree))
        FixtureTreeGrantActivity.reset()
        instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        host = instrumentation.startActivitySync(Intent(context, FixtureTreeGrantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        // The initial-location hint is not guaranteed after provider/package changes. Explicitly
        // select the root from the drawer; a toolbar title with the same text is not that row.
        click(instrumentation, "Show roots")
        click(instrumentation, "Goldenage SAF Fixture", rootsOnly = true)
        awaitText(instrumentation, "FILES FROM GOLDENAGE SAF FIXTURE")
        click(instrumentation, "USE THIS FOLDER")
        click(instrumentation, "ALLOW")
        assertTrue("DocumentsUI did not return", FixtureTreeGrantActivity.awaitResult(10_000))
        val result = requireNotNull(FixtureTreeGrantActivity.result)
        assertEquals(tree, result.uri)
        assertTrue("system tree result did not persist", grants.takePersistedRead(result.uri, result.activityResultFlags))
        assertTrue(grants.hasPersistedRead(tree))
        instrumentation.waitForIdleSync()
        RealSafFixtureProvider.Events.reset()
    }

    @After fun releaseFixture() {
        if (!ownsFixture) return
        RealSafFixtureProvider.Events.releaseBlockedQuery()
        host?.let { activity -> instrumentation.runOnMainSync {
            activity.finishActivity(7)
            activity.finish()
        } }
        if (grants.hasPersistedRead(tree)) resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        RealSafFixtureProvider.Events.reset()
    }

    @Test fun documentsUiGrantFeedsProductionGrantAndResolverReader() = runBlocking {

        // DocumentsUI legitimately queried the tree while rendering it; isolate the production reader call.
        RealSafFixtureProvider.Events.reset()
        val rows = mutableListOf<ScanObservation>()
        assertEquals(SafChildReadResult.Complete, SafChildReader(resolver).read(
            tree,
            ROOT_DOCUMENT_ID,
            CancellationSignal(),
        ) { rows += it })
        assertEquals(listOf("goldenage-fixture-child"), rows.map(ScanObservation::documentId))
        assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
        assertEquals(SafChildReader.projection().toList(), RealSafFixtureProvider.Events.lastChildProjection)
        assertEquals(1, RealSafFixtureProvider.Events.closeCount.get())

        RealSafFixtureProvider.Events.reset()
        RealSafFixtureProvider.Events.mode = RealSafFixtureProvider.Events.Mode.Null
        assertEquals(SafChildReadResult.Unavailable, SafChildReader(resolver).read(tree, ROOT_DOCUMENT_ID,
            CancellationSignal()) { fail("Unavailable provider must not deliver rows") })
        assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
        assertEquals(0, RealSafFixtureProvider.Events.closeCount.get())

        for ((mode, expected) in listOf(
            RealSafFixtureProvider.Events.Mode.Loading to SafChildReadResult.Loading,
            RealSafFixtureProvider.Events.Mode.Notice to SafChildReadResult.ProviderNotice,
        )) {
            RealSafFixtureProvider.Events.reset()
            RealSafFixtureProvider.Events.mode = mode
            assertEquals(expected, SafChildReader(resolver).read(tree, ROOT_DOCUMENT_ID,
                CancellationSignal()) { fail("Incomplete provider result must not deliver rows") })
            assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
            assertEquals(1, RealSafFixtureProvider.Events.closeCount.get())
        }
        RealSafFixtureProvider.Events.reset()
        RealSafFixtureProvider.Events.mode = RealSafFixtureProvider.Events.Mode.Security
        try {
            SafChildReader(resolver).read(tree, ROOT_DOCUMENT_ID, CancellationSignal()) { fail("No rows") }
            fail("SecurityException expected")
        } catch (_: SecurityException) {
            assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
            assertEquals(0, RealSafFixtureProvider.Events.closeCount.get())
        } finally {
            RealSafFixtureProvider.Events.reset()
        }

        supervisorScope {
            RealSafFixtureProvider.Events.reset()
            RealSafFixtureProvider.Events.beginBlockedQuery()
            val signal = CancellationSignal()
            val blocked = async(Dispatchers.Default) {
                SafChildReader(resolver).read(tree, ROOT_DOCUMENT_ID, signal) { fail("No rows") }
            }
            try {
                assertTrue("provider query did not start", RealSafFixtureProvider.Events.awaitQueryStart(5_000))
                signal.cancel()
                assertFalse("reader returned before provider quiesced", blocked.isCompleted)
                RealSafFixtureProvider.Events.releaseBlockedQuery()
                withTimeout(5_000) { blocked.await() }
                fail("Cancellation must win after the blocked provider returns")
            } catch (_: OperationCanceledException) {
                assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
                assertEquals(1, RealSafFixtureProvider.Events.releasedQueryCount.get())
                assertEquals(1, RealSafFixtureProvider.Events.closeCount.get())
            } finally {
                RealSafFixtureProvider.Events.releaseBlockedQuery()
                blocked.join()
                RealSafFixtureProvider.Events.reset()
            }
        }

        // Terminal fixture action: do not recreate a grant after proving release is observable.
        resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertFalse("released tree grant remained visible", grants.hasPersistedRead(tree))
    }

    /**
     * `currentDescriptor` and `openDescriptor` were reached only through a test double, which
     * cannot check either rule that matters here: fields must be read while the cursor is still
     * positioned on the row, and a provider answering with more than one row must be refused
     * rather than have its first row taken. A double asserts the intent and so always agrees.
     */
    @Test fun realDocumentCallsReadOneRowAndRefuseAnAmbiguousProvider() {
        val calls = AndroidDescriptorReaderAndroidDocumentCalls(resolver)
        val child = DocumentsContract.buildDocumentUriUsingTree(tree, CHILD_DOCUMENT_ID)
        val expected = ScanObservationRow("generation", CHILD_DOCUMENT_ID, ROOT_DOCUMENT_ID,
            null, null, null, null, null)

        val observed = requireNotNull(calls.currentDescriptor(child, expected, CancellationSignal()))
        assertEquals(CHILD_DOCUMENT_ID, observed.documentId)
        assertEquals("application/octet-stream", observed.mimeType)
        assertEquals("fixture.bin", observed.displayName)
        assertEquals(1L, observed.sizeBytes)
        // The frozen parent is relationship evidence; the single-document projection has no
        // parent column, so it must survive the read rather than be replaced by null.
        assertEquals(ROOT_DOCUMENT_ID, observed.parentDocumentId)
        assertEquals("generation", observed.generationId)

        RealSafFixtureProvider.Events.duplicateDocumentRow = true
        try {
            assertNull("a provider answering twice for one document must be refused",
                calls.currentDescriptor(child, expected, CancellationSignal()))
        } finally {
            RealSafFixtureProvider.Events.duplicateDocumentRow = false
        }

        // This fixture exposes metadata only, so opening must fail closed rather than propagate.
        assertNull(calls.openDescriptor(child, CancellationSignal()))
        assertTrue(calls.hasPersistedRead(tree))
        assertTrue(calls.isChildDocument(
            DocumentsContract.buildDocumentUriUsingTree(tree, ROOT_DOCUMENT_ID), child))
    }

    @Test fun systemGrantedProviderValidatesBoundedRootScopeContainment() {
        val root = RootScopeDescriptor("personal", FIXTURE_AUTHORITY, ROOT_DOCUMENT_ID)
        val child = RootScopeDescriptor("personal", FIXTURE_AUTHORITY, "goldenage-fixture-child")
        assertEquals(
            RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated,
            androidRootScopeVerifier(resolver).verify(root, child),
        )
    }

    @Test fun heldProviderCannotCompleteAfterStopOrRootReplacement() = runBlocking {
        for (stop in listOf(true, false)) {
            withFixtureStore { store ->
                val generation = seedGeneration(store)
                val scheduler = ScanAdmissionScheduler(store.scanAdmissions(), { 0L }, maxPermits = 1)
                assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
                val permit = requireNotNull(scheduler.acquire().permit)
                val adapter = ScanDirectoryAdapter(store.scans(), scheduler, grants, SafChildReader(resolver))
                supervisorScope {
                    RealSafFixtureProvider.Events.beginBlockedQuery()
                    val running = async(Dispatchers.Default) { adapter.run(permit) }
                    try {
                        assertTrue("adapter provider query did not start", RealSafFixtureProvider.Events.awaitQueryStart(5_000))
                        if (stop) assertEquals(ScanScheduleStopResult.CancellingActive, adapter.stop(generation))
                        else store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'real-root'") }
                        assertFalse("held provider was reported quiescent", running.isCompleted)
                        assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)
                        RealSafFixtureProvider.Events.releaseBlockedQuery()
                        assertEquals(ScanDirectoryAdapterResult.Cancelled, withTimeout(5_000) { running.await() })
                        assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
                        assertEquals(1, RealSafFixtureProvider.Events.releasedQueryCount.get())
                        assertEquals(1, RealSafFixtureProvider.Events.closeCount.get())
                        assertFenced(store, generation)
                        assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
                    } finally {
                        RealSafFixtureProvider.Events.releaseBlockedQuery()
                        running.join()
                        RealSafFixtureProvider.Events.reset()
                    }
                }
            }
        }
    }

    @Test fun systemGrantedProviderControllerStopRecoveryAndLaterExplicitScanStayFenced() = runBlocking {
        withTimeout(15_000) {
            withFixtureStore { store ->
                val roots = StoreLibraryFolderRoots(store)
                assertNotNull(roots.register(LibraryFolderCandidate(
                    tree.toString(), "personal", FIXTURE_AUTHORITY, ROOT_DOCUMENT_ID,
                )))
                val oldEvents = ScanSessionEventCoordinator.open(store, grants, SafChildReader(resolver))
                val old = LibraryScanController.forTesting(store) { oldEvents }
                supervisorScope {
                    RealSafFixtureProvider.Events.reset()
                    RealSafFixtureProvider.Events.beginBlockedQuery()
                    val oldAction = async(Dispatchers.Default) { old.scanGames() }
                    try {
                        assertTrue("controller provider query did not start",
                            RealSafFixtureProvider.Events.awaitQueryStart(5_000))
                        assertEquals(LibraryScanStatus.Stopped, old.stop())
                        assertFalse("Stop waited for the provider to quiesce", oldAction.isCompleted)
                        assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
                        assertEquals(0, RealSafFixtureProvider.Events.closeCount.get())

                        val replacementEvents = ScanSessionEventCoordinator.open(store, grants, SafChildReader(resolver))
                        val replacement = LibraryScanController.forTesting(store) { replacementEvents }
                        assertEquals(LibraryScanStatus.Busy, replacement.recover())
                        assertEquals("Recovery must not query the provider", 1,
                            RealSafFixtureProvider.Events.childQueryCount.get())
                        assertEquals(0L, generationCount(store, "complete_staged"))

                        RealSafFixtureProvider.Events.releaseBlockedQuery()
                        assertEquals(LibraryScanStatus.Stopped, withTimeout(5_000) { oldAction.await() })
                        assertEquals(1, RealSafFixtureProvider.Events.releasedQueryCount.get())
                        assertEquals(1, RealSafFixtureProvider.Events.closeCount.get())
                        val stoppedGeneration = singleGeneration(store, "fenced")
                        assertFenced(store, stoppedGeneration)

                        RealSafFixtureProvider.Events.reset()
                        assertEquals(LibraryScanStatus.Staged, replacement.scanGames())
                        assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
                        assertEquals(1, RealSafFixtureProvider.Events.closeCount.get())
                        assertEquals(1L, generationCount(store, "complete_staged"))
                        assertEquals(1L, generationCount(store, "fenced"))
                    } finally {
                        RealSafFixtureProvider.Events.releaseBlockedQuery()
                        oldAction.join()
                        RealSafFixtureProvider.Events.reset()
                    }
                }
            }
        }
    }

    @Test fun releasedGrantAndChangedRootIssueNoProviderQuery() = runBlocking {
        for (releaseGrant in listOf(false, true)) {
            withFixtureStore { store ->
                val generation = seedGeneration(store)
                val scheduler = ScanAdmissionScheduler(store.scanAdmissions(), { 0L }, maxPermits = 1)
                assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
                val permit = requireNotNull(scheduler.acquire().permit)
                if (releaseGrant) resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                else store.assetTransaction { execSQL("UPDATE library_root SET grantUri = 'content://wrong/tree/root' WHERE rootId = 'real-root'") }
                val result = ScanDirectoryAdapter(store.scans(), scheduler, grants, SafChildReader(resolver)).run(permit)
                assertEquals(if (releaseGrant) ScanDirectoryAdapterResult.GrantUnavailable else ScanDirectoryAdapterResult.Cancelled, result)
                assertEquals(0, RealSafFixtureProvider.Events.childQueryCount.get())
                assertFenced(store, generation)
                assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
            }
        }
    }

    @Test fun realProviderRetryKeepsPublishedSentinelUntilFreshDirectoryEvidence() = runBlocking {
        for ((mode, closesCursor) in listOf(
            RealSafFixtureProvider.Events.Mode.Loading to true,
            RealSafFixtureProvider.Events.Mode.Notice to true,
            RealSafFixtureProvider.Events.Mode.Null to false,
            RealSafFixtureProvider.Events.Mode.Security to false,
        )) {
            withFixtureStore { store ->
                RealSafFixtureProvider.Events.reset()
                val generation = seedGeneration(store)
                seedPublishedSentinel(store)
                var now = 0L
                val scheduler = ScanAdmissionScheduler(store.scanAdmissions(), { now },
                    ScanRetryPolicy(baseDelayMillis = 1_000, maxDelayMillis = 1_000), maxPermits = 1)
                assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
                val first = requireNotNull(scheduler.acquire().permit)
                RealSafFixtureProvider.Events.mode = mode
                val adapter = ScanDirectoryAdapter(store.scans(), scheduler, grants, SafChildReader(resolver))
                assertEquals(ScanDirectoryAdapterResult.Retrying, adapter.run(first))
                assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
                assertEquals(if (closesCursor) 1 else 0, RealSafFixtureProvider.Events.closeCount.get())
                assertRetryRetainsSentinel(store, generation)
                assertEquals(ScanScheduleAcquireResult.Waiting, scheduler.acquire().result)

                now = 1_000L
                RealSafFixtureProvider.Events.reset()
                val replacement = requireNotNull(scheduler.acquire().permit)
                assertEquals(ScanDirectoryAdapterResult.DirectoryComplete, adapter.run(replacement))
                assertEquals(1, RealSafFixtureProvider.Events.childQueryCount.get())
                store.assetTransaction {
                    assertEquals(1L, count("SELECT COUNT(*) FROM content_set WHERE setId = 'retained-set'"))
                    assertEquals(1L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
                    assertEquals("complete", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = '$ROOT_DOCUMENT_ID'"))
                }
                val checkpoint = store.scanAdmissions().checkpoint(generation)
                assertEquals(ScanAdmissionCheckpoints.CHARGED, checkpoint?.phase)
                assertEquals(2, checkpoint?.attemptsStarted)
            }
        }
    }

    @Test fun rootFinishGateRequiresLiveGrantAndFencesChangedRoots() = runBlocking {
        // Grant release is terminal for this one fresh picker approval, so run it last.
        for (failure in listOf("none", "root", "grant")) {
            withFixtureStore { store ->
                RealSafFixtureProvider.Events.reset()
                val generation = seedGeneration(store)
                seedPublishedSentinel(store)
                val scheduler = ScanAdmissionScheduler(store.scanAdmissions(), { 0L }, maxPermits = 1)
                assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
                val permit = requireNotNull(scheduler.acquire().permit)
                assertEquals(ScanDirectoryAdapterResult.DirectoryComplete,
                    ScanDirectoryAdapter(store.scans(), scheduler, grants, SafChildReader(resolver)).run(permit))
                if (failure == "grant") resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (failure == "root") store.assetTransaction {
                    execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'real-root'")
                }
                val result = ScanRootFinishGate(store.scans(), scheduler, grants).finish(permit)
                assertEquals(when (failure) {
                    "none" -> ScanRootFinishResult.Completed
                    "grant" -> ScanRootFinishResult.GrantUnavailable
                    else -> ScanRootFinishResult.Fenced
                }, result)
                store.assetTransaction {
                    assertEquals(1L, count("SELECT COUNT(*) FROM content_set WHERE setId = 'retained-set'"))
                    assertEquals(if (failure == "none") "complete_staged" else "fenced",
                        text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
                    assertEquals(0L, count("SELECT COUNT(*) FROM content_set WHERE rootId = 'real-root' AND setId != 'retained-set'"))
                }
                assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(generation)?.phase)
                assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
            }
        }
    }

    private suspend fun withFixtureStore(block: suspend (DurableStore) -> Unit) {
        val name = "persistence-test-real-saf-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try { block(store) } finally { store.close(); deleteTestDatabase(context, name) }
    }

    private suspend fun seedGeneration(store: DurableStore): UUID {
        store.assetTransaction {
            usePrepared("INSERT INTO library_root(rootId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('real-root', ?, 'available', 1, 'personal', ?, ?)") {
                it.bindText(1, tree.toString()); it.bindText(2, FIXTURE_AUTHORITY); it.bindText(3, ROOT_DOCUMENT_ID); it.step()
            }
        }
        return UUID.randomUUID().also {
            assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(it, "real-root", 1, ROOT_DOCUMENT_ID, 1)))
        }
    }

    private suspend fun seedPublishedSentinel(store: DurableStore) = store.assetTransaction {
        execSQL("INSERT INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('retained-game', 'rom', NULL, 1, 0)")
        execSQL("INSERT INTO content_set(setId, gameId, rootId, relationshipVersion) VALUES ('retained-set', 'retained-game', 'real-root', 1)")
    }

    private suspend fun assertRetryRetainsSentinel(store: DurableStore, generation: UUID) {
        val checkpoint = store.scanAdmissions().checkpoint(generation)
        assertEquals(ScanAdmissionCheckpoints.QUEUED, checkpoint?.phase)
        assertEquals(1, checkpoint?.attemptsStarted)
        assertEquals(1_000L, checkpoint?.retryDelayMillis)
        store.assetTransaction {
            assertEquals("staging", text("SELECT state FROM scan_generation WHERE generationId = '$generation'"))
            assertEquals("pending", text("SELECT state FROM scan_frontier WHERE generationId = '$generation' AND documentId = '$ROOT_DOCUMENT_ID'"))
            assertEquals(0L, count("SELECT COUNT(*) FROM scan_observation WHERE generationId = '$generation'"))
            assertEquals(1L, count("SELECT COUNT(*) FROM content_set WHERE setId = 'retained-set'"))
        }
    }

    private suspend fun assertFenced(store: DurableStore, generation: UUID) {
        assertEquals(ScanAdmissionCheckpoints.TERMINAL, store.scanAdmissions().checkpoint(generation)?.phase)
        store.assetTransaction {
            usePrepared("SELECT state FROM scan_generation WHERE generationId = ?") {
                it.bindText(1, generation.toString()); check(it.step()); assertEquals("fenced", it.getText(0))
            }
            for (sql in listOf("SELECT COUNT(*) FROM scan_observation", "SELECT COUNT(*) FROM scan_frontier WHERE state = 'complete'", "SELECT COUNT(*) FROM content_set")) {
                usePrepared(sql) { check(it.step()); assertEquals(0L, it.getLong(0)) }
            }
        }
    }

    private suspend fun generationCount(store: DurableStore, state: String): Long = store.assetTransaction {
        usePrepared("SELECT COUNT(*) FROM scan_generation WHERE state = ?") {
            it.bindText(1, state); check(it.step()); it.getLong(0)
        }
    }

    private suspend fun singleGeneration(store: DurableStore, state: String): UUID = store.assetTransaction {
        usePrepared("SELECT generationId FROM scan_generation WHERE state = ?") {
            it.bindText(1, state); check(it.step()); UUID.fromString(it.getText(0))
        }
    }

    private suspend fun androidx.room.PooledConnection.count(sql: String): Long =
        usePrepared(sql) { check(it.step()); it.getLong(0) }
    private suspend fun androidx.room.PooledConnection.text(sql: String): String =
        usePrepared(sql) { check(it.step()); it.getText(0) }

    private fun click(instrumentation: android.app.Instrumentation, label: String, rootsOnly: Boolean = false) {
        val ui = instrumentation.uiAutomation
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            ui.waitForIdle(100, 1_000)
            // DocumentsUI can replace its roots row after accessibility lookup. Reacquire
            // after a refused click; never repeat an action that reported success.
            val node = if (rootsOnly) findInRoots(ui.rootInActiveWindow, label) else find(ui.rootInActiveWindow, label)
            if (node == null || !node.isEnabled) continue
            var clickable: AccessibilityNodeInfo? = node
            while (clickable != null && !clickable.isClickable) clickable = clickable.parent
            if (clickable?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
        }
        throw AssertionError("DocumentsUI control could not be clicked within its deadline: $label")
    }

    private fun awaitText(instrumentation: android.app.Instrumentation, label: String) {
        val ui = instrumentation.uiAutomation
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            ui.waitForIdle(100, 1_000)
            if (find(ui.rootInActiveWindow, label) != null) return
        }
        throw AssertionError("DocumentsUI state missing: $label")
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString()?.equals(label, ignoreCase = true) == true ||
            node.contentDescription?.toString()?.equals(label, ignoreCase = true) == true) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }

    private fun findInRoots(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.viewIdResourceName?.endsWith("/roots_list") == true) return find(node, label)
        for (index in 0 until node.childCount) findInRoots(node.getChild(index), label)?.let { return it }
        return null
    }

    private companion object {
        const val FIXTURE_AUTHORITY = "com.goldenageretro.persistence.test.saf-fixture"
        const val ROOT_DOCUMENT_ID = "goldenage-fixture-root"
        const val CHILD_DOCUMENT_ID = "goldenage-fixture-child"
    }
}
