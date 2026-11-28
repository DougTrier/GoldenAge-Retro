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
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.system.Os
import android.view.WindowManager
import android.view.inspector.WindowInspector
import java.nio.file.Files
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual test-APK pack resources/public choice owners and one real chooser component; no other-app launch. */
@RunWith(AndroidJUnit4::class)
class IconPack824Test {
    @get:Rule val ui824 = createAndroidComposeRule<MainActivity>()
    private val instrumentation824 = InstrumentationRegistry.getInstrumentation()
    private val real824 get() = instrumentation824.targetContext
    private val pack824 get() = instrumentation824.context.packageName
    private val main824 get() = ComponentName(real824.packageName, MainActivity::class.java.name)
    private lateinit var files824: IconFiles824

    private class IconFiles824(real824: Context) {
        val root824 = File(real824.cacheDir, "icon824-" + UUID.randomUUID()).apply { check(mkdir()) }
        val context824 = object : ContextWrapper(real824) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root824
        }
    }

    @Before fun own824() {
        assertEquals("com.goldenageretro.launcher.proof", real824.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("icon824-mode"))
        assertEquals(real824.packageName + ".test", pack824)
        val tab824 = hasText(real824.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui824.waitUntil(20000) { ui824.onAllNodes(tab824).fetchSemanticsNodes().isNotEmpty() }
        files824 = IconFiles824(real824)
        assertNull(IconPacks.chosen(files824.context824))
        assertTrue(IconPacks.ownIcons(files824.context824).isEmpty())
    }

    @After fun release824() {
        if (::files824.isInitialized) {
            ui824.activityRule.scenario.onActivity { it.setContent {} }; ui824.waitForIdle()
            check(files824.root824.canonicalFile.parentFile == real824.cacheDir.canonicalFile)
            check(files824.root824.name.startsWith("icon824-")); check(files824.root824.deleteRecursively())
        }
    }

    private fun pixel824(): Int {
        val drawable824 = checkNotNull(IconPacks.icon(files824.context824, main824, 160))
        val bitmap824 = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        return try {
            drawable824.setBounds(0, 0, 4, 4); drawable824.draw(Canvas(bitmap824)); bitmap824.getPixel(2, 2)
        } finally { bitmap824.recycle() }
    }

    @Test fun aInstalledFiveActionPackDeduplicatesAndLoadsNativeDecoration() {
        val actions824 = listOf("org.adw.launcher.THEMES", "com.gau.go.launcherex.theme", "com.novalauncher.THEME",
            "com.teslacoilsw.launcher.THEME", "com.anddoes.launcher.THEME")
        assertEquals(actions824, IconPacks.ACTIONS)
        for (action824 in actions824) {
            val hits824 = real824.packageManager.queryIntentActivities(Intent(action824), 0)
                .filter { it.activityInfo.packageName == pack824 }
            assertEquals(1, hits824.size)
            assertEquals("android.app.Activity", hits824.single().activityInfo.name)
        }
        val list824 = IconPacks.installed(files824.context824).filter { it.packageName == pack824 }
        assertEquals(1, list824.size); assertEquals("Owned icon pack824", list824.single().label)
        val identity824 = real824.packageManager.getActivityInfo(main824, 0)
        assertTrue(IconPacks.choose(files824.context824, pack824)); assertEquals(Color.RED, pixel824())
        val after824 = real824.packageManager.getActivityInfo(main824, 0)
        assertEquals(identity824.packageName, after824.packageName); assertEquals(identity824.name, after824.name)
        assertEquals(identity824.applicationInfo.uid, after824.applicationInfo.uid)
    }

    @Test fun bCompiledMapAndOwnExceptionsRemainIndependentOfGlobalChoice() {
        val other824 = ComponentName("games.unmapped824", "games.unmapped824.Main")
        assertTrue(IconPacks.choose(files824.context824, pack824)); assertEquals(Color.RED, pixel824())
        assertNull(IconPacks.icon(files824.context824, other824, 160))
        assertTrue(IconPacks.keepOwn(files824.context824, main824, true))
        assertTrue(IconPacks.keepOwn(files824.context824, other824, true))
        val own824 = File(files824.root824, "icon-pack-own").readBytes()
        assertNull(IconPacks.icon(files824.context824, main824, 160))
        assertTrue(IconPacks.choose(files824.context824, null)); assertNull(IconPacks.chosen(files824.context824))
        assertTrue(own824.contentEquals(File(files824.root824, "icon-pack-own").readBytes()))
        assertTrue(IconPacks.choose(files824.context824, pack824))
        assertNull(IconPacks.icon(files824.context824, main824, 160))
        assertTrue(IconPacks.keepOwn(files824.context824, main824, false)); assertEquals(Color.RED, pixel824())
        assertEquals(setOf(other824.flattenToString()), IconPacks.ownIcons(files824.context824))
    }

    @Test fun cNativeAssetMapPathUsesActualAssetsAndStrictComponentSubset() {
        val resources824 = real824.packageManager.getResourcesForApplication(pack824)
        val reader824 = IconPacks::class.java.getDeclaredMethod("readMap", String::class.java, Resources::class.java)
        reader824.isAccessible = true
        val observed824 = reader824.invoke(IconPacks, "games.asset824.only", resources824)
        assertEquals(mapOf(main824.flattenToString() to "icon824_blue",
            "games.asset824/games.asset824.Relative" to "icon824_red"), observed824)
        assertTrue(IconPacks.choose(files824.context824, pack824)); assertEquals(Color.RED, pixel824())
    }

    @Test fun dTwoAcknowledgedOwnIconEditsNeverLoseAnotherApp() {
        val first824 = ComponentName("games.first824", "games.first824.Main")
        val second824 = ComponentName("games.second824", "games.second824.Main")
        val firstReady824 = CountDownLatch(1); val secondReady824 = CountDownLatch(1)
        val firstRelease824 = CountDownLatch(1); val secondRelease824 = CountDownLatch(1)
        val calls824 = ThreadLocal.withInitial { 0 }
        val context824 = object : ContextWrapper(files824.context824) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File {
                val name824 = Thread.currentThread().name
                if (name824 == "icon824-workerA" || name824 == "icon824-workerB") {
                    val count824 = checkNotNull(calls824.get()) + 1; calls824.set(count824)
                    if (count824 == 2) {
                        val firstWorker824 = name824 == "icon824-workerA"
                        (if (firstWorker824) firstReady824 else secondReady824).countDown()
                        check((if (firstWorker824) firstRelease824 else secondRelease824).await(5, TimeUnit.SECONDS))
                    }
                }
                return files824.root824
            }
        }
        val a824 = FutureTask { IconPacks.keepOwn(context824, first824, true) }
        val b824 = FutureTask { IconPacks.keepOwn(context824, second824, true) }
        val threadA824 = Thread(a824, "icon824-workerA"); val threadB824 = Thread(b824, "icon824-workerB")
        try {
            threadA824.start(); assertTrue(firstReady824.await(5, TimeUnit.SECONDS)); threadB824.start()
            val deadline824 = android.os.SystemClock.uptimeMillis() + 5000
            while (secondReady824.count != 0L && threadB824.state != Thread.State.BLOCKED &&
                android.os.SystemClock.uptimeMillis() < deadline824) Thread.sleep(10)
            assertTrue(secondReady824.count == 0L || threadB824.state == Thread.State.BLOCKED)
            firstRelease824.countDown(); assertTrue(a824.get(5, TimeUnit.SECONDS))
            secondRelease824.countDown(); assertTrue(b824.get(5, TimeUnit.SECONDS))
            assertEquals(setOf(first824.flattenToString(), second824.flattenToString()),
                IconPacks.ownIcons(files824.context824))
        } finally {
            firstRelease824.countDown(); secondRelease824.countDown()
            threadA824.join(5000); threadB824.join(5000)
            assertFalse(threadA824.isAlive); assertFalse(threadB824.isAlive)
        }
    }

    @Test fun ePackDirectoryCannotBeAcknowledgedAsSaved() {
        val blocker824 = File(files824.root824, "icon-pack").apply { check(mkdir()) }
        val canary824 = File(blocker824, "keep824").apply { writeText("retained824") }
        assertFalse(IconPacks.choose(files824.context824, pack824))
        assertEquals("retained824", canary824.readText()); assertTrue(blocker824.isDirectory)
    }

    @Test fun fOwnExceptionDirectoryCannotBeAcknowledgedAsSaved() {
        val blocker824 = File(files824.root824, "icon-pack-own").apply { check(mkdir()) }
        val canary824 = File(blocker824, "keep824").apply { writeText("retained824") }
        assertFalse(IconPacks.keepOwn(files824.context824, main824, true))
        assertEquals("retained824", canary824.readText()); assertTrue(blocker824.isDirectory)
    }

    @Test fun gActualChooserNamesMissingPackAndCommitsAvailablePackOrNone() {
        val absent824 = "games.absent824.pack"
        assertTrue(IconPacks.choose(files824.context824, absent824))
        assertTrue(IconPacks.chosenMissing(files824.context824))
        assertNull(IconPacks.icon(files824.context824, main824, 160))
        val theme824 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui824.activityRule.scenario.onActivity { activity824 ->
            activity824.setContent {
                CompositionLocalProvider(LocalContext provides files824.context824,
                    LocalActivityResultRegistryOwner provides activity824) { AppearancePage(theme824) }
            }
        }
        iconSection824()
        val caption824 = real824.getString(R.string.look_icon_pack_missing, absent824)
        ui824.waitUntil(15000) { ui824.onAllNodes(hasText(caption824)).fetchSemanticsNodes().isNotEmpty() }
        ui824.onNodeWithText(caption824).performScrollTo()
        packMenu824(absent824, packLabel824())
        ui824.waitUntil(10000) { IconPacks.chosen(files824.context824) == pack824 }
        assertFalse(IconPacks.chosenMissing(files824.context824)); assertEquals(Color.RED, pixel824())
        ui824.onNodeWithText(real824.getString(R.string.look_icon_pack_none)).performScrollTo().performClick()
        ui824.waitUntil(10000) { IconPacks.chosen(files824.context824) == null }
        assertFalse(IconPacks.chosenMissing(files824.context824))
    }
    @Test fun hActualChooserReportsRefusedWriteWithoutRemovingDirectoryCanary() {
        val blocker824 = File(files824.root824, "icon-pack").apply { check(mkdir()) }
        val canary824 = File(blocker824, "keep824").apply { writeText("retained824") }
        val theme824 = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui824.activityRule.scenario.onActivity { activity824 ->
            activity824.setContent {
                CompositionLocalProvider(LocalContext provides files824.context824,
                    LocalActivityResultRegistryOwner provides activity824) { AppearancePage(theme824) }
            }
        }
        iconSection824()
        packMenu824(real824.getString(R.string.look_icon_pack_none), packLabel824())
        val failure824 = real824.getString(R.string.look_not_saved)
        ui824.waitUntil(10000) { ui824.onAllNodes(hasText(failure824)).fetchSemanticsNodes().isNotEmpty() }
        ui824.onNodeWithText(failure824).performScrollTo()
        assertEquals("retained824", canary824.readText()); assertTrue(blocker824.isDirectory)
        assertTrue(canary824.delete()); assertTrue(blocker824.delete())
        packMenu824(real824.getString(R.string.look_icon_pack_none), packLabel824())
        ui824.waitUntil(10000) { IconPacks.chosen(files824.context824) == pack824 }
        ui824.waitUntil(10000) { ui824.onAllNodes(hasText(failure824)).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun iInvalidAuthorityAndUnreadableOwnDataRefuseWithoutChangingCanary() {
        val canary824 = File(files824.root824, "retained824.bin").apply { writeBytes(byteArrayOf(17, 24, 31)) }
        val original824 = canary824.readBytes()
        for (suffix824 in listOf("", ".new", ".bak")) {
            val link824 = File(files824.root824, "icon-pack" + suffix824)
            Os.symlink(canary824.absolutePath, link824.absolutePath)
            try {
                assertFalse(IconPacks.choose(files824.context824, pack824))
                assertTrue(original824.contentEquals(canary824.readBytes()))
                assertTrue(Files.isSymbolicLink(link824.toPath()))
            } finally { if (Files.isSymbolicLink(link824.toPath())) Files.delete(link824.toPath()) }
        }
        val raw824 = byteArrayOf(0xC3.toByte(), 0x28)
        val own824 = File(files824.root824, "icon-pack-own").apply { writeBytes(raw824) }
        assertFalse(IconPacks.keepOwn(files824.context824, main824, true))
        assertTrue(raw824.contentEquals(own824.readBytes()))
        assertTrue(IconPacks.choose(files824.context824, pack824))
        assertNull(IconPacks.icon(files824.context824, main824, 160))
        assertTrue(raw824.contentEquals(own824.readBytes()))
        assertTrue(original824.contentEquals(canary824.readBytes()))
    }

    /**
     * The Icons section, where the packs and their notes are shown: Theming opens on Elements since baseline 1052,
     * which came after these chooser cases were written (Claude, round 20 test review). Navigation only; nothing is
     * asserted here.
     */
    private fun iconSection824() =
        menu824(real824.getString(R.string.theming1052_elements), real824.getString(R.string.look_icon_packs))

    private fun packLabel824(): String {
        val name = "Owned icon pack824"
        val matches = IconPacks.installed(files824.context824).count { it.label.equals(name, ignoreCase = true) }
        return if (matches == 1) name else real824.getString(R.string.look_icon_pack_identity, name, pack824)
    }

    /** The packs are offered in a dropdown named by the current choice (LookDropdown872); [pack] is picked from it. */
    private fun packMenu824(current: String, pack: String) = menu824(current, pack)

    private fun menu824(current: String, next: String) {
        val button = real824.getString(R.string.look872_dropdown, current)
        ui824.waitUntil(15000) { ui824.onAllNodes(hasText(button)).fetchSemanticsNodes().isNotEmpty() }
        // The section selector sits in the header, which does not scroll; a pack dropdown sits in the page, which does.
        runCatching { ui824.onNodeWithText(button).performScrollTo() }
        ui824.onNodeWithText(button).performClick()
        ui824.waitUntil(15000) { ui824.runOnIdle {
            WindowInspector.getGlobalWindowViews().any { view ->
                val params = view.layoutParams
                params is WindowManager.LayoutParams && params.type == WindowManager.LayoutParams.TYPE_APPLICATION &&
                    view.hasWindowFocus()
            }
        } }
        ui824.waitUntil(15000) { ui824.onAllNodes(hasText(next)).fetchSemanticsNodes().isNotEmpty() }
        // A choice in the open popup, brought into view where the popup scrolls.
        runCatching { ui824.onNodeWithText(next).performScrollTo() }
        ui824.onNodeWithText(next).performClick()
        ui824.waitForIdle()
    }
}
