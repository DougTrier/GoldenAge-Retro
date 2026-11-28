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

import android.app.NotificationManager
import android.content.pm.PackageManager
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsNotices
import com.goldenageretro.bbs.android.BbsService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * The notice record's failure and recovery on a device (IMPLEMENTATION-BASELINE-305; INV-296, INV-369, INV-146): a runtime
 * fault in admission posts nothing and is shown, never thrown into the watcher; damage in the notice record is kept aside,
 * shown on the BBS page and resumed only by its explicit acknowledgment, after the five-minute pause. Everything happens in
 * the test's own leased storage; synthetic keys only. "A game in front" is simulated (AndroidBbs.inFront).
 */
@RunWith(AndroidJUnit4::class)
class BbsNoticeRecoveryTest {
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var storageLease: AndroidBbsTestStorage.Lease? = null

    /** Owns real cache storage before the activity starts, as BbsPageTest does; personal BBS files stay in place. */
    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            storageLease = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                waitUntil(10_000, "BBS fixture quiescent after activity disposal") {
                    !AndroidBbs.inFront && BbsService.current == null && AndroidBbs.call == null
                }
                storageLease?.close()
            } catch (failure: IllegalStateException) {
                throw AssertionError("BBS fixture disposal: foreground=${AndroidBbs.inFront}, " +
                    "host=${BbsService.current != null}, caller=${AndroidBbs.call != null}", failure)
            }
        }
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }

    private fun bbs(id: Int) = context.getString(id)
    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** Presses the control with exactly [label], scrolled into view first, as a person would. */
    private fun press(label: String) {
        val node = ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
    }

    private fun noticeId(key: String) = BbsNotices.NOTICE_BASE + (key.hashCode() and 0xFFFF)

    private fun fixture(id: Int): StatusBarNotification? = manager.activeNotifications.singleOrNull {
        it.id == id && it.packageName == context.packageName && it.notification.channelId == BbsNotices.CHANNEL
    }

    /** Prerequisites Root establishes; checked before anything is written. Fails, never skips. */
    private fun preflight() {
        assertTrue("prerequisite: the BBS is off", BbsService.current == null && AndroidBbs.call == null)
        if (android.os.Build.VERSION.SDK_INT >= 33) assertEquals("prerequisite: notification permission granted by Root",
            PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
        assertTrue("prerequisite: notifications enabled for Goldenage", manager.areNotificationsEnabled())
        manager.getNotificationChannel(BbsNotices.CHANNEL)?.let {
            assertTrue("prerequisite: the notices channel is not blocked", it.importance != NotificationManager.IMPORTANCE_NONE)
        }
    }

    /** A synthetic 64-hex key whose computed notice id no active notification uses; never a real friend's key. */
    private fun unusedFixtureKey(): String {
        repeat(100) {
            val key = (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", "")
            if (manager.activeNotifications.none { it.id == noticeId(key) }) return key
        }
        throw AssertionError("prerequisite: no unused fixture notice id found")
    }

    /** The page's current notice-record occurrence; fails if it is not the damaged warning. */
    private fun damaged(): com.goldenageretro.bbs.BbsNoticeHistory.Recovery {
        val history = AndroidBbs.view(context).noticeHistory
        assertTrue("the notice record warning is shown: $history", history is AndroidBbs.NoticeHistory.Damaged)
        return (history as AndroidBbs.NoticeHistory.Damaged).recovery
    }

    /** The recovery action's own node (merged button semantics), and whether it holds focus. */
    private fun action() = ui.onAllNodesWithText(bbs(BbsR.string.bbs_notice_history_got_it)).filter(hasClickAction()).onFirst()
    private fun actionFocused() = action().fetchSemanticsNode().config
        .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Focused) { false }

    /**
     * Moves focus with real D-pad keys through the activity, at most [MAX_STEPS] presses (down first, then up), until the
     * notice record's action holds it; fails with what is focused instead. Never requests focus directly.
     */
    private fun dpadToAction() {
        for (step in 0 until MAX_STEPS) {
            ui.waitForIdle()
            if (actionFocused()) return
            instrumentation.sendKeyDownUpSync(if (step < MAX_STEPS / 2) android.view.KeyEvent.KEYCODE_DPAD_DOWN
                else android.view.KeyEvent.KEYCODE_DPAD_UP)
        }
        ui.waitForIdle()
        val focusedNow = ui.onAllNodes(androidx.compose.ui.test.isFocused()).fetchSemanticsNodes().map { "${it.id} ${it.config}" }
        assertTrue("the D-pad reached the notice record's action within $MAX_STEPS presses; focused now $focusedNow", actionFocused())
    }

    /** A controller's A, down then up, through the activity (as BbsPageTest sends it). */
    private fun pressA() = instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BUTTON_A)

    private companion object { const val MAX_STEPS = 24 }

    /** The leased notice record folder; never the person's own. */
    private fun noticeFolder() = File(checkNotNull(storageLease).directory, "bbs-notices")

    private fun originals(dir: File) = dir.listFiles().orEmpty().filter { it.isFile && it.name.matches(Regex("unreadable-[0-9]+-state-[ab]")) }
        .associate { it.name to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() }

    /**
     * F2: a runtime fault inside admission (here the record's own key check refusing a malformed key) suppresses the notice,
     * returns normally to the watcher's look and is shown on the BBS page; it is never thrown into the watcher thread.
     */
    @Test fun aRuntimeFaultInAdmissionPostsNothingAndIsShown() {
        preflight()
        var bad: String
        do { bad = "fixture-not-a-key-" + UUID.randomUUID() } while (manager.activeNotifications.any { it.id == noticeId(bad) })
        val id = noticeId(bad)
        val wasInFront = AndroidBbs.inFront
        try {
            AndroidBbs.inFront = false
            // Must return normally: the old IOException-only admission let this IllegalArgumentException escape.
            BbsNotices(context).observe(mapOf(bad to "Fixture Fault"), emptyMap())
            Thread.sleep(1_500)
            assertNull("no notice without a durable reservation", fixture(id))
            assertTrue("the failure is reported", AndroidBbs.view(context).noticeAdmissionFailed)
        } finally {
            AndroidBbs.inFront = wasInFront
            manager.cancel(id)
        }
        press(context.getString(R.string.bbs_tab))
        ui.waitUntil(10_000) { present(bbs(BbsR.string.bbs_notice_admission_failed)) }
    }

    /**
     * F1: damage in the notice record is kept aside unchanged and shown; it suppresses every notice until the SYSOP's
     * explicit acknowledgment of that occurrence, which pauses notices for five more minutes; then notices resume.
     */
    @Test fun damagedNoticeRecordIsShownAndOnlyItsExplicitAcknowledgmentResumesNotices() {
        preflight()
        val dir = noticeFolder()
        assertTrue("prerequisite: an empty leased notice record", !dir.exists() || dir.listFiles().isNullOrEmpty())
        assertTrue(dir.mkdirs() || dir.isDirectory)
        listOf("state-a", "state-b").forEachIndexed { index, name -> File(dir, name).writeText("damaged fixture $index") }
        val first = unusedFixtureKey()
        val later = unusedFixtureKey()
        val ids = listOf(noticeId(first), noticeId(later))
        val wasInFront = AndroidBbs.inFront
        try {
            AndroidBbs.inFront = false
            BbsNotices(context).observe(mapOf(first to "Fixture Damaged"), emptyMap())
            Thread.sleep(1_500)
            assertNull("damaged record: no notice", fixture(ids[0]))
            val before = originals(dir)
            assertEquals("both damaged copies kept aside", 2, before.size)
            assertTrue(AndroidBbs.view(context).noticeHistory is AndroidBbs.NoticeHistory.Damaged)
            AndroidBbs.inFront = wasInFront

            press(context.getString(R.string.bbs_tab))
            ui.waitUntil(10_000) { present(bbs(BbsR.string.bbs_notice_history_damaged)) }
            // Not acknowledged by being shown: the warning stays until the explicit choice.
            Thread.sleep(2_500)
            val shown = damaged()
            assertEquals(2, shown.keptAside)

            // A controller user: the D-pad reaches the exact action under the warning (no touch, no forced focus).
            instrumentation.setInTouchMode(false)
            ui.waitForIdle()
            dpadToAction()

            // Failure regression in the leased record: the acknowledgment's receipt cannot be written.
            val blocked = File(dir, "recovery-b").apply { assertTrue(mkdir()) }
            val keep = File(blocked, "owned").apply { writeText("fixture obstruction") }
            pressA()
            ui.waitUntil(10_000) { present(bbs(BbsR.string.bbs_notice_history_ack_failed)) }
            val afterFailure = damaged()
            assertEquals("the same occurrence is still shown", shown.keptAside, afterFailure.keptAside)
            assertTrue(AndroidBbs.view(context).noticeAcknowledgmentFailed)
            assertEquals("originals unchanged by a failed acknowledgment", before, originals(dir))
            assertTrue(keep.delete()); assertTrue(blocked.delete())

            // A down alone acknowledges nothing; A up acknowledges the occurrence on screen.
            dpadToAction()
            val down = android.os.SystemClock.uptimeMillis()
            instrumentation.sendKeySync(android.view.KeyEvent(down, down, android.view.KeyEvent.ACTION_DOWN,
                android.view.KeyEvent.KEYCODE_BUTTON_A, 0))
            ui.waitForIdle()
            Thread.sleep(1_500)
            assertEquals("A down alone acknowledges nothing", shown.keptAside, damaged().keptAside)
            instrumentation.sendKeySync(android.view.KeyEvent(down, android.os.SystemClock.uptimeMillis(),
                android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BUTTON_A, 0))
            ui.waitUntil(10_000) { present(bbs(BbsR.string.bbs_notice_history_paused)) }
            assertTrue(AndroidBbs.view(context).noticeHistory is AndroidBbs.NoticeHistory.Paused)
            assertTrue("a successful acknowledgment clears the failure", !AndroidBbs.view(context).noticeAcknowledgmentFailed)
            assertEquals("originals unchanged", before, originals(dir))

            AndroidBbs.inFront = false
            BbsNotices(context).observe(mapOf(first to "Fixture Paused"), emptyMap())
            Thread.sleep(1_500)
            assertNull("paused for five minutes after the acknowledgment", fixture(ids[0]))
            // A watcher whose clock is past the pause posts again.
            BbsNotices(context) { System.currentTimeMillis() + BbsNotices.QUIET_MS + 1_000 }
                .observe(mapOf(later to "Fixture Resumed"), emptyMap())
            waitUntil(5_000, "the notice after the pause") { fixture(ids[1]) != null }
            assertEquals(before, originals(dir))
        } finally {
            AndroidBbs.inFront = wasInFront
            instrumentation.setInTouchMode(true)
            ids.forEach { manager.cancel(it) }
        }
    }
}
