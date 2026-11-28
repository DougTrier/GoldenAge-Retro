/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.backup

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.LibraryPanel
import com.goldenageretro.launcher.PanelChoice
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.LookCredits897
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Positive durable A versus different unaccepted B; private proof state only, no library/scale scan. */
@RunWith(AndroidJUnit4::class)
class BackupAppearance744Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val appearance744File get() = File(context.filesDir, "appearance.json")
    private val durable744Look = Look(mapOf("color.accent" to "#FFCC00"), emptyMap(),
        LookCredits897("Synthetic artist897", "Synthetic source attribution897"))
    private val trial744Look = Look(mapOf("color.accent" to "#00FFCC"), emptyMap())

    @Before fun require744ProofAndSeedDurableAppearance() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backup744-mode"))
        Appearance.load(context)
        assertTrue(Appearance.commit(durable744Look))
    }

    @After fun finish744TrialOnOwnedState() {
        if (context.packageName == "com.goldenageretro.launcher.proof") {
            Appearance.cancelTrial()
            Appearance.load(context)
        }
    }

    @Test fun exportDuringPreviewContainsDurableLookAndDoesNotAcceptOrCancelTrial() = runBlocking {
        val before = appearance744File.readBytes()
        Appearance.startTrial("744 unaccepted", trial744Look)
        val staged = writeAndStage744()
        assertEquals("export must contain the committed look, never the visible trial", durable744Look, look744(staged))
        assertEquals(trial744Look, Appearance.shown.value)
        assertNotNull(Appearance.trying.value)
        assertArrayEquals(before, appearance744File.readBytes())
        Appearance.cancelTrial()
        assertEquals(durable744Look, Appearance.shown.value)
    }

    @Test fun preRestoreRecoveryDuringPreviewContainsThePriorDurableLook() = runBlocking {
        val panels = PanelChoice(context)
        assertTrue(panels.save(setOf(LibraryPanel.ClockAndBattery)))
        val incoming = writeAndStage744()
        assertTrue(panels.save(setOf(LibraryPanel.RecentlyAdded)))
        val before = appearance744File.readBytes()
        Appearance.startTrial("744 recovery trial", trial744Look)
        val results = Backups.restore(context, incoming, setOf(BackupSection.SETTINGS))
        assertNotNull(results)
        assertEquals(listOf(SectionResult(BackupSection.SETTINGS, 1, 0, 0)), results)
        val (recovered, refusal) = Backups.recoveryFile(context).inputStream().use { Backups.stage(it) }
        assertNull(refusal)
        assertEquals("recovery must preserve the prior committed look, never the preview", durable744Look, look744(recovered!!))
        assertEquals("RecentlyAdded", JSONObject(String(recovered.sections.getValue(BackupSection.SETTINGS))).getString("panels-choice"))
        assertEquals(setOf(LibraryPanel.ClockAndBattery), panels.read())
        assertArrayEquals(before, appearance744File.readBytes())
        assertEquals(trial744Look, Appearance.shown.value)
        assertNotNull(Appearance.trying.value)
    }

    @Test fun anAcceptedTrialBecomesTheNewDurableBackupValue() = runBlocking {
        Appearance.startTrial("744 accepted", trial744Look)
        assertTrue(Appearance.keepTrial())
        assertNull(Appearance.trying.value)
        Appearance.load(context)
        assertEquals(trial744Look, Appearance.shown.value)
        assertEquals(trial744Look, look744(writeAndStage744()))
    }

    @Test fun malformedOrNewerDurableAppearanceRefusesExportAndRecoveryBeforeSettingsChange() = runBlocking {
        val panels = PanelChoice(context)
        assertTrue(panels.save(setOf(LibraryPanel.ClockAndBattery)))
        val incomingBytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        val (incoming, refusal) = Backups.stage(incomingBytes.inputStream())
        assertNull(refusal)
        val original = appearance744File.readBytes()
        try {
            val wrongOverrides = JSONObject(String(original)).also {
                it.getJSONObject("look").put("overrides", 42)
            }
            val wrongBackdrop = JSONObject(String(original)).also {
                it.getJSONObject("look").getJSONObject("backdrops").put("MAIN", 42)
            }
            val futureScope = JSONObject(String(original)).also {
                it.getJSONObject("look").getJSONObject("backdrops").put("FUTURE", "unrecognized")
            }
            val wrongSource = JSONObject(String(original)).also {
                it.getJSONObject("look").put("sourceCredits", 42)
            }
            val wrongCredits = JSONObject(String(original)).also {
                it.getJSONObject("look").getJSONObject("sourceCredits").put("credits", JSONObject.NULL)
            }
            val oversizedCredits = JSONObject(String(original)).also {
                it.getJSONObject("look").getJSONObject("sourceCredits").put("credits", "C".repeat(2001))
            }
            for (bad in listOf("{", JSONObject(String(original)).put("schema", 2).toString(),
                wrongOverrides.toString(), wrongBackdrop.toString(), futureScope.toString(),
                wrongSource.toString(), wrongCredits.toString(), oversizedCredits.toString())) {
                appearance744File.writeText(bad)
                val corrupt = appearance744File.readBytes()
                assertTrue(panels.save(setOf(LibraryPanel.RecentlyAdded)))
                Backups.recoveryFile(context).writeBytes(incomingBytes)
                val out = ByteArrayOutputStream()
                var refused = false
                try { Backups.write(context, out) } catch (_: IOException) { refused = true }
                assertTrue("existing unreadable/newer appearance must stop export, never become a default", refused)
                assertEquals(0, out.size())
                assertNull("a failed recovery stops all selected writes", Backups.restore(context, incoming!!, setOf(BackupSection.SETTINGS)))
                assertEquals(setOf(LibraryPanel.RecentlyAdded), panels.read())
                assertArrayEquals(incomingBytes, Backups.recoveryFile(context).readBytes())
                assertArrayEquals(corrupt, appearance744File.readBytes())
            }
        } finally {
            appearance744File.writeBytes(original)
            Appearance.load(context)
        }
    }

    @Test fun genuinelyAbsentAppearanceIsDefaultWithoutAcceptingAnActivePreview() = runBlocking {
        assertTrue(appearance744File.delete())
        Appearance.load(context)
        Appearance.startTrial("744 no stored look", trial744Look)
        assertEquals(Look.EMPTY, look744(writeAndStage744()))
        assertEquals(trial744Look, Appearance.shown.value)
        assertNotNull(Appearance.trying.value)
        assertTrue("export cannot create a durable appearance", !appearance744File.exists())
    }

    @Test fun aStoredLookIsBackedUpEvenWhenTheRenderingProjectionIsDefault() = runBlocking {
        val before = appearance744File.readBytes()
        // Existing per-file test boundary models an unloaded/default rendering projection without changing stored state.
        val unused = File(context.cacheDir, "backup744-unloaded-look.json")
        assertTrue(!unused.exists())
        Appearance.load(unused)
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertEquals(durable744Look, look744(writeAndStage744()))
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertArrayEquals(before, appearance744File.readBytes())
    }

    @Test fun currentAttributionSurvivesActualBackupRestoreAndLocalNamedUndo() = runBlocking {
        assertTrue(Appearance.name("Attributed897"))
        val incoming = writeAndStage744()
        assertEquals(durable744Look, look744(incoming))
        assertTrue(Appearance.set("metric.cornerDp", "12"))
        Appearance.load(context)
        assertEquals(durable744Look.sourceCredits, Appearance.shown.value.sourceCredits)
        assertTrue(Appearance.use(Appearance.names().single { it.name == "Attributed897" }))
        Appearance.load(context)
        assertEquals(durable744Look, Appearance.shown.value)
        assertTrue(Appearance.resetAll())
        assertEquals(Look.EMPTY, Appearance.shown.value)
        assertTrue(Appearance.undo())
        assertEquals(durable744Look, Appearance.shown.value)
        assertTrue(Appearance.resetAll())
        val result = Backups.restore(context, incoming, setOf(BackupSection.APPEARANCE))
        assertEquals(listOf(SectionResult(BackupSection.APPEARANCE, 1, 0, 0)), result)
        Appearance.load(context)
        assertEquals(durable744Look, Appearance.shown.value)
        assertEquals(durable744Look, look744(writeAndStage744()))
    }

    private suspend fun writeAndStage744(): StagedBackup {
        val bytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        val (staged, refusal) = Backups.stage(bytes.inputStream())
        assertNull(refusal)
        assertNotNull(staged)
        return staged!!
    }

    private fun look744(staged: StagedBackup): Look =
        Look.of(JSONObject(String(staged.sections.getValue(BackupSection.APPEARANCE), Charsets.UTF_8)))
}
