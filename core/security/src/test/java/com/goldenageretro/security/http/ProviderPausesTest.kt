/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security.http

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The durable record of hosts that asked to slow down (baseline 519; INV-28, INV-434), on real files in a temporary
 * folder with a test-owned wall clock: how long a pause lasts, that nothing shortens it, that it outlives the process,
 * and that a damaged or unwritable record never blocks a host for good.
 */
class ProviderPausesTest {
    @get:Rule val folder = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private val host = "api.screenscraper.fr"

    private fun pauses(directory: File = folder.root) = ProviderPauses(directory) { now }

    private fun advice(seconds: Long) = RetryAfter.parse(seconds.toString(), now)!!

    @Test fun aPauseLastsAsLongAsTheServerAsked() {
        val pauses = pauses()
        val until = pauses.record(host, advice(120))
        assertEquals(now + 120_000, until)
        now += 119_999
        assertEquals(until, pauses.pausedUntil(host))
        now += 1
        assertNull("the host may be asked again once its wait has passed", pauses.pausedUntil(host))
    }

    @Test fun aThrottleWithoutAdvicePausesOneMinute() {
        val pauses = pauses()
        assertEquals(now + 60_000, pauses.record(host, null))
        assertEquals(now + 60_000, pauses.pausedUntil(host))
    }

    @Test fun aLaterShorterThrottleNeverShortensThePause() {
        val pauses = pauses()
        val long = pauses.record(host, advice(600))
        now += 1_000
        assertEquals("a shorter wait asked later keeps the longer one", long, pauses.record(host, advice(10)))
        assertEquals(long, pauses.pausedUntil(host))
        assertEquals("the record on disk keeps it too", long, pauses().pausedUntil(host))
        val longer = pauses.record(host, advice(3_600))
        assertEquals(now + 3_600_000, longer)
        assertEquals(longer, pauses.pausedUntil(host))
    }

    @Test fun aSuccessElsewhereNeverClearsAPause() {
        val pauses = pauses()
        val until = pauses.record(host, advice(300))
        assertNull("another host is not paused", pauses.pausedUntil("api.github.com"))
        pauses.record("api.github.com", advice(5))
        now += 10_000
        assertNull(pauses.pausedUntil("api.github.com"))
        assertEquals("another host's pause ending leaves this one", until, pauses.pausedUntil(host))
    }

    @Test fun aPauseSurvivesARestart() {
        val until = pauses().record(host, advice(900))
        // A new instance on the same folder is a restarted process: it has only the file.
        assertEquals(until, pauses().pausedUntil(host))
        assertEquals("one record per host and no temporary file left", 1, folder.root.listFiles()!!.size)
        assertTrue(folder.root.listFiles()!!.single().name.matches(Regex("pause-[0-9a-f]{64}")))
    }

    @Test fun aClockMovedBackwardsIsReadAsAtMostOneDay() {
        pauses().record(host, advice(3_600))
        now -= 10L * 86_400_000
        assertEquals("never more than one day ahead", now + 86_400_000, pauses().pausedUntil(host))
    }

    @Test fun anUnreadableRecordIsAShortPauseNeverABlock() {
        pauses().record(host, advice(3_600))
        val record = folder.root.listFiles()!!.single()
        record.writeText("not a time")
        assertTrue(record.setLastModified(now))
        assertEquals("a damaged record pauses one minute from when it was written", now + 60_000, pauses().pausedUntil(host))
        now += 60_000
        assertNull("and then the host may be asked again", pauses().pausedUntil(host))
        val pauses = pauses()
        assertEquals("a new throttle replaces the damaged record", now + 30_000, pauses.record(host, advice(30)))
        assertEquals(now + 30_000, pauses().pausedUntil(host))
    }

    @Test fun aPauseThatCannotBeWrittenStillHoldsForTheProcess() {
        val blocked = folder.newFile("not-a-folder")
        val pauses = pauses(File(blocked, "pauses"))
        val until = pauses.record(host, advice(120))
        assertEquals("the pause holds in this process", until, pauses.pausedUntil(host))
        assertNull("nothing could be kept on disk", pauses(File(blocked, "pauses")).pausedUntil(host))
    }

    @Test fun oneSharedInstancePerFolder() {
        val first = ProviderPauses.shared(folder.root)
        assertTrue(first === ProviderPauses.shared(File(folder.root.path)))
        assertTrue(first !== ProviderPauses.shared(folder.newFolder("other")))
    }
}
