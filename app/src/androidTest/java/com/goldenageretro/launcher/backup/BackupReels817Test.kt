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
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.CoverStyleEditor
import com.goldenageretro.persistence.CoverStyleOpen
import com.goldenageretro.persistence.CoverStyleStatus
import com.goldenageretro.persistence.ReelSystemsEditor
import com.goldenageretro.persistence.ReelSystemsOpen
import com.goldenageretro.persistence.ReelSystemsStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Small portable-field semantic cases, real backup owners and private stores; no ROM, UI, SQL or device settings. */
@RunWith(AndroidJUnit4::class)
class BackupReels817Test {
    private val real817 = InstrumentationRegistry.getInstrumentation().targetContext
    private val wire817 = "random.reelSystemsOff"

    @Before fun require817() {
        assertEquals("com.goldenageretro.launcher.proof", real817.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup817-mode"))
    }

    private class Files817(real817: Context) {
        val root817 = File(real817.filesDir, "backup-reels-proof817-" + UUID.randomUUID()).apply { check(mkdir()) }
        private val private817 = File(root817, "no_backup").apply { check(mkdir()) }
        @Volatile var refuse817 = false
        @Volatile var refused817 = false
        val context817 = object : ContextWrapper(real817) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root817
            override fun getNoBackupFilesDir(): File = private817
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") {
                    if (refuse817 && File(root817, "backup-before-restore.zip").isFile) {
                        refused817 = true
                        throw IOException("Owned817 path admission refused after recovery")
                    }
                    return File(root817, name)
                }
                val path817 = File(name).canonicalFile
                require(File(name).isAbsolute && path817.toPath().startsWith(root817.canonicalFile.toPath()))
                require(path817.name == "database.db")
                return path817
            }
        }
    }

    private suspend fun off817(context817: Context): Set<String> {
        val open817 = ReelSystemsEditor.open(context817)
        check(open817 is ReelSystemsOpen.Opened)
        try {
            assertEquals(ReelSystemsStatus.Kept, open817.editor.state.value.status)
            return open817.editor.state.value.durable
        } finally { open817.editor.close() }
    }

    private suspend fun set817(context817: Context, wanted817: Set<String>) {
        val open817 = ReelSystemsEditor.open(context817)
        check(open817 is ReelSystemsOpen.Opened)
        val editor817 = open817.editor
        try {
            val current817 = editor817.state.value.durable
            for (system817 in (current817 + wanted817).sorted()) {
                editor817.switch(system817, system817 !in wanted817)
                val result817 = withTimeout(10_000) { editor817.state.first { it.status != ReelSystemsStatus.Pending } }
                assertEquals(ReelSystemsStatus.Kept, result817.status)
            }
            assertEquals(wanted817, editor817.state.value.durable)
        } finally { editor817.close() }
    }

    private suspend fun written817(context817: Context): StagedBackup {
        val bytes817 = ByteArrayOutputStream().also { Backups.write(context817, it) }.toByteArray()
        val result817 = Backups.stage(bytes817.inputStream())
        assertNull(result817.second)
        return requireNotNull(result817.first)
    }

    private fun settings817(staged817: StagedBackup) =
        JSONObject(String(staged817.sections.getValue(BackupSection.SETTINGS), Charsets.UTF_8))

    private suspend fun style817(context817: Context, wanted817: CoverStyle? = null): CoverStyle {
        val open817 = CoverStyleEditor.open(context817)
        check(open817 is CoverStyleOpen.Opened)
        try {
            if (wanted817 != null) open817.editor.select(wanted817)
            val view817 = withTimeout(10_000) {
                open817.editor.state.first { it.status != CoverStyleStatus.Pending }
            }
            assertEquals(CoverStyleStatus.Kept, view817.status)
            return view817.durable
        } finally { open817.editor.close() }
    }

    private suspend fun feature817(context817: Context): Int {
        val bytes817 = ByteArrayOutputStream().also { Backups.write(context817, it) }.toByteArray()
        ZipInputStream(bytes817.inputStream()).use { zip817 ->
            while (true) {
                val entry817 = zip817.nextEntry ?: error("manifest absent")
                if (entry817.name == "manifest.json") {
                    return JSONObject(String(zip817.readBytes(), Charsets.UTF_8)).getInt("minimumFeatureVersion")
                }
            }
        }
    }

    private fun archive817(settings817: JSONObject, feature817: Int): ByteArray {
        val bytes817 = settings817.toString().toByteArray(Charsets.UTF_8)
        val digest817 = MessageDigest.getInstance("SHA-256").digest(bytes817).joinToString("") { "%02x".format(it) }
        val spec817 = JSONObject().put("file", "settings.json").put("sha256", digest817)
            .put("count", settings817.length())
        val manifest817 = JSONObject().put("format", "goldenage-backup").put("schemaVersion", 1)
            .put("minimumFeatureVersion", feature817).put("appVersion", "fixture817").put("created", 1L)
            .put("excluded", JSONArray(Backups.EXCLUDED)).put("pictures", JSONObject())
            .put("sections", JSONObject().put("SETTINGS", spec817))
        return ByteArrayOutputStream().also { out817 ->
            ZipOutputStream(out817).use { zip817 ->
                val entries817 = listOf("manifest.json" to manifest817.toString().toByteArray(),
                    "settings.json" to bytes817)
                for ((name817, data817) in entries817) {
                    zip817.putNextEntry(ZipEntry(name817)); zip817.write(data817); zip817.closeEntry()
                }
            }
        }.toByteArray()
    }

    @Test fun aExplicitSystemChoicesAreExportedAndRestored() = runBlocking {
        val fixture817 = Files817(real817); val context817 = fixture817.context817
        set817(context817, setOf("switch", "nes"))
        val incoming817 = written817(context817)
        assertEquals("portable durable preference is included", "nes,switch", settings817(incoming817).opt(wire817))
        set817(context817, setOf("wii"))
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)),
            Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)))
        assertEquals(setOf("nes", "switch"), off817(context817))
    }

    @Test fun bExplicitEmptyIsPresentAndClearsTheSelectedDestinationChoice() = runBlocking {
        val context817 = Files817(real817).context817
        set817(context817, setOf("nes")); set817(context817, emptySet())
        val incoming817 = written817(context817)
        assertTrue("explicit empty is not unset", settings817(incoming817).has(wire817))
        assertEquals("", settings817(incoming817).getString(wire817))
        set817(context817, setOf("wii"))
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)),
            Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)))
        assertEquals(emptySet<String>(), off817(context817))
    }

    @Test fun cLegacyArchiveAbsentFieldPreservesTheDestinationChoice() = runBlocking {
        val context817 = Files817(real817).context817
        val fresh817 = written817(context817)
        assertFalse("never chosen stays omitted", settings817(fresh817).has(wire817))
        val bytes817 = archive817(JSONObject().put("panels-choice", "ClockAndBattery"), 1)
        val (legacy817, refusal817) = Backups.stage(bytes817.inputStream())
        assertNull(refusal817); set817(context817, setOf("wii"))
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)),
            Backups.restore(context817, requireNotNull(legacy817), setOf(BackupSection.SETTINGS)))
        assertEquals(setOf("wii"), off817(context817))
    }

    @Test fun dUnselectedSettingsPreserveTheDestinationAndArchiveBytes() = runBlocking {
        val context817 = Files817(real817).context817
        set817(context817, setOf("nes"))
        val bytes817 = ByteArrayOutputStream().also { Backups.write(context817, it) }.toByteArray()
        val original817 = bytes817.copyOf(); val (incoming817, refusal817) = Backups.stage(bytes817.inputStream())
        assertNull(refusal817); set817(context817, setOf("wii"))
        assertEquals(listOf(SectionResult(BackupSection.FOLDERS, 0, 0, 0)),
            Backups.restore(context817, requireNotNull(incoming817), setOf(BackupSection.FOLDERS)))
        assertEquals(setOf("wii"), off817(context817)); assertArrayEquals(original817, bytes817)
    }

    @Test fun eMalformedOrCapabilityMismatchedSystemValuesAreRefused() {
        for (value817 in listOf("NES", "nes,nes", "switch,nes", "nes,not-a-system", "nes,")) {
            val bytes817 = archive817(JSONObject().put(wire817, value817), 2)
            assertEquals(value817, BackupRefusal.Damaged, Backups.stage(bytes817.inputStream()).second)
        }
        val wrongCapability817 = archive817(JSONObject().put(wire817, "nes"), 1)
        assertEquals(BackupRefusal.Damaged, Backups.stage(wrongCapability817.inputStream()).second)
    }

    @Test fun fRecoveryIncludesThePriorDurableSystemChoice() = runBlocking {
        val context817 = Files817(real817).context817
        set817(context817, setOf("nes")); val incoming817 = written817(context817)
        set817(context817, setOf("wii"))
        assertNotNull(Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)))
        val (recovery817, refusal817) = Backups.recoveryFile(context817).inputStream().use { Backups.stage(it) }
        assertNull(refusal817)
        assertEquals("wii", settings817(requireNotNull(recovery817)).opt(wire817))
        assertEquals(setOf("nes"), off817(context817))
    }

    @Test fun gAdmissionRefusalAfterRecoveryCannotClaimTheSettingWasRestored() = runBlocking {
        val fixture817 = Files817(real817); val context817 = fixture817.context817
        set817(context817, setOf("nes")); val incoming817 = written817(context817)
        set817(context817, setOf("wii")); assertFalse(Backups.recoveryFile(context817).exists())
        fixture817.refuse817 = true
        val result817 = try { Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)) }
            finally { fixture817.refuse817 = false }
        assertTrue("actual owned path admission must have refused", fixture817.refused817)
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 0, 0, 1)), result817)
        assertEquals(setOf("wii"), off817(context817))
    }

    @Test fun hLegacySuccessSurvivesPortableRefusalAndExplicitRetry() = runBlocking {
        val fixture817 = Files817(real817); val context817 = fixture817.context817
        set817(context817, setOf("wii"))
        val bytes817 = archive817(JSONObject().put("panels-choice", "ClockAndBattery").put(wire817, "nes"), 2)
        val incoming817 = requireNotNull(Backups.stage(bytes817.inputStream()).first)
        fixture817.refuse817 = true
        val result817 = try { Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)) }
            finally { fixture817.refuse817 = false }
        assertTrue(fixture817.refused817)
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 1)), result817)
        assertEquals("ClockAndBattery", File(context817.filesDir, "panels-choice").readText())
        assertEquals(setOf("wii"), off817(context817))
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 2, 0, 0)),
            Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)))
        assertEquals(setOf("nes"), off817(context817))
    }

    @Test fun iExportsRequireTheNewCapabilityOnlyForPresentPortableChoices() = runBlocking {
        val context817 = Files817(real817).context817
        assertEquals(1, feature817(context817))
        set817(context817, setOf("nes"))
        assertEquals(2, feature817(context817))
        set817(context817, emptySet())
        assertEquals("explicit empty still requires the new reader", 2, feature817(context817))
    }

    @Test fun jCoverStyleRoundTripRecoveryAndLegacyAbsencePreserveMeaning() = runBlocking {
        val context817 = Files817(real817).context817
        val styleWire817 = "appearance.coverStyle"
        assertFalse(settings817(written817(context817)).has(styleWire817))
        assertEquals(CoverStyle.Physical, style817(context817, CoverStyle.Physical))
        val incoming817 = written817(context817)
        assertEquals("physical", settings817(incoming817).getString(styleWire817))
        assertEquals(2, feature817(context817))
        assertEquals(CoverStyle.Box3d, style817(context817, CoverStyle.Box3d))
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)),
            Backups.restore(context817, incoming817, setOf(BackupSection.SETTINGS)))
        assertEquals(CoverStyle.Physical, style817(context817))
        val recovery817 = Backups.recoveryFile(context817).inputStream().use { Backups.stage(it) }
        assertNull(recovery817.second)
        assertEquals("box3d", settings817(requireNotNull(recovery817.first)).getString(styleWire817))
        val legacy817 = archive817(JSONObject().put("panels-choice", "ClockAndBattery"), 1)
        assertNotNull(Backups.restore(context817, requireNotNull(Backups.stage(legacy817.inputStream()).first),
            setOf(BackupSection.SETTINGS)))
        assertEquals(CoverStyle.Physical, style817(context817))
        assertEquals(CoverStyle.Flat, style817(context817, CoverStyle.Flat))
        val flat817 = written817(context817)
        assertEquals("flat", settings817(flat817).getString(styleWire817))
        assertEquals(CoverStyle.Box3d, style817(context817, CoverStyle.Box3d))
        assertNotNull(Backups.restore(context817, flat817, setOf(BackupSection.SETTINGS)))
        assertEquals(CoverStyle.Flat, style817(context817))
    }

    @Test fun kCoverStyleValidationAndFutureCapabilityRemainStrict() {
        val styleWire817 = "appearance.coverStyle"
        for (value817 in listOf("", "box3D", "Flat", "physical ", "box3d,flat")) {
            val bytes817 = archive817(JSONObject().put(styleWire817, value817), 2)
            assertEquals(value817, BackupRefusal.Damaged, Backups.stage(bytes817.inputStream()).second)
        }
        val inconsistent817 = archive817(JSONObject().put(styleWire817, "flat"), 1)
        assertEquals(BackupRefusal.Damaged, Backups.stage(inconsistent817.inputStream()).second)
        val future817 = archive817(JSONObject().put(styleWire817, "flat"), Backups.FEATURE + 1)
        assertEquals(BackupRefusal.Newer, Backups.stage(future817.inputStream()).second)
        val excessive817 = archive817(JSONObject().put(wire817, "n".repeat(16385)), 2)
        assertEquals(BackupRefusal.Damaged, Backups.stage(excessive817.inputStream()).second)
    }
}
