/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.apps.ApkDownloadProgressBanner
import com.goldenageretro.launcher.assertWholeLabel
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmulatorDownloadLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun narrowRtlTransferShowsFullLabelAndSizeWithoutInterpretingPercentCharacters() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val label = "RetroArch 100% (AArch64)"
        val start = EmulatorDownloadProgress("test", label, EmulatorDownloadPhase.CONNECTING)
        val current = mutableStateOf(start)
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) { ApkDownloadProgressBanner(theme, current.value) }
            }
        }
        fun whole(text: String) = ui.onNodeWithText(text).assertIsDisplayed().assertWholeLabel(text)
        whole(context.getString(R.string.emu_install_connecting, label))
        val download = start.copy(phase = EmulatorDownloadPhase.DOWNLOADING, bytesDownloaded = 5L * 1024 * 1024)
        ui.runOnIdle { current.value = download }
        val phase = context.getString(R.string.emu_install_downloading, label)
        whole(context.getString(R.string.emu_install_size, phase, 5.0))
        ui.runOnIdle { current.value = download.copy(totalBytes = download.bytesDownloaded * 2) }
        val result = whole(context.getString(R.string.emu_install_progress, phase, 5.0, 10.0, 50))
        assertTrue(result.lineCount > 1)
        ui.runOnIdle { current.value = download.copy(phase = EmulatorDownloadPhase.VERIFYING) }
        val verifying = context.getString(R.string.emu_install_verifying, label)
        whole(context.getString(R.string.emu_install_size, verifying, 5.0))
    }
}

/** All attempts stop at or before cache lookup, before a temporary file, network connection or session exists. */
@RunWith(AndroidJUnit4::class)
class EmulatorDownloadRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val installer = EmulatorPackageInstaller
    private val entry = checkNotNull(EmulatorUpdateCatalog.entryForPackage("com.flycast.emulator"))
    private val url = "${entry.officialPageUrl}/download/v2.7/flycast.apk"
    private val privateMarker = "private-cache-failure-157"

    private class FailingCache(base: Context, val failure: () -> Exception) : ContextWrapper(base) {
        val attempts = AtomicInteger()
        override fun getApplicationContext(): Context = this
        override fun getPackageManager(): PackageManager = throw AssertionError("Unexpected installer access")
        override fun getCacheDir(): File {
            attempts.incrementAndGet()
            throw failure()
        }
    }

    private fun idle() {
        assertNull(installer.progress.value)
        assertNull(installer.events.value)
    }

    private suspend fun expectTempFailure(cache: FailingCache) {
        val response = installer.downloadAndInstallVerified(cache, entry, url)
        assertFalse(response.contains(privateMarker))
        assertEquals(context.getString(R.string.emu_install_temp), response)
        idle()
    }

    @Test fun deniedOrUnavailableCacheRedactsTheReasonAndAllowsImmediateRetry() = runBlocking {
        idle()
        assertTrue(entry.directCertSha256Allowlist.isNotEmpty())
        assertTrue(installer.isAllowedDownloadUrl(url))
        for (cache in listOf(
            FailingCache(context) { SecurityException(privateMarker) },
            FailingCache(context) { IllegalStateException(privateMarker) },
        )) {
            repeat(2) { expectTempFailure(cache) }
            assertEquals(2, cache.attempts.get())
        }
    }

    @Test fun overlapIsBusyUntilTheOriginalPreparationFails() = runBlocking {
        idle()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val owner = FailingCache(context) {
            entered.countDown()
            assertTrue("Cache gate was never released", release.await(20, TimeUnit.SECONDS))
            SecurityException(privateMarker)
        }
        val other = FailingCache(context) { IllegalStateException(privateMarker) }
        val first = async(Dispatchers.IO) { expectTempFailure(owner) }
        try {
            assertTrue("First request never reached cache", entered.await(10, TimeUnit.SECONDS))
            repeat(2) {
                val response = installer.downloadAndInstallVerified(other, entry, url)
                assertEquals(context.getString(R.string.emu_install_busy), response)
                assertEquals(0, other.attempts.get())
                assertNull(installer.events.value)
            }
        } finally {
            release.countDown()
        }
        first.await()
        assertEquals(1, owner.attempts.get())
        expectTempFailure(other)
        assertEquals(1, other.attempts.get())
    }

    @Test fun cancellationDuringPreparationPropagatesAndReleasesTheGuard() = runBlocking {
        idle()
        val stop = CancellationException(privateMarker)
        val cache = FailingCache(context) { stop }
        val observed = try {
            installer.downloadAndInstallVerified(cache, entry, url)
            null
        } catch (cancelled: CancellationException) {
            cancelled
        }
        assertEquals(stop.message, observed?.message)
        assertEquals(1, cache.attempts.get())
        idle()
        expectTempFailure(FailingCache(context) { SecurityException(privateMarker) })
    }
}
