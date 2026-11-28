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
import android.system.Os
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

/** Private ordinary remount and retired-callback boundaries; no system setting or external activity. */
@RunWith(AndroidJUnit4::class)
class PerAppIconIntent1001Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var wrapped: Context
    private val armed1001 = AtomicBoolean(false)
    private val lateAccess1001 = CountDownLatch(1)
    private val canary = byteArrayOf(10, 0, 1)
    private val first get() = ComponentName(context.packageName, "First1001")
    private val second get() = ComponentName(context.packageName, "Second1001")

    @Before fun own1001() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("look894-mode"))
        wait1001(context.getString(R.string.library))
        root = File(context.cacheDir, "icon-intent1001-" + UUID.randomUUID())
        check(root.mkdir())
        assertOwned1001()
        File(root, "canary").writeBytes(canary)
        wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                if (armed1001.get()) lateAccess1001.countDown()
                return root
            }
        }
        Appearance.load(wrapped)
        assertTrue(IconPacks.choose(wrapped, "org.goldenage.unavailable1001"))
    }

    @After fun retire1001() {
        armed1001.set(false)
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle()
        try {
            if (::root.isInitialized) {
                // Join the existing native choice lock before disposing this private owner.
                IconPacks.ownIcons(wrapped)
                assertOwned1001()
                assertArrayEquals(canary, File(root, "canary").readBytes())
                check(root.deleteRecursively())
            }
        } finally { Appearance.load(context) }
    }

    @Test fun failedChoiceRemainsVisibleAfterOrdinaryRemount1001() {
        val selected = mutableStateOf<ComponentName?>(first)
        mount1001(selected)
        val before = File(root, "appearance.json").readBytes()
        val blocker = refuse1001()
        fail1001()
        ui.runOnIdle { selected.value = null }
        ui.waitForIdle()
        assertTrue(ui.onAllNodesWithText(text1001(R.string.app_icon_not_saved)).fetchSemanticsNodes().isEmpty())
        ui.runOnIdle { selected.value = first }
        wait1001(text1001(R.string.app_icon_not_saved))
        ui.onNodeWithText(retry1001()).assertIsDisplayed()
        assertTrue(IconPacks.ownIcons(wrapped).isEmpty())
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
        unblock1001(blocker)
        ui.onNodeWithText(retry1001()).performClick()
        ui.waitUntil(READY_MS) { IconPacks.ownIcons(wrapped) == setOf(first.flattenToString()) }
        wait1001(text1001(R.string.app_icon_pack))
        assertTrue(ui.onAllNodesWithText(text1001(R.string.app_icon_not_saved)).fetchSemanticsNodes().isEmpty())
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    @Test fun retiredRetryCannotWriteAfterAnotherComponentIsShown1001() {
        val selected = mutableStateOf<ComponentName?>(first)
        mount1001(selected)
        val before = File(root, "appearance.json").readBytes()
        val blocker = refuse1001()
        fail1001()
        val retired1001 = checkNotNull(ui.onNodeWithText(retry1001()).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action)
        unblock1001(blocker)
        // Same call site, as a replacement dialog: do not add a fixture-only composition key.
        ui.runOnIdle { selected.value = second }
        wait1001(text1001(R.string.app_icon_own))
        assertTrue(ui.onAllNodesWithText(text1001(R.string.app_icon_not_saved)).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText(text1001(R.string.app_icon_own)).performClick()
        ui.waitUntil(READY_MS) { IconPacks.ownIcons(wrapped) == setOf(second.flattenToString()) }
        wait1001(text1001(R.string.app_icon_pack))
        armed1001.set(true)
        val retiredResult1001 = ui.runOnIdle { runCatching { retired1001() } }
        val refusal1001 = retiredResult1001.exceptionOrNull()
        if (refusal1001 != null) {
            assertTrue("Only the observed detached-node framework refusal is admitted",
                refusal1001 is IllegalStateException && refusal1001.message ==
                    "Cannot read CompositionLocal because the Modifier node is not currently attached.")
        }
        File(context.cacheDir, "per-app-icon1001-retired.json").writeText(JSONObject()
            .put("disposition", if (refusal1001 == null) "callback_returned" else "framework_detached_refusal")
            .put("app_callback_admission_proven", false).toString())
        ui.waitForIdle()
        val touched1001 = lateAccess1001.await(2, TimeUnit.SECONDS)
        armed1001.set(false)
        val after1001 = IconPacks.ownIcons(wrapped)
        assertEquals("Retired component cannot add an exception", setOf(second.flattenToString()), after1001)
        assertFalse("Retired retry cannot request storage", touched1001)
        assertArrayEquals(before, File(root, "appearance.json").readBytes())
    }

    private fun mount1001(selected: MutableState<ComponentName?>) {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalContext provides wrapped) {
                    Column { selected.value?.let { AppIconChoice(theme, it) } }
                }
            }
        }
        wait1001(text1001(R.string.app_icon_own))
    }

    private fun refuse1001(): File = File(root, "icon-pack-own").apply {
        check(mkdir())
        File(this, "canary1001").writeText("retained1001")
    }

    private fun unblock1001(blocker: File) {
        val marker = File(blocker, "canary1001")
        assertEquals("retained1001", marker.readText())
        check(marker.delete()); check(blocker.delete())
    }

    private fun fail1001() {
        ui.onNodeWithText(text1001(R.string.app_icon_own)).assertIsDisplayed().performClick()
        wait1001(text1001(R.string.app_icon_not_saved))
        ui.onNodeWithText(retry1001()).assertIsDisplayed()
    }

    private fun retry1001(): String = text1001(R.string.app_icon_retry, text1001(R.string.app_icon_own))

    private fun wait1001(label: String) {
        ui.waitUntil(READY_MS) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun assertOwned1001() {
        assertEquals(context.cacheDir.canonicalFile, root.canonicalFile.parentFile)
        assertEquals(Process.myUid(), Os.lstat(root.path).st_uid)
    }

    private fun text1001(id: Int, vararg values: Any): String = context.getString(id, *values)

    private companion object { const val READY_MS = 20_000L }
}
