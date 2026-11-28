/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.CollectionListRead
import com.goldenageretro.persistence.CollectionMembersRead
import com.goldenageretro.persistence.LibraryCollectionCreate
import com.goldenageretro.persistence.LibraryCollections
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Eight finite private databases; actual collection writers/readers remain responsible for revision fencing. */
@RunWith(AndroidJUnit4::class)
class BackupCollections766Test {
    private val real766 = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun admit766BeforeAnyStore() {
        assertEquals("com.goldenageretro.launcher.proof", real766.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup766-mode"))
    }
    private class Fixture766(real766: Context) {
        val root766 = File(real766.filesDir, "backup-collections-proof766-" + UUID.randomUUID()).apply { check(mkdir()) }
        val noBackup766 = File(root766, "no_backup").apply { check(mkdir()) }
        val context766 = object : ContextWrapper(real766) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root766
            override fun getNoBackupFilesDir(): File = noBackup766
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root766, name)
                val candidate766 = File(name).canonicalFile
                require(File(name).isAbsolute && candidate766.toPath().startsWith(root766.canonicalFile.toPath()))
                require(candidate766.name == "database.db")
                return candidate766
            }
        }
        val output766 = ByteArrayOutputStream()
        suspend fun create766(name766: String, position766: Long) {
            val admission766 = LibraryCollectionCreate.submit(context766, name766, position766, UUID.randomUUID())
            val handle766 = when (admission766) {
                is CollectionCreateAdmission.Accepted -> admission766.handle
                else -> throw AssertionError("fixture collection admission must succeed")
            }
            assertTrue(withTimeout(20000) { handle766.await() } is CollectionCreateOutcome.Written)
        }
        suspend fun ready766(): CollectionListRead.Ready = when (val read766 = LibraryCollections.open(context766).list()) {
            is CollectionListRead.Ready -> read766
            else -> throw AssertionError("fixture collection list must be readable")
        }
        suspend fun refused766(reads766: BackupCollectionReads) {
            val failure766 = try { Backups.write(context766, output766, reads766); null }
                catch (caught766: IOException) { caught766 }
            assertNotNull("changed collection read must refuse instead of exporting a partial archive", failure766)
            assertEquals(0, output766.size())
        }
        suspend fun stable766(expected766: Int) {
            val counts766 = Backups.write(context766, output766)
            assertEquals(expected766, counts766.getValue(BackupSection.COLLECTIONS))
            val staged766 = Backups.stage(ByteArrayInputStream(output766.toByteArray()))
            assertNull(staged766.second); assertNotNull(staged766.first)
            val names766 = JSONArray(String(staged766.first!!.sections.getValue(BackupSection.COLLECTIONS), Charsets.UTF_8))
            assertEquals(expected766, names766.length())
            assertEquals(expected766, List(names766.length()) { index766 -> names766.getJSONObject(index766).getString("name") }.toSet().size)
        }
    }
    @Test fun initialUnknownNeverProducesAnArchive() = runBlocking {
        val fixture766 = Fixture766(real766); val base766 = BackupCollectionReads.open(fixture766.context766)
        fixture766.refused766(BackupCollectionReads({ CollectionListRead.Unknown }, base766.members))
    }
    @Test fun initialChangedNeverProducesAnArchive() = runBlocking {
        val fixture766 = Fixture766(real766); val base766 = BackupCollectionReads.open(fixture766.context766)
        fixture766.refused766(BackupCollectionReads({ CollectionListRead.Changed }, base766.members))
    }
    @Test fun unavailableMembersNeverProduceAnEmptyCollection() = runBlocking {
        val fixture766 = Fixture766(real766); fixture766.create766("member766", 0)
        val base766 = BackupCollectionReads.open(fixture766.context766)
        fixture766.refused766(BackupCollectionReads(base766.list, { _, _ -> CollectionMembersRead.Unknown }))
        assertEquals(1, fixture766.ready766().items.size)
    }
    @Test fun durableEditBetweenListAndMembersRefusesInsteadOfTruncating() = runBlocking {
        val fixture766 = Fixture766(real766); fixture766.create766("before766", 0)
        val base766 = BackupCollectionReads.open(fixture766.context766)
        var changed766 = false
        val reads766 = BackupCollectionReads({ cursor766 ->
            val page766 = base766.list(cursor766)
            assertTrue(page766 is CollectionListRead.Ready)
            fixture766.create766("during766", 1)
            page766
        }, { collection766, cursor766 ->
            base766.members(collection766, cursor766).also { changed766 = it == CollectionMembersRead.Changed }
        })
        fixture766.refused766(reads766)
        assertTrue("actual store must report its invalidated member snapshot", changed766)
        assertEquals(setOf("before766", "during766"), fixture766.ready766().items.map { it.name }.toSet())
    }
    @Test fun durableEditBeforeSecondListPageRefusesItsPrefix() = runBlocking {
        val fixture766 = Fixture766(real766)
        repeat(49) { fixture766.create766("page766-" + it, it.toLong()) }
        val base766 = BackupCollectionReads.open(fixture766.context766)
        var changed766 = false
        var sawNext766 = false
        val reads766 = BackupCollectionReads({ cursor766 ->
            if (cursor766 != null) {
                sawNext766 = true
                fixture766.create766("later766", 49)
            }
            base766.list(cursor766).also { if (cursor766 != null) changed766 = it == CollectionListRead.Changed }
        }, base766.members)
        fixture766.refused766(reads766)
        assertTrue(sawNext766); assertTrue("actual store must reject its invalidated list cursor", changed766)
        assertEquals(48, fixture766.ready766().items.size)
        assertNotNull(fixture766.ready766().next)
    }
    @Test fun stableEmptyCollectionExportRemainsValid() = runBlocking {
        Fixture766(real766).stable766(0)
    }
    @Test fun stableTwoPageCollectionExportRetainsEveryName() = runBlocking {
        val fixture766 = Fixture766(real766)
        repeat(49) { fixture766.create766("stable766-" + it, it.toLong()) }
        fixture766.stable766(49)
    }
    @Test fun cancelledCollectionReadRemainsCancellation() = runBlocking {
        val fixture766 = Fixture766(real766); val base766 = BackupCollectionReads.open(fixture766.context766)
        val failure766 = try {
            Backups.write(fixture766.context766, fixture766.output766,
                BackupCollectionReads({ throw CancellationException("cancel766") }, base766.members)); null
        } catch (caught766: CancellationException) { caught766 }
        assertNotNull(failure766); assertEquals("cancel766", failure766!!.message)
        assertEquals(0, fixture766.output766.size())
    }
}
