/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import com.goldenageretro.launcher.SourceRule
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-560 (baseline 657): a clip is deleted only through Android's own delete confirmation, and Delete is the clip's last
 * choice. Doug: "there is now way to delete them if maybe you shared it already".
 */
class ClipDeleteTest {
    private val page = SourceRule.structural("src/main/java/com/goldenageretro/launcher/capture/RecordingsPage.kt",
        rule = "a clip is deleted only through Android's confirmation")

    @Test fun aClipIsDeletedOnlyThroughAndroidsConfirmation() {
        assertTrue("Android's delete request", page.contains("MediaStore.createDeleteRequest("))
        assertFalse("never a silent delete", Regex("""contentResolver\s*\.\s*delete\s*\(""").containsMatchIn(page))
    }

    @Test fun deleteIsTheClipsLastChoice() {
        val play = page.indexOf("R.string.capture_play")
        val share = page.indexOf("R.string.capture_share")
        val delete = page.indexOf("R.string.capture_delete)")
        assertTrue("Play, Share, then Delete", play in 0 until share && share < delete)
    }
}
