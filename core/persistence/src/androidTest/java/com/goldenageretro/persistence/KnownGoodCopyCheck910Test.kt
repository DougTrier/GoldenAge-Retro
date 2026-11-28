/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-910 (the Thor, November 8): checking the closed known-good copy must not hold the live store. On the Thor's
 * 3.6 GB library the start-up check of the 3.5 GB copy held writer admission for 30 to 110 s, and the Library waited
 * behind it. Only the step that reads the live database (VACUUM INTO) may hold admission.
 */
@RunWith(AndroidJUnit4::class)
class KnownGoodCopyCheck910Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "persistence-test-copy910-${UUID.randomUUID()}.db"
    private val markers = File(context.cacheDir, "known-good-copy910-${UUID.randomUUID()}")
    private var store: DurableStore? = null

    @After fun close() = runBlocking {
        KnownGoodCopy.probe = null
        store?.close()
        // Only the randomly named fixture marker directory; never a default store or external source.
        if (markers.exists()) check(markers.deleteRecursively())
    }

    @Test fun anEditCompletesWhileTheFreshCopyIsChecked() = runBlocking {
        prepareVerified()
        assertAnEditCompletesDuringTheCheck()
    }

    @Test fun anEditCompletesWhileTheNewCopyIsChecked() = runBlocking {
        prepareVerified()
        assertTrue(KnownGoodCopy.file(context, name, markers)
            .setLastModified(System.currentTimeMillis() - 2 * KnownGoodCopy.MIN_REFRESH_MILLIS))
        val before = KnownGoodCopy.file(context, name, markers).lastModified()
        assertAnEditCompletesDuringTheCheck()
        assertTrue("the expired copy was replaced", KnownGoodCopy.file(context, name, markers).lastModified() > before)
    }

    private suspend fun assertAnEditCompletesDuringTheCheck() {
        val checking = CountDownLatch(1)
        val release = CountDownLatch(1)
        KnownGoodCopy.probe = {
            if (it == KnownGoodCopy.Step.Checking) {
                checking.countDown()
                release.await(30, TimeUnit.SECONDS)
            }
        }
        runBlocking(Dispatchers.IO) {
            val recording = async { KnownGoodGeneration.record(context, markers, name) }
            assertTrue("the copy check was reached", checking.await(30, TimeUnit.SECONDS))
            val edited = withTimeoutOrNull(5_000) { edit(true) }
            release.countDown()
            assertEquals("an edit must not wait behind the closed copy's check", true, edited)
            assertTrue("the verified start is still recorded", recording.await())
        }
        KnownGoodCopy.probe = null
    }

    private suspend fun prepareVerified() {
        store = DurableStore.open(context, name)
        assertTrue(edit(false))
        assertTrue(KnownGoodGeneration.record(context, markers, name))
    }

    private suspend fun edit(value: Boolean): Boolean {
        val opened = requireNotNull(store)
        val state = opened.snapshot()
        return opened.edit(EditCommand(state.generation, state.epoch, UUID.randomUUID(), "settings",
            listOf(FieldEdit(SettingKey.ReducedMotion,
                state.fields.getValue(SettingKey.ReducedMotion).revision, value)))) is EditResult.Durable
    }
}
