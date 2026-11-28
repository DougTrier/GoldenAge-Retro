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

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsNotices
import com.goldenageretro.bbs.android.BbsService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import java.util.UUID

/**
 * The in-game notice's lifetime boundaries (IMPLEMENTATION-BASELINE-304; INV-146, INV-286, INV-296): Android's own removal
 * after the minute, the tap from an external Settings task returning the one existing Goldenage to its BBS page, and the
 * five-minute limit across a newly made watcher. Synthetic fixture keys only, never a real friend, network or BBS identity.
 * "A game in front" is simulated here (AndroidBbs.inFront or an external Settings task); these are notice/transport
 * fixtures, not game, render or frame-pacing qualification.
 */
@RunWith(AndroidJUnit4::class)
class BbsNoticeLifetimeTest {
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

    /** Some OEMs expose no accessibility root for Settings; require a fresh exact WindowManager focus instead. */
    private fun settingsHasTheForeground(settingsPackage: String): Boolean {
        instrumentation.uiAutomation.rootInActiveWindow?.packageName?.let {
            return it.toString() == settingsPackage
        }
        val windows = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("dumpsys window"),
        ).bufferedReader().use { it.readText() }
        val focus = Regex("""(?m)^\s*mCurrentFocus=Window\{[^\n]*\bu[0-9]+\s+([^/\s}]+)/[^\n]*\}""")
            .findAll(windows).map { it.groupValues[1] }.toList()
        return focus.size == 1 && focus.single() == settingsPackage
    }

    private fun waitUntil(ms: Long, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!condition()) { check(System.currentTimeMillis() < end) { "$what did not happen" }; Thread.sleep(50) }
    }

    private fun present(label: String) = ui.onAllNodesWithText(label, substring = true).fetchSemanticsNodes().isNotEmpty()

    /** The id BbsNotices gives [key], computed here from its published constant. */
    private fun noticeId(key: String) = BbsNotices.NOTICE_BASE + (key.hashCode() and 0xFFFF)

    /** Only this test's own notice: its computed id, on the notices' channel, from this package. */
    private fun fixture(id: Int): StatusBarNotification? = manager.activeNotifications.singleOrNull {
        it.id == id && it.packageName == context.packageName && it.notification.channelId == BbsNotices.CHANNEL
    }

    private fun title(sbn: StatusBarNotification) = sbn.notification.extras.getString(android.app.Notification.EXTRA_TITLE)

    /**
     * Prerequisites Root establishes before the run; checked before anything is posted. Fails, never skips: the BBS is off,
     * notices are allowed (never granted or revoked here) and an existing notices channel is not blocked.
     */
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
            val id = noticeId(key)
            if (manager.activeNotifications.none { it.id == id }) return key
        }
        throw AssertionError("prerequisite: no unused fixture notice id found")
    }

    /**
     * Clause 1 (INV-296 as amended in baseline 653: a friend's joined notice "times out after a minute"): posted with a 60,000 ms
     * timeout and Android itself removes it after that minute: still present 55 s after posting, gone by 90 s. Distinct
     * from reading the field in source.
     */
    @Test fun androidRemovesTheNoticeAfterItsMinute() {
        preflight()
        val key = unusedFixtureKey()
        val id = noticeId(key)
        val wasInFront = AndroidBbs.inFront
        try {
            AndroidBbs.inFront = false
            BbsNotices(context).observe(emptyMap(), mapOf(key to "Fixture Timeout"))
            waitUntil(5_000, "the fixture notice") { fixture(id) != null }
            val posted = checkNotNull(fixture(id))
            assertEquals("joined title", context.getString(BbsR.string.bbs_notice_joined, "Fixture Timeout"), title(posted))
            assertEquals("posted with a one-minute timeout", 60_000L, posted.notification.timeoutAfter)
            val postTime = posted.postTime
            val stillThere = postTime + 55_000 - System.currentTimeMillis()
            if (stillThere > 0) Thread.sleep(stillThere)
            assertNotNull("still present 55 s after posting (not removed early)", fixture(id))
            waitUntil(postTime + 90_000 - System.currentTimeMillis(), "Android removing the notice after its minute") {
                fixture(id) == null
            }
            assertTrue("removed after the minute, not before", System.currentTimeMillis() - postTime >= 55_000)
        } finally {
            AndroidBbs.inFront = wasInFront
            manager.cancel(id)
        }
    }

    /**
     * INV-296 as amended (baselines 653 and 655): a call notice is kept only while the caller waits. Posted with the desk's
     * live wait as its timeout, still there after the pop-up's few seconds, and withdrawn as soon as the caller stops
     * waiting. Doug: "if the android setting page is open you do not see a notification on the thor".
     */
    @Test fun aCallNoticeIsKeptWhileTheCallerWaitsAndWithdrawnWhenTheyStop() {
        preflight()
        val key = unusedFixtureKey()
        val id = noticeId(key)
        val wasInFront = AndroidBbs.inFront
        try {
            AndroidBbs.inFront = false
            val notices = BbsNotices(context)
            notices.observe(mapOf(key to "Fixture Call"), emptyMap(), mapOf(key to "500-330-0253"))
            waitUntil(5_000, "the fixture call notice") { fixture(id) != null }
            val posted = checkNotNull(fixture(id))
            assertEquals("call title", context.getString(BbsR.string.bbs_notice_call, "Fixture Call"), title(posted))
            assertEquals("kept for the desk's live wait", com.goldenageretro.bbs.CallNoticeRule.KEPT_MS, posted.notification.timeoutAfter)
            assertEquals("two buttons", 2, posted.notification.actions.size)
            Thread.sleep(10_000)
            assertNotNull("still in the shade after the pop-up's few seconds", fixture(id))
            notices.observe(emptyMap(), emptyMap())
            waitUntil(5_000, "the notice withdrawn once the caller stops waiting") { fixture(id) == null }
        } finally {
            AndroidBbs.inFront = wasInFront
            manager.cancel(id)
        }
    }

    /**
     * Clause 2 (INV-296 "the Goldenage already open, never a second copy"): with an actual external Settings task in front,
     * the notice's own content intent brings back the same MainActivity object in the same task, on the BBS page, with no
     * second activity or task. External-activity transport only, never game or render qualification.
     */
    @Test fun aTapFromSettingsReturnsTheSameGoldenageToTheBbs() {
        preflight()
        val key = unusedFixtureKey()
        val id = noticeId(key)
        val wasInFront = AndroidBbs.inFront
        val scenario = ui.activityRule.scenario
        val activities = context.getSystemService(ActivityManager::class.java)
        var before: MainActivity? = null
        scenario.onActivity { before = it }
        val original = checkNotNull(before)
        val taskBefore = original.taskId
        val tasksBefore = activities.appTasks.map {
            checkNotNull(it.taskInfo) { "prerequisite: an app task disappeared or its info is unreadable before the tap" }.taskId
        }.toSet()
        assertTrue("the activity's task is one of the app's tasks", taskBefore in tasksBefore)
        val bbsOff = context.getString(BbsR.string.bbs_state_off)
        assertFalse("starts away from the BBS page", present(bbsOff))
        try {
            // An actual external Settings task in front.
            val settings = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val settingsPackage = checkNotNull(context.packageManager.resolveActivity(settings, 0)) {
                "prerequisite: a Settings activity"
            }.activityInfo.packageName
            context.startActivity(settings)
            ui.waitUntil(15_000) { scenario.state == Lifecycle.State.CREATED && !AndroidBbs.inFront }
            ui.waitUntil(15_000) { settingsHasTheForeground(settingsPackage) }

            BbsNotices(context).observe(mapOf(key to "Fixture Tap"), emptyMap())
            ui.waitUntil(5_000) { fixture(id) != null }
            val tap = checkNotNull(checkNotNull(fixture(id)).notification.contentIntent) { "the notice opens Goldenage" }
            tap.send()

            ui.waitUntil(15_000) { scenario.state == Lifecycle.State.RESUMED }
            ui.waitUntil(10_000) { present(bbsOff) }
            var after: MainActivity? = null
            scenario.onActivity { after = it }
            assertSame("the same MainActivity object", original, after)
            assertEquals("the same task", taskBefore, checkNotNull(after).taskId)
            assertEquals("no second task", tasksBefore, activities.appTasks.map {
                checkNotNull(it.taskInfo) { "an app task disappeared or its info is unreadable after the tap" }.taskId
            }.toSet())
            var mains = emptyList<android.app.Activity>()
            instrumentation.runOnMainSync {
                val registry = ActivityLifecycleMonitorRegistry.getInstance()
                mains = Stage.values().flatMap { registry.getActivitiesInStage(it) }.filterIsInstance<MainActivity>().distinct()
            }
            assertEquals("exactly one MainActivity", listOf<android.app.Activity>(original), mains)
            assertTrue("Goldenage in front", AndroidBbs.inFront)
        } finally {
            AndroidBbs.inFront = wasInFront
            manager.cancel(id)
        }
    }

    /**
     * Clause 3 (INV-296 "at most once per friend per 5 minutes", unconditional): BbsService makes a fresh BbsNotices at each
     * turn-on, so a newly made watcher seeing the same friend key one minute later (controlled clock) must post nothing. Its
     * different fixture title makes a replacement visible. Same-instance limits are covered by BbsPageTest.
     */
    @Test fun aFreshWatcherKeepsTheFiveMinuteLimitForTheSameFriend() {
        preflight()
        val key = unusedFixtureKey()
        val id = noticeId(key)
        val wasInFront = AndroidBbs.inFront
        val start = 1_000_000L
        try {
            AndroidBbs.inFront = false
            BbsNotices(context) { start }.observe(mapOf(key to "Fixture First"), emptyMap())
            waitUntil(5_000, "the first watcher's notice") { fixture(id) != null }
            val first = checkNotNull(fixture(id))
            val firstTitle = context.getString(BbsR.string.bbs_notice_call, "Fixture First")
            assertEquals(firstTitle, title(first))

            BbsNotices(context) { start + 60_000 }.observe(mapOf(key to "Fixture Second"), emptyMap())
            Thread.sleep(1_500)
            val now = checkNotNull(fixture(id)) { "the first notice is still within its minute" }
            assertEquals("no second notice from a fresh watcher within five minutes", firstTitle, title(now))
            assertEquals("not posted again", first.postTime, now.postTime)
        } finally {
            AndroidBbs.inFront = wasInFront
            manager.cancel(id)
        }
    }
}
