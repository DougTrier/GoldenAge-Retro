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
import android.os.SystemClock
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Two operator invocations with distinct real PIDs; recovered records never confer write authority. */
@RunWith(AndroidJUnit4::class)
class IconOwnProcess1001Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var root: File
    private lateinit var wrapped: Context
    private lateinit var token: String
    private lateinit var case: String
    private var retire = false
    private val canary = byteArrayOf(10, 0, 0, 1)
    private val component get() = ComponentName(context.packageName, "Recovered1001")
    private val other get() = ComponentName(context.packageName, "Unrelated1001")
    private val journal get() = IconIntentFiles1001(root, component.flattenToString())

    @Before fun processOwner1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        val arguments = InstrumentationRegistry.getArguments()
        assertEquals("operator", arguments.getString("look894-mode"))
        token = checkNotNull(arguments.getString("icon1001-token"))
        assertEquals(UUID.fromString(token).toString(), token)
        case = checkNotNull(arguments.getString("icon1001-case"))
        assertTrue(case == "confirm" || case == "discard")
        root = File(context.cacheDir, "icon-process1001-$token")
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
    }

    @After fun processCleanup1001() {
        if (::root.isInitialized && Files.exists(root.toPath(), NOFOLLOW_LINKS)) {
            drain1001()
            assertOwner1001()
            assertArrayEquals(canary, File(root, "canary").readBytes())
            if (retire) check(root.deleteRecursively())
        }
    }

    @Test fun prepareFailedRequestForSeparateProcess1001() {
        check(root.mkdir())
        assertOwner1001()
        File(root, "canary").writeBytes(canary)
        assertTrue(IconPacks.keepOwn(wrapped, other, true))
        val saved = File(root, "icon-pack-own").readBytes()
        val holder = load1001()
        assertEquals(false, holder.state.value.saved)
        val blocker = File(root, "icon-pack-own.new").apply { check(mkdir()) }
        val marker = File(blocker, "canary1001").apply { writeBytes(canary) }
        main1001 { assertTrue(holder.choose1001(wrapped, IconOwnLease1001(), holder.state.value.id)) }
        wait1001 { !holder.state.value.pending }
        val failed = holder.state.value
        assertTrue(failed.failed && failed.hasIntent && failed.desired && failed.retained)
        assertFalse(failed.recovered)
        assertArrayEquals(saved, File(root, "icon-pack-own").readBytes())
        assertArrayEquals(canary, marker.readBytes())
        assertEquals(true, journal.read()?.own)
        check(marker.delete()); check(blocker.delete())
        File(root, "saved-before").writeBytes(saved)
        File(root, "draft-before").writeBytes(File(root, journal.name).readBytes())
        File(root, "prepared.json").writeText(JSONObject().put("token", token).put("case", case)
            .put("pid", Process.myPid()).put("uid", Process.myUid()).toString())
    }

    @Test fun newProcessInspectsThenExplicitlyConfirms1001() {
        assertEquals("confirm", case)
        val holder = recovered1001()
        main1001 { assertTrue(holder.choose1001(wrapped, IconOwnLease1001(), holder.state.value.id)) }
        wait1001 { !holder.state.value.pending }
        drain1001()
        assertEquals(setOf(other.flattenToString(), component.flattenToString()), IconPacks.ownIcons(wrapped))
        assertEquals(true, holder.state.value.saved)
        assertFalse(holder.state.value.failed || holder.state.value.hasIntent)
        assertNull(journal.read())
        receipt1001()
        retire = true
    }

    @Test fun newProcessDiscardsOnlyUnfinishedRequest1001() {
        assertEquals("discard", case)
        val holder = recovered1001()
        main1001 { assertTrue(holder.discard1001(wrapped, IconOwnLease1001(), holder.state.value.id)) }
        wait1001 { !holder.state.value.pending }
        drain1001()
        assertArrayEquals(File(root, "saved-before").readBytes(), File(root, "icon-pack-own").readBytes())
        assertEquals(setOf(other.flattenToString()), IconPacks.ownIcons(wrapped))
        assertEquals(false, holder.state.value.saved)
        assertFalse(holder.state.value.failed || holder.state.value.hasIntent)
        assertNull(journal.read())
        receipt1001()
        retire = true
    }

    private fun recovered1001(): IconOwnHolder1001 {
        assertOwner1001()
        val prepared = JSONObject(File(root, "prepared.json").readText())
        assertEquals(token, prepared.getString("token"))
        assertEquals(case, prepared.getString("case"))
        assertEquals(Process.myUid(), prepared.getInt("uid"))
        assertNotEquals("Must be an actual new process", prepared.getInt("pid"), Process.myPid())
        val holder = load1001()
        drain1001()
        val view = holder.state.value
        assertTrue(view.recovered && view.hasIntent && view.desired && view.failed)
        assertFalse(view.pending || view.unreadable)
        assertEquals(false, view.saved)
        assertArrayEquals(File(root, "saved-before").readBytes(), File(root, "icon-pack-own").readBytes())
        assertArrayEquals(File(root, "draft-before").readBytes(), File(root, journal.name).readBytes())
        assertEquals(setOf(other.flattenToString()), IconPacks.ownIcons(wrapped))
        return holder
    }

    private fun load1001(): IconOwnHolder1001 {
        val holder = IconOwnHolders1001.holder1001(wrapped, component)
        main1001 { holder.load1001(wrapped) }
        wait1001 { holder.state.value.loaded }
        return holder
    }

    private fun drain1001() {
        val drained = AtomicBoolean()
        wait1001 { main1001 { IconOwnWork1001.admit1001 { drained.set(true) } } }
        wait1001 { drained.get() }
    }

    private fun receipt1001() {
        val prepared = JSONObject(File(root, "prepared.json").readText())
        File(context.cacheDir, "icon-process1001-$token-result.json").writeText(
            prepared.put("recovered_pid", Process.myPid()).put("no_replay", true)
                .put("explicit_action", case).put("journal_retired", true).toString())
    }

    private fun <T> main1001(block: () -> T): T {
        val value = AtomicReference<T>()
        instrumentation.runOnMainSync { value.set(block()) }
        return value.get()
    }

    private fun wait1001(ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            SystemClock.sleep(20)
        }
        assertTrue("Bounded process operation did not settle", ready())
    }

    private fun assertOwner1001() {
        assertTrue(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }
}
