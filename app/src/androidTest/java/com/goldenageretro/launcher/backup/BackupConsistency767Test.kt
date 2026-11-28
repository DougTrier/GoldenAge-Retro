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
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.ManualFollow
import com.goldenageretro.launcher.apps.AndroidGameChoices
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.custom.CustomCheck
import com.goldenageretro.launcher.custom.CustomProviders
import com.goldenageretro.launcher.scrape.MediaExtras
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.persistence.CollectionCreateAdmission
import com.goldenageretro.persistence.CollectionCreateOutcome
import com.goldenageretro.persistence.LibraryCollectionCreate
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Seventeen finite private contexts; every interleaved edit uses an actual ordinary owner. */
@RunWith(AndroidJUnit4::class)
class BackupConsistency767Test {
    private val real767 = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun admit767BeforeAnyStore() {
        assertEquals("com.goldenageretro.launcher.proof", real767.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup767-mode"))
    }
    private class Fixture767(real767: Context) {
        val root767 = File(real767.filesDir, "backup-consistency-proof767-" + UUID.randomUUID()).apply { check(mkdir()) }
        private val noBackup767 = File(root767, "no_backup").apply { check(mkdir()) }
        val restoreThread767 = ThreadLocal.withInitial { false }
        val mutationEntered767 = CountDownLatch(1)
        val mutationRelease767 = CountDownLatch(1)
        private val pauseClaimed767 = AtomicBoolean(false)
        val context767 = object : ContextWrapper(real767) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                if (restoreThread767.get() == true && File(root767, "backup-before-restore.zip").isFile &&
                    pauseClaimed767.compareAndSet(false, true)) {
                    mutationEntered767.countDown()
                    check(mutationRelease767.await(15, TimeUnit.SECONDS)) { "restore mutation release deadline" }
                }
                return root767
            }
            override fun getNoBackupFilesDir(): File = noBackup767
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root767, name)
                val candidate767 = File(name).canonicalFile
                require(File(name).isAbsolute && candidate767.toPath().startsWith(root767.canonicalFile.toPath()))
                require(candidate767.name == "database.db")
                return candidate767
            }
        }
        val output767 = ByteArrayOutputStream()
        var picture767 = ""
        suspend fun create767(name767: String) {
            val admitted767 = LibraryCollectionCreate.submit(context767, name767, 0, UUID.randomUUID())
            val handle767 = when (admitted767) {
                is CollectionCreateAdmission.Accepted -> admitted767.handle
                else -> throw AssertionError("fixture collection admission must succeed")
            }
            assertTrue(withTimeout(20000) { handle767.await() } is CollectionCreateOutcome.Written)
        }
        fun source767(name767: String) {
            val definition767 = """{"endpoint":{"version":1,"origin":"https://backup767.invalid","mediaOrigins":[],"lookup":{"path":"/lookup","query":{"title":"{title}"}},"maxPages":1,"timeoutSeconds":5,"maxResponseBytes":1024,"maxMediaBytes":1024,"imageRoles":["box"]},"response":{"results":"games","title":"title","images":{"box":"box"}}}"""
            val checked767 = when (val value767 = CustomProviders.check(name767, "", definition767)) {
                is CustomCheck.Ready -> value767.source
                else -> throw AssertionError("synthetic source must validate without networking")
            }
            assertTrue(CustomProviders.save(context767, checked767))
        }
        fun picture767(color767: Int): String {
            val bitmap767 = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
            bitmap767.eraseColor(color767)
            val bytes767 = ByteArrayOutputStream().also { assertTrue(bitmap767.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
            bitmap767.recycle()
            val stored767 = AppearancePictures.store(context767, bytes767)
            assertNull(stored767.second); assertNotNull(stored767.first)
            return stored767.first!!
        }
        suspend fun prepare767() {
            Appearance.load(context767)
            picture767 = picture767(0xff4d8f37.toInt())
            assertTrue(Appearance.commit(Look(mapOf("color.accent" to "#FFCC00"), mapOf(ScreenScope.MAIN to picture767))))
            assertTrue(PanelChoice(context767).save(setOf(LibraryPanel.ClockAndBattery)))
            assertTrue(ScrapeChoice(context767).save(ScrapeChoice.Choice(setOf(MediaKind.BOX), true)))
            assertTrue(ManualFollow(context767).save(true)); assertTrue(MediaExtras.set(context767, false))
            assertTrue(AndroidGameChoices(context767).set("com.synthetic.before767", 0, true))
            source767("Before767"); create767("Collection767")
        }
        suspend fun valid767(): StagedBackup {
            val bytes767 = ByteArrayOutputStream()
            val counts767 = Backups.write(context767, bytes767)
            val staged767 = Backups.stage(ByteArrayInputStream(bytes767.toByteArray()))
            assertNull(staged767.second); assertNotNull(staged767.first)
            assertEquals(BackupSection.entries.toSet(), counts767.keys)
            assertEquals(counts767, staged767.first!!.counts)
            return staged767.first!!
        }
    }
    private suspend fun refused767(mixed767: Boolean = false, change767: suspend (Fixture767) -> Unit): Fixture767 {
        val fixture767 = Fixture767(real767); fixture767.prepare767()
        val base767 = BackupCollectionReads.open(fixture767.context767)
        var changed767 = false
        val reads767 = BackupCollectionReads({ cursor767 ->
            assertFalse(changed767); change767(fixture767); changed767 = true
            base767.list(cursor767)
        }, base767.members)
        val failure767 = try { Backups.write(fixture767.context767, fixture767.output767, reads767); null }
            catch (caught767: IOException) { caught767 }
        assertTrue(changed767)
        if (mixed767 && failure767 == null) {
            val staged767 = Backups.stage(ByteArrayInputStream(fixture767.output767.toByteArray()))
            assertNull(staged767.second); assertNotNull(staged767.first)
            val early767 = JSONObject(String(staged767.first!!.sections.getValue(BackupSection.SETTINGS), Charsets.UTF_8))
            val late767 = JSONArray(String(staged767.first!!.sections.getValue(BackupSection.ANDROID_GAMES), Charsets.UTF_8))
            assertEquals("ClockAndBattery", early767.getString("panels-choice"))
            assertTrue(List(late767.length()) { late767.getString(it) }.contains("com.synthetic.after767"))
            assertEquals(setOf(LibraryPanel.RecentlyAdded), PanelChoice(fixture767.context767).read())
        }
        assertNotNull("capture must reject edits across backed-up owners", failure767)
        assertEquals(0, fixture767.output767.size())
        return fixture767
    }
    @Test fun mixedEarlyPanelAndLateAndroidChoiceNeverPublish() = runBlocking<Unit> {
        val fixture767 = refused767(mixed767 = true) {
            assertTrue(PanelChoice(it.context767).save(setOf(LibraryPanel.RecentlyAdded)))
            assertTrue(AndroidGameChoices(it.context767).set("com.synthetic.after767", 0, true))
        }
        assertEquals(setOf(LibraryPanel.RecentlyAdded), PanelChoice(fixture767.context767).read())
        assertTrue("com.synthetic.after767" to 0L in AndroidGameChoices(fixture767.context767).added())
    }
    @Test fun panelAbaCannotHideAWriteDuringCapture() = runBlocking<Unit> {
        val fixture767 = refused767 {
            val choice767 = PanelChoice(it.context767)
            assertTrue(choice767.save(setOf(LibraryPanel.RecentlyAdded)))
            assertTrue(choice767.save(setOf(LibraryPanel.ClockAndBattery)))
        }
        assertEquals(setOf(LibraryPanel.ClockAndBattery), PanelChoice(fixture767.context767).read())
    }
    @Test fun scrapeChoiceWriteInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { assertTrue(ScrapeChoice(it.context767).save(ScrapeChoice.Choice(emptySet(), false))) }
        assertFalse(ScrapeChoice(fixture767.context767).read().details)
    }
    @Test fun manualFollowWriteInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { assertTrue(ManualFollow(it.context767).save(false)) }
        assertFalse(ManualFollow(fixture767.context767).read())
    }
    @Test fun mediaExtrasWriteInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { assertTrue(MediaExtras.set(it.context767, true)) }
        assertTrue(MediaExtras.on(fixture767.context767))
    }
    @Test fun androidChoiceWriteInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { assertTrue(AndroidGameChoices(it.context767).set("com.synthetic.after767", 0, true)) }
        assertTrue("com.synthetic.after767" to 0L in AndroidGameChoices(fixture767.context767).added())
    }
    @Test fun customSourceWriteInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { it.source767("After767") }
        assertEquals("After767", CustomProviders.saved(fixture767.context767)!!.first)
    }
    @Test fun customSourceRemovalInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { assertTrue(CustomProviders.remove(it.context767)) }
        assertNull(CustomProviders.saved(fixture767.context767))
    }
    @Test fun durableLookWriteInvalidatesCapture() = runBlocking<Unit> {
        val fixture767 = refused767 { assertTrue(Appearance.set("color.accent", "#00CCFF")) }
        assertEquals("#00CCFF", Appearance.snapshotForBackup(fixture767.context767).overrides["color.accent"])
    }
    @Test fun originalPictureWriteInvalidatesCapture() = runBlocking<Unit> {
        var hash767 = ""
        val fixture767 = refused767 { hash767 = it.picture767(0xff2828aa.toInt()) }
        assertNotEquals(fixture767.picture767, hash767)
        assertNotNull(AppearancePictures.original(fixture767.context767, hash767))
    }
    @Test fun realDatabaseCommitDuringCaptureNeverPublishes() = runBlocking<Unit> {
        val fixture767 = refused767 { it.create767("During767") }
        val staged767 = fixture767.valid767()
        val collections767 = JSONArray(String(staged767.sections.getValue(BackupSection.COLLECTIONS), Charsets.UTF_8))
        assertEquals(setOf("Collection767", "During767"), List(collections767.length()) { collections767.getJSONObject(it).getString("name") }.toSet())
    }
    @Test fun foregroundWriterCompletesWhileCaptureIsReading() = runBlocking<Unit> {
        refused767 { fixture767 -> coroutineScope {
            val write767 = async(Dispatchers.Default) { PanelChoice(fixture767.context767).save(setOf(LibraryPanel.RecentlyAdded)) }
            assertTrue(withTimeout(5000) { write767.await() })
        } }
    }
    @Test fun refusedFileWriteDoesNotPoisonNextCapture() = runBlocking<Unit> {
        val fixture767 = refused767 {
            val blocked767 = File(it.root767, "panels-choice.next"); assertTrue(blocked767.mkdir())
            try { assertFalse(PanelChoice(it.context767).save(setOf(LibraryPanel.RecentlyAdded))) }
            finally { assertTrue(blocked767.delete()) }
        }
        assertEquals(setOf(LibraryPanel.ClockAndBattery), PanelChoice(fixture767.context767).read())
        fixture767.valid767()
    }
    @Test fun cancelledCaptureReleasesResourcesForNextCapture() = runBlocking<Unit> {
        val fixture767 = Fixture767(real767); fixture767.prepare767()
        val base767 = BackupCollectionReads.open(fixture767.context767)
        val failure767 = try {
            Backups.write(fixture767.context767, fixture767.output767,
                BackupCollectionReads({ throw CancellationException("cancel767") }, base767.members)); null
        } catch (caught767: CancellationException) { caught767 }
        assertNotNull(failure767); assertEquals("cancel767", failure767!!.message)
        assertEquals(0, fixture767.output767.size())
        withTimeout(10000) { fixture767.valid767() }
    }
    @Test fun stablePopulatedFilesAndCollectionCaptureRemainValid() = runBlocking<Unit> {
        val fixture767 = Fixture767(real767); fixture767.prepare767()
        val staged767 = fixture767.valid767()
        val settings767 = JSONObject(String(staged767.sections.getValue(BackupSection.SETTINGS), Charsets.UTF_8))
        assertEquals("ClockAndBattery", settings767.getString("panels-choice"))
        assertEquals("1", settings767.getString("manual-follow")); assertEquals("0", settings767.getString("media-extras"))
        assertEquals(setOf(fixture767.picture767), staged767.pictures.keys)
        assertEquals("Before767", JSONObject(String(staged767.sections.getValue(BackupSection.CUSTOM_SOURCE), Charsets.UTF_8)).getString("name"))
    }
    private suspend fun restoreCapture767(section767: BackupSection): Fixture767 = coroutineScope {
        val fixture767 = Fixture767(real767); fixture767.prepare767()
        if (section767 == BackupSection.SETTINGS)
            assertTrue(PanelChoice(fixture767.context767).save(setOf(LibraryPanel.RecentlyAdded)))
        else fixture767.source767("AfterRestore767")
        val staged767 = fixture767.valid767()
        if (section767 == BackupSection.SETTINGS)
            assertTrue(PanelChoice(fixture767.context767).save(setOf(LibraryPanel.ClockAndBattery)))
        else assertTrue(CustomProviders.remove(fixture767.context767))
        val restore767 = async(Dispatchers.IO + fixture767.restoreThread767.asContextElement(true)) {
            Backups.restore(fixture767.context767, staged767, setOf(section767))
        }
        try {
            assertTrue(withContext(Dispatchers.IO) { fixture767.mutationEntered767.await(15, TimeUnit.SECONDS) })
            val output767 = ByteArrayOutputStream()
            val failure767 = try { Backups.write(fixture767.context767, output767); null }
                catch (error767: IOException) { error767 }
            assertNotNull("an active selected restore must refuse concurrent capture", failure767)
            assertEquals(0, output767.size())
        } finally { fixture767.mutationRelease767.countDown() }
        val result767 = withTimeout(20000) { restore767.await() }
        assertNotNull(result767); assertEquals(0, result767!!.single().failed)
        assertTrue(result767.single().applied > 0)
        fixture767.valid767()
        fixture767
    }
    @Test fun settingsRestoreMutationRefusesConcurrentCaptureThenRemainsDurable() = runBlocking<Unit> {
        val fixture767 = restoreCapture767(BackupSection.SETTINGS)
        assertEquals(setOf(LibraryPanel.RecentlyAdded), PanelChoice(fixture767.context767).read())
    }
    @Test fun customRestoreMutationRefusesConcurrentCaptureThenRemainsDurable() = runBlocking<Unit> {
        val fixture767 = restoreCapture767(BackupSection.CUSTOM_SOURCE)
        assertEquals("AfterRestore767", CustomProviders.saved(fixture767.context767)!!.first)
    }

}
