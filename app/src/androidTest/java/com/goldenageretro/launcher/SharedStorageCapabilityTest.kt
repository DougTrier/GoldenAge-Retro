/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher

import android.os.Environment
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.AndroidStorageFolderBrowser
import com.goldenageretro.persistence.SharedStorageAccess
import com.goldenageretro.persistence.StorageBrowserFolder
import com.goldenageretro.persistence.StorageSourceKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Observes actual permission; never grants, revokes or writes shared storage. */
class SharedStorageCapabilityTest {
    @Test fun directAccessRequiresAndroidCapabilityAndNeverCreatesSafPermission() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = context.contentResolver.persistedUriPermissions.map { it.uri.toString() }
        val browser = AndroidStorageFolderBrowser(context)
        val direct = browser.locations().filter { it.sourceKind == StorageSourceKind.DirectPath }
        assertEquals(SharedStorageAccess.locations(context).map { it.id + ":" }.toSet(), direct.map { it.document }.toSet())
        if (!Environment.isExternalStorageManager()) {
            assertTrue(direct.isEmpty())
            val id = "shared-primary:"
            val uri = DocumentsContract.buildTreeDocumentUri(context.packageName + ".ownedfolders", id)
            assertNull(browser.selection(StorageBrowserFolder(uri.toString(), id, "Unverified", true, StorageSourceKind.DirectPath)))
        } else {
            assertNull(browser.accessRequest())
            for (folder in direct) assertEquals(0, requireNotNull(browser.selection(folder)).flags)
        }
        assertEquals(before, context.contentResolver.persistedUriPermissions.map { it.uri.toString() })
    }
}
