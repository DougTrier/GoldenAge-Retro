/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-08.06 (baseline 650), on a test-owned folder only: the installed app's look and pictures are never written.
 * T79 (INV-79) each slot sets and resets alone; T82 (INV-82) a trial never touches the committed look; T83 (INV-83) an
 * edit changes only its own key; T84 (INV-84) a package reports what it cannot bring;
 * T81 and T86 (INV-81, INV-86) bytes
 * decide, originals are kept as they were; T42 (INV-42) a missing picture keeps the choice; T88 (INV-88) a package
 * cannot smuggle a picture under another hash. CU-05 and CU-06: export names and credits only the look, and import
 * reports refused values, unknown parts and missing pictures (the novice walk-through is QA-02's).
 */
@RunWith(AndroidJUnit4::class)
class AppearanceDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "appearance-test-${UUID.randomUUID()}")

    @Before fun ownFolder() {
        folder.mkdirs()
        AppearancePictures.testRoot = File(folder, "pictures")
        val state = File(folder, "appearance.json")
        state.writeText(JSONObject().put("look", Look.EMPTY.toJson()).toString())
        Appearance.load(state)
    }

    @After fun backToTheApp() {
        AppearancePictures.testRoot = null
        Appearance.load(context)
        folder.deleteRecursively()
    }

    private fun png(width: Int, height: Int, alpha: Boolean = false): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(if (alpha) Color.argb(64, 200, 10, 10) else Color.rgb(10, 200, 10))
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun packageUri(json: JSONObject): Uri =
        Uri.fromFile(File(folder, "look-${UUID.randomUUID()}.json").apply { writeText(json.toString()) })

    @Test fun eachSlotSetsAndResetsAloneAndAnEditTouchesOnlyItsKey() {
        assertTrue(Appearance.set("color.accent", "#FFCC00"))
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        assertTrue(Appearance.set("color.accent", null))
        assertEquals(mapOf("metric.cornerDp" to "12"), Appearance.shown.value.overrides)
        assertTrue(Appearance.undo())
        assertEquals("#FFCC00", Appearance.shown.value.overrides["color.accent"])
        assertTrue(Appearance.resetAll())
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun aTrialNeverTouchesTheCommittedLookUntilKept() {
        Appearance.set("color.accent", "#FFCC00")
        val committed = File(folder, "appearance.json").readBytes()
        Appearance.startTrial("Imported look", Look(mapOf("color.accent" to "#00FFCC"), emptyMap()))
        assertEquals("#00FFCC", Appearance.shown.value.overrides["color.accent"])
        assertArrayEquals("a trial is never written", committed, File(folder, "appearance.json").readBytes())
        Appearance.cancelTrial()
        assertEquals("#FFCC00", Appearance.shown.value.overrides["color.accent"])
        Appearance.startTrial("Imported look", Look(mapOf("color.accent" to "#00FFCC"), emptyMap()))
        assertTrue(Appearance.keepTrial())
        Appearance.load(File(folder, "appearance.json"))
        assertEquals("kept means committed", "#00FFCC", Appearance.shown.value.overrides["color.accent"])
    }

    @Test fun resetDuringATrialOnlyAddsThePreviouslySavedLookToUndo() {
        val saved = Look(mapOf("metric.cornerDp" to "12"), emptyMap())
        assertTrue(Appearance.commit(saved))
        Appearance.startTrial("Preview", Look(mapOf("metric.cornerDp" to "24"), emptyMap()))
        assertTrue(Appearance.resetAll())
        assertNull(Appearance.trying.value)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        Appearance.load(File(folder, "appearance.json"))
        assertTrue(Appearance.undo())
        assertEquals(saved, Appearance.shown.value)
    }

    @Test fun resetFromDefaultDismissesATrialWithoutMakingAnUndoEntry() {
        Appearance.startTrial("Preview", Look(mapOf("metric.cornerDp" to "24"), emptyMap()))
        assertTrue(Appearance.resetAll())
        assertNull(Appearance.trying.value)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertFalse(Appearance.undo())
    }

    @Test fun corruptUndoEntriesDoNotReplaceTheSavedLookOrMotion() {
        val path = File(folder, "appearance.json")
        val older = Look(mapOf("metric.cornerDp" to "8"), emptyMap())
        val newer = Look(mapOf("metric.cornerDp" to "12"), emptyMap())
        val saved = Look(mapOf("metric.cornerDp" to "24"), emptyMap())
        val motion = AppearanceMotion(true, "content://example.test/current-song")
        path.writeText(JSONObject().put("revision", 9).put("look", saved.toJson())
            .put("motionSound", motion.toJson()).put("history",
                JSONArray().put(older.toJson()).put("corrupt").put(JSONObject.NULL).put(newer.toJson()))
            .toString())
        val original = path.readBytes()

        Appearance.load(path)

        assertEquals("the current saved look survives damaged Undo history", saved, Appearance.shown.value)
        assertEquals(motion, Appearance.motionShown.value)
        assertArrayEquals("loading does not rewrite the damaged file", original, path.readBytes())
        assertTrue(Appearance.undo())
        assertEquals(newer, Appearance.shown.value)
        assertTrue(Appearance.undo())
        assertEquals(older, Appearance.shown.value)
        assertFalse(Appearance.canUndo())
    }

    @Test fun reselectingASongKeepsItsReadGrantWhileAnotherEditAgesOutUndo() {
        val song = Uri.parse("content://example.test/oldest-undo-song")
        val granted = AtomicBoolean(true)
        val acquired = CountDownLatch(1)
        val finishAcquisition = CountDownLatch(1)
        val resolver = object : ContentResolver(context) {
            override fun getPersistedUriPermissions() = emptyList<android.content.UriPermission>()
            override fun takePersistableUriPermission(uri: Uri, modeFlags: Int) {
                assertEquals(song, uri)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, modeFlags)
                granted.set(true)
                acquired.countDown()
                assertTrue(finishAcquisition.await(5, TimeUnit.SECONDS))
            }
            override fun releasePersistableUriPermission(uri: Uri, modeFlags: Int) {
                assertEquals(song, uri)
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, modeFlags)
                granted.set(false)
            }
        }
        val owner = object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = folder
            override fun getContentResolver() = resolver
        }
        val path = File(folder, "appearance.json")
        val history = JSONArray().put(
            Look.EMPTY.toJson().put("motionSound", AppearanceMotion(song = song.toString()).toJson())
        )
        repeat(29) { history.put(Look.EMPTY.toJson()) }
        path.writeText(JSONObject().put("look", Look.EMPTY.toJson())
            .put("motionSound", AppearanceMotion().toJson()).put("history", history).toString())
        Appearance.load(owner)

        val selection = FutureTask { BackgroundMusic.choose(owner, song) }
        val appearanceEdit = FutureTask { Appearance.commit(Look(mapOf("metric.cornerDp" to "12"), emptyMap())) }
        val choosing = Thread(selection, "test-song-selection")
        val editing = Thread(appearanceEdit, "test-undo-aging")
        choosing.start()
        try {
            assertTrue("the song's grant has been acquired", acquired.await(5, TimeUnit.SECONDS))
            editing.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!appearanceEdit.isDone && editing.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertTrue("the competing edit reached the appearance owner",
                appearanceEdit.isDone || editing.state == Thread.State.BLOCKED)
        } finally {
            finishAcquisition.countDown()
            choosing.join(5_000)
            editing.join(5_000)
        }
        assertTrue(selection.get(5, TimeUnit.SECONDS))
        assertTrue(appearanceEdit.get(5, TimeUnit.SECONDS))
        assertEquals(song, BackgroundMusic.file(owner))
        assertEquals(song.toString(), JSONObject(path.readText()).getJSONObject("motionSound").getString("music-file"))
        assertTrue("the durably selected song still has its read grant", granted.get())
    }

    @Test fun aSuccessfulResetFencesDelayedEditsButAllowsNewOnes() {
        assertTrue(Appearance.set("metric.brandSp", "52.8"))
        val pendingGeneration = Appearance.editorGeneration.value
        assertTrue(Appearance.resetAll())
        Appearance.keepEditorEdit(pendingGeneration) { Appearance.set("metric.brandSp", "62.4") }
        Appearance.load(File(folder, "appearance.json"))
        assertEquals(Look.EMPTY, Appearance.shown.value)
        Appearance.keepEditorEdit(Appearance.editorGeneration.value) { Appearance.set("metric.brandSp", "33.6") }
        assertEquals("33.6", Appearance.shown.value.overrides["metric.brandSp"])
    }

    @Test fun resetAndUndoKeepMotionAndLookInTheSameDurableRevision() {
        val path = File(folder, "appearance.json")
        val legacy = AppearanceMotion(true, "content://example.test/song", MotionSound.Choice.entries.toSet())
        Appearance.load(path, legacy)
        assertEquals(legacy, Appearance.motionShown.value)
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        val previous = path.readBytes()
        val pendingGeneration = Appearance.editorGeneration.value
        val obstructed = File(folder, "appearance.json.new")
        assertTrue(obstructed.mkdir())
        try {
            assertFalse(Appearance.resetAll())
            assertArrayEquals(previous, path.readBytes())
            assertEquals(legacy, Appearance.motionShown.value)
            assertEquals(pendingGeneration, Appearance.editorGeneration.value)
        } finally {
            assertTrue(obstructed.delete())
        }
        assertTrue(Appearance.resetAll())
        Appearance.load(path, legacy)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertEquals(AppearanceMotion(), Appearance.motionShown.value)
        assertTrue(Appearance.undo())
        Appearance.load(path, legacy)
        assertEquals(mapOf("metric.cornerDp" to "12"), Appearance.shown.value.overrides)
        assertEquals(legacy, Appearance.motionShown.value)
    }

    @Test fun resetRestoresOwnIconsAndUndoRestoresTheSelectedPack() {
        val pack = IconDependency984("example.icon.pack")
        assertTrue(Appearance.commit(Look.EMPTY.copy(iconDependency = pack)))
        assertTrue(Appearance.resetAll())
        assertEquals(IconDependency984(null), Appearance.shown.value.iconDependency)
        assertTrue(Appearance.undo())
        assertEquals(pack, Appearance.shown.value.iconDependency)
    }

    @Test fun bytesDecideAndOriginalsAreKeptExactly() {
        val picture = png(64, 32, alpha = true)
        val (hash, refused) = AppearancePictures.store(context, picture)
        assertNull(refused)
        assertEquals(AppearancePictures.sha256(picture), hash)
        assertArrayEquals(picture, AppearancePictures.original(context, hash!!))
        val drawn = checkNotNull(AppearancePictures.derived(context, hash, 256))
        assertTrue("transparency kept", drawn.hasAlpha())
        assertEquals("proportions kept", 2f, drawn.width.toFloat() / drawn.height, 0.05f)
        // A file that claims to be a GIF but declares no size. "GIF89a but not really" read as a 25,120 x 29,813 GIF on
        // API 37 reports a header's size where API 30 reports none (October 15, 2026);
        // both refused it.
        val fakeGif = "GIF89a".toByteArray() + byteArrayOf(0, 0, 0, 0) + "but not really".toByteArray()
        assertEquals(PictureRefusal.NotAPicture, AppearancePictures.store(context, fakeGif).second)
        assertEquals(PictureRefusal.TooManyPixels, AppearancePictures.store(context, png(8_193, 1)).second)
    }

    @Test fun aMissingPictureKeepsTheChoiceAndDrawsNothing() {
        val hash = "0".repeat(64)
        assertTrue(Appearance.setBackdrop(ScreenScope.MAIN, hash))
        assertNull(AppearancePictures.derived(context, hash, 512))
        assertEquals(
            "the choice is kept for when the picture returns", hash,
            Appearance.shown.value.backdrops[ScreenScope.MAIN]
        )
    }

    @Test fun aPackageReportsWhatItCannotBringAndNeverStoresAMislabelledPicture() {
        val good = png(16, 16)
        val goodHash = AppearancePictures.sha256(good)
        val other = png(8, 8)
        val json = JSONObject().put("schemaVersion", 1).put("minimumFeatureVersion", 1).put("name", "Sunset")
            .put("author", "Doug").put("credits", "Own art").put("futurePart", true)
            .put("overrides", JSONObject().put("color.accent", "#FF8800").put("color.nonsense", "#123456"))
            .put("backdrops", JSONObject().put("MAIN", goodHash).put("COMPANION", "f".repeat(64)))
            .put("pictures", JSONObject().put(goodHash, Base64.encodeToString(good, Base64.NO_WRAP))
                .put("f".repeat(64), Base64.encodeToString(other, Base64.NO_WRAP)))
        val read = LookPackages.read(context, packageUri(json)) as PackageRead.Ready
        assertEquals("Sunset", read.name)
        assertEquals(setOf("futurePart"), read.unknownFields)
        assertEquals("a picture whose bytes are not its hash is refused", 1, read.missingPictures)
        assertEquals(mapOf(ScreenScope.MAIN to goodHash), read.look.backdrops)
        assertTrue("an unknown key is reported, not applied silently", "color.nonsense" in read.refused)
        assertFalse(File(File(folder, "pictures"), "originals/" + "f".repeat(64)).exists())
    }

    @Test fun aNewerOrForeignPackageIsRefusedWhole() {
        // Schema 2 (scoped, 955) and 3 (icon dependency, 984) are current; 4 is the first newer format.
        assertEquals(PackageRead.Newer, LookPackages.read(context, packageUri(JSONObject().put("schemaVersion", 4))))
        assertEquals(PackageRead.Newer, LookPackages.read(context,
            packageUri(JSONObject().put("schemaVersion", 1).put("minimumFeatureVersion", 9))))
        assertEquals(PackageRead.NotAPackage, LookPackages.read(context, packageUri(JSONObject().put("name", "x"))))
        val notJson = Uri.fromFile(File(folder, "not.json").apply { writeText("<svg onload=alert(1)/>") })
        assertEquals(PackageRead.NotAPackage, LookPackages.read(context, notJson))
    }
}
