/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMPLEMENTATION-BASELINE-495 on a device: the real staging directory, the shared client's own URL parser on this
 * platform and the real downloader's refusals. Every case here is decided before any connection is made, so no network
 * or release is needed; the streamed network path is `UpdateDownloaderWireTest` on the JVM.
 */
@RunWith(AndroidJUnit4::class)
class UpdateDownloaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = UpdateDownloader.directory(context)
    private val bytes = ByteArray(300_000) { (it % 253).toByte() }

    @After fun clean() {
        UpdateStaging.clear(directory)
    }

    private fun left() = directory.listFiles()?.map { it.name }.orEmpty()

    /** [data] pushed into a writer expecting [expected] bytes, in the client's piece size, then finished. */
    private fun stage(data: ByteArray, expected: Long): Staging =
        when (val opened = UpdateStaging.open(expected, ReleaseFeed.MAX_APK_BYTES, directory)) {
            is Opened.Failed -> Staging.Failed(opened.reason)
            is Opened.Writing -> opened.writer.use { writer ->
                try {
                    for (at in data.indices step PIECE) {
                        val count = minOf(PIECE, data.size - at)
                        writer.write(data.copyOfRange(at, at + count), count)
                    }
                } catch (_: StagingStoppedException) {
                    // The writer's failure says why; finish reports it.
                }
                writer.finish()
            }
        }

    @Test fun downloadsAreStagedInTheAppsOwnNoBackupDirectory() {
        assertEquals(context.noBackupFilesDir.canonicalFile, directory.canonicalFile.parentFile)
    }

    @Test fun truncatedAndOversizedDownloadsLeaveNothing() {
        assertEquals(Staging.Failed(StagingFailure.INCOMPLETE), stage(bytes.copyOf(bytes.size - 1), bytes.size.toLong()))
        assertEquals(emptyList<String>(), left())
        assertEquals(Staging.Failed(StagingFailure.TOO_LARGE), stage(bytes + 1, bytes.size.toLong()))
        assertEquals(emptyList<String>(), left())
        assertEquals(Staging.Failed(StagingFailure.TOO_LARGE), stage(bytes, ReleaseFeed.MAX_APK_BYTES + 1))
        val staged = stage(bytes, bytes.size.toLong())
        assertTrue(staged is Staging.Staged)
        assertEquals(listOf(UpdateStaging.CANDIDATE), left())
        UpdateDownloader(directory).clear()
        assertEquals(emptyList<String>(), left())
    }

    @Test fun onlyHttpsToGitHubHostsIsEverATarget() {
        for (url in listOf("http://github.com/o/r/releases/download/v0.2.0+7/a.apk", "https://evil.example/a.apk",
            "https://github.com.evil.example/a.apk", "https://user@github.com/a.apk", "https://github.com:8443/a.apk",
            "https://GITHUB.com/a.apk", "https://github.com./a.apk", "not a url")) {
            assertNull(url, UpdateDownloader.target(url))
        }
        // Android's java.net.URI is not the PC's: both this check and the client's own parser must agree on device.
        val target = UpdateDownloader.target("https://github.com/o/r/releases/download/v0.2.0+7/a.apk")
        assertNotNull(target)
        assertEquals("github.com", target!!.host)
        assertEquals(443, target.port)
    }

    @Test fun aReleasePointingElsewhereIsRefusedWithoutAConnection() {
        val foreign = ReleaseFeed.Release("v0.2.0+7", ReleaseFeed.Version(0, 2, 0, 7),
            ReleaseFeed.Asset("a.apk", "https://evil.example/a.apk", 4096), null,
            ReleaseFeed.Asset("a.apk.sha256", "http://github.com/o/r/releases/download/v0.2.0+7/a.apk.sha256", 90))
        val downloader = UpdateDownloader(directory)
        assertEquals(Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader.download(foreign) {})
        assertEquals(Fetched.Failed(UpdateFailure.REDIRECT_REFUSED), downloader.digest(foreign))
        assertEquals(emptyList<String>(), left())
    }

    private companion object {
        const val PIECE = 16 * 1024
    }
}
