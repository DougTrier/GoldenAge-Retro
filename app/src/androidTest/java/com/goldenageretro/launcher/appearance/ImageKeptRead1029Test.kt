/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.appearance

import android.system.ErrnoException
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageKeptRead1029Test {
    @Test fun boundedNamesEightFilePagesAndBothBatchDirectionsKeepAllOtherBytes1029() =
        ImageKeptScene1029().use { scene ->
            val added = (1..137).map { id ->
                File(scene.directory, "kept-payload-00000000-0000-0000-0000-" + "%012d".format(id))
                    .apply { writeBytes(byteArrayOf()) }.name
            }
            val expected = (added + scene.kept.name).sorted()
            val reader = ImageKeptRead1029(scene.context)
            val first = reader.read(scene.location)
            assertTrue(reader.peakRetained <= 129)
            assertEquals(expected.take(128), first.window.names)
            assertEquals(expected.take(8), first.entries.map { it.name })
            assertEquals(16, first.pages)
            assertTrue(first.window.later)
            val inserted = File(scene.directory, "kept-payload-00000000-0000-0000-0000-000000000000")
            inserted.writeBytes(byteArrayOf())
            val before = scene.files()
            val page = reader.read(scene.location, first.window.request, 1, first)
            assertEquals(expected.drop(8).take(8), page.entries.map { it.name })
            assertFalse(inserted.name in page.window.names)
            val last = reader.read(scene.location, ImageKeptRequest1029(after = first.window.last))
            assertEquals(expected.drop(128), last.window.names)
            val earlier = reader.read(scene.location, ImageKeptRequest1029(before = last.window.first))
            assertEquals(expected.take(128), earlier.window.names)
            assertTrue(earlier.window.earlier)
            assertEquals(before, scene.files())
        }

    @Test fun cancellationAndReadLaneBusyCloseAllHeldDirectoriesAndFileDescriptors1029() =
        ImageKeptScene1029().use { scene ->
            val before = scene.files()
            val path = scene.directory.canonicalPath
            fun leases(): Int = File("/proc/self/fd").listFiles()!!.count {
                val target = try { Os.readlink(it.path) } catch (_: ErrnoException) { "" }
                target == path || target.startsWith("$path/")
            }
            for (stop in listOf(2, 4, 6)) {
                var calls = 0
                var stopped = false
                try { ImageKeptRead1029(scene.context) {
                    if (++calls == stop) throw CancellationException("STOP1029")
                }.read(scene.location) } catch (_: CancellationException) { stopped = true }
                assertTrue(stopped)
                assertEquals(0, leases())
            }
            ImageHistoryLane1022.run {
                assertEquals(null, imageGuard1014<ImageKeptReview1029?>(null) { scene.review() })
            }
            assertEquals(before, scene.files())
            assertEquals(0, leases())
            assertEquals(1, scene.review().entries.size)
        }

    @Test fun failedMetadataForeignFrozenWindowsAndChangedSelectedEvidenceRefuse1029() =
        ImageKeptScene1029().use { scene ->
            val first = scene.review()
            assertEquals(null, imageGuard1014<ImageKeptReview1029?>(null) {
                ImageKeptRead1029(scene.context).read(scene.location, frozen = first.copy(failed = true))
            })
            val selected = File(scene.directory, "selected")
            selected.writeText("changed1029")
            val before = scene.files()
            assertEquals(null, imageGuard1014<ImageKeptReview1029?>(null) { scene.review() })
            assertEquals(before, scene.files())
            assertTrue(scene.kept.exists())
        }
}
