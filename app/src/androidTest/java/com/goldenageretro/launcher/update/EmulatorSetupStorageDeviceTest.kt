/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real private preferences and file descriptors. The resolver never publishes to system Downloads. */
@RunWith(AndroidJUnit4::class)
class EmulatorSetupStorageDeviceTest {
    private val real = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun reconnectingEachFolderKeepsItsOwnOriginalUntilRestored() {
        val privateName = "setup-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                real.getSharedPreferences(privateName, Context.MODE_PRIVATE)
        }
        val pkg = "test.disposable.emulator"
        val first = DocumentsContract.buildTreeDocumentUri("test.provider", "one")
        val second = DocumentsContract.buildTreeDocumentUri("test.provider", "two")
        fun save(tree: Uri, backup: String?) {
            DeviceSetupStore(context) { 1234L }.saveMapping(
                pkg, tree, null, ControllerFaceLayout.XBOX, backup == null, backup,
            )
        }
        try {
            val store = DeviceSetupStore(context)
            save(first, "first-original.bak")
            save(first, "first-reapplied.bak")
            assertEquals("first-original.bak", store.recordFor(pkg).lastBackupRelPath)
            save(second, null)
            assertNull(store.recordFor(pkg).lastBackupRelPath)
            save(second, "second-original.bak")
            save(first, null)
            assertEquals(first.toString(), store.savedSafTreeUri(pkg))
            assertTrue(store.recordFor(pkg).mappedSecondaryOnly)
            assertEquals("first-original.bak", store.recordFor(pkg).lastBackupRelPath)
            store.updateRecord(pkg, DeviceSetupDecisions::afterRestore)
            save(second, "second-reapplied.bak")
            assertEquals("second-original.bak", store.recordFor(pkg).lastBackupRelPath)
            save(first, null)
            assertNull(store.recordFor(pkg).lastBackupRelPath)
        } finally {
            real.deleteSharedPreferences(privateName)
        }
    }

    private class Downloads(root: File) : ContentProvider() {
        val own = "content://test.downloads/pending/1".toUri()
        val output = File(root, "pack (1).json")
        val earlier = File(root, ObtainiumPackExporter.FILE_NAME).apply { writeText("earlier export") }
        var pending = true
        var publishBeforeFailure = false
        var cleanupCalls = 0
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/json"
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(uri == MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            check(values?.getAsInteger(MediaStore.Downloads.IS_PENDING) == 1)
            return own
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(uri == own && mode == "w")
            return ParcelFileDescriptor.open(output, ParcelFileDescriptor.parseMode(mode))
        }
        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ): MatrixCursor {
            check(uri == own)
            return MatrixCursor(arrayOf(MediaStore.Downloads.DISPLAY_NAME)).apply {
                addRow(arrayOf<Any>(output.name))
            }
        }
        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
        ): Int {
            check(uri == own && output.length() > 0)
            check(values?.getAsInteger(MediaStore.Downloads.IS_PENDING) == 0)
            if (publishBeforeFailure) pending = false
            throw IOException("Injected publication failure")
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            check(uri == own)
            check(selection == "${MediaStore.Downloads.IS_PENDING} = ?" && selectionArgs?.single() == "1")
            cleanupCalls++
            return if (pending && output.delete()) 1 else 0
        }
    }

    @Test fun cleanupRemovesOnlyPendingFilesEvenIfThePublishReplyWasLost() {
        for (published in listOf(false, true)) {
            val root = Files.createTempDirectory(real.cacheDir.toPath(), "export-test-").toFile()
            try {
                val provider = Downloads(root)
                provider.publishBeforeFailure = published
                provider.attachInfo(real, ProviderInfo().apply { authority = provider.own.authority })
                val resolver = ContentResolver.wrap(provider)
                val context = object : ContextWrapper(real) {
                    override fun getContentResolver(): ContentResolver = resolver
                    override fun getApplicationContext(): Context = this
                }
                val result = ObtainiumPackExporter.exportToDownloads(context)
                assertFalse(result.saved)
                assertEquals("earlier export", provider.earlier.readText())
                assertEquals(1, provider.cleanupCalls)
                assertEquals(published, provider.output.isFile)
                if (published) assertEquals(ObtainiumPackExporter.buildPackJson().first, provider.output.readText())
            } finally {
                check(root.deleteRecursively())
            }
        }
    }

    @Test fun cancelledExportDiscardsItsPartialFileAndPropagates() {
        val pending = File.createTempFile("cancelled-export-", ".json", real.cacheDir)
        try {
            assertThrows(CancellationException::class.java) {
                ObtainiumPackExporter.publishNewPack(
                    count = 1,
                    insert = { pending },
                    write = { file ->
                        file.writeText("{")
                        throw CancellationException("Cancelled during write")
                    },
                    publish = { error("Partial exports must remain private") },
                    publishedName = { error("Cancelled exports have no final name") },
                    discard = { file -> check(file.delete()) },
                )
            }
            assertFalse(pending.exists())
        } finally {
            pending.delete()
        }
    }
}
