/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Bundle
import android.hardware.display.DisplayManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.UsableSurfaces
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureHistoryRead
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCaptureRetireCommand
import com.goldenageretro.persistence.LibraryCaptureRetireResult
import com.goldenageretro.persistence.LibraryFavoriteAction
import com.goldenageretro.persistence.LibraryFavoriteCommand
import com.goldenageretro.persistence.LibraryFavoriteJobsRead
import com.goldenageretro.persistence.LibraryFavoriteResult
import com.goldenageretro.persistence.LibraryFavoriteSnapshot
import com.goldenageretro.persistence.LibraryFavoriteStart
import com.goldenageretro.persistence.LibraryFavoriteState
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit operator component proof: two actual windows, production panels and shared execution owner. */
@RunWith(AndroidJUnit4::class)
class BulkDisplay832Test {
    @get:Rule val ui832 = createAndroidComposeRule<MainActivity>()
    private val instrument832 = InstrumentationRegistry.getInstrumentation()
    private val app832 get() = instrument832.targetContext
    private val automation832 get() = instrument832.uiAutomation
    private val shelf832 by lazy { LibraryShelf.open(app832) }
    private val theme832 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var flags832: Int? = null
    private fun word832(id832: Int) = app832.getString(id832)
    private fun job832(): LibraryFavoriteSnapshot = runBlocking {
        val read832 = shelf832.bulkFavorites().jobs()
        check(read832 is LibraryFavoriteJobsRead.Ready && read832.next == null && read832.jobs.size == 1)
        read832.jobs.single()
    }
    private fun favorites832() = runBlocking {
        LibraryShelf.every(app832, LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE, null).map { it.gameId }.toSet()
    }

    @Before fun requireOwnedPair832() {
        assertEquals("com.goldenageretro.launcher.proof", app832.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("bulk832-mode"))
        assertEquals(2, UsableSurfaces.usable(AndroidCapabilityObserver(app832).observe()).size)
        assertEquals(3L, runBlocking { shelf832.platforms().first })
        assertTrue(favorites832().isEmpty())
        ui832.waitUntil(20000) {
            ui832.onAllNodes(hasText(word832(R.string.library))).fetchSemanticsNodes().isNotEmpty()
        }
        val info832 = automation832.serviceInfo
        flags832 = info832.flags
        info832.flags = info832.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation832.serviceInfo = info832
    }

    @After fun releaseOwnedWindows832() {
        ui832.runOnUiThread { ui832.activity.setContent { } }
        ui832.waitForIdle()
        flags832?.let { saved832 ->
            val info832 = automation832.serviceInfo
            info832.flags = saved832
            automation832.serviceInfo = info832
        }
    }

    private fun paused832(): LibraryFavoriteSnapshot = runBlocking {
        val query832 = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            ui832.activity.resources.configuration.locales[0].toLanguageTag(), LibraryGameQuery.Order.Title)
        val context832 = query832.context(UUID.nameUUIDFromBytes(query832.specification.toByteArray(Charsets.UTF_8)))
        val shown832 = LibrarySearchInput.platforms(app832, query832.scope, query832.filter, query832.collection)
        check(shown832 is LibraryPlatformRead.Ready)
        val capture832 = shelf832.bulkCapture().capture(LibraryCaptureCommand(UUID.randomUUID(),
            shelf832.selections().read(context832), query832, LibraryCaptureMode.AllMatches, shown832, 3))
        check(capture832 is LibraryCaptureResult.Recorded)
        val snapshot832 = capture832.snapshot
        val result832 = shelf832.bulkFavorites().start(LibraryFavoriteStart(UUID.randomUUID(),
            snapshot832.generation, snapshot832.epoch, snapshot832))
        check(result832 is LibraryFavoriteResult.Recorded)
        result832.snapshot
    }

    private fun dialog832(display832: Int): View? = ui832.runOnUiThread {
        WindowInspector.getGlobalWindowViews().singleOrNull {
            it.isShown && it.display?.displayId == display832 && contains832(it)
        }
    }

    private fun contains832(view832: View): Boolean = view832.javaClass.simpleName == "DialogLayout" ||
        view832 is ViewGroup && (0 until view832.childCount).any { contains832(view832.getChildAt(it)) }

    private fun windows832(job832: LibraryFavoriteSnapshot): Pair<Int, Int> {
        val main832 = checkNotNull(ui832.activity.display).displayId
        val displays832 = app832.getSystemService(DisplayManager::class.java).displays
        val other832 = displays832.single { it.displayId != main832 }
        val primary832 = mutableStateOf(false)
        val ownerA832 = Any()
        val ownerB832 = Any()
        val surface832 = CompanionSurface(other832)
        ui832.runOnUiThread { ui832.activity.setContent {
            CompositionLocalProvider(LocalCompanionSurface provides surface832) {
                CompanionGameDetails {
                    FavoriteJobsPanel(theme832, shelf832, ownerB832, job832.jobId, allowed = { true }, onClose = {})
                }
                if (primary832.value) {
                    FavoriteJobsPanel(theme832, shelf832, ownerA832, job832.jobId, allowed = { true }, onClose = {})
                }
            }
        } }
        ui832.waitUntil(20000) { dialog832(other832.displayId) != null }
        ui832.runOnUiThread { primary832.value = true }
        ui832.waitUntil(20000) { dialog832(main832) != null }
        instrument832.sendStatus(0, Bundle().apply {
            putString("stream", "\nBULK832_WINDOWS main=" + main832 + " other=" + other832.displayId + "\n")
        })
        return main832 to other832.displayId
    }

    private fun node832(display832: Int, label832: String): AccessibilityNodeInfo? {
        val windows832 = automation832.windowsOnAllDisplays.get(display832).orEmpty()
        for (window832 in windows832) {
            val root832 = window832.root
            if (root832 != null && root832.packageName?.toString() == app832.packageName && root832.isVisibleToUser) {
                val found832 = textNode832(root832, label832, 0)
                if (found832 != null) return found832
            }
        }
        return null
    }

    private fun textNode832(node832: AccessibilityNodeInfo, label832: String, depth832: Int): AccessibilityNodeInfo? {
        var found832: AccessibilityNodeInfo? = null
        if (depth832 <= 20) {
            if (node832.isVisibleToUser &&
                (node832.text?.toString() == label832 || node832.contentDescription?.toString() == label832)) {
                found832 = node832
            }
            var index832 = 0
            while (found832 == null && index832 < minOf(node832.childCount, 100)) {
                val child832 = node832.getChild(index832++)
                if (child832 != null) found832 = textNode832(child832, label832, depth832 + 1)
            }
        }
        return found832
    }

    private fun point832(display832: Int, x832: Int, y832: Int) {
        val native832 = app832.getSystemService(DisplayManager::class.java).getDisplay(display832)
        check(native832 != null && native832.isValid)
        val view832 = checkNotNull(dialog832(display832))
        val bounds832 = ui832.runOnUiThread {
            val location832 = IntArray(2).also(view832::getLocationOnScreen)
            val own832 = Rect(location832[0], location832[1], location832[0] + view832.width,
                location832[1] + view832.height)
            val maximum832 = view832.context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            own832 to maximum832
        }
        check(bounds832.first.contains(x832, y832) && bounds832.second.contains(x832, y832)) {
            "Refuse outside own native bounds: display=" + display832 + " point=" + x832 + "," + y832 +
                " own=" + bounds832.first + " maximum=" + bounds832.second
        }
        // Only observed own-UI coordinates on this verified native display; no key, setting or other-app command.
        val command832 = "input -d " + display832 + " tap " + x832 + " " + y832
        automation832.executeShellCommand(command832).use { descriptor832 ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor832).use { stream832 ->
                check(stream832.bufferedReader().readText().isBlank())
            }
        }
    }

    private fun tap832(display832: Int, node832: AccessibilityNodeInfo) {
        check(node832.packageName?.toString() == app832.packageName && node832.isVisibleToUser)
        val bounds832 = Rect().also(node832::getBoundsInScreen)
        check(bounds832.width() > 0 && bounds832.height() > 0)
        point832(display832, bounds832.centerX(), bounds832.centerY())
    }

    private fun focus832(display832: Int) {
        val view832 = checkNotNull(dialog832(display832))
        val position832 = ui832.runOnUiThread {
            check(view832.isShown && view832.windowVisibility == View.VISIBLE &&
                view832.width > 0 && view832.height > 0)
            val location832 = IntArray(2).also(view832::getLocationOnScreen)
            val inset832 = minOf(view832.height - 1, (8 * view832.resources.displayMetrics.density).toInt())
            (location832[0] + view832.width / 2) to (location832[1] + inset832)
        }
        point832(display832, position832.first, position832.second)
        ui832.waitUntil(15000) { view832.hasWindowFocus() }
    }

    private fun scrollNode832(node832: AccessibilityNodeInfo, depth832: Int): AccessibilityNodeInfo? {
        var found832: AccessibilityNodeInfo? = null
        if (depth832 <= 20) {
            if (node832.isVisibleToUser && node832.isScrollable) found832 = node832
            var index832 = 0
            while (found832 == null && index832 < minOf(node832.childCount, 100)) {
                val child832 = node832.getChild(index832++)
                if (child832 != null) found832 = scrollNode832(child832, depth832 + 1)
            }
        }
        return found832
    }

    private fun scroll832(display832: Int): Boolean {
        for (window832 in automation832.windowsOnAllDisplays.get(display832).orEmpty()) {
            val root832 = window832.root
            if (root832 != null && root832.packageName?.toString() == app832.packageName && root832.isVisibleToUser) {
                val scroll832 = scrollNode832(root832, 0)
                if (scroll832 != null) return scroll832.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
        }
        return false
    }

    private fun press832(display832: Int, resource832: Int) {
        focus832(display832)
        val label832 = word832(resource832)
        var scrolls832 = 0
        try {
            ui832.waitUntil(15000) {
                if (node832(display832, label832) == null && scrolls832 < 12) {
                    scrolls832 = if (scroll832(display832)) scrolls832 + 1 else 12
                    ui832.waitForIdle()
                }
                node832(display832, label832) != null
            }
        } catch (failure832: androidx.compose.ui.test.ComposeTimeoutException) {
            val windows832 = automation832.windowsOnAllDisplays
            val facts832 = (0 until windows832.size()).flatMap { index832 ->
                windows832.valueAt(index832).map { window832 ->
                    val root832 = window832.root
                    "display=" + windows832.keyAt(index832) + ",type=" + window832.type +
                        ",own=" + (root832?.packageName?.toString() == app832.packageName) +
                        ",visible=" + root832?.isVisibleToUser + ",focus=" + window832.isFocused
                }
            }
            throw AssertionError("Missing own control " + label832 + " display=" + display832 +
                " flags=" + automation832.serviceInfo.flags + " lifecycle=" + ui832.activity.lifecycle.currentState +
                " job=" + job832() + " windows=" + facts832, failure832)
        }
        tap832(display832, checkNotNull(node832(display832, label832)))
    }

    private fun budget832(block832: () -> Unit) {
        val scope832 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val release832 = CompletableDeferred<Unit>()
        val held832 = CountDownLatch(4)
        val jobs832 = List(4) {
            scope832.launch { LibraryBackgroundWork.run { held832.countDown(); release832.await() } }
        }
        try {
            assertTrue(held832.await(30, TimeUnit.SECONDS))
            block832()
        } finally {
            release832.complete(Unit)
            runBlocking { withTimeout(30000) { jobs832.joinAll() } }
            scope832.cancel()
        }
    }

    private fun retire832() = runBlocking {
        val snapshot832 = job832()
        assertEquals(LibraryFavoriteResult.Retired(snapshot832.jobId), shelf832.bulkFavorites().execute(
            LibraryFavoriteCommand(UUID.randomUUID(), snapshot832, LibraryFavoriteAction.Retire)))
        val query832 = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            ui832.activity.resources.configuration.locales[0].toLanguageTag(), LibraryGameQuery.Order.Title)
        val key832 = query832.context(UUID.nameUUIDFromBytes(query832.specification.toByteArray(Charsets.UTF_8)))
        val history832 = shelf832.bulkCapture().history(key832)
        check(history832 is LibraryCaptureHistoryRead.Ready && history832.captures.size == 1)
        val capture832 = history832.captures.single()
        assertEquals(LibraryCaptureRetireResult.Retired(capture832.operationId), shelf832.bulkCapture().retire(
            LibraryCaptureRetireCommand(UUID.randomUUID(), capture832, history832.authority)))
        assertTrue(favorites832().isEmpty())
    }

    @Test fun duplicateResumeAcrossDisplaysKeepsOneRunAndOtherDisplayCanCancel() {
        val paused832 = paused832()
        val (main832, other832) = windows832(paused832)
        budget832 {
            press832(main832, R.string.favorite266_resume)
            ui832.waitUntil(15000) { LibraryFavoriteWork.active?.granted == true }
            val active832 = checkNotNull(LibraryFavoriteWork.active)
            focus832(other832)
            val otherView832 = checkNotNull(dialog832(other832))
            val accepted832 = ui832.runOnUiThread { LibraryFavoriteWork.control(shelf832.bulkFavorites(),
                paused832, LibraryFavoriteAction.Resume, Any()) { otherView832.hasWindowFocus() } }
            assertTrue(!accepted832)
            assertSame(active832.handle, LibraryFavoriteWork.active?.handle)
            assertEquals(active832.operationId, job832().executionId)
            assertEquals(0L, job832().counts.processed)
            press832(other832, R.string.favorite266_cancel)
            ui832.waitUntil(15000) {
                job832().let { it.state == LibraryFavoriteState.Cancelled && it.executionId == null }
            }
        }
        ui832.waitUntil(15000) { LibraryFavoriteWork.active == null }
        assertEquals(0L, job832().counts.processed); assertTrue(favorites832().isEmpty())
        retire832()
    }

    @Test fun undoHandoffRejectsOldAddCancelAndOtherDisplayCancelsTheUndo() {
        val (main832, other832) = windows832(paused832())
        budget832 {
            press832(main832, R.string.favorite266_resume)
            ui832.waitUntil(15000) { LibraryFavoriteWork.active?.granted == true }
            val add832 = job832()
            press832(other832, R.string.favorite266_undo)
            ui832.waitUntil(15000) {
                job832().let { it.state == LibraryFavoriteState.UndoPaused &&
                    it.executionId != add832.executionId && LibraryFavoriteWork.active?.operationId == it.executionId &&
                    LibraryFavoriteWork.active?.granted == true
                }
            }
            val undo832 = checkNotNull(LibraryFavoriteWork.active)
            val stale832 = runBlocking { shelf832.bulkFavorites().execute(LibraryFavoriteCommand(UUID.randomUUID(),
                add832, LibraryFavoriteAction.Cancel)) }
            assertEquals(LibraryFavoriteResult.Changed, stale832)
            assertSame(undo832.handle, LibraryFavoriteWork.active?.handle)
            assertEquals(undo832.operationId, job832().executionId)
            press832(main832, R.string.favorite266_cancel)
            ui832.waitUntil(15000) {
                job832().let { it.state == LibraryFavoriteState.UndoPaused && it.executionId == null }
            }
            assertEquals(0L, job832().counts.undoProcessed); assertTrue(favorites832().isEmpty())
        }
        ui832.waitUntil(15000) { LibraryFavoriteWork.active == null }
        press832(other832, R.string.favorite266_resume_undo)
        ui832.waitUntil(15000) { job832().state == LibraryFavoriteState.Undone }
        assertEquals(0L, job832().counts.undone); assertTrue(favorites832().isEmpty())
        retire832()
    }
}
