/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import android.util.AtomicFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.shortcuts.GameShortcut
import com.goldenageretro.launcher.shortcuts.GameShortcuts
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-854 on Android's own AtomicFile and the shortcut file's JSON: a stored list that cannot be decoded is
 * unreadable, never empty, and an edit leaves its bytes exactly as they were. Works only in its own scratch folder;
 * the person's game-shortcuts.json is never opened.
 */
@RunWith(AndroidJUnit4::class)
class StoredListDeviceTest {
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
        "stored-list-${UUID.randomUUID()}").apply { mkdirs() }
    private val atomic = AtomicFile(File(folder, "game-shortcuts.json"))
    private val lock = Any()
    private val moonlight = GameShortcut("com.limelight", "halo", 0, "Halo")

    private fun list() = StoredListFile(lock, { BoundedRead.atomic(atomic, 64 * 1024) },
        { BoundedRead.replace(atomic, it) }, GameShortcuts::decode,
        { rows -> org.json.JSONArray().apply {
            rows.forEach { put(org.json.JSONObject().put("package", it.packageName).put("id", it.shortcutId)
                .put("user", it.userSerial).put("label", it.label)) }
        }.toString().toByteArray(Charsets.UTF_8) })

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun noFileIsMissingAndTheFirstKeepCreatesIt() {
        assertNull(BoundedRead.atomic(atomic, 1024))
        assertEquals(StoredList.Missing, list().read())
        assertEquals(ListEdit.SAVED, list().edit { it + moonlight })
        assertEquals(listOf(moonlight), list().read().rows)
    }

    @Test fun aShortcutRowMissingAFieldMakesTheFileUnreadableAndKeepLeavesItAsItWas() {
        val bytes = """[{"package":"com.limelight","id":"halo","user":0,"label":"Halo"},{"package":"app.gamenative"}]"""
            .toByteArray(Charsets.UTF_8)
        File(folder, "game-shortcuts.json").writeBytes(bytes)
        assertTrue(list().read() is StoredList.Unreadable)
        assertEquals(ListEdit.UNREADABLE, list().edit { it + moonlight.copy(shortcutId = "forza") })
        assertArrayEquals(bytes, File(folder, "game-shortcuts.json").readBytes())
    }

    @Test fun textThatIsNotJsonIsUnreadable() {
        val failure = runCatching { GameShortcuts.decode("not json".toByteArray()) }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun aFileOverItsBoundIsUnreadableNotTruncated() {
        File(folder, "game-shortcuts.json").writeBytes(ByteArray(64 * 1024 + 1) { ' '.code.toByte() })
        assertTrue(list().read() is StoredList.Unreadable)
    }
}
