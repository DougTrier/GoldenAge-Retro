/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsDialer
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.PhoneBook
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 101: real native cache files and production state/book objects. The "original" is an
 * owned cache fixture, so forced-red mutations cannot touch a person's no-backup files.
 * Run as its own instrumentation invocation before any activity-based class.
 */
@RunWith(AndroidJUnit4::class)
class BbsStorageFixtureTest {
    private val leases = mutableListOf<AndroidBbsTestStorage.Lease>()
    private lateinit var originalState: BbsState
    private lateinit var originalBook: PhoneBook
    private lateinit var before: Map<String, String>

    @Before fun rememberOriginalFixture() {
        assertFalse(AndroidBbs.inFront)
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
        originalState = AndroidBbs.state(original)
        originalBook = AndroidBbs.book(original)
        // Check the seeded fixture before any write through a process-wide cached object.
        assertEquals("Original fixture", originalState.name)
        assertEquals(listOf(NUMBER), originalBook.all().map { it.number })
        before = manifest(original.noBackupFilesDir)
    }

    @After fun restoreOwnedFixtures() {
        AndroidBbs.hangUp()
        context.stopService(Intent(context, BbsCallService::class.java))
        AndroidBbs.callFactory = null
        AndroidBbs.inFront = false
        waitForCallerServiceToEnd()
        leases.asReversed().forEach { it.close() }
        assertEquals("original fixture bytes changed", before, manifest(original.noBackupFilesDir))
        assertSame(originalState, AndroidBbs.state(original))
        assertSame(originalBook, AndroidBbs.book(original))
    }

    private fun open(): AndroidBbsTestStorage.Lease =
        AndroidBbsTestStorage.open(original).also { leases += it }

    private fun refused(action: () -> Unit) {
        try {
            action()
            throw AssertionError("storage ownership change was accepted while in use")
        } catch (_: IllegalStateException) {
            // The production ownership guard must reject before changing either cached object.
        }
    }

    @Test fun storageUnavailableViewContainsTheRealReadFailureWithoutCreatingDefaultState() {
        val lease = open()
        val obstruction = File(lease.directory, "bbs")
        val bytes = "owned-unavailable-directory-obstruction".toByteArray()
        obstruction.writeBytes(bytes)
        var failure: java.io.IOException? = null
        val view = try { AndroidBbs.view(original) } catch (e: java.io.IOException) { failure = e; null }
        assertNull("BBS view must represent unavailable storage without throwing", failure)
        assertNotNull(view)
        assertFalse(view!!.on)
        assertTrue(view.storageProblem is java.nio.file.NotDirectoryException)
        assertEquals("", view.name)
        assertNull(view.number)
        assertFalse(view.writeFailed)
        try {
            AndroidBbs.state(original)
            fail("unavailable storage must not acquire a default state owner")
        } catch (_: java.io.IOException) { }
        assertTrue(bytes.contentEquals(obstruction.readBytes()))
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
        assertTrue(obstruction.delete())
        val dir = File(lease.directory, "bbs").apply { assertTrue(mkdir()) }
        val seeded = BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
        assertTrue(seeded.rename("Recovered fixture", "Preserved welcome"))
        val board = seeded.boards.create("Preserved board", false)
        seeded.boards.addPost(board.id, "Fixture", "11".repeat(32), "Preserved post")
        seeded.persist()
        File(dir, "unreadable-1-state-a").writeBytes(bytes)
        val repairedBytes = manifest(dir)
        val repaired = AndroidBbs.view(original)
        assertNull(repaired.storageProblem)
        assertEquals("Recovered fixture", repaired.name)
        assertEquals("Preserved welcome", repaired.welcome)
        assertEquals(listOf("Preserved board"), repaired.boards.map { it.name })
        assertEquals(1, repaired.posts[board.id]?.size)
        assertTrue(repaired.notices.single() is BbsState.Notice.Unreadable)
        val owner = AndroidBbs.state(original)
        assertEquals("Recovered fixture", AndroidBbs.view(original).name)
        assertSame(owner, AndroidBbs.state(original))
        assertEquals("read recovery rewrote stored data", repairedBytes, manifest(dir))
        assertNull(BbsService.current)
        assertNull(AndroidBbs.call)
    }

    @Test fun fixtureWritesUseTheirOwnNativeDirectoryAndPreserveOriginalBytes() {
        val lease = open()
        val state = AndroidBbs.state(original)
        val book = AndroidBbs.book(original)
        assertNotSame(originalState, state)
        assertNotSame(originalBook, book)
        assertNull(state.name)
        assertTrue(book.all().isEmpty())
        assertTrue(state.rename("Fixture only", "Native fixture welcome"))
        state.persist()
        assertTrue(book.answered("555-020-0002", ByteArray(32) { 2 }, "Fixture caller"))
        val files = manifest(lease.directory)
        assertTrue(files.keys.any { it.startsWith("bbs/") })
        assertTrue(files.keys.any { it.startsWith("bbs-calls/") })
        // Independent reload proves durable native bytes, rather than only in-memory changes.
        assertEquals("Fixture only", BbsState.open(
            BbsStateStore(File(lease.directory, "bbs"), syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis).name)
        assertEquals(listOf("555-020-0002"), PhoneBook.open(
            BbsStateStore(File(lease.directory, "bbs-calls"), syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis).all().map { it.number })
        assertEquals(before, manifest(original.noBackupFilesDir))
    }

    @Test fun cachedOriginalObjectsReturnAndAnOldLeaseCannotClearItsReplacement() {
        val first = open()
        val firstState = AndroidBbs.state(original)
        val firstBook = AndroidBbs.book(original)
        first.close()
        assertSame(originalState, AndroidBbs.state(original))
        assertSame(originalBook, AndroidBbs.book(original))
        val second = open()
        val secondState = AndroidBbs.state(original)
        val secondBook = AndroidBbs.book(original)
        assertNotSame(firstState, secondState)
        assertNotSame(firstBook, secondBook)
        first.close()
        assertSame(secondState, AndroidBbs.state(original))
        assertSame(secondBook, AndroidBbs.book(original))
        second.close()
        second.close()
        assertSame(originalState, AndroidBbs.state(original))
        assertSame(originalBook, AndroidBbs.book(original))
    }

    @Test fun acknowledgedOriginalNoticesReturnWithoutAcknowledgingAnotherOwnedLoad() {
        val originalNotices = originalState.notices
        assertEquals(1, originalNotices.size)
        assertTrue(originalNotices.single() is BbsState.Notice.AudioSkipped)
        assertSame("the read-only original remains pending", originalNotices, AndroidBbs.view(original).notices)
        val lease = open()
        val directory = File(lease.directory, "bbs").apply { mkdirs() }
        BbsStateStore.SLOTS.forEach { File(directory, it).writeText("owned-unreadable-fixture") }
        val fixtureState = AndroidBbs.state(original)
        val fixtureNotices = AndroidBbs.view(original).notices
        assertEquals(1, fixtureNotices.size)
        assertTrue(fixtureNotices.single() is BbsState.Notice.Unreadable)
        AndroidBbs.acknowledgeNotices(originalNotices)
        assertSame("a different load retains its own acknowledgment authority", fixtureNotices, AndroidBbs.view(original).notices)
        AndroidBbs.acknowledgeNotices(fixtureNotices)
        assertTrue(AndroidBbs.view(original).notices.isEmpty())
        assertNotSame(originalState, fixtureState)
        lease.close()
        assertSame(originalState, AndroidBbs.state(original))
        assertSame(originalBook, AndroidBbs.book(original))
        assertSame("the original pending notices must return with their state", originalNotices, AndroidBbs.view(original).notices)
        assertEquals(before, manifest(original.noBackupFilesDir))
    }

    private fun damagedPayloadFixture(lease: AndroidBbsTestStorage.Lease): Pair<BbsStateStore, String> {
        val dir = File(lease.directory, "bbs")
        val store = BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder)
        val first = BbsState.open(store, System::currentTimeMillis)
        first.name = "Payload fixture"
        val board = first.boards.create("Owned board", false)
        first.boards.addPost(board.id, "Original author", "11".repeat(32), "Original post")
        first.persist()
        val form = (store.load() as BbsStateStore.Load.Loaded).state.toMutableMap()
        form["voice"] = mapOf("on" to true, "greeting" to "22".repeat(32), "messages" to emptyList<Any>())
        store.save(form)
        File(dir, "board-${board.id}.json").writeText("{owned damaged board")
        return store to board.id
    }

    @Test fun payloadIncidentsAndOriginalsSurviveFreshNativeOwnersAndNewPosts() {
        val lease = open()
        val (store, board) = damagedPayloadFixture(lease)
        val state = BbsState.open(store, System::currentTimeMillis)
        assertEquals(2, state.notices.size)
        val dir = File(lease.directory, "bbs")
        val kept = dir.listFiles()!!.filter { it.name.startsWith("lost-") }.associate { it.name to it.readBytes().toList() }
        state.name = "New native name"
        state.boards.addPost(board, "New author", "33".repeat(32), "New native post")
        state.persist()
        val fresh = BbsState.open(BbsStateStore(dir, syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
        assertEquals(2, fresh.notices.size)
        assertEquals("New native name", fresh.name)
        assertEquals("New native post", fresh.boards.posts(board).single().text)
        kept.forEach { (name, bytes) -> assertEquals(bytes, File(dir, name).readBytes().toList()) }
        assertNull(BbsService.current); assertNull(AndroidBbs.call)
    }

    @Test fun payloadReceiptUsesNativeDurabilityAfterARealRenameObstruction() {
        val lease = open()
        val (store, _) = damagedPayloadFixture(lease)
        val state = BbsState.open(store, System::currentTimeMillis)
        val shown = state.notices
        val obstruction = File(lease.directory, "bbs/recovery-b").apply { assertTrue(mkdir()) }
        try {
            state.acknowledgeUnreadable(shown)
            fail("obstructed native receipt must not report durable success")
        } catch (problem: java.io.IOException) {
            assertSame(problem, state.acknowledgmentProblem)
        }
        state.name = "Ordinary native edit"; state.persist()
        assertSame(shown, state.notices)
        assertNotNull(state.acknowledgmentProblem)
        assertEquals(2, BbsState.open(store, System::currentTimeMillis).notices.size)
        assertTrue(obstruction.delete())
        assertTrue(state.retryUnreadableAcknowledgment())
        val fresh = BbsState.open(BbsStateStore(File(lease.directory, "bbs"), syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
        assertTrue(fresh.notices.isEmpty())
        assertEquals("Ordinary native edit", fresh.name)
        assertNull(BbsService.current); assertNull(AndroidBbs.call)
    }

    @Test fun foregroundAndNestedOwnershipChangesAreRefusedWithoutReplacingStorage() {
        AndroidBbs.inFront = true
        try { refused { open() } } finally { AndroidBbs.inFront = false }
        assertSame(originalState, AndroidBbs.state(original))
        assertSame(originalBook, AndroidBbs.book(original))
        val lease = open()
        val state = AndroidBbs.state(original)
        val book = AndroidBbs.book(original)
        refused { open() }
        assertSame(state, AndroidBbs.state(original))
        assertSame(book, AndroidBbs.book(original))
        AndroidBbs.inFront = true
        try { refused { lease.close() } } finally { AndroidBbs.inFront = false }
        assertSame(state, AndroidBbs.state(original))
        assertSame(book, AndroidBbs.book(original))
    }

    @Test fun aRealOwnedCallerPreventsStorageDisposalUntilHangUp() {
        val lease = open()
        val state = AndroidBbs.state(original)
        val book = AndroidBbs.book(original)
        TestRelay().use { relay ->
            AndroidBbs.callFactory = {
                BbsDialer(SoftwareIdentity(), listOf(relay.uri), "Fixture caller", book,
                    System::currentTimeMillis, candidates = { emptyList() }, allowLoopback = true)
            }
            assertTrue(AndroidBbs.dial(original, "555-030-0003"))
            assertTrue(AndroidBbs.call != null)
            // Do not stop a requested foreground service before its onStartCommand has run.
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!BbsCallService.running && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue("owned caller service did not start", BbsCallService.running)
            refused { lease.close() }
            assertSame(state, AndroidBbs.state(original))
            assertSame(book, AndroidBbs.book(original))
            AndroidBbs.hangUp()
            context.stopService(Intent(context, BbsCallService::class.java))
            waitForCallerServiceToEnd()
            lease.close()
            assertSame(originalState, AndroidBbs.state(original))
            assertSame(originalBook, AndroidBbs.book(original))
        }
    }

    private fun waitForCallerServiceToEnd() {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (BbsCallService.running && System.nanoTime() < deadline) Thread.sleep(20)
        assertFalse("owned caller service did not end", BbsCallService.running)
    }

    companion object {
        private const val NUMBER = "555-010-0001"
        private val context: Context
            get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val original: Context by lazy {
            val directory = File(context.cacheDir, "bbs-original-fixture-${UUID.randomUUID()}")
            check(directory.mkdir())
            val state = BbsState.open(BbsStateStore(File(directory, "bbs"), syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
            check(state.rename("Original fixture", "Original fixture welcome"))
            state.persist()
            val originalStore = BbsStateStore(File(directory, "bbs"), syncFolder = AndroidBbs::syncFolder)
            val saved = (originalStore.load() as BbsStateStore.Load.Loaded).state.toMutableMap()
            saved["voice"] = mapOf("on" to true, "greeting" to "22".repeat(32), "messages" to emptyList<Any>())
            originalStore.save(saved)
            check(PhoneBook.open(BbsStateStore(File(directory, "bbs-calls"), syncFolder = AndroidBbs::syncFolder), System::currentTimeMillis)
                .answered(NUMBER, ByteArray(32) { 1 }, "Original caller"))
            object : ContextWrapper(context) {
                override fun getNoBackupFilesDir(): File = directory
            }
        }

        private fun manifest(root: File): Map<String, String> =
            root.walkTopDown().filter { it.isFile }.associate { file ->
                file.relativeTo(root).invariantSeparatorsPath to
                    MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                        .joinToString("") { "%02x".format(it) }
            }
    }
}
