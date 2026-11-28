/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import com.goldenageretro.launcher.apps.AndroidGameIconPort
import com.goldenageretro.launcher.apps.AndroidGameIcons
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.BackupSection
import com.goldenageretro.launcher.backup.BackupRefusal
import com.goldenageretro.launcher.backup.SectionResult
import kotlinx.coroutines.runBlocking
import com.goldenageretro.persistence.providers.AndroidGameLocator
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONArray
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.runner.RunWith

/** Real owned look/icon selection and private publication only; no installed app or shared provider changed. */
@RunWith(AndroidJUnit4::class)
class IconDependency984Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = "look984-" + UUID.randomUUID()
    private lateinit var root: File
    private lateinit var saved: File
    private var created = false
    private val canary = byteArrayOf(9, 8, 4, 19, 26)

    @Before fun ownedDependency984() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        root = File(context.cacheDir, token)
        check(root.mkdir()); created = true
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
        File(root, "canary").writeBytes(canary)
        saved = File(root, "appearance.json")
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        Appearance.load(saved)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertFalse(Appearance.canUndo())
    }

    @After fun retireDependency984() {
        var owned = false
        try {
            if (created) {
                assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
                assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
                assertArrayEquals(canary, File(root, "canary").readBytes())
                owned = true
            }
        } finally {
            Appearance.load(context)
            if (owned) check(root.deleteRecursively())
        }
    }

    @Test fun deniedOwnIconReadIsContainedWithoutLosingExceptions998() {
        val readable = ownedContext984()
        val component = ComponentName(PRIVATE_APP, "PrivateActivity")
        assertTrue(IconPacks.keepOwn(readable, component, true))
        val original = File(root, "icon-pack-own").readBytes()
        val denied = object : ContextWrapper(readable) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = throw SecurityException("owned injected read denial998")
        }
        assertFalse(IconPacks.keepOwn(denied, component, false))
        assertArrayEquals(original, File(root, "icon-pack-own").readBytes())
        assertTrue("denial must use the existing read-failure fallback", IconPacks.ownIcons(denied).isEmpty())
        assertEquals(setOf(component.flattenToString()), IconPacks.ownIcons(readable))
        assertArrayEquals(original, File(root, "icon-pack-own").readBytes())
    }

    @Test fun wholeExportRecordsDesiredPackWithoutPrivateExceptions984() {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, PACK))
        assertTrue(IconPacks.keepOwn(wrapped, ComponentName(PRIVATE_APP, "PrivateActivity"), true))
        File(root, "unrelated-apk-resource").writeText(RESOURCE_CANARY)
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val before = Appearance.shown.value
        val durable = saved.readBytes()
        val publication = PublicationFixture894(wrapped, root, 1)
        assertTrue(LookPackages.export(publication.context, token, "", "", before))
        val body = publication.output.readText()
        assertTrue("chosen external icon dependency must be recorded in whole appearance export", body.contains(PACK))
        assertFalse("private per-app choices never travel", body.contains(PRIVATE_APP))
        assertFalse("APK resources never travel", body.contains(RESOURCE_CANARY))
        assertEquals(PACK, IconPacks.chosen(wrapped))
        assertEquals(before, Appearance.shown.value)
        assertArrayEquals(durable, saved.readBytes())
    }

    @Test fun selectedMetricExportDoesNotWidenIntoIconOwner984() {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, PACK))
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val before = Appearance.shown.value
        val durable = saved.readBytes()
        val publication = PublicationFixture894(wrapped, root, 1)
        assertTrue(ScopedLookPackage955.export(publication.context, token, "", "", before,
            LookScope955(setOf("metric.cornerDp"))))
        val body = publication.output.readText()
        assertFalse("unselected icon choice stays local", body.contains(PACK))
        val json = JSONObject(body)
        assertEquals(2, json.getInt("schemaVersion"))
        assertEquals(listOf("metric.cornerDp"),
            List(json.getJSONArray("scope").length()) { json.getJSONArray("scope").getString(it) })
        assertEquals(PACK, IconPacks.chosen(wrapped))
        assertEquals(before, Appearance.shown.value)
        assertArrayEquals(durable, saved.readBytes())
    }

    @Test fun dependencyCodecDistinguishesLegacyOwnAndExternalAndRejectsMalformed984() {
        assertEquals(null, IconDependency984.read(JSONObject()))
        val pack = IconDependency984(PACK)
        assertEquals(IconDependency984(null), IconDependency984.read(JSONObject().put("iconPack", "")))
        assertEquals(pack, IconDependency984.read(JSONObject().put("iconPack", PACK)))
        assertEquals(Look.EMPTY, Look.of(Look.EMPTY.toJson()))
        for (choice in listOf(pack, IconDependency984(null))) {
            val look = Look.EMPTY.copy(iconDependency = choice)
            assertEquals(look, Look.of(look.toJson()))
            assertFalse(look.toJson().getJSONObject("overrides").has(IconDependency984.KEY))
        }
        for (value in listOf(7, true, JSONObject())) {
            val error = runCatching { IconDependency984.read(JSONObject().put("iconPack", value)) }.exceptionOrNull()
            assertTrue("malformed type must be a real codec refusal", error is JSONException)
        }
    }

    @Test fun dependencyFollowsTrialCancelKeepUndoNamedAndBackup984() {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, PACK))
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val first = Appearance.shown.value
        assertTrue(Appearance.name("First984"))
        val durable = saved.readBytes()
        val incoming = first.copy(iconDependency = IconDependency984(OTHER_PACK))
        Appearance.startTrial("Other", incoming)
        assertEquals(OTHER_PACK, IconPacks.chosen(wrapped))
        assertEquals(first, Appearance.snapshotForBackup(wrapped))
        assertArrayEquals(durable, saved.readBytes())
        Appearance.cancelTrial()
        assertEquals(first, Appearance.shown.value)
        Appearance.startTrial("Other", incoming)
        assertTrue(Appearance.keepTrial())
        Appearance.load(wrapped)
        assertEquals(OTHER_PACK, IconPacks.chosen(wrapped))
        assertTrue(Appearance.undo())
        assertEquals(first, Appearance.shown.value)
        assertTrue(IconPacks.choose(wrapped, null))
        assertEquals(null, IconPacks.chosen(wrapped))
        assertTrue(Appearance.use(Appearance.names().single()))
        assertEquals(PACK, IconPacks.chosen(wrapped))
        Appearance.startTrial("Legacy palette", Look.EMPTY.copy(overrides = mapOf("metric.cornerDp" to "6")))
        assertEquals(PACK, IconPacks.chosen(wrapped))
        Appearance.cancelTrial()
        assertEquals(first, Appearance.shown.value)
    }

    @Test fun legacyReferenceIsPreservedAndUnreadableSourceIsNotInvented984() {
        val wrapped = ownedContext984()
        val legacy = File(root, "icon-pack")
        legacy.writeText(PACK)
        val bytes = legacy.readBytes()
        Appearance.load(wrapped)
        assertEquals(PACK, Appearance.shown.value.iconDependency?.packageName)
        assertTrue(IconPacks.chosenMissing(wrapped))
        assertArrayEquals(bytes, legacy.readBytes())
        assertTrue(IconPacks.choose(wrapped, OTHER_PACK))
        assertTrue(Appearance.undo())
        assertEquals(PACK, IconPacks.chosen(wrapped))
        assertArrayEquals(bytes, legacy.readBytes())
        // Return only this owned fixture to its initial legacy state, then corrupt its private preference.
        saved.writeText("""{"schema":1,"revision":0,"look":{"overrides":{},"backdrops":{}},"history":[],"named":[]}""")
        legacy.writeText("../not-an-icon-pack")
        Appearance.load(wrapped)
        assertTrue(Appearance.iconProblem984(wrapped))
        val publication = PublicationFixture894(wrapped, root, 1)
        assertFalse(LookPackages.export(publication.context, token, "", "", Appearance.shown.value))
        assertTrue(ScopedLookPackage955.export(publication.context, token, "", "", Appearance.shown.value,
            LookScope955(setOf("metric.cornerDp"))))
        assertEquals("../not-an-icon-pack", legacy.readText())
    }

    @Test fun decorationChangesInvalidateCacheWithoutChangingLaunchIdentity984() {
        val target = AndroidGameLocator("org.goldenage.synthetic984", "org.goldenage.synthetic984.Main", 19L)
        var variant = "first"
        var draws = 0
        val port = object : AndroidGameIconPort {
            override fun version(locator: AndroidGameLocator): Long = 1L
            override fun decoration(locator: AndroidGameLocator): String = variant
            override fun icon(locator: AndroidGameLocator): ColorDrawable {
                assertEquals(target, locator)
                draws++
                return ColorDrawable(if (variant == "first") Color.RED else Color.BLUE)
            }
        }
        val icons = AndroidGameIcons(port)
        val first = checkNotNull(icons.icon(target, 24))
        assertEquals(Color.RED, first.getPixel(12, 12))
        assertSame(first, icons.icon(target, 24))
        variant = "second"
        val second = checkNotNull(icons.icon(target, 24))
        assertNotSame(first, second)
        assertEquals(Color.BLUE, second.getPixel(12, 12))
        variant = "first"
        assertSame(first, icons.icon(target, 24))
        assertEquals(2, draws)
        assertEquals(AndroidGameLocator("org.goldenage.synthetic984", "org.goldenage.synthetic984.Main", 19L), target)
    }

    @Test fun packageAdmissionReportsDependencyAndRejectsAmbiguousOlderScopes984() {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, OTHER_PACK))
        val json = JSONObject().put("schemaVersion", 3).put("minimumFeatureVersion", 3)
            .put("name", "Dependency984").put("author", "").put("credits", "")
            .put("scope", JSONArray(listOf(IconDependency984.KEY, "metric.cornerDp")))
            .put("overrides", JSONObject().put("metric.cornerDp", "4"))
            .put("backdrops", JSONObject()).put("pictures", JSONObject()).put("iconPack", PACK)
        val packageFile = File(root, "input.json")
        fun read(): PackageRead {
            packageFile.writeText(json.toString())
            return LookPackages.read(wrapped, Uri.fromFile(packageFile))
        }
        val unavailable984 = ready984(read())
        assertTrue(unavailable984.missingIconPack)
        assertEquals(PACK, unavailable984.look.iconDependency?.packageName)
        assertEquals(OTHER_PACK, IconPacks.chosen(wrapped))
        for (invalid in listOf(7, "../pack", JSONObject.NULL)) {
            json.put("iconPack", invalid)
            val refused = ready984(read())
            assertTrue(IconDependency984.KEY in refused.refused)
            val merge = Appearance.startScopedTrial955("Partial", refused, checkNotNull(refused.selection))
            assertEquals(OTHER_PACK, merge.look.iconDependency?.packageName)
            assertEquals("4", merge.look.overrides["metric.cornerDp"])
            Appearance.cancelTrial()
        }
        json.remove("iconPack")
        assertTrue(IconDependency984.KEY in ready984(read()).refused)
        json.put("iconPack", "")
        val own = ready984(read())
        assertFalse(own.missingIconPack)
        assertEquals(IconDependency984(null), own.look.iconDependency)
        json.put("schemaVersion", 2).put("minimumFeatureVersion", 2)
        assertEquals(PackageRead.NotAPackage, read())
        json.put("schemaVersion", 3).put("minimumFeatureVersion", 3)
            .put("scope", JSONArray(listOf("metric.cornerDp")))
        assertEquals(PackageRead.NotAPackage, read())
        json.put("schemaVersion", 4).put("minimumFeatureVersion", 4)
            .put("pictures", JSONObject().put("future-content-not-decoded", "not base64"))
        assertEquals("future format must be reported before inspecting its future payload", PackageRead.Newer, read())
    }

    @Test fun failedKeepRetainsAcknowledgedDependencyAndExactPriorRevision984() {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, PACK))
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val acknowledged = Appearance.shown.value
        val before = saved.readBytes()
        Appearance.startTrial("Other", acknowledged.copy(iconDependency = IconDependency984(OTHER_PACK)))
        val previous = File(root, "held-appearance.json")
        check(saved.renameTo(previous))
        check(saved.mkdir())
        val child = File(saved, "preserve").apply { writeBytes(canary) }
        try {
            assertFalse("a collision must not acknowledge Keep", Appearance.keepTrial())
            assertArrayEquals(before, previous.readBytes())
            assertArrayEquals(canary, child.readBytes())
            assertEquals("failed Keep retains the acknowledged revision", acknowledged, Appearance.shown.value)
            assertEquals(PACK, IconPacks.chosen(wrapped))
        } finally {
            check(child.delete()); check(saved.delete()); check(previous.renameTo(saved))
        }
        Appearance.cancelTrial()
        assertEquals(acknowledged, Appearance.shown.value)
    }

    @Test fun installedDependencyRoundTripUsesPackResourcesAndPreservesTarget984() {
        val wrapped = ownedContext984()
        val pack = InstrumentationRegistry.getInstrumentation().context.packageName
        assertEquals(context.packageName + ".test", pack)
        assertEquals(1, IconPacks.installed(wrapped).count { it.packageName == pack })
        val target = ComponentName(context.packageName, "com.goldenageretro.launcher.MainActivity")
        val identity = context.packageManager.getActivityInfo(target, 0)
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, pack))
        assertFalse(IconPacks.chosenMissing(wrapped))
        val durable = saved.readBytes()
        val publication = PublicationFixture894(wrapped, root, 1)
        assertTrue(LookPackages.export(publication.context, token, "", "", Appearance.shown.value))
        val ready = ready984(LookPackages.read(wrapped, Uri.fromFile(publication.output)))
        assertFalse("installed dependency must be reported available before Try", ready.missingIconPack)
        assertEquals(pack, ready.look.iconDependency?.packageName)
        assertArrayEquals(durable, saved.readBytes())
        assertTrue(IconPacks.choose(wrapped, null))
        Appearance.startScopedTrial955("Installed", ready, checkNotNull(ready.selection))
        val drawable = checkNotNull(IconPacks.icon(wrapped, target, 160))
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, 4, 4)
            drawable.draw(Canvas(bitmap))
            assertEquals("trial resolves actual compiled pack artwork", Color.RED, bitmap.getPixel(2, 2))
        } finally { bitmap.recycle() }
        Appearance.cancelTrial()
        assertEquals(null, IconPacks.chosen(wrapped))
        assertEquals(null, IconPacks.icon(wrapped, target, 160))
        val after = context.packageManager.getActivityInfo(target, 0)
        assertEquals(identity.packageName, after.packageName)
        assertEquals(identity.name, after.name)
        assertEquals(identity.applicationInfo.uid, after.applicationInfo.uid)
    }

    @Test fun backupAdmissionAcceptsDependencyWithoutChangingAcknowledgedLook984() {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, PACK))
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val original = saved.readBytes()
        val look = Appearance.snapshotForBackup(wrapped)
        for (dependency in listOf(look.iconDependency, IconDependency984(null), null)) {
            val body = look.copy(iconDependency = dependency).toJson()
            val (staged, refusal) = Backups.stage(backup984(body).inputStream())
            assertEquals("valid dependency must pass actual backup staging", null, refusal)
            checkNotNull(staged)
            assertArrayEquals(body.toString().toByteArray(), staged.sections[BackupSection.APPEARANCE])
            assertEquals(if (dependency == null) 1 else 2, staged.counts[BackupSection.APPEARANCE])
        }
        assertArrayEquals(original, saved.readBytes())
        assertEquals(look, Appearance.shown.value)
    }

    @Test fun backupAdmissionRetainsLegacyAndRefusesMalformedOrUnknownFields984() {
        val look = Look.EMPTY.copy(overrides = mapOf("metric.cornerDp" to "4"))
        val original = saved.readBytes()
        for (feature in listOf(1, 2)) {
            assertEquals(null, Backups.stage(backup984(look.toJson(), feature).inputStream()).second)
        }
        for (invalid in listOf(7, "../pack", JSONObject.NULL)) {
            val body = look.toJson().put("iconPack", invalid)
            assertEquals(BackupRefusal.Damaged, Backups.stage(backup984(body).inputStream()).second)
        }
        val unknown = look.toJson().put("unknown984", PACK)
        assertEquals(BackupRefusal.Damaged, Backups.stage(backup984(unknown).inputStream()).second)
        assertArrayEquals(original, saved.readBytes())
        assertEquals(Look.EMPTY, Appearance.shown.value)
    }

    @Test fun backupFeatureFloorAndCountsPreserveLegacySettingsAndExplicitIcons984() {
        val legacy = Look.EMPTY.copy(overrides = mapOf("metric.cornerDp" to "4"))
        assertEquals(1, Backups.minimumFeature984(legacy, false))
        assertEquals(2, Backups.minimumFeature984(legacy, true))
        assertEquals(1, Backups.appearanceCount984(legacy))
        for (dependency in listOf(IconDependency984(PACK), IconDependency984(null))) {
            val look = legacy.copy(iconDependency = dependency)
            assertEquals(3, Backups.minimumFeature984(look, false))
            assertEquals(3, Backups.minimumFeature984(look, true))
            assertEquals(2, Backups.appearanceCount984(look))
            assertEquals(BackupRefusal.Damaged, Backups.stage(backup984(look.toJson(), 2).inputStream()).second)
        }
        val future = legacy.toJson().put("iconPack", JSONObject())
        assertEquals(BackupRefusal.Newer,
            Backups.stage(backup984(future, Backups.FEATURE + 1).inputStream()).second)
    }

    @Test fun actualBackupWriterAndSelectedRestorePreserveIconOwnership985() = runBlocking {
        val wrapped = ownedContext984()
        Appearance.load(wrapped)
        val exception = ComponentName(PRIVATE_APP, "PrivateActivity")
        assertTrue(IconPacks.keepOwn(wrapped, exception, true))
        assertTrue(IconPacks.choose(wrapped, PACK))
        assertTrue(Appearance.set("metric.cornerDp", "4"))
        val exported = Appearance.shown.value
        val durable = saved.readBytes()
        val bytes = ByteArrayOutputStream()
        val counts = Backups.write(wrapped, bytes)
        assertEquals(2, counts[BackupSection.APPEARANCE])
        assertArrayEquals(durable, saved.readBytes())
        val (incoming, refusal) = Backups.stage(bytes.toByteArray().inputStream())
        assertEquals(null, refusal)
        checkNotNull(incoming)
        assertEquals(exported, Look.of(JSONObject(String(incoming.sections.getValue(BackupSection.APPEARANCE)))))
        assertTrue(IconPacks.choose(wrapped, null))
        assertTrue(Appearance.set("metric.cornerDp", "8"))
        val beforeRestore = Appearance.shown.value
        val unselected = File(root, "panels-choice").apply { writeText("RecentlyAdded") }
        val unselectedBytes = unselected.readBytes()
        assertEquals(listOf(SectionResult(BackupSection.APPEARANCE, 2, 0, 0)),
            Backups.restore(wrapped, incoming, setOf(BackupSection.APPEARANCE)))
        Appearance.load(wrapped)
        assertEquals(exported, Appearance.shown.value)
        assertEquals(PACK, IconPacks.chosen(wrapped))
        assertArrayEquals(unselectedBytes, unselected.readBytes())
        assertEquals(setOf(exception.flattenToString()), IconPacks.ownIcons(wrapped))
        val (recovery, recoveryRefusal) = Backups.recoveryFile(wrapped).inputStream().use { Backups.stage(it) }
        assertEquals(null, recoveryRefusal)
        checkNotNull(recovery)
        assertEquals(beforeRestore,
            Look.of(JSONObject(String(recovery.sections.getValue(BackupSection.APPEARANCE)))))
    }

    private fun backup984(body: JSONObject, feature: Int = Backups.FEATURE): ByteArray {
        val bytes = body.toString().toByteArray()
        val section = BackupSection.APPEARANCE
        val descriptor = JSONObject().put("file", section.file).put("sha256", Backups.sha256(bytes))
            .put("count", if (body.has("iconPack")) 2 else 1)
        val manifest = JSONObject().put("format", "goldenage-backup").put("schemaVersion", Backups.SCHEMA)
            .put("minimumFeatureVersion", feature).put("created", 984L).put("appVersion", "984")
            .put("sections", JSONObject().put(section.name, descriptor))
        return ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                val entries = listOf("manifest.json" to manifest.toString().toByteArray(), section.file to bytes)
                for ((name, value) in entries) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    private fun ready984(value: PackageRead): PackageRead.Ready {
        check(value is PackageRead.Ready)
        return value
    }

    private fun ownedContext984(): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = root
    }

    private companion object {
        const val PACK = "org.goldenage.icondependency984"
        const val OTHER_PACK = "org.goldenage.other984"
        const val PRIVATE_APP = "org.private.app984"
        const val RESOURCE_CANARY = "private-resource-content984"
    }
}
