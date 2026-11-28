/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Actual backup writer; only an in-process provider can receive this fixture's export operations. */
@RunWith(AndroidJUnit4::class)
class BackupPublication765Test {
    private val real765 = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun admit765BeforeProviderOrOutput() {
        assertEquals("com.goldenageretro.launcher.proof", real765.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup765-mode"))
    }

    private class Fixture765(real765: Context, val update765: Int = 1,
        val refuseInsert765: Boolean = false, val refuseOpenAt765: Int = 0,
        val throwUpdate765: Boolean = false, val cancelUpdate765: Boolean = false,
        val refuseSync765: Boolean = false) {
        val root765 = File(real765.filesDir, "backup-publication-proof765-" + UUID.randomUUID()).apply { check(mkdir()) }
        val output765 = File(root765, "new.zip")
        val neighbor765 = File(root765, "retained.zip").apply { writeText("retained765") }
        val own765 = Uri.parse("content://media/external/downloads/765")
        val inserted765 = mutableListOf<ContentValues>()
        val deleted765 = mutableListOf<Uri>()
        val events765 = mutableListOf<String>()
        var opened765 = 0
        var published765 = false
        val provider765 = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/zip"
            // Its own row reads as MediaStore's would: pending until deleted, visible once published, so after an
            // uncertain publication only a row read as pending is removed (Codex release re-audit 18, 18-06).
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
                if (uri != own765) null else MatrixCursor(arrayOf(MediaStore.MediaColumns.IS_PENDING)).apply {
                    if (deleted765.isEmpty()) addRow(arrayOf<Any>(if (published765) 0 else 1))
                }
            override fun insert(uri: Uri, values: ContentValues?): Uri? {
                assertEquals(MediaStore.Downloads.EXTERNAL_CONTENT_URI, uri)
                events765.add("insert"); inserted765.add(ContentValues(values))
                return if (refuseInsert765) null else own765
            }
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                assertEquals(own765, uri); assertEquals("w", mode)
                opened765++
                events765.add(if (opened765 == 1) "create" else "open")
                if (opened765 == refuseOpenAt765) throw FileNotFoundException("synthetic-open765")
                // Writes can succeed, but a character device cannot acknowledge a durable backup.
                if (opened765 > 1 && refuseSync765) {
                    return ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_WRITE_ONLY)
                        .also { events765.add("non-durable-descriptor") }
                }
                return ParcelFileDescriptor.open(output765, ParcelFileDescriptor.MODE_WRITE_ONLY or
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
            }
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                assertEquals(own765, uri); assertNull(selection); assertNull(selectionArgs)
                if (values?.containsKey(MediaStore.Downloads.DISPLAY_NAME) == true) {
                    assertEquals(1, values.size())
                    assertTrue(values.getAsString(MediaStore.Downloads.DISPLAY_NAME).endsWith(".zip"))
                    assertTrue("the file must exist before rename", output765.isFile)
                    assertEquals(0L, output765.length())
                    events765.add("name")
                    return 1
                }
                assertEquals(0, values?.getAsInteger(MediaStore.Downloads.IS_PENDING))
                events765.add("publish")
                assertFalse("a non-durable descriptor must never be published", refuseSync765)
                assertTrue(output765.length() > 0)
                if (throwUpdate765) throw IllegalArgumentException("synthetic-publish765")
                if (cancelUpdate765) throw CancellationException("synthetic-cancel765")
                published765 = update765 == 1
                return update765
            }
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
                assertEquals(own765, uri); assertNull(selectionArgs)
                assertTrue(selection == null || selection == "is_pending = 1")
                assertFalse(published765)
                events765.add("delete"); deleted765.add(uri)
                return 1
            }
        }.apply { attachInfo(real765, ProviderInfo().apply { authority = "media" }) }
        private val resolver765 = ContentResolver.wrap(provider765)
        val context765 = object : ContextWrapper(real765) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver() = resolver765
        }
        fun retained765() {
            assertEquals("retained765", neighbor765.readText())
            assertEquals(1, inserted765.size)
            assertEquals(1, inserted765.single().getAsInteger(MediaStore.Downloads.IS_PENDING))
        }
        fun refused765() {
            assertFalse(published765); assertEquals(listOf(own765), deleted765)
            assertEquals(listOf("insert", "create", "name", "open", "publish", "delete"), events765)
            retained765()
        }
    }

    @Test fun zeroPublicationNeverReportsSuccess() = runBlocking {
        val fixture765 = Fixture765(real765, update765 = 0)
        assertNull("zero updated rows cannot publish an exported backup", Backups.export(fixture765.context765))
        fixture765.refused765()
    }
    @Test fun multiplePublicationRowsNeverReportSuccess() = runBlocking {
        val fixture765 = Fixture765(real765, update765 = 2)
        assertNull(Backups.export(fixture765.context765)); fixture765.refused765()
    }
    @Test fun publicationExceptionRefusesAndCleansOnlyOwnedItem() = runBlocking {
        val fixture765 = Fixture765(real765, throwUpdate765 = true)
        assertNull(Backups.export(fixture765.context765)); fixture765.refused765()
    }
    @Test fun cancelledPublicationPropagatesAndCleansOnlyOwnedItem() = runBlocking {
        val fixture765 = Fixture765(real765, cancelUpdate765 = true)
        val failure765 = try { Backups.export(fixture765.context765); null } catch (caught765: CancellationException) { caught765 }
        assertNotNull(failure765); assertEquals("synthetic-cancel765", failure765!!.message)
        fixture765.refused765()
    }
    @Test fun refusedInsertNeverOpensOrDeletesAnything() = runBlocking {
        val fixture765 = Fixture765(real765, refuseInsert765 = true)
        assertNull(Backups.export(fixture765.context765))
        assertEquals(0, fixture765.opened765); assertTrue(fixture765.deleted765.isEmpty())
        assertEquals(listOf("insert"), fixture765.events765)
        fixture765.retained765()
    }
    @Test fun refusedOpenCleansOnlyInsertedItem() = runBlocking {
        val create765 = Fixture765(real765, refuseOpenAt765 = 1)
        assertNull(Backups.export(create765.context765))
        assertFalse(create765.published765)
        assertEquals(listOf(create765.own765), create765.deleted765)
        assertEquals(listOf("insert", "create", "delete"), create765.events765)
        create765.retained765()
        val fixture765 = Fixture765(real765, refuseOpenAt765 = 2)
        assertNull(Backups.export(fixture765.context765)); assertFalse(fixture765.published765)
        assertEquals(listOf(fixture765.own765), fixture765.deleted765)
        assertEquals(listOf("insert", "create", "name", "open", "delete"), fixture765.events765)
        fixture765.retained765()
    }
    @Test fun syncRefusalNeverPublishesAndCleansOnlyThePendingBackup() = runBlocking {
        val fixture765 = Fixture765(real765, refuseSync765 = true)
        assertNull(Backups.export(fixture765.context765))
        assertFalse(fixture765.published765)
        assertEquals(listOf(fixture765.own765), fixture765.deleted765)
        assertEquals(listOf("insert", "create", "name", "open", "non-durable-descriptor", "delete"),
            fixture765.events765)
        fixture765.retained765()
    }

    @Test fun onePublicationReturnsVerifiedArchiveWithoutCleanup() = runBlocking {
        val fixture765 = Fixture765(real765)
        val counts765 = Backups.export(fixture765.context765)
        assertNotNull(counts765); assertTrue(fixture765.published765); assertTrue(fixture765.deleted765.isEmpty())
        assertEquals(listOf("insert", "create", "name", "open", "publish"), fixture765.events765)
        fixture765.retained765()
        val entries765 = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(fixture765.output765.readBytes())).use { zip765 ->
            while (true) { val entry765 = zip765.nextEntry ?: break
                assertNull(entries765.put(entry765.name, zip765.readBytes())); zip765.closeEntry()
            }
        }
        val manifest765 = JSONObject(String(entries765.getValue("manifest.json"), Charsets.UTF_8))
        val sections765 = manifest765.getJSONObject("sections")
        assertEquals(BackupSection.entries.map { it.name }.toSet(), sections765.keys().asSequence().toSet())
        for (section765 in BackupSection.entries) {
            val row765 = sections765.getJSONObject(section765.name)
            assertEquals(Backups.sha256(entries765.getValue(section765.file)), row765.getString("sha256"))
            assertEquals(counts765!![section765], row765.getInt("count"))
        }
        val staged765 = Backups.stage(ByteArrayInputStream(fixture765.output765.readBytes()))
        assertNull(staged765.second); assertNotNull(staged765.first)
    }
}
