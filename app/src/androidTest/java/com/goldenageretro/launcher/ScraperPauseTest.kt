/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.launcher.scrape.ScreenScraperClient
import com.goldenageretro.launcher.scrape.ScreenScraperCredentials
import com.goldenageretro.launcher.scrape.pauseTime
import com.goldenageretro.security.http.ProviderPauses
import com.goldenageretro.security.http.RetryAfter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T25, T28 (INV-25, INV-28).
/**
 * A pause ScreenScraper asked for holds in the app, on the device (baseline 519, INV-434): with its host's pause recorded
 * in the app's own folder, every ScreenScraper request answers Paused with its time and sends nothing, and the time is
 * shown in the device's own format. The pause is a few seconds and is waited out, so later tests reach the service.
 */
@RunWith(AndroidJUnit4::class)
class ScraperPauseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun aPausedScreenScraperAnswersPausedAndSendsNothing() {
        assumeTrue("this build has no ScreenScraper credentials", ScreenScraperCredentials.available)
        ScreenScraperClient.configure(context)
        val pauses = AppProviderPauses.of(context)
        val until = pauses.record(ScreenScraperClient.HOST, RetryAfter.parse(PAUSE_SECONDS.toString(), System.currentTimeMillis()))
        try {
            // Refused from the record alone: an unknown login is never sent, so ScreenScraper never sees it.
            assertEquals(ScraperResult.Paused(until), ScreenScraperClient.account("goldenage-paused-0519", "not-sent"))
            assertEquals(ScraperResult.Paused(until), ScreenScraperClient.infrastructure())
            assertEquals("a restarted process reads the same pause", until,
                ProviderPauses(File(context.noBackupFilesDir, "provider-pauses")).pausedUntil(ScreenScraperClient.HOST))
        } finally {
            val left = until - System.currentTimeMillis()
            if (left > 0) SystemClock.sleep(left + SLACK_MILLIS)
        }
        assertNull("the pause ended by itself", pauses.pausedUntil(ScreenScraperClient.HOST))
    }

    @Test fun thePauseTimeIsTheDevicesOwnFormatWithTheDateOnAnotherDay() {
        val now = System.currentTimeMillis()
        for (at in listOf(now + 1_000, now + DateUtils.DAY_IN_MILLIS)) {
            val flags = if (DateUtils.isToday(at)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE
            assertEquals(DateUtils.formatDateTime(context, at, flags), pauseTime(context, at))
        }
        val tomorrow = now + DateUtils.DAY_IN_MILLIS
        assertNotEquals("another day names the day", DateUtils.formatDateTime(context, tomorrow, DateUtils.FORMAT_SHOW_TIME),
            pauseTime(context, tomorrow))
    }

    private companion object {
        const val PAUSE_SECONDS = 5L
        const val SLACK_MILLIS = 250L
    }
}
