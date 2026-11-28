/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-716 (baseline 1095): a title from File Transfer's browser page takes its place in the same order as the
 * handheld's own edits, and keeps the description saved before it. It once wrote at once, with a description read
 * before an edit still waiting, so the waiting edit then put the old title back.
 */
@RunWith(AndroidJUnit4::class)
class GameEditOrder1095Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val game = UUID.randomUUID().toString()

    @After fun forget() { GameEdits(context).saveText(game, null, null) }

    @Test fun aBrowserTitleLandsAfterTheHandheldEditWaitingBeforeItAndKeepsItsDescription() = runBlocking {
        assertTrue(GameEdits(context).saveText(game, "First title", "First description"))
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Holds the one writer, as a slow cover change would, so both edits below wait in order.
        val cover = GameEditWrites.changeCover(context, game) { held.countDown(); release.await(10, TimeUnit.SECONDS); null }
        assertTrue("the writer is held", held.await(10, TimeUnit.SECONDS))
        GameEditWrites.saveText(context, game, "Handheld title", "Handheld description")
        val browser = GameEditWrites.saveTitle(context, game, "Browser title")
        release.countDown()
        withTimeout(15_000) { cover.await(); assertTrue("the browser's title was kept", browser.await()) }
        val kept = checkNotNull(GameEdits(context).media(game))
        assertEquals("the later browser title", "Browser title", kept.title)
        assertEquals("the handheld's description, saved before it", "Handheld description", kept.description)
    }
}
