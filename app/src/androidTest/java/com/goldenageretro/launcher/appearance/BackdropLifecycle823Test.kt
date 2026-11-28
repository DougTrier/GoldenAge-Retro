/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.appearance

import android.graphics.drawable.AnimatedImageDrawable
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.Copy
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real rendered owner/native drawable lifetime; desktop operator restores one explicit Android motion setting. */
@RunWith(AndroidJUnit4::class)
class BackdropLifecycle823Test {
    @get:Rule val ui823 = createAndroidComposeRule<MainActivity>()
    private val instrumentation823 = InstrumentationRegistry.getInstrumentation()
    private val app823 get() = instrumentation823.targetContext
    private val theme823 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val visible823 = mutableStateOf(true)
    private lateinit var root823: File
    private lateinit var picture823: String
    private val sample823 = Base64.decode(
        "UklGRqgAAABXRUJQVlA4WAoAAAASAAAA/wEA/wAAQU5JTQYAAAAAAAAAAABBTk1GOgAAAAAAAAAAAP8BAP8AALQAAA" +
        "JWUDhMIgAAAC//wT8QDxDzH/MfDDJpm/k3vXNMQSL6PwHh/713/gM+7wdBTk1GOgAAAAAAAAAAAP8BAP8AALQAAAJW" +
        "UDhMIgAAAC//wT8QDzD/EfMfDDJpm/k3vXNMQSL6PwHh/713/gM+7wc=", Base64.DEFAULT)
    private val phase823 get() = File(app823.filesDir, "backdrop823-motion-phase")
    private fun scale823() = Settings.Global.getFloat(app823.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE, 1f)

    @Before fun own823() {
        assertEquals("com.goldenageretro.launcher.proof", app823.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("backdrop823-mode"))
        assertFalse(phase823.exists())
        val expected823 = checkNotNull(InstrumentationRegistry.getArguments().getString("backdrop823-scale")).toFloat()
        assertEquals(expected823, scale823(), 0f)
        val tab823 = hasText(app823.getString(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui823.waitUntil(20000) { ui823.onAllNodes(tab823).fetchSemanticsNodes().isNotEmpty() }
        root823 = File(app823.cacheDir, "backdrop823-" + UUID.randomUUID()).apply { check(mkdir()) }
        AppearancePictures.testRoot = File(root823, "pictures")
        Appearance.load(File(root823, "look.json"))
        val stored823 = AppearancePictures.store(app823, sample823)
        assertEquals(null, stored823.second)
        picture823 = checkNotNull(stored823.first)
        assertTrue(Appearance.setBackdrop(ScreenScope.BOTH, picture823))
    }

    @After fun release823() {
        if (::root823.isInitialized) {
            ui823.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            ui823.activityRule.scenario.onActivity { it.setContent {} }
            ui823.waitForIdle()
            if (::picture823.isInitialized) {
                assertArrayEquals(sample823, AppearancePictures.original(app823, picture823))
            }
            AppearancePictures.testRoot = null
            Appearance.load(app823)
            check(root823.canonicalFile.parentFile == app823.cacheDir.canonicalFile)
            check(root823.name.startsWith("backdrop823-"))
            check(root823.deleteRecursively())
        }
        if (phase823.exists()) check(phase823.delete())
    }

    private fun mount823() {
        ui823.activityRule.scenario.onActivity { activity823 ->
            activity823.setContent {
                Box(Modifier.fillMaxSize()) {
                    if (visible823.value) {
                        val consumed823 = appearanceBackdrop(theme823, ScreenScope.MAIN)
                        Copy(if (consumed823) "backdrop823ready" else "backdrop823loading", theme823,
                            MetricRole.CAPTION, ColorRole.TEXT)
                    }
                }
            }
        }
        ui823.waitForIdle()
        ui823.waitUntil(15000) {
            ui823.onAllNodes(hasText("backdrop823ready")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun animations823(): List<AnimatedImageDrawable> {
        val found823 = mutableListOf<AnimatedImageDrawable>()
        fun visit823(view823: View) {
            if (view823 is ImageView) {
                val drawable823 = view823.drawable
                if (drawable823 is AnimatedImageDrawable) found823 += drawable823
            }
            if (view823 is ViewGroup) {
                var index823 = 0
                while (index823 < view823.childCount) { visit823(view823.getChildAt(index823)); index823++ }
            }
        }
        ui823.activityRule.scenario.onActivity { visit823(it.window.decorView) }
        return found823
    }

    private fun running823(drawable823: AnimatedImageDrawable): Boolean {
        var active823 = false
        instrumentation823.runOnMainSync { active823 = drawable823.isRunning }
        return active823
    }

    private fun wait823(label823: String, condition823: () -> Boolean) {
        val deadline823 = SystemClock.uptimeMillis() + 5000
        while (!condition823() && SystemClock.uptimeMillis() < deadline823) Thread.sleep(25)
        assertTrue(label823, condition823())
    }

    private fun started823(): AnimatedImageDrawable {
        wait823("native823animationVisible") { animations823().size == 1 }
        val drawable823 = animations823().single()
        wait823("native823animationRunning") { running823(drawable823) }
        return drawable823
    }

    @Test fun aNativeAnimationStopsWhilePausedAndDisposedAndResumesOnlyInFront() {
        assertEquals(1f, scale823(), 0f)
        mount823(); val original823 = started823()
        ui823.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        wait823("native823pausedMustStop") { !running823(original823) }
        ui823.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui823.waitForIdle(); val resumed823 = started823()
        ui823.runOnIdle { visible823.value = false }
        ui823.waitForIdle()
        wait823("native823disposedMustStop") { !running823(resumed823) }
        assertTrue(animations823().isEmpty())
    }

    @Test fun bActualReducedMotionMountUsesStaticFallbackAndNeverStartsNativeView() {
        assertEquals(0f, scale823(), 0f)
        mount823()
        assertTrue(animations823().isEmpty())
        assertEquals(0f, scale823(), 0f)
        assertArrayEquals(sample823, AppearancePictures.original(app823, picture823))
    }

    private fun phase823(value823: String) {
        FileOutputStream(phase823).use { output823 ->
            output823.write(value823.toByteArray(Charsets.US_ASCII)); output823.fd.sync()
        }
    }

    @Test fun cLiveMotionSettingStopsWithoutRemountAndHiddenEnableWaitsForResume() {
        assertEquals(1f, scale823(), 0f)
        mount823(); val original823 = started823()
        phase823("disable823")
        wait823("operator823actualScaleZero") { scale823() == 0f }
        wait823("native823liveReducedMotionMustStop") { !running823(original823) }
        ui823.waitForIdle(); assertTrue(animations823().isEmpty())
        ui823.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        phase823("enable823")
        wait823("operator823actualScaleOne") { scale823() == 1f }
        assertFalse(running823(original823))
        ui823.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui823.waitForIdle(); val current823 = started823()
        ui823.runOnIdle { visible823.value = false }; ui823.waitForIdle()
        wait823("native823finalDisposalMustStop") { !running823(current823) }
    }
}
