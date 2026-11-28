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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.NetworkChoice
import com.goldenageretro.hardware.Recognizer
import com.goldenageretro.hardware.VoiceInput
import com.goldenageretro.launcher.apps.InstalledApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Baseline405: controlled native recognition result, actual hold/UI/app dispatch; not live speech. */
@RunWith(AndroidJUnit4::class)
class AppsNativeVoiceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixture get() = "${instrumentation.context.packageName}/$FIXTURE"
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

    @Test fun nativeHoldAndReleaseOpensTheCurrentSettingsAppThroughTheActualAppsPage() {
        assertTrue("owned emulator fixture only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals("exact selected fixture", fixture,
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service"))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        assertTrue("production voice preference is enabled", VoiceSwitch.on(context))
        assertEquals("no alternate recognizer substitution", Recognizer.NetworkOnly, VoiceCapture.available(context))
        assertEquals("production input admission", VoiceInput.Available, VoiceInputCapability.check(context))
        // An ordinary app, not a voice command word ("open Settings" is the global Android Settings command).
        val target = InstalledApps(context).list().single { it.component.packageName == "com.android.contacts" }
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text(R.string.apps)).filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText(text(R.string.apps)).filter(hasClickAction()).onFirst().performClick()
        ui.waitUntil(15_000) { present(R.string.apps_title) && ui.activity.hasWindowFocus() }
        val before = sessionChoice
        var held: Long? = null
        // INV-513 (baseline 1099): judged by what Goldenage asked Android to start, as Android's own start log records it,
        // and by that app coming to the front; the app's next screen (Android 11 Settings' trampoline to its homepage, in
        // a task it may reuse) is not Goldenage's to answer for. Goldenage starts apps through LauncherApps, a system
        // call no in-process monitor sees. The owned emulator's log only (asserted above).
        shell("logcat -c")
        try {
            ui.runOnUiThread { sessionChoice = NetworkChoice.Unasked }
            val question = SystemClock.uptimeMillis()
            key(KeyEvent.ACTION_DOWN, question)
            key(KeyEvent.ACTION_UP, question)
            ui.waitUntil(5_000) { present(R.string.voice_network_use) }
            ui.onAllNodesWithText(text(R.string.voice_network_use)).filter(hasClickAction()).onFirst().performClick()
            ui.waitUntil(5_000) { !present(R.string.voice_network_use) && ui.activity.hasWindowFocus() }
            val started = SystemClock.uptimeMillis()
            held = started
            key(KeyEvent.ACTION_DOWN, started)
            ui.waitUntil(5_000) { present(R.string.browser_listening) }
            ui.waitUntil(5_000) {
                shell("dumpsys activity service $fixture").contains("APPS405_NATIVE_STARTS=1")
            }
            phase("native_started")
            shell("dumpsys activity service $fixture apps405-phrase=contacts")
            assertEquals("no external app before release", context.packageName,
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString())
            key(KeyEvent.ACTION_UP, started)
            held = null
            phase("released")
            ui.waitUntil(15_000) {
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == target.component.packageName
            }
            val asked = shell("logcat -d -s ActivityTaskManager:I").lineSequence().filter {
                "START u0" in it && "cmp=${target.component.flattenToShortString()}" in it
            }.toList()
            assertEquals("Goldenage asked Android for exactly the selected native component, once: $asked", 1, asked.size)
            assertTrue("asked by Goldenage itself: ${asked.single()}",
                asked.single().contains("from uid ${context.applicationInfo.uid}"))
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
    }
}
