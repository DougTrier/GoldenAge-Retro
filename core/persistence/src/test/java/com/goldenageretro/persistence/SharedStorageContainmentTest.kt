/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.persistence

import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SharedStorageContainmentTest {
    @Test fun sharedNamesAreCanonicalContainedAndPrivateDirectoriesStayExcluded() {
        val base = Files.createTempDirectory("shared-storage-test").toFile()
        try {
            val download = File(base, "Download").apply { mkdir() }
            assertEquals(download, sharedStorageFile(base, "Download"))
            assertEquals(base, sharedStorageFile(base, ""))
            for (name in listOf("../escape", "/absolute", "Download/../Download", "Download//", "Android/data", "Android/obb", "a\\b", "a\u0000b")) {
                assertThrows(FileNotFoundException::class.java) { sharedStorageFile(base, name) }
            }
        } finally { base.deleteRecursively() }
    }
}
