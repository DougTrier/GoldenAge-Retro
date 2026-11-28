/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.display.DisplayManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.appearance.Appearance
import com.goldenageretro.launcher.appearance.AppearancePictures
import com.goldenageretro.launcher.appearance.Look
import com.goldenageretro.launcher.appearance.ScreenScope
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 1053 (INV-640), found on the Thor on 2026-10-28: Theming offers a "Second screen" background and keeps it,
 * but the second screen's resting page always drew the theme's arcade picture. Now it draws the person's picture for
 * that screen, then one for both screens, then the theme's. Measured on a real overlay screen: the resting page's
 * pixels are the picture's solid colour. Forced red: before the fix the arcade picture is drawn instead.
 */
@RunWith(AndroidJUnit4::class)
class CompanionBackdrop1053Test {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var root: File

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    @Before fun privateLookAndOverlay() {
        assertEquals("com.goldenageretro.launcher.proof", context.packageName)
        root = File(context.cacheDir, "companion-backdrop1053-" + UUID.randomUUID()).apply { check(mkdirs()) }
    }

    @After fun cleanUp() {
        OverlayScreens.remove()
        Appearance.resetAll()
        root.deleteRecursively()
    }

    private fun solid(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** The picture under the theme's background shade: red and blue well above green; the arcade art is dark blue. */
    private fun magenta(shade: Int) = Color.red(shade) > Color.green(shade) * 3 && Color.blue(shade) > Color.green(shade) * 3 &&
        Color.red(shade) > 60

    @Test fun theSecondScreenDrawsItsOwnPicture() {
        val magenta = Color.rgb(250, 0, 250)
        val bytes = solid(magenta)
        Appearance.load(context)
        val (hash, refused) = AppearancePictures.store(context, bytes)
        assertEquals("the picture is kept", null, refused)
        assertTrue(Appearance.commit(Look(emptyMap(), mapOf(ScreenScope.COMPANION to hash!!))))
        shell("settings put global overlay_display_devices 1280x720/213")
        val displays = context.getSystemService(DisplayManager::class.java)
        val deadline = System.currentTimeMillis() + 20_000
        while (displays.displays.size < 2 && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertEquals("prerequisite: an overlay screen", 2, displays.displays.size)
        val other = displays.displays.single { it.displayId != android.view.Display.DEFAULT_DISPLAY }.displayId
        // Started as the Home icon starts it; monkey turned the rotation lock off on every start (baseline 1101).
        val home = context.packageManager.getLaunchIntentForPackage(context.packageName)!!.component!!.flattenToShortString()
        shell("am start -n $home -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
        // The resting page is drawn on the overlay; its centre left edge is the background, away from the wordmark.
        var shade = 0
        val until = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < until) {
            // screencap writes the overlay screen's PNG to stdout; read it as bytes.
            val png = instrumentation.uiAutomation.executeShellCommand("screencap -d $other -p").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
            android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size)?.let { image ->
                shade = image.getPixel(image.width / 12, image.height / 2)
                image.recycle()
            }
            if (magenta(shade)) break
            Thread.sleep(500)
        }
        assertTrue("the second screen shows its own picture, saw #" + Integer.toHexString(shade),
            magenta(shade))
    }
}
