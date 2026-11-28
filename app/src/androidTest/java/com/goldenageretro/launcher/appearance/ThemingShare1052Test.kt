/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.backup.BackupSection
import com.goldenageretro.launcher.backup.Backups
import com.goldenageretro.launcher.backup.SectionResult
import com.goldenageretro.theme.ElementProperty
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeResolver
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1052 (INV-633), Doug Oct 28: "each persons custom theme can be backed up or exportable so it can be imported
 * into another GoldenAge Retro app and applied". A look with every element and word value leaves by whole-look export
 * and by Backup and comes back with every value. Proof package only; the proof app's own look is reset afterwards.
 */
@RunWith(AndroidJUnit4::class)
class ThemingShare1052Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File

    @Before fun proofOnly() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        root = File(context.cacheDir, "theming-share1052-" + UUID.randomUUID()).apply { check(mkdir()) }
        Appearance.load(context)
    }

    @After fun backToEmpty() {
        if (context.packageName == "com.goldenageretro.launcher.proof") {
            Appearance.resetAll()
            Appearance.load(context)
        }
        root.deleteRecursively()
    }

    /** Forced red: an export that leaves out element or word values reads back without them. */
    @Test fun aWholeLookExportBringsBackEveryElementAndWordValue() {
        val look = Look(fullTheme1052(), emptyMap())
        val provider = PublicationFixture894(context, root, 1)
        assertTrue(LookPackages.export(provider.context, "Theming 1052", "", "", look))
        val read = LookPackages.read(context, Uri.fromFile(provider.output))
        assertTrue("$read", read is PackageRead.Ready)
        read as PackageRead.Ready
        assertTrue("nothing refused: ${read.refused}", read.refused.isEmpty())
        assertEquals(look.overrides, read.look.overrides)
    }

    /** Forced red: a backup that leaves out element or word values restores without them. */
    @Test fun aBackupRestoresEveryElementAndWordValue() = runBlocking {
        val look = Look(fullTheme1052(), emptyMap())
        assertTrue(Appearance.commit(look))
        val bytes = ByteArrayOutputStream().also { Backups.write(context, it) }.toByteArray()
        val (staged, refusal) = Backups.stage(bytes.inputStream())
        assertNull(refusal)
        assertTrue(Appearance.resetAll())
        assertEquals(Look.EMPTY, Appearance.shown.value)
        val result = Backups.restore(context, staged!!, setOf(BackupSection.APPEARANCE))
        assertEquals(listOf(SectionResult(BackupSection.APPEARANCE, look.overrides.size, 0, 0)), result)
        Appearance.load(context)
        assertEquals(look.overrides, Appearance.shown.value.overrides)
    }
}

/** Every element, Match all and word value set to one the theme accepts, so nothing can be refused on the way back. */
internal fun fullTheme1052(): Map<String, String> = ThemeResolver.elementKeys().associateWith { key ->
    val parts = key.split('.')
    if (parts[0] == "label") return@associateWith "Word"
    val property = ElementProperty.entries.first { it.key == parts.last() }
    val element = ThemeElement.entries.firstOrNull { it.key == parts[1] }
    when {
        property in setOf(ElementProperty.FILL, ElementProperty.CONTENT, ElementProperty.BORDER) -> "#203040"
        element != null -> element.range(property)!!.start.toString()
        else -> ThemeElement.entries.mapNotNull { it.range(property)?.start }.max().toString()
    }
}.also { values -> check(ThemeResolver.bundled().resolve(values).rejectedKeys.isEmpty()) }
