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
import android.content.ContentValues
import android.content.Intent
import android.database.CursorWrapper
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** System external-storage provider evidence using only a newly owned, generated AVD fixture. */
@RunWith(AndroidJUnit4::class)
class LocalSafProviderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val grants = AndroidPersistedSafGrants(resolver)

    @Test fun systemProviderGrantEnumerationAndRevocationRetainPriorState() = runBlocking {
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Disposable Android Emulator required" }
        val provider = requireNotNull(context.packageManager.resolveContentProvider(AUTHORITY, 0))
        assertNotEquals("Must cross a real provider UID boundary", Process.myUid(), provider.applicationInfo.uid)
        val packageInfo = context.packageManager.getPackageInfo(provider.packageName, 0)
        val fixtureId = UUID.randomUUID()
        val folder = "$FOLDER_PREFIX$fixtureId"
        val documentId = "primary:Download/$folder"
        val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, documentId)
        val fixtureBytes = "Generated Goldenage SAF fixture $fixtureId\n".toByteArray(Charsets.UTF_8)
        val media = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "fixture.txt")
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/$folder/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        var host: Activity? = null
        val databaseName = "persistence-test-local-saf-$fixtureId.db"
        var store: DurableStore? = null
        try {
            requireNotNull(resolver.openOutputStream(media)).use { it.write(fixtureBytes) }
            assertEquals(1, resolver.update(media, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null))
            val originalHash = hash(media)
            assertEquals(digest(fixtureBytes), originalHash)
            assertFalse(grants.hasPersistedRead(tree))
            assertQueryDenied(tree, documentId, "before grant")

            FixtureTreeGrantActivity.reset()
            instrumentation.uiAutomation.serviceInfo = instrumentation.uiAutomation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            host = instrumentation.startActivitySync(Intent(context, FixtureTreeGrantActivity::class.java)
                .setData(DocumentsContract.buildDocumentUri(AUTHORITY, documentId))
                .putExtra(FixtureTreeGrantActivity.KEEP_RESULT_HOST, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            awaitControl(folder)
            click("USE THIS FOLDER")
            click("ALLOW")
            assertTrue("DocumentsUI result missing", FixtureTreeGrantActivity.awaitResult(10_000))
            val result = requireNotNull(FixtureTreeGrantActivity.result)
            assertEquals(tree, result.uri)
            assertTrue(grants.takePersistedRead(tree, result.activityResultFlags))
            assertTrue(grants.hasPersistedRead(tree))
            // Finish the picker host; this alone does not prove all transient grants are gone.
            val grantHost = requireNotNull(host)
            instrumentation.runOnMainSync { grantHost.finishAndRemoveTask() }
            instrumentation.waitForIdleSync()

            val database = DurableStore.open(context, databaseName)
            store = database
            val generation = seed(database, tree, documentId)
            val scheduler = ScanAdmissionScheduler(database.scanAdmissions(), { 0L }, maxPermits = 1)
            assertEquals(ScanScheduleRequestResult.Queued, scheduler.request(generation))
            val permit = requireNotNull(scheduler.acquire().permit)
            var queries = 0
            var closes = 0
            val reader = SafChildReader { uri, projection, signal ->
                assertEquals(DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId), uri)
                assertArrayEquals(SafChildReader.projection(), projection)
                queries++
                resolver.query(uri, projection, null, null, null, signal)?.let { cursor ->
                    object : CursorWrapper(cursor) {
                        override fun close() { try { super.close() } finally { closes++ } }
                    }
                }
            }
            val started = SystemClock.elapsedRealtime()
            assertEquals(ScanDirectoryAdapterResult.DirectoryComplete,
                ScanDirectoryAdapter(database.scans(), scheduler, grants, reader).run(permit))
            val elapsed = SystemClock.elapsedRealtime() - started
            assertEquals(1, queries)
            assertEquals(1, closes)
            database.assetTransaction {
                usePrepared("SELECT documentId, displayName, sizeBytes FROM scan_observation WHERE generationId = ?") {
                    it.bindText(1, generation.toString())
                    assertTrue(it.step())
                    assertEquals("$documentId/fixture.txt", it.getText(0))
                    assertEquals("fixture.txt", it.getText(1))
                    assertEquals(fixtureBytes.size.toLong(), it.getLong(2))
                    assertFalse(it.step())
                }
            }
            val scopedRoot = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            val scopedChild = DocumentsContract.buildDocumentUriUsingTree(tree, "$documentId/fixture.txt")
            assertTrue("Containment must work through the selected tree grant", DocumentsContract.isChildDocument(resolver, scopedRoot, scopedChild))
            assertEquals(originalHash, hash(scopedChild))
            resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            assertFalse(grants.hasPersistedRead(tree))
            assertEquals(ScanRootFinishResult.GrantUnavailable,
                ScanRootFinishGate(database.scans(), scheduler, grants).finish(permit))
            assertEquals(1, queries) // The gate did not perform another child query.
            // releasePersistableUriPermission intentionally preserves non-persistent grants.
            // Revoke this app's grants to this UUID-owned fixture via the public Android API.
            context.revokeUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val revokeQueries = awaitRevokedQueryDenial(tree, documentId)
            database.assetTransaction {
                usePrepared("SELECT state FROM scan_generation WHERE generationId = ?") {
                    it.bindText(1, generation.toString()); assertTrue(it.step()); assertEquals("fenced", it.getText(0))
                }
                usePrepared("SELECT setId FROM content_set") {
                    assertTrue(it.step()); assertEquals("retained-set", it.getText(0)); assertFalse(it.step())
                }
            }
            assertEquals(ScanAdmissionCheckpoints.TERMINAL, database.scanAdmissions().checkpoint(generation)?.phase)
            assertEquals(ScanScheduleAcquireResult.Empty, scheduler.acquire().result)
            assertEquals(originalHash, hash(media))
            instrumentation.sendStatus(0, Bundle().apply {
                // Telemetry must occupy whole lines. Without the leading newline this merges with
                // the runner's class header, and the observer cannot count the class at all --
                // which is why this class has never been gate-confirmable.
                putString("stream", "\nLocal SAF: provider=${provider.packageName}/${packageInfo.longVersionCode}, " +
                    "providerUid=${provider.applicationInfo.uid}, clientUid=${Process.myUid()}, " +
                    "queries=$queries closes=$closes rows=1 directoryMillis=$elapsed revokeProbes=$revokeQueries sha256=$originalHash; " +
                    "scopedContainment=true; pre-grant and post-self-revocation query denied; persisted-release gate and retained sentinel verified\n")
            })
        } finally {
            try {
                host?.let { activity -> instrumentation.runOnMainSync { activity.finishAndRemoveTask() } }
                if (grants.hasPersistedRead(tree)) resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.revokeUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } finally {
                try { store?.close(); deleteTestDatabase(context, databaseName) }
                finally {
                    try { assertEquals("Delete only the exact owned MediaStore fixture", 1, resolver.delete(media, null, null)) }
                    finally { removeOwnedFolder(folder) }
                }
            }
        }
        // A run leaves no fixture folder behind, this run's or an earlier one's (INV-320).
        assertEquals("Goldenage-SAF-* folders left in Download", emptyList<String>(), leftFixtureFolders())
    }

    /**
     * MediaStore makes the folder for a fixture's relative path and never removes it, so deleting the fixture alone left
     * one empty `Goldenage-SAF-<uuid>` folder per run (about 70 on the API 37 emulator by 2026-09-29; INV-320). The shell's
     * `rmdir` removes only this run's own folder, and only when it is empty: nothing else in Download is ever touched.
     */
    private fun removeOwnedFolder(folder: String) {
        shell("rmdir $DOWNLOAD/$folder")
    }

    private fun leftFixtureFolders(): List<String> =
        shell("ls $DOWNLOAD").lines().map { it.trim() }.filter { it.startsWith(FOLDER_PREFIX) }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    private suspend fun seed(store: DurableStore, tree: Uri, documentId: String): UUID {
        store.assetTransaction {
            usePrepared("INSERT INTO library_root(rootId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('local-root', ?, 'available', 1, 'personal', ?, ?)") {
                it.bindText(1, tree.toString()); it.bindText(2, AUTHORITY); it.bindText(3, documentId); it.step()
            }
            execSQL("INSERT INTO game_identity(gameId, kind, canonicalGameId, linkRevision, tombstoned) VALUES ('retained-game', 'rom', NULL, 1, 0)")
            execSQL("INSERT INTO content_set(setId, gameId, rootId, relationshipVersion) VALUES ('retained-set', 'retained-game', 'local-root', 1)")
        }
        return UUID.randomUUID().also {
            assertEquals(ScanStageBeginResult.Staged, store.scans().begin(ScanGenerationRequest(it, "local-root", 1, documentId, 1)))
        }
    }

    private suspend fun assertQueryDenied(tree: Uri, documentId: String, phase: String) {
        try {
            SafChildReader(resolver).read(tree, documentId, CancellationSignal()) { fail("Unauthorized rows delivered $phase") }
            fail("The system provider allowed an ungranted tree query $phase")
        } catch (_: SecurityException) { /* Required real system-provider denial, not an injected mode. */ }
    }

    /** Observe remote permission propagation with a bounded probe; never stage these rows. */
    private suspend fun awaitRevokedQueryDenial(tree: Uri, documentId: String): Int {
        repeat(50) { probe ->
            try { SafChildReader(resolver).read(tree, documentId, CancellationSignal()) { } }
            catch (_: SecurityException) { return probe + 1 }
            kotlinx.coroutines.delay(100)
        }
        val permission = context.checkUriPermission(tree, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        throw AssertionError("Remote query still readable after self-revocation; local permission=$permission")
    }

    private fun hash(uri: Uri): String = requireNotNull(resolver.openInputStream(uri)).use { digest(it.readBytes()) }
    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    /** Match semantic controls; timeout is a test failure, never an API-level skip. */
    private fun awaitControl(label: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            instrumentation.uiAutomation.waitForIdle(100, 1_000)
            find(instrumentation.uiAutomation.rootInActiveWindow, label)?.let { return it }
        }
        throw AssertionError("DocumentsUI control missing: $label")
    }

    private fun click(label: String) {
        var node: AccessibilityNodeInfo? = awaitControl(label)
        assertTrue("Disabled: $label", requireNotNull(node).isEnabled)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue("Click refused: $label", requireNotNull(node).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun find(node: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.text?.toString()?.equals(label, true) == true || node.contentDescription?.toString()?.equals(label, true) == true) return node
        for (index in 0 until node.childCount) find(node.getChild(index), label)?.let { return it }
        return null
    }

    private companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        const val FOLDER_PREFIX = "Goldenage-SAF-"
        const val DOWNLOAD = "/sdcard/Download"
    }
}
