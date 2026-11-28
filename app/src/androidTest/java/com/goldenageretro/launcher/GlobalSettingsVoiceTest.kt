/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.NetworkChoice
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.apps.InstalledApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**416: every normal page uses native Y and the selected Android service; controlled text, not live speech. */
@RunWith(AndroidJUnit4::class)
class GlobalSettingsVoiceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixture get() = "${instrumentation.context.packageName}/" +
        if (InstrumentationRegistry.getArguments().getString("settings418_phrase") != null) {
            "com.goldenageretro.launcher.BareSettingsRecognitionFixture"
        } else FIXTURE
    private fun text(id: Int) = context.getString(id)
    private fun present(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    private fun key(action: Int, started: Long) {
        assertTrue("native Y event admitted", instrumentation.uiAutomation.injectInputEvent(
            KeyEvent(started, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_BUTTON_Y,
                0, 0, KeyEvent.KEYCODE_UNKNOWN, 0, 0, InputDevice.SOURCE_GAMEPAD), true))
    }

    private fun phase(value: String) {
        instrumentation.sendStatus(1, Bundle().apply { putString("apps405_phase", value) })
    }

    @Test fun bbsYOpensAndroidSettings() = exercise(R.string.bbs_tab)
    @Test fun libraryYOpensAndroidSettings() = exercise(R.string.library)
    @Test fun manualYOpensAndroidSettings() = exercise(R.string.manual)
    @Test fun settingsYOpensAndroidSettings() = exercise(R.string.settings)
    @Test fun voiceSectionYOpensAndroidSettings() = exercise(R.string.settings, voiceSection = true)

    private fun exercise(tab: Int, voiceSection: Boolean = false) {
        assertTrue("owned emulator fixture only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals("exact selected fixture", fixture,
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service"))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertTrue("production voice preference is enabled", VoiceSwitch.on(context))
        assertEquals("no alternate recognizer substitution", Recognizer.NetworkOnly, VoiceCapture.available(context))
        assertEquals("production input admission", VoiceInput.Available, VoiceInputCapability.check(context))
        val settingsApp = InstalledApps(context).list().single { it.component.packageName == "com.android.settings" }
        // 416 qualifies ACTION_SETTINGS, whose component can differ from the launcher's icon activity (458).
        val resolved = context.packageManager.resolveActivity(Intent(Settings.ACTION_SETTINGS), 0)?.activityInfo
        assertNotNull("the public Android Settings route resolves before any input", resolved)
        assertTrue("the public Settings component is enabled and exported", resolved!!.enabled && resolved.exported)
        assertEquals("the independently resolved route belongs to the installed Settings app",
            settingsApp.component.packageName, resolved.packageName)
        val settings = ComponentName(resolved.packageName, resolved.name)
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text(tab)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText(text(tab)).filter(hasClickAction()).onFirst().performClick()
        ui.waitUntil(15_000) { ui.activity.hasWindowFocus() }
        if (voiceSection) {
            // Settings shows one group at a time since baseline 882; Voice search is under Device and controls.
            selectSettingsCategory(ui, SettingsCategory882.DEVICE)
            ui.waitUntil(15_000) { ui.onAllNodesWithText(text(R.string.voice_title)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodesWithText(text(R.string.voice_title)).filter(hasClickAction()).onFirst().performClick()
        }
        ui.waitForIdle()
        val before = sessionChoice
        var held: Long? = null
        try {
            ui.runOnUiThread { sessionChoice = NetworkChoice.Unasked }
            val question = SystemClock.uptimeMillis()
            key(KeyEvent.ACTION_DOWN, question)
            key(KeyEvent.ACTION_UP, question)
            try {
                ui.waitUntil(5_000) { present(R.string.voice_network_use) }
            } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("Missing network question: page=$tab voice=$voiceSection " +
                    "lifecycle=${ui.activity.lifecycle.currentState} nativeFocus=${ui.activity.hasWindowFocus()} " +
                    "viewFocus=${ui.activity.window.decorView.hasWindowFocus()} handler=${ui.activity.unhandledY != null} " +
                    "root=${instrumentation.uiAutomation.rootInActiveWindow?.packageName}\n" +
                    shell("dumpsys activity activities"), failure)
            }
            ui.onAllNodesWithText(text(R.string.voice_network_use)).filter(hasClickAction()).onFirst()
                .assertIsDisplayed().performClick()
            ui.waitUntil(5_000) { !present(R.string.voice_network_use) && ui.activity.hasWindowFocus() }
            val started = SystemClock.uptimeMillis()
            held = started
            key(KeyEvent.ACTION_DOWN, started)
            ui.waitUntil(5_000) { (present(R.string.browser_listening) || present(R.string.voice_listening)) }
            ui.waitUntil(5_000) {
                shell("dumpsys activity service $fixture").contains("APPS405_NATIVE_STARTS=1")
            }
            InstrumentationRegistry.getArguments().getString("settings418_phrase")?.let { phrase ->
                val words = when (phrase) {
                    "settings" -> "Settings"
                    "android-settings" -> "Android Settings"
                    "go-settings" -> "Go Settings"
                    "go-to-android-settings" -> "Go to Android Settings"
                    "go-to-settings" -> "Go To Settings"
                    else -> error("Unreviewed test phrase")
                }
                assertTrue("exact selected owner phrase", shell(
                    "dumpsys activity service $fixture settings418-phrase=$phrase").contains("SETTINGS418_WORDS=$words"))
            }
            phase("native_started")
            assertEquals("no external app before release", context.packageName,
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString())
            key(KeyEvent.ACTION_UP, started)
            held = null
            phase("released")
            ui.waitUntil(15_000) {
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == settings.packageName
            }
            // Android 11 names the line mResumedActivity; Android 13 and later list ResumedActivity: and per-display
            // Resumed: lines only (OdinRouteCheck found the same). The resolved entry may be an activity-alias, which the
            // activity manager can list under its target class; either names the same selected component.
            val resumed = shell("dumpsys activity activities").lineSequence()
                .filter { "ResumedActivity" in it || it.trimStart().startsWith("Resumed:") }.toList()
            // The reverse also holds: Android 11 resumed the Settings task under its `.Settings` alias while the route
            // named the alias's target (nightly 10-13 to 10-15). A resumed name counts when it is, or aliases, the
            // selected activity.
            val target = resolved.targetActivity ?: resolved.name
            val named = resumed.flatMap { line -> COMPONENT.findAll(line).map { it.value }.toList() }
                .mapNotNull { ComponentName.unflattenFromString(it) }
            val same = named.any { name ->
                name.packageName == settings.packageName && runCatching {
                    context.packageManager.getActivityInfo(name, 0).let { it.targetActivity ?: it.name }
                }.getOrNull() == target
            }
            assertTrue("the exact selected native component resumed: $settings ($target) in $resumed", same)
            phase("exact_component_resumed")
        } finally {
            if (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName) {
                held?.let { key(KeyEvent.ACTION_UP, it) }
            }
            shell("am start -n ${context.packageName}/com.goldenageretro.launcher.MainActivity")
            ui.runOnUiThread { sessionChoice = before }
        }
    }

    private companion object {
        const val FIXTURE = "com.goldenageretro.launcher.AppsRecognitionFixture"
        /** A component as the activity manager prints it: package/class, the class possibly short (".Settings"). */
        val COMPONENT = Regex("""[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+""")
    }
}
