/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Notification
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ScanProgress
import com.goldenageretro.persistence.ScanStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The background scan's notification (IMPLEMENTATION-BASELINE-38). Doug: "give distintive name so ther not it belongs
 * to Goldenage Retro". It shows counts and Stop, never a path.
 */
@RunWith(AndroidJUnit4::class)
class ScanNotificationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun stopIntentsAreStableForOneScanAndDistinctAcrossScans() {
        fun stop(token: String) = ScanService.notification(context, null, token).actions.single().actionIntent
        val previous = stop("first")
        assertEquals(previous, stop("first"))
        assertNotEquals(previous, stop("second"))
    }

    @Test fun anUnmeasuredWalkNeverClaimsZeroFilesAfterTheWriterCommits() {
        val progress = ScanProgress(ScanStep.Walking, 0, 0, 0, null, null, null)
        val text = ScanService.notification(context, progress).extras.getCharSequence(Notification.EXTRA_TEXT)
        assertEquals(context.getString(R.string.scan_notification_starting), text.toString())
        assertFalse(progress.copy(foldersChecked = 1).awaitingObservations())
        assertFalse(progress.copy(step = ScanStep.BuildingView).awaitingObservations())
    }

    @Test fun theChannelAndNotificationNameGoldenageRetroAndShowCountsAndStopButNoPath() {
        ScanService.channel(context)
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(ScanService.CHANNEL)
        assertTrue("channel: ${channel.name}", channel.name.toString().contains("Goldenage Retro"))
        val progress = ScanProgress(ScanStep.Walking, 1204, 57, 3, null, null, "Roms/SNES")
        val notification = ScanService.notification(context, progress)
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue("title: $title", title.contains("Goldenage Retro"))
        assertEquals("1,204 files checked in 57 folders", text)
        assertFalse("never a folder name or path", text.contains("SNES") || title.contains("SNES"))
        assertTrue("ongoing while it scans", notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(context.getString(R.string.stop_scan), notification.actions.single().title.toString())
    }
}
