/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.goldenageretro.launcher.R

/**
 * Reviewed official installation guidance, separate from installed/qualified launch routes (398, INV-377).
 * A website handoff never establishes emulator availability, installation or gameplay. Only an explicit foreground
 * action opens it. Addresses are fixed reviewed HTTPS pages, never game metadata or an automatically opened fallback.
 */
internal class EmulatorInstallHelp private constructor(
    val label: Int, val explanation: Int, val address: String,
) {
    /** True means Android accepted the website request only; a missing or refusing browser returns false. */
    fun open(context: Context): Boolean = try {
        if (!address.startsWith("https://")) false else {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, address.toUri())
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    companion object {
        private val switch = EmulatorInstallHelp(
            R.string.launch398_switch_downloads, R.string.launch398_switch_guidance,
            "https://eden-emu.dev/downloads/")

        private val standalone = mapOf(
            "nintendo-64" to "https://github.com/JoeysRetroHandhelds/Joey64/releases",
            "gamecube" to "https://dolphin-emu.org/download/",
            "wii" to "https://dolphin-emu.org/download/",
            "nintendo-3ds" to "https://azahar-emu.org/",
            "nintendo-ds" to "https://github.com/rafaelvcaetano/melonDS-android/releases",
            "psp" to "https://www.ppsspp.org/download/",
            "playstation-2" to "https://purei.org/downloads.php",
            "wii-u" to "https://github.com/SSimco/Cemu/releases",
        )

        /** Unknown systems deliberately get no guessed, obsolete or third-party APK address. */
        fun forPlatform(platformId: String?): EmulatorInstallHelp? = if (platformId == "switch") switch
            else standalone[platformId]?.let {
                EmulatorInstallHelp(R.string.emulator_setup_downloads, R.string.emulator_setup_install_note, it)
            }
    }
}
